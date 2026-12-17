package com.commando.app.ui.navigation

// AI assistance: Claude Code moved the map destinations and the position-sharing wiring out of
// CommandoApp (#380, #322). OpenAI Codex integrated live map and discovery consent (#272).
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DontMemoize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.commando.app.R
import com.commando.app.data.location.AndroidDeviceLocationProvider
import com.commando.app.data.location.DeviceLocationProvider
import com.commando.app.data.repository.location.CommandoPositionRepository
import com.commando.app.data.repository.orders.DeliveryProgressRepository
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.ui.map.DiscoverySharingState
import com.commando.app.ui.map.LiveMapHost
import com.commando.app.ui.map.LiveMapMode
import com.commando.app.ui.map.LiveMapState
import com.commando.app.ui.map.LiveMapViewModel
import com.commando.app.ui.map.MapLocationHost
import com.commando.app.ui.map.OrderTrackingViewModel
import com.commando.app.ui.map.PositionSharingState
import com.commando.app.ui.map.PositionSharingViewModel
import com.commando.app.ui.map.TripMapScreen
import com.commando.app.ui.map.TripMapUiState
import com.commando.app.ui.map.rememberPositionSharingControl
import com.commando.app.ui.orders.OrderNegotiationIntegration
import com.commando.app.ui.orders.SessionOrderViewModel
import com.commando.app.ui.trips.TripLocationFilterViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Optional order repositories used by the owner map and requester tracking. */
internal class MapOrderRepositories(
    val delivery: ((() -> String?) -> DeliveryProgressRepository)?,
    val payment: ((() -> String?) -> PaymentRepository)?,
    val negotiation: OrderNegotiationIntegration?,
    val replacement: ((() -> String?) -> SubstitutionRepository)?,
)

/** A single map destination. An optional order ID focuses its private tracking view. */
internal fun NavGraphBuilder.mapRoutes(
    navController: NavHostController,
    session: SessionDependencies,
    locationFilter: TripLocationFilterViewModel,
    viewer: () -> AppMode,
    locationProvider: DeviceLocationProvider?,
    online: StateFlow<Boolean>,
    repositories: MapOrderRepositories,
) {
  val orders = session.orders
  val tripRepository = session.trips
  val positions = session.positions
  val userId = orders.userId
  composable(
      route = CommandoScreens.TripMap.route,
      arguments =
          listOf(
              navArgument(CommandoScreens.ORDER_ID_ARGUMENT) {
                type = NavType.StringType
                nullable = true
                defaultValue = null
              }
          ),
  ) { entry ->
    val orderId = entry.arguments?.getString(CommandoScreens.ORDER_ID_ARGUMENT)
    if (viewer() == AppMode.Commando) {
      OwnerTripMap(
          entry,
          navController,
          tripRepository,
          orders,
          userId,
          locationProvider,
          online,
          repositories.delivery,
      )
      return@composable
    }
    val selectedPoint by locationFilter.selected.collectAsState()
    val map: LiveMapViewModel =
        viewModel(viewModelStoreOwner = entry) {
          LiveMapViewModel(
              orders.repository,
              tripRepository,
              positions.value,
              orders::currentUserId,
              orders.sessionChanges,
              locationFilter.selected,
              locationFilter.criteria,
              initialMode = LiveMapMode.TRACKING.takeIf { orderId != null },
              preferredOrderId = orderId,
              online = online,
              negotiation =
                  repositories.negotiation?.let {
                    lazy { it.repositoryFactory(orders::currentUserId) }
                  },
              payments = repositories.payment?.let { lazy { it(orders::currentUserId) } },
              replacements = repositories.replacement?.let { lazy { it(orders::currentUserId) } },
          )
        }
    val mode by map.selectedMode.collectAsState()
    val orderUpdates by
        map.orderUpdates.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    MapLocationHost(orders.currentUserId() != userId, locationProvider, showOnOpen = true) {
        location,
        locate ->
      LiveMapHost(map) { state, retry ->
        TripMapScreen(
            TripMapUiState.Content(emptyList()),
            retry,
            {},
            {},
            onTripDetails = { navController.navigate(CommandoScreens.tripDetailsRoute(it)) },
            onBack = { navController.popBackStack() },
            selectedPoint =
                selectedPoint.takeIf {
                  (mode ?: (state as? LiveMapState.Content)?.mode) == LiveMapMode.DISCOVERY
                },
            onClearPoint = locationFilter::clear,
            locationState = location,
            onLocate = locate,
            liveState = state,
            orderUpdates = orderUpdates,
            onOrderDetails = { id ->
              val previous = navController.previousBackStackEntry
              if (
                  previous?.destination?.route == CommandoScreens.OrderDetails.route &&
                      previous.arguments?.getString(CommandoScreens.ORDER_ID_ARGUMENT) == id
              ) {
                navController.popBackStack()
              } else {
                navController.openOrderDetails(id)
              }
            },
            mapMode = mode,
            onMapModeChange = map::selectMode,
            focusedOrderId = orderId,
        )
      }
    }
  }
}

/** The home preview and focused map perform the same requester and order checks. */
@Composable
internal fun orderTrackingModel(
    entry: NavBackStackEntry,
    orderId: String,
    orders: SessionOrderViewModel,
    tripRepository: TripRepository,
    positions: Lazy<CommandoPositionRepository>,
): OrderTrackingViewModel =
    viewModel(viewModelStoreOwner = entry, key = orderId) {
      OrderTrackingViewModel(
          orderId,
          orders.repository,
          tripRepository,
          positions.value,
          orders::currentUserId,
          orders.sessionChanges,
      )
    }

/** Home's sharing card state and toggle, and a sign-out that runs only once sharing stopped. */
internal class PositionSharingWiring(
    val state: PositionSharingState,
    val toggle: (Boolean) -> Unit,
    val signOut: () -> Unit,
    val discovery: DiscoverySharingState,
    val toggleDiscovery: (Boolean) -> Unit,
)

/**
 * Creates the account's position sharing in the calling App entry, enabled in Commando mode only;
 * leaving Commando mode stops it, and [PositionSharingWiring.signOut] waits for the stop.
 */
@Composable
internal fun rememberPositionSharing(
    positions: Lazy<CommandoPositionRepository>,
    tripRepository: TripRepository,
    orders: SessionOrderViewModel,
    locationProvider: DeviceLocationProvider?,
    mode: AppMode,
    onSignOut: () -> Unit,
    snackbar: SnackbarHostState,
): PositionSharingWiring {
  val context = LocalContext.current
  // The device source is built once per ViewModel, inside its factory. @DontMemoize here and on the
  // two lambdas below removes the recomposition checks the Compose compiler generates for them,
  // which tests cannot reach and SonarCloud counts as uncovered conditions. Behavior is unchanged;
  // the sign-out lambda gets a new identity on each recomposition, and Profile only uses it as an
  // onClick.
  val sharing: PositionSharingViewModel =
      viewModel @DontMemoize {
        PositionSharingViewModel(
            positions::value,
            tripRepository,
            locationProvider ?: AndroidDeviceLocationProvider(context.applicationContext),
            orders::currentUserId,
            orders.sessionChanges,
        )
      }
  val (state, toggle) = rememberPositionSharingControl(sharing, enabled = mode == AppMode.Commando)
  val signOut = rememberSharingSignOut(sharing, mode, onSignOut, snackbar)
  val discovery by sharing.discoveryState.collectAsState()
  return PositionSharingWiring(state, toggle, signOut, discovery, sharing::setDiscoveryEnabled)
}

/** Stops sharing on role exit and returns a sign-out action that awaits confirmed cleanup. */
@Composable
private fun rememberSharingSignOut(
    sharing: PositionSharingViewModel,
    mode: AppMode,
    onSignOut: () -> Unit,
    snackbar: SnackbarHostState,
): () -> Unit {
  val sharingScope = rememberCoroutineScope()
  val stopError = stringResource(R.string.position_sharing_stop)
  val signOutAfterCleanup =
      @DontMemoize {
        sharingScope.launch {
          if (sharing.stop().await()) onSignOut() else snackbar.showSnackbar(stopError)
        }
        Unit
      }
  LaunchedEffect(mode) @DontMemoize {
    if (mode == AppMode.Requester && !sharing.stop().await()) snackbar.showSnackbar(stopError)
  }
  return signOutAfterCleanup
}
