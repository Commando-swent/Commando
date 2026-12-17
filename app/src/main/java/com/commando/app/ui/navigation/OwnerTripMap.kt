package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex.

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import com.commando.app.R
import com.commando.app.data.location.DeviceLocationProvider
import com.commando.app.data.repository.orders.DeliveryProgressRepository
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.ui.home.HomeTripUiState
import com.commando.app.ui.home.HomeViewModel
import com.commando.app.ui.map.*
import com.commando.app.ui.map.MapFloatingSurface
import com.commando.app.ui.map.MapLocationHost
import com.commando.app.ui.map.TripMapScreen
import com.commando.app.ui.map.TripMapUiState
import com.commando.app.ui.orders.SessionOrderViewModel
import com.commando.app.ui.trips.CommandoTripStep
import com.commando.app.ui.trips.TripDetailsUiState
import com.commando.app.ui.trips.TripDetailsViewModel
import com.commando.app.ui.trips.localizedPlaceName
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.StateFlow

@Composable
internal fun OwnerTripMap(
    entry: NavBackStackEntry,
    nav: NavHostController,
    trips: TripRepository,
    orders: SessionOrderViewModel,
    userId: String,
    locationProvider: DeviceLocationProvider?,
    online: StateFlow<Boolean>,
    deliveryFactory: ((() -> String?) -> DeliveryProgressRepository)?,
) {
  val home: HomeViewModel = viewModel(entry, key = "map-current-trip") { HomeViewModel(trips) }
  val current by home.uiState.collectAsStateWithLifecycle()
  RefreshOnResume(home, home::refresh)
  val trip = (current as? HomeTripUiState.Content)?.trip?.takeIf { it.ownerId == userId }
  if (trip == null) {
    MapLocationHost(orders.currentUserId() != userId, locationProvider, showOnOpen = true) {
        position,
        locate ->
      TripMapScreen(
          TripMapUiState.Content(emptyList()),
          home::refresh,
          {},
          {},
          {},
          { nav.popBackStack() },
          locationState = position,
          onLocate = locate,
          ownerControls = {
            MapFloatingSurface(Modifier.fillMaxWidth()) {
              Column(Modifier.padding(14.dp)) {
                when (current) {
                  HomeTripUiState.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                  is HomeTripUiState.Error ->
                      TextButton(home::refresh) { Text(stringResource(R.string.trips_retry)) }
                  else ->
                      Text(
                          stringResource(R.string.map_no_current_trip),
                          style = MaterialTheme.typography.bodyMedium,
                      )
                }
              }
            }
          },
      )
    }
  } else
      key(trip.id) {
        ActiveOwnerTripMap(
            entry,
            nav,
            trips,
            orders,
            userId,
            locationProvider,
            online,
            deliveryFactory,
            trip,
            home::refresh,
        )
      }
}

@Composable
private fun ActiveOwnerTripMap(
    entry: NavBackStackEntry,
    nav: NavHostController,
    trips: TripRepository,
    orders: SessionOrderViewModel,
    userId: String,
    locationProvider: DeviceLocationProvider?,
    online: StateFlow<Boolean>,
    deliveryFactory: ((() -> String?) -> DeliveryProgressRepository)?,
    trip: Trip,
    refresh: () -> Unit,
) {
  val tripModel: TripDetailsViewModel =
      viewModel(entry, key = "map-trip/${trip.id}") {
        TripDetailsViewModel(
            trips,
            trip.id,
            currentUserId = orders::currentUserId,
            sessionChanges = orders.sessionChanges,
            online = online,
        )
      }
  val current = tripModel.uiState.collectAsStateWithLifecycle().value as? TripDetailsUiState.Content
  RefreshOnResume(tripModel, tripModel::retry)
  val activeTrip = current?.trip ?: trip
  LaunchedEffect(current?.trip?.status) {
    if (current?.trip?.status in setOf(TripStatus.COMPLETED, TripStatus.CANCELLED)) refresh()
  }
  val progress =
      rememberOwnerTripProgress(nav, entry, activeTrip, trips, orders, online, deliveryFactory) {
        tripModel.retry()
        refresh()
      }
  val minutes = rememberMinutesUntil(activeTrip.returnAt)
  val openTrip: () -> Unit = { nav.navigate(CommandoScreens.tripDetailsRoute(activeTrip.id)) }
  val headingToHandoff =
      progress?.state?.step?.let { it >= CommandoTripStep.ON_THE_WAY }
          ?: (activeTrip.status == TripStatus.IN_PROGRESS)
  val destination = if (headingToHandoff) activeTrip.handoffLocation else activeTrip.store
  MapLocationHost(
      orders.currentUserId() != userId,
      locationProvider,
      showOnOpen = true,
      followInForeground = true,
  ) { position, locate ->
    TripMapScreen(
        TripMapUiState.Content(emptyList()),
        tripModel::retry,
        {},
        {},
        {},
        { nav.popBackStack() },
        locationState = position,
        onLocate = locate,
        ownerTrip = activeTrip,
        ownerDestination = destination,
        ownerHeader =
            progress?.let { p -> { MapTripPill(p.state.step, p.state.delayed, minutes) } },
        ownerControls = {
          if (progress != null) {
            val state = progress.state
            val time =
                DateTimeFormatter.ofPattern("HH:mm", LocalConfiguration.current.locales[0])
                    .withZone(ZoneId.systemDefault())
            val (figure, caption) =
                when (state.step) {
                  CommandoTripStep.OPEN ->
                      time.format(activeTrip.scheduledAt) to R.string.commando_trip_figure_opens
                  CommandoTripStep.SHOPPING ->
                      pluralStringResource(
                          R.plurals.commando_trip_figure_orders,
                          state.orderCount,
                          state.orderCount,
                      ) to null
                  CommandoTripStep.ON_THE_WAY ->
                      activeTrip.returnAt?.let(time::format) to R.string.commando_trip_figure_return
                  CommandoTripStep.ARRIVED ->
                      if (state.orderCount == 0) null to null
                      else
                          stringResource(
                              R.string.commando_trip_figure_ratio,
                              state.deliveredCount,
                              state.orderCount,
                          ) to R.string.commando_trip_figure_handed
                  CommandoTripStep.DONE -> null to null
                }
            MapNextStopCard(
                state,
                localizedPlaceName(destination),
                headingToHandoff,
                figure,
                caption?.let { stringResource(it) },
                onManageTrip = openTrip,
            )
          } else
              MapFloatingSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                  Text(localizedPlaceName(destination), style = MaterialTheme.typography.titleSmall)
                  TextButton(openTrip) { Text(stringResource(R.string.home_manage_trip)) }
                }
              }
        },
    )
  }
}
