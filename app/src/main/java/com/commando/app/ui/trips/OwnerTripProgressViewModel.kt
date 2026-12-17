package com.commando.app.ui.trips

// AI assistance: Claude Code.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.DeliveryProgressRepository
import com.commando.app.data.repository.orders.DeliveryStage
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.Order
import com.commando.app.model.OrderStatus
import com.commando.app.model.TripStatus
import com.commando.app.model.TripTransition
import com.commando.app.model.blocksTripCompletion
import com.commando.app.ui.common.runUiOperation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Trip-wide progress of the signed-in Commando's trip [tripId], shared by the Home trip card and
 * the map next-stop card. One tap on the next action moves the trip, or all its active orders, one
 * step; only server-confirmed state is displayed.
 *
 * @param initialStatus Status of the trip as last loaded by the screen.
 * @param ordersForTrip Confirmed orders of the trip, e.g. `observeOrdersForTrip(tripId)`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OwnerTripProgressViewModel(
    private val tripId: String,
    initialStatus: TripStatus,
    private val trips: TripRepository,
    private val ordersForTrip: Flow<OrderResult<List<Order>>?>,
    private val delivery: DeliveryProgressRepository,
    private val currentUserId: () -> String?,
    sessionChanges: Flow<String?>,
    private val online: StateFlow<Boolean>,
) : ViewModel() {
  private val user = currentUserId()
  private var ended = user == null
  private val status = MutableStateFlow(initialStatus)
  private val refresh = MutableStateFlow(0)
  private val mutable =
      MutableStateFlow(OwnerTripProgressState(commandoTripStep(initialStatus, emptyList())))
  /** Orders a delivery write applies to: accepted or ready for handoff. */
  private var activeStages: Map<String, DeliveryStage?> = emptyMap()

  /** Confirmed progress of the trip; never ahead of the server. */
  val state: StateFlow<OwnerTripProgressState> = mutable.asStateFlow()

  init {
    viewModelScope.launch {
      sessionChanges.collect {
        if (it != user) {
          ended = true
          mutable.value = OwnerTripProgressState(CommandoTripStep.DONE)
        }
      }
    }
    viewModelScope.launch {
      online
          .combine(refresh) { connected, _ -> connected }
          .collectLatest { connected ->
            mutable.update { it.copy(online = false) }
            if (connected && validSession())
                ordersForTrip
                    .filterNotNull()
                    .flatMapLatest(::withStages)
                    .combine(status) { snapshot, tripStatus -> snapshot to tripStatus }
                    .collect { (snapshot, tripStatus) ->
                      if (validSession()) {
                        activeStages = snapshot?.stages.orEmpty()
                        mutable.update { it.from(snapshot, tripStatus).copy(online = true) }
                      }
                    }
          }
    }
  }

  /** Reconcile transitions performed from another destination. */
  fun syncStatus(confirmed: TripStatus) {
    if (validSession() && confirmed.ordinal > status.value.ordinal) status.value = confirmed
  }

  /** Reattaches the listeners after a read failure, without repeating a write. */
  fun retry() {
    if (validSession()) refresh.value++
  }

  /** Performs [CommandoTripStep.nextAction]; ignored offline, while busy or when not allowed. */
  fun advance() {
    val current = state.value
    val action = current.nextAction ?: return
    if (!current.canAdvance) return
    write { perform(action) }
  }

  /** Tells requesters the Commando is late; allowed while shopping or on the way. */
  fun reportDelay() {
    val current = state.value
    if (
        current.delayed ||
            !current.step.canReportDelay ||
            !current.online ||
            current.failed ||
            current.busy
    )
        return
    write { perform(CommandoTripAction.Deliver(DeliveryStage.DELAYED)) }
  }

  private fun write(operation: suspend () -> Boolean) {
    if (!validSession()) return
    mutable.update { it.copy(busy = true, updateFailed = false) }
    viewModelScope.launch {
      val success = runUiOperation(onFailure = { _ -> false }) { operation() }
      if (validSession()) mutable.update { it.copy(busy = false, updateFailed = !success) }
    }
  }

  private suspend fun perform(action: CommandoTripAction): Boolean =
      when (action) {
        is CommandoTripAction.Transition ->
            when (val result = trips.transitionTrip(tripId, action.transition)) {
              is RepositoryResult.Success -> {
                status.value = result.data.status
                true
              }
              is RepositoryResult.Error -> false
            }
        is CommandoTripAction.Deliver ->
            coroutineScope {
              activeStages
                  .filterValues { confirmed -> canAdvanceDelivery(confirmed, action.stage) }
                  .keys
                  .map { id -> async { delivery.update(id, action.stage) } }
                  .awaitAll()
                  .all { it is RepositoryResult.Success }
            }
      }

  /** Joins the confirmed delivery stage of every active order to the order snapshot. */
  private fun withStages(result: OrderResult<List<Order>>): Flow<TripSnapshot?> {
    val orders = (result as? RepositoryResult.Success)?.data ?: return flowOf(null)
    val mine = orders.filter { it.tripId == tripId }
    val active = mine.filter { it.status in ACTIVE_STATUSES }
    if (active.isEmpty()) return flowOf(TripSnapshot(mine, emptyMap(), readFailed = false))
    return combine(active.map { order -> delivery.observe(order.id) }) { results ->
      TripSnapshot(
          mine,
          active
              .mapIndexed { index, order ->
                order.id to (results[index] as? RepositoryResult.Success)?.data
              }
              .toMap(),
          readFailed = results.any { it is RepositoryResult.Error },
      )
    }
  }

  private fun OwnerTripProgressState.from(
      snapshot: TripSnapshot?,
      tripStatus: TripStatus,
  ): OwnerTripProgressState {
    if (snapshot == null || snapshot.readFailed) return copy(failed = true)
    val counted = snapshot.orders.filter { it.status in COUNTED_STATUSES }
    return copy(
        // Nothing left to deliver: the only step left is ending the trip.
        step =
            if (tripStatus == TripStatus.IN_PROGRESS && snapshot.stages.isEmpty())
                CommandoTripStep.ARRIVED
            // The pre-delay step lives in memory. A new session starts at Shopping when all
            // orders are delayed because their saved delivery stage carries no earlier step.
            else commandoTripStep(tripStatus, snapshot.stages.values, beforeDelay = step),
        delayed = DeliveryStage.DELAYED in snapshot.stages.values,
        hasPending = snapshot.orders.any { it.status == OrderStatus.PENDING },
        orderCount = counted.size,
        deliveredCount = counted.count { it.status == OrderStatus.DELIVERED },
        canComplete = snapshot.orders.none { it.status.blocksTripCompletion() },
        failed = false,
    )
  }

  private fun validSession() = !ended && currentUserId() == user

  private data class TripSnapshot(
      val orders: List<Order>,
      val stages: Map<String, DeliveryStage?>,
      val readFailed: Boolean,
  )

  private companion object {
    val ACTIVE_STATUSES = setOf(OrderStatus.ACCEPTED, OrderStatus.READY_FOR_HANDOFF)
    val COUNTED_STATUSES = ACTIVE_STATUSES + OrderStatus.DELIVERED
  }
}

/**
 * What the trip progress UI shows.
 *
 * @property orderCount Accepted, ready or delivered orders of the trip.
 * @property canComplete False while an order still blocks completing the trip.
 * @property failed A read failed and needs [OwnerTripProgressViewModel.retry].
 * @property updateFailed The last write was not confirmed; the previous step is kept.
 */
data class OwnerTripProgressState(
    val step: CommandoTripStep,
    val delayed: Boolean = false,
    val orderCount: Int = 0,
    val deliveredCount: Int = 0,
    val canComplete: Boolean = false,
    val online: Boolean = false,
    val busy: Boolean = false,
    val failed: Boolean = false,
    val updateFailed: Boolean = false,
    val hasPending: Boolean = false,
) {
  /** The write the next-action button performs, or null once the trip is done. */
  val nextAction: CommandoTripAction?
    get() = step.nextAction

  /** True when the next-action button is enabled. */
  val canAdvance: Boolean
    get() {
      val action = nextAction ?: return false
      val completing =
          action is CommandoTripAction.Transition && action.transition == TripTransition.COMPLETE
      return online && !failed && !busy && (!completing || canComplete)
    }
}
