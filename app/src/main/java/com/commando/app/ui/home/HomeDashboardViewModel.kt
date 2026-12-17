package com.commando.app.ui.home

// AI assistance: OpenAI Codex.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderNegotiationRepository
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.model.Order
import com.commando.app.model.OrderStatus
import com.commando.app.model.Trip
import com.commando.app.ui.common.runUiOperation
import com.commando.app.ui.navigation.AppMode
import com.commando.app.ui.navigation.SessionDependencies
import com.commando.app.ui.orders.MyOrderRow
import com.commando.app.ui.orders.MyOrdersUiState
import com.commando.app.ui.orders.MyOrdersViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** The Home cards shown for the signed-in account and current role. */
internal data class HomeDashboardState(
    val tripState: HomeTripUiState = HomeTripUiState.Empty,
    val ownedTrip: Trip? = null,
    val requesterOrders: MyOrdersUiState? = null,
    val incomingOrders: List<Order> = emptyList(),
    val requesterNames: Map<String, String> = emptyMap(),
    val orderUpdates: Map<String, HomeOrderUpdate> = emptyMap(),
    val trackableOrderId: String? = null,
)

internal class HomeOrderUpdateRepositories(
    val negotiation: Lazy<OrderNegotiationRepository>?,
    val payments: Lazy<PaymentRepository>?,
    val replacements: Lazy<SubstitutionRepository>?,
)

/** Ties order listeners and reads to the resumed Home destination and its signed-in account. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class HomeDashboardViewModel(
    private val userId: String,
    private val session: SessionDependencies,
    private val home: HomeViewModel,
    private val myOrders: MyOrdersViewModel,
    mode: Flow<AppMode>,
    online: StateFlow<Boolean>,
    private val updates: HomeOrderUpdateRepositories,
) : ViewModel() {
  private val orders = session.orders.repository
  val uiState =
      combine(mode.distinctUntilChanged(), online, session.orders.sessionChanges) {
              role,
              connected,
              identity ->
            Triple(role, connected, identity)
          }
          .distinctUntilChanged()
          .flatMapLatest { (role, connected, identity) ->
            when {
              identity != userId -> flowOf(HomeDashboardState())
              role == AppMode.Requester -> requesterDashboard(connected)
              else -> commandoDashboard(connected)
            }
          }
          .stateIn(
              viewModelScope,
              SharingStarted.WhileSubscribed(replayExpirationMillis = 0),
              HomeDashboardState(),
          )

  private fun commandoDashboard(connected: Boolean): Flow<HomeDashboardState> =
      home.uiState.flatMapLatest { state ->
        val trip = (state as? HomeTripUiState.Content)?.trip?.takeIf { it.ownerId == userId }
        val ownerState =
            if (state is HomeTripUiState.Content && trip == null) HomeTripUiState.Empty else state
        val base = HomeDashboardState(tripState = ownerState, ownedTrip = trip)
        if (trip == null || !connected) flowOf(base)
        else
            orders
                .observeOrdersForTrip(trip.id)
                .map { result ->
                  (result as? RepositoryResult.Success)?.data.orEmpty().filter {
                    it.tripId == trip.id
                  }
                }
                .distinctUntilChanged()
                .flatMapLatest { incoming ->
                  combine(requesterNames(incoming), orderUpdates(incoming, requester = false)) {
                      names,
                      labels ->
                    base.copy(
                        incomingOrders = incoming,
                        requesterNames = names,
                        orderUpdates = labels,
                    )
                  }
                }
                .onStart { emit(base) }
      }

  private fun requesterDashboard(connected: Boolean): Flow<HomeDashboardState> {
    // A reload recreates the row listeners. Remember the remote change across that reload so
    // an eventually consistent list cannot send Home into an immediate refresh loop.
    val requested = mutableMapOf<String, Pair<Int, OrderStatus>>()
    return myOrders.uiState
        .map { it.forRequester(userId) }
        .distinctUntilChanged()
        .flatMapLatest { state ->
          val rows =
              (state as? MyOrdersUiState.Content)
                  ?.takeIf { it.confirmedAt == null }
                  ?.activeOrders
                  .orEmpty()
          if (!connected || rows.isEmpty()) flowOf(requesterState(state, rows, emptyMap()))
          else
              channelFlow {
                rows.forEach { row ->
                  launch {
                    orders.observeOrder(row.order.id).collect { result ->
                      val confirmed = (result as? RepositoryResult.Success)?.data
                      if (
                          confirmed != null &&
                              session.orders.currentUserId() == userId &&
                              shouldRefreshHomeOrder(userId, row.order, confirmed)
                      ) {
                        val version = confirmed.revision to confirmed.status
                        if (requested[confirmed.id] != version) {
                          requested[confirmed.id] = version
                          myOrders.retry()
                        }
                      }
                    }
                  }
                }
                orderUpdates(rows.map(MyOrderRow::order), requester = true).collect { labels ->
                  send(requesterState(state, rows, labels))
                }
              }
        }
  }

  private fun requesterState(
      orders: MyOrdersUiState,
      rows: List<MyOrderRow>,
      labels: Map<String, HomeOrderUpdate>,
  ): HomeDashboardState {
    val first = rows.firstOrNull { labels[it.order.id]?.action != null } ?: rows.firstOrNull()
    val trackable = first?.takeIf { it.trip?.id == it.order.tripId }?.order?.id
    return HomeDashboardState(
        requesterOrders = orders,
        orderUpdates = labels,
        trackableOrderId = trackable,
    )
  }

  private fun requesterNames(incoming: List<Order>): Flow<Map<String, String>> = flow {
    emit(emptyMap())
    emit(
        incoming
            .map(Order::requesterId)
            .distinct()
            .mapNotNull { id ->
              runUiOperation(onFailure = { null }) {
                session.publicProfiles.value.getDisplayName(id)?.let { id to it }
              }
            }
            .toMap()
    )
  }

  private fun orderUpdates(
      visible: List<Order>,
      requester: Boolean,
  ): Flow<Map<String, HomeOrderUpdate>> =
      if (visible.isEmpty()) flowOf(emptyMap())
      else
          flow {
            emit(emptyMap())
            val accepted = visible.any { it.status == OrderStatus.ACCEPTED }
            emitAll(
                observeHomeOrderUpdates(
                    visible,
                    userId,
                    requester,
                    updates.negotiation
                        ?.takeIf { visible.any { it.status == OrderStatus.PENDING } }
                        ?.value,
                    updates.payments?.takeIf { accepted }?.value,
                    updates.replacements?.takeIf { requester && accepted }?.value,
                )
            )
          }
}

/** Home reloads a row only after a confirmed update for that same requester's order. */
internal fun shouldRefreshHomeOrder(userId: String, current: Order, confirmed: Order?): Boolean =
    confirmed != null &&
        confirmed.id == current.id &&
        confirmed.requesterId == userId &&
        (confirmed.revision > current.revision ||
            (confirmed.revision == current.revision && confirmed.status != current.status))
