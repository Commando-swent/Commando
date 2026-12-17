package com.commando.app.ui.navigation

// AI assistance: Claude Code moved the trip destinations out of CommandoApp (#322) and added the
// owner's earnings (#301), and wired the trip form's saved, offline-aware publication (#429).
// AI assistance: Claude Code (#546); OpenAI Codex (review fixes).
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.orders.DeliveryProgressRepository
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.profile.PublicProfileRepository
import com.commando.app.data.repository.ratings.RatingRepository
import com.commando.app.data.repository.ratings.RatingResult
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.ReliabilitySummary
import com.commando.app.model.Trip
import com.commando.app.model.TripLocations
import com.commando.app.model.TripStatus
import com.commando.app.ui.orders.SessionOrderViewModel
import com.commando.app.ui.profile.UsualDeliveryLocationViewModel
import com.commando.app.ui.trips.AvailableTripsScreen
import com.commando.app.ui.trips.AvailableTripsViewModel
import com.commando.app.ui.trips.CreateTripScreen
import com.commando.app.ui.trips.CreateTripViewModel
import com.commando.app.ui.trips.MyTripsScreen
import com.commando.app.ui.trips.MyTripsViewModel
import com.commando.app.ui.trips.OwnerTripProgressActions
import com.commando.app.ui.trips.SavedTripSearchViewModel
import com.commando.app.ui.trips.SavedTripSearches
import com.commando.app.ui.trips.TripDetailsScreen
import com.commando.app.ui.trips.TripDetailsUiState
import com.commando.app.ui.trips.TripDetailsViewModel
import com.commando.app.ui.trips.TripEarningsViewModel
import com.commando.app.ui.trips.TripLocationFilterViewModel
import com.commando.app.ui.trips.TripRatingUiState
import com.commando.app.ui.trips.TripRatingViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * The signed-in account as seen by the trip routes. [mode] is read when a destination composes, not
 * when the graph is built, so Trip Details shows the current mode's actions. [ratingRepository] and
 * [orderRepository] and [publicProfiles] are bound to the session; public names never use Auth
 * names.
 */
internal class TripRouteSession(
    val userId: String,
    val mode: () -> AppMode,
    val ratingRepository: () -> RatingRepository,
    val orderRepository: OrderRepository,
    val publicProfiles: Lazy<PublicProfileRepository>,
    val currentUserId: () -> String?,
    val sessionChanges: Flow<String?>,
    val cache: SessionCache? = null,
    val ownerProgress: OwnerTripProgressIntegration? = null,
)

/** Session-scoped dependencies for the shared owner progress ViewModel. */
internal class OwnerTripProgressIntegration(
    val orders: SessionOrderViewModel,
    val deliveryFactory: (() -> String?) -> DeliveryProgressRepository,
)

/** Registers trip creation, discovery, the owner's list and Trip Details. */
internal fun NavGraphBuilder.tripRoutes(
    navController: NavHostController,
    tripRepository: TripRepository,
    session: TripRouteSession,
    locationFilter: TripLocationFilterViewModel,
    savedSearchViewModel: SavedTripSearchViewModel,
    isOnline: StateFlow<Boolean>,
    usualLocation: UsualDeliveryLocationViewModel,
) {
  composable(route = CommandoScreens.CreateTrip.name) { entry ->
    val createTripViewModel: CreateTripViewModel =
        viewModel(viewModelStoreOwner = entry) {
          CreateTripViewModel(tripRepository, createSavedStateHandle(), session.userId, isOnline)
        }
    CreateTripScreen(
        viewModel = createTripViewModel,
        onBack = { navController.popBackStack() },
        onTripPublished = {
          // Resuming Home refreshes its current trip from the shared repository.
          navController.popBackStack(CommandoScreens.Home.name, inclusive = false)
        },
    )
  }
  composable(route = CommandoScreens.AvailableTrips.name) { entry ->
    AvailableTripsRoute(
        entry,
        navController,
        tripRepository,
        session.userId,
        locationFilter,
        savedSearchViewModel,
        usualLocation,
    )
  }
  composable(route = CommandoScreens.MyTrips.name) { entry ->
    // The authenticated graph is keyed by account, so this list never outlives its owner.
    val myTripsViewModel: MyTripsViewModel =
        viewModel(viewModelStoreOwner = entry) { MyTripsViewModel(tripRepository, session.userId) }
    // Coming back from Trip Details shows a status the owner just changed there.
    RefreshOnResume(myTripsViewModel, myTripsViewModel::retry)
    MyTripsScreen(
        viewModel = myTripsViewModel,
        onTripSelected = { tripId ->
          navController.navigate(CommandoScreens.tripDetailsRoute(tripId))
        },
        onPublishTrip = {
          navController.navigate(CommandoScreens.CreateTrip.name) { launchSingleTop = true }
        },
    )
  }
  tripDetailsRoute(navController, tripRepository, session, isOnline)
}

/** Registers Trip Details with the session and its entry-scoped models. */
private fun NavGraphBuilder.tripDetailsRoute(
    navController: NavHostController,
    tripRepository: TripRepository,
    session: TripRouteSession,
    isOnline: StateFlow<Boolean>,
) {
  composable(
      route = CommandoScreens.TripDetails.route,
      arguments =
          listOf(navArgument(CommandoScreens.TRIP_ID_ARGUMENT) { type = NavType.StringType }),
  ) { entry ->
    TripDetailsRoute(entry, navController, tripRepository, session, isOnline)
  }
}

/** Trip Details with its ratings, reliability, earnings and role-dependent actions. */
@Composable
private fun TripDetailsRoute(
    entry: NavBackStackEntry,
    navController: NavHostController,
    tripRepository: TripRepository,
    session: TripRouteSession,
    isOnline: StateFlow<Boolean>,
) {
  val tripId =
      requireNotNull(entry.arguments?.getString(CommandoScreens.TRIP_ID_ARGUMENT)) {
        "Trip Details requires the ${CommandoScreens.TRIP_ID_ARGUMENT} argument"
      }
  val tripDetailsViewModel: TripDetailsViewModel =
      viewModel(viewModelStoreOwner = entry) {
        TripDetailsViewModel(
            tripRepository,
            tripId,
            session.publicProfiles,
            session.currentUserId,
            session.sessionChanges,
            session.cache,
            isOnline,
            loadImmediately = false,
        )
      }
  // Expiry and other order changes may release capacity while this entry is on the back stack.
  RefreshOnResume(tripDetailsViewModel, tripDetailsViewModel::refresh)
  val tripState by tripDetailsViewModel.uiState.collectAsState()
  val connected by isOnline.collectAsState()
  val content = tripState as? TripDetailsUiState.Content
  val ownerId = content?.trip?.ownerId
  val isOwner = ownerId == session.userId
  val canReadLive = connected && content != null && content.cachedAt == null
  val reputation =
      rememberTripReputation(ownerId, entry, session, canReadLive, tripDetailsViewModel)
  val isTripOwner = session.mode() == AppMode.Commando && isOwner
  val allowOrdering = session.mode() == AppMode.Requester && !isOwner
  val showOwnerActions = isTripOwner && (canReadLive || content.transitionInProgress)
  val progress =
      rememberDetailsProgress(
          content?.takeIf { isTripOwner && canReadLive }?.trip,
          session.ownerProgress,
          navController,
          entry,
          tripRepository,
          isOnline,
          tripDetailsViewModel::retry,
      )
  TripDetailsScreen(
      ownerProgress = progress,
      viewModel = tripDetailsViewModel,
      onBack = { navController.popBackStack() },
      onAddItems =
          if (canReadLive && allowOrdering) {
            { selectedTripId ->
              navController.navigate(CommandoScreens.catalogueRoute(selectedTripId))
            }
          } else null,
      onViewOrders =
          if (isTripOwner) {
            { selectedTripId ->
              navController.navigate(CommandoScreens.incomingOrdersRoute(selectedTripId)) {
                launchSingleTop = true
              }
            }
          } else null,
      showOwnerActions = showOwnerActions,
      allowOrdering = allowOrdering,
      ratingState = reputation.rating,
      onRetryRating = { reputation.model?.retry() },
      reliabilityState = reputation.reliability,
      onRetryReliability = { reputation.model?.retryReliability() },
      commandoName = reputation.publicName,
      earningsViewModel =
          rememberTripEarnings(
              isTripOwner && canReadLive,
              tripId,
              entry,
              session.orderRepository,
          ),
  )
}

private data class TripReputation(
    val model: TripRatingViewModel?,
    val rating: TripRatingUiState?,
    val reliability: RatingResult<ReliabilitySummary>?,
    val publicName: String?,
)

/** Keeps live reads and cached reputation rules together in the details destination. */
@Composable
private fun rememberTripReputation(
    ownerId: String?,
    entry: NavBackStackEntry,
    session: TripRouteSession,
    canReadLive: Boolean,
    model: TripDetailsViewModel,
): TripReputation {
  val name by model.publicName.collectAsState()
  if (canReadLive) {
    RefreshOnResume(model to ownerId) { model.refreshPublicName(ownerId) }
  }
  val ratings = rememberTripRating(ownerId, entry, session, canReadLive)
  val rating = key(ownerId) { ratings?.uiState?.collectAsState()?.value }
  val reliability =
      if (canReadLive) key(ownerId) { ratings?.reliabilityState?.collectAsState()?.value } else null
  return TripReputation(
      ratings,
      rating.takeIf {
        canReadLive || it is TripRatingUiState.Content || it == TripRatingUiState.Empty
      },
      reliability,
      name?.takeIf { it.first == ownerId }?.second,
  )
}

/**
 * Retains the owner's earnings in the Trip Details entry and reloads them each time the owner comes
 * back. Returns null, so no order query runs, unless [show] is true for the trip's owner.
 */
@Composable
private fun rememberTripEarnings(
    show: Boolean,
    tripId: String,
    entry: NavBackStackEntry,
    orderRepository: OrderRepository,
): TripEarningsViewModel? {
  if (!show) return null
  val model: TripEarningsViewModel =
      viewModel(viewModelStoreOwner = entry, key = "trip-earnings/$tripId") {
        // The resume observer below loads on entry and on every return.
        TripEarningsViewModel(orderRepository, tripId, loadImmediately = false)
      }
  RefreshOnResume(model, model::refresh)
  return model
}

/**
 * Retains owner-specific ratings in the Trip Details entry; [session] is bound to the signed-in
 * session by the caller.
 */
@Composable
private fun rememberDetailsProgress(
    trip: Trip?,
    integration: OwnerTripProgressIntegration?,
    nav: NavHostController,
    entry: NavBackStackEntry,
    trips: TripRepository,
    online: StateFlow<Boolean>,
    onTripChanged: () -> Unit,
): (@Composable () -> Unit)? {
  if (trip?.status != TripStatus.IN_PROGRESS || integration == null) return null
  val progress =
      rememberOwnerTripProgress(
          nav,
          entry,
          trip,
          trips,
          integration.orders,
          online,
          integration.deliveryFactory,
          onTripChanged,
      ) ?: return null
  return {
    OwnerTripProgressActions(
        progress.state,
        progress.onAdvance,
        progress.onReportDelay,
        progress.onRetry,
    )
  }
}

@Composable
private fun rememberTripRating(
    ownerId: String?,
    entry: NavBackStackEntry,
    session: TripRouteSession,
    canReadLive: Boolean,
): TripRatingViewModel? {
  if (ownerId == null) return null
  return key(ownerId) {
    val model: TripRatingViewModel =
        viewModel(viewModelStoreOwner = entry, key = "trip-rating/$ownerId") {
          TripRatingViewModel(
              session.ratingRepository(),
              session.currentUserId,
              session.sessionChanges,
          )
        }
    if (canReadLive) {
      RefreshOnResume(model to ownerId) { model.refreshAll(ownerId) }
    }
    model
  }
}

/** Owns the trip-list state and the once-per-visit usual-location default. */
@Composable
private fun AvailableTripsRoute(
    entry: NavBackStackEntry,
    navController: NavHostController,
    tripRepository: TripRepository,
    requesterId: String,
    locationFilter: TripLocationFilterViewModel,
    savedSearchViewModel: SavedTripSearchViewModel,
    usualLocation: UsualDeliveryLocationViewModel,
) {
  val availableTripsViewModel: AvailableTripsViewModel =
      viewModel(viewModelStoreOwner = entry) {
        // The resume observer below loads on entry and on every return.
        AvailableTripsViewModel(
            tripRepository,
            locationFilter.selected,
            loadImmediately = false,
            criteria = locationFilter.criteria,
            requesterId = requesterId,
        )
      }
  RefreshOnResume(availableTripsViewModel, availableTripsViewModel::retry)
  val usual by usualLocation.uiState.collectAsState()
  // Each visit starts on the usual location when no point is selected; the user can change or
  // clear it for this visit (#546).
  var defaultHandled by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(usual.location) {
    val point = usual.location ?: return@LaunchedEffect
    if (!defaultHandled) {
      defaultHandled = true
      if (locationFilter.selected.value == null) locationFilter.select(point)
    }
  }
  val selectedPoint by locationFilter.selected.collectAsState()
  val criteria by locationFilter.criteria.collectAsState()
  AvailableTripsScreen(
      viewModel = availableTripsViewModel,
      selectedPoint = selectedPoint,
      points = TripLocations.handoffPoints,
      onSelectPoint = {
        defaultHandled = true
        locationFilter.select(it)
      },
      onClearPoint = {
        defaultHandled = true
        locationFilter.clear()
      },
      criteria = criteria,
      onCriteriaChange = locationFilter::setCriteria,
      onClearCriteria = locationFilter::clearCriteria,
      presets = {
        val presetState by savedSearchViewModel.uiState.collectAsState()
        SavedTripSearches(
            state = presetState,
            onSave = { savedSearchViewModel.save(it, criteria) },
            // A preset replaces the criteria only; the delivery point is kept.
            onApply = { locationFilter.setCriteria(it.criteria) },
            onRename = savedSearchViewModel::rename,
            onDelete = savedSearchViewModel::delete,
        )
      },
      onTripSelected = { tripId ->
        navController.navigate(CommandoScreens.tripDetailsRoute(tripId))
      },
      onOpenMap = navController::openCampusMap,
  )
}
