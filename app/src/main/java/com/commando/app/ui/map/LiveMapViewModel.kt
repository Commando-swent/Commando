package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.CommandoPositionRepository
import com.commando.app.data.repository.orders.OrderNegotiationRepository
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.*
import com.commando.app.ui.common.runUiOperation
import com.commando.app.ui.home.observeHomeOrderUpdates
import com.commando.app.ui.session.SessionGuard
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** One person retains all associated trips/orders even when its position cannot be displayed. */
data class LiveCommando(
    val ownerId: String,
    val trips: List<Trip>,
    val orders: List<Order> = emptyList(),
    val position: CommandoPosition? = null,
    val positionUnavailable: Boolean = false,
    val positionTripId: String? = null,
)

/** Campus exploration and private tracking are separate views of the same map. */
enum class LiveMapMode {
  DISCOVERY,
  TRACKING,
}

/** Loading and error states apply to the visible map view. */
sealed interface LiveMapState {
  data object Loading : LiveMapState

  data object Unavailable : LiveMapState

  data class Content(
      val mode: LiveMapMode,
      val commandos: List<LiveCommando>,
      val criteriaProblem: CriteriaProblem? = null,
  ) : LiveMapState
}

/** Session-bound live map state; the screen owner starts/stops it with foreground visibility. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveMapViewModel(
    private val orders: OrderRepository,
    private val trips: TripRepository,
    private val positions: CommandoPositionRepository,
    currentUserId: () -> String?,
    sessionChanges: Flow<String?>,
    private val selectedPoint: StateFlow<Location?> = MutableStateFlow(null),
    private val criteria: StateFlow<TripSearchCriteria> = MutableStateFlow(TripSearchCriteria()),
    private val clock: Clock = Clock.systemDefaultZone(),
    initialMode: LiveMapMode? = null,
    private val preferredOrderId: String? = null,
    online: StateFlow<Boolean> = MutableStateFlow(true),
    negotiation: Lazy<OrderNegotiationRepository>? = null,
    payments: Lazy<PaymentRepository>? = null,
    replacements: Lazy<SubstitutionRepository>? = null,
) : ViewModel() {
  private val session = SessionGuard(currentUserId)
  private val mutableState = MutableStateFlow<LiveMapState>(LiveMapState.Loading)
  val uiState = mutableState.asStateFlow()
  private val requestedMode = MutableStateFlow(initialMode)
  val selectedMode = requestedMode.asStateFlow()

  /** A foreground collector enables the updates for confirmed deliveries shown on this map. */
  val orderUpdates =
      combine(uiState, online) { state, connected ->
            val tracking =
                (state as? LiveMapState.Content)?.takeIf { it.mode == LiveMapMode.TRACKING }
            if (!connected || session.hasEnded() || tracking == null) emptyList()
            else tracking.commandos.flatMap { it.orders }.distinctBy(Order::id)
          }
          .distinctUntilChanged()
          .flatMapLatest { displayed ->
            if (displayed.isEmpty()) flowOf(emptyMap())
            else
                flow {
                  emit(emptyMap())
                  emitAll(
                      observeHomeOrderUpdates(
                          displayed,
                          checkNotNull(session.initialUserId),
                          requester = true,
                          negotiation =
                              negotiation
                                  ?.takeIf { displayed.any { it.status == OrderStatus.PENDING } }
                                  ?.value,
                          payments =
                              payments
                                  ?.takeIf { displayed.any { it.status == OrderStatus.ACCEPTED } }
                                  ?.value,
                          replacements =
                              replacements
                                  ?.takeIf { displayed.any { it.status == OrderStatus.ACCEPTED } }
                                  ?.value,
                          clock = clock,
                      )
                  )
                }
          }
          .stateIn(
              viewModelScope,
              SharingStarted.WhileSubscribed(replayExpirationMillis = 0),
              emptyMap(),
          )

  fun selectMode(mode: LiveMapMode) {
    if (!session.hasEnded()) requestedMode.value = mode
  }

  private var observer: Job? = null
  private var generation = 0L

  init {
    viewModelScope.launch { sessionChanges.collect { if (session.hasEnded(it)) stop() } }
  }

  /** Retry replaces every subscription. An ended session can never restart this instance. */
  fun start() {
    val previous = observer
    stop()
    if (session.initialUserId == null || session.hasEnded()) return
    val epoch = generation
    observer = viewModelScope.launch {
      previous?.join()
      runUiOperation(onFailure = { _ -> show(LiveMapState.Unavailable, epoch) }) {
        requestedMode.collectLatest { mode ->
          show(LiveMapState.Loading, epoch)
          if (mode == LiveMapMode.DISCOVERY) discover(epoch) else observeOrders(mode, epoch)
        }
      }
    }
  }

  private suspend fun observeOrders(mode: LiveMapMode?, epoch: Long) {
    orders.observeMyOrders().collectLatest { result ->
      show(LiveMapState.Loading, epoch)
      when (result) {
        null -> Unit
        is RepositoryResult.Error -> show(LiveMapState.Unavailable, epoch)
        is RepositoryResult.Success -> {
          check(result.data.all { it.requesterId == session.initialUserId })
          val active = result.data.filter { it.status.isActiveForTracking() }
          if (active.isEmpty() && mode == null) discover(epoch) else track(active, epoch)
        }
      }
    }
  }

  private suspend fun discover(epoch: Long) {
    trips.observeUpcomingTrips().collectLatest { result ->
      when (result) {
        null -> show(LiveMapState.Loading, epoch)
        is RepositoryResult.Error -> show(LiveMapState.Unavailable, epoch)
        is RepositoryResult.Success ->
            combine(selectedPoint, criteria, ticks()) { point, filters, now ->
                  val eligible =
                      result.data.filter {
                        it.status == TripStatus.PUBLISHED &&
                            !it.isFull &&
                            it.scheduledAt > now &&
                            it.ownerId != session.initialUserId
                      }
                  DiscoverySelection(
                      searchTrips(eligible, point, filters, now, clock.zone),
                      criteriaProblem(filters, now, clock.zone),
                  )
                }
                .distinctUntilChanged()
                .collectLatest { selection ->
                  val people =
                      selection.trips
                          .groupBy { it.ownerId }
                          .map { (uid, owned) -> LiveCommando(uid, owned) }
                  observePeople(people, LiveMapMode.DISCOVERY, epoch, selection.problem)
                }
      }
    }
  }

  private suspend fun track(active: List<Order>, epoch: Long) {
    val associated =
        active
            .map { it.tripId }
            .distinct()
            .map { id ->
              val trip = (trips.getTripById(id) as? RepositoryResult.Success)?.data
              check(
                  trip?.id == id &&
                      trip.ownerId.isNotBlank() &&
                      trip.ownerId != session.initialUserId
              )
              trip
            }
    val people =
        associated
            .groupBy { it.ownerId }
            .map { (uid, owned) ->
              LiveCommando(
                  uid,
                  owned,
                  active.filter { order -> owned.any { it.id == order.tripId } }.sortedBy { it.id },
              )
            }
    observePeople(people, LiveMapMode.TRACKING, epoch)
  }

  private suspend fun observePeople(
      people: List<LiveCommando>,
      mode: LiveMapMode,
      epoch: Long,
      problem: CriteriaProblem? = null,
  ) {
    val updates =
        people
            .sortedBy { it.ownerId }
            .map { person ->
              val fixes =
                  if (mode == LiveMapMode.TRACKING) trackingFixes(person)
                  else {
                    val streams =
                        person.trips.map { trip ->
                          flow { emitAll(positions.observeDiscovery(person.ownerId, trip.id)) }
                              .catch { emit(null) }
                        }
                    combine(streams) { values ->
                          values.filterNotNull().maxByOrNull { it.capturedAt }
                        }
                        .map { person.copy(position = it) }
                  }
              fixes.onStart { emit(person) }.catch { emit(person.copy(positionUnavailable = true)) }
            }
    val live = if (updates.isEmpty()) flowOf(emptyList()) else combine(updates) { it.toList() }
    combine(live, selectedPoint, ticks()) { commandos, point, _ ->
          val now = clock.instant()
          val origin = point?.takeIf { it.hasValidCoordinates() } ?: CAMPUS_DISCOVERY_CENTER
          val current = commandos.mapNotNull { person ->
            val fix = person.position?.takeIf { it.isFresh(now) }
            if (mode == LiveMapMode.TRACKING)
                return@mapNotNull person.copy(
                    position = fix,
                    positionTripId = person.positionTripId.takeIf { fix != null },
                )
            val nearbyFix = fix?.takeIf {
              distanceMeters(origin, Location("", it.latitude, it.longitude)) <=
                  HANDOFF_RADIUS_METERS
            }
            val nearbyTrips =
                person.trips.filter {
                  distanceMeters(origin, it.handoffLocation) <= HANDOFF_RADIUS_METERS
                }
            when {
              nearbyFix != null -> person.copy(position = nearbyFix)
              nearbyTrips.isNotEmpty() -> person.copy(trips = nearbyTrips, position = null)
              else -> null
            }
          }
          LiveMapState.Content(mode, current, problem)
        }
        .collect { show(it, epoch) }
  }

  // The rules authorize the exact shared trip, which can change without an order update.
  private fun trackingFixes(person: LiveCommando): Flow<LiveCommando> = flow {
    val witnesses = person.orders.sortedBy { it.id != preferredOrderId }.distinctBy { it.tripId }
    while (currentCoroutineContext().isActive) {
      for (order in witnesses) {
        emitAll(
            flow { emitAll(positions.observe(person.ownerId, order.id)) }
                .map {
                  person.copy(
                      position = it,
                      positionTripId = order.tripId.takeIf { _ -> it != null },
                  )
                }
                .catch { emit(person.copy(positionUnavailable = true)) }
        )
      }
      // Retry every witness after exhaustion; delay is cancelled with the owning observation.
      delay(WITNESS_RETRY_MILLIS)
    }
  }

  private suspend fun show(state: LiveMapState, epoch: Long) {
    currentCoroutineContext().ensureActive()
    if (generation == epoch && !session.hasEnded()) mutableState.value = state
  }

  /**
   * Drops coordinates immediately and cancels all child listeners on map/background/session exit.
   */
  fun stop() {
    generation++
    observer?.cancel()
    observer = null
    mutableState.value = LiveMapState.Loading
  }

  private fun ticks(): Flow<Instant> = flow {
    while (currentCoroutineContext().isActive) {
      emit(clock.instant())
      delay(LOCAL_REFRESH_MILLIS)
    }
  }

  private data class DiscoverySelection(val trips: List<Trip>, val problem: CriteriaProblem?)

  companion object {
    const val LOCAL_REFRESH_MILLIS = 1_000L
    const val WITNESS_RETRY_MILLIS = 1_000L
  }
}

/** Campus fallback without a selected delivery point; uses the shared 500 m radius. */
internal val CAMPUS_DISCOVERY_CENTER = Location("EPFL", 46.521, 6.566)
