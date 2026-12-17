package com.commando.app.ui.navigation

// AI assistance: Claude Code.
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import com.commando.app.data.repository.orders.DeliveryProgressRepository
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.ui.orders.SessionOrderViewModel
import com.commando.app.ui.trips.CommandoTripStep
import com.commando.app.ui.trips.OwnerTripProgressState
import com.commando.app.ui.trips.OwnerTripProgressViewModel
import kotlinx.coroutines.flow.StateFlow

/** What a screen needs to draw and drive the trip progress of the signed-in Commando. */
data class OwnerTripProgressBinding(
    val state: OwnerTripProgressState,
    val onAdvance: () -> Unit,
    val onReportDelay: () -> Unit,
    val onRetry: () -> Unit,
)

/**
 * Trip progress of [trip], shared by the Home card and the map card: both screens use the same
 * ViewModel logic, so one tap updates what both show.
 *
 * The session graph retains the shared step across Trip Details, Home and Map, including during a
 * delay. Its listeners stay attached between those destinations while the session is online.
 *
 * @param onTripChanged Called once the trip was closed or ended, so the screen reloads its trip.
 * @return null when delivery progress is not available (no factory, e.g. in some tests).
 */
@Composable
internal fun rememberOwnerTripProgress(
    nav: NavHostController,
    entry: NavBackStackEntry,
    trip: Trip,
    trips: TripRepository,
    orders: SessionOrderViewModel,
    online: StateFlow<Boolean>,
    deliveryFactory: ((() -> String?) -> DeliveryProgressRepository)?,
    onTripChanged: () -> Unit,
): OwnerTripProgressBinding? {
  val factory = deliveryFactory ?: return null
  val owner = remember(entry, nav) { nav.getBackStackEntry(nav.graph.id) }
  val model: OwnerTripProgressViewModel =
      viewModel(owner, key = "trip-progress/${trip.ownerId}/${trip.id}") {
        OwnerTripProgressViewModel(
            tripId = trip.id,
            initialStatus = trip.status,
            trips = trips,
            ordersForTrip = orders.repository.observeOrdersForTrip(trip.id),
            delivery = factory(orders::currentUserId),
            currentUserId = orders::currentUserId,
            sessionChanges = orders.sessionChanges,
            online = online,
        )
      }
  LaunchedEffect(model, trip.status) { model.syncStatus(trip.status) }
  val state by model.state.collectAsStateWithLifecycle()
  // The screen's own copy of the trip is stale once the trip was closed or ended here.
  val tripMoved =
      state.step == CommandoTripStep.DONE ||
          (trip.status == TripStatus.PUBLISHED && state.step != CommandoTripStep.OPEN)
  LaunchedEffect(tripMoved) { if (tripMoved) onTripChanged() }
  return OwnerTripProgressBinding(state, model::advance, model::reportDelay, model::retry)
}
