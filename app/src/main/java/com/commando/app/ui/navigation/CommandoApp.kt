package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex (real-trip map integration and conflict resolution); Claude Code
// (connectivity monitor wiring, #393, and into trip publication, #429; session cache closed on
// sign-out, #428; session-bound trips, #463; cache purged on sign-out, #464; campus verification
// gate, #529).
// Claude Code contributed the shared resume refresh, incoming orders (#147), checklist (#193)
// and the trip owner's close and complete actions (#233), and moved the shared helpers, session
// dependencies, authentication, trip and map routes into their own files (#322). OpenAI Codex
// extracted the profile and catalogue routes, and Claude Code rebased them onto the shared
// helpers (#323), then moved the order destinations into their own file (#378) and Review
// Order into the order-flow routes (#379).
// AI assistance: Claude Code (#546); OpenAI Codex (review fixes).
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.credentials.exceptions.ClearCredentialException
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.commando.app.R
import com.commando.app.data.cache.FirestoreCachePurger
import com.commando.app.data.connectivity.AndroidConnectivityMonitor
import com.commando.app.data.connectivity.ConnectivityMonitor
import com.commando.app.data.location.DeviceLocationProvider
import com.commando.app.data.repository.catalogue.ProductRepository
import com.commando.app.data.repository.catalogue.ProductRepositoryFirestore
import com.commando.app.data.repository.chat.OrderChatRepository
import com.commando.app.data.repository.chat.OrderChatRepositoryFirestore
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.CommandoPositionRepository
import com.commando.app.data.repository.notifications.NotificationRepository
import com.commando.app.data.repository.orders.DeliveryProgressRepository
import com.commando.app.data.repository.orders.HandoffDetailsRepository
import com.commando.app.data.repository.orders.OrderProblemRepository
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.ReceiptRepository
import com.commando.app.data.repository.orders.ShoppingChecklistRepository
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.profile.ProfilePhotoRepository
import com.commando.app.data.repository.profile.PublicProfileRepository
import com.commando.app.data.repository.ratings.RatingRepository
import com.commando.app.data.repository.ratings.RatingRepositoryFirestore
import com.commando.app.data.repository.trips.SavedTripSearchRepository
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthRepository
import com.commando.app.model.authentication.AuthRepositoryProvider
import com.commando.app.ui.auth.AndroidGoogleCredentialClient
import com.commando.app.ui.auth.AuthMode
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.auth.VerifyEmailScreen
import com.commando.app.ui.auth.VerifyEmailViewModel
import com.commando.app.ui.chat.OrderChatHost
import com.commando.app.ui.chat.OrderChatViewModel
import com.commando.app.ui.home.HomeScreen
import com.commando.app.ui.home.HomeTripUiState
import com.commando.app.ui.home.HomeViewModel
import com.commando.app.ui.home.observeHomeOrderUpdates
import com.commando.app.ui.map.OrderTrackingState
import com.commando.app.ui.map.PositionSharingCard
import com.commando.app.ui.map.rememberResumedOrderTracking
import com.commando.app.ui.orders.MyOrdersUiState
import com.commando.app.ui.orders.MyOrdersViewModel
import com.commando.app.ui.orders.OrderNegotiationIntegration
import com.commando.app.ui.profile.AppLanguage
import com.commando.app.ui.profile.ProfilePhotoSnackbarHost
import com.commando.app.ui.profile.ProfileViewModel
import com.commando.app.ui.profile.PublicNameWritesViewModel
import com.commando.app.ui.profile.UsualDeliveryLocationViewModel
import com.commando.app.ui.session.SessionRefreshDialog
import com.commando.app.ui.session.SessionViewModel
import com.commando.app.ui.trips.SavedTripSearchViewModel
import com.commando.app.ui.trips.TripLocationFilterViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The form and session share the same repository; tests can inject an in-memory implementation. */
@Composable
fun CommandoApp(
    repository: AuthRepository = AuthRepositoryProvider.repository,
    tripRepository: TripRepository? = null,
    googleCredentials: GoogleCredentialClient? = null,
    photoRepository: ProfilePhotoRepository? = null,
    productRepository: ProductRepository? = null,
    orderRepositoryFactory: ((() -> String?) -> OrderRepository)? = null,
    checklistRepositoryFactory: ((() -> String?) -> ShoppingChecklistRepository)? = null,
    savedSearchRepositoryFactory: ((() -> String?) -> SavedTripSearchRepository)? = null,
    onLanguageSelected: (AppLanguage) -> Unit = {},
    positionRepositoryFactory: ((() -> String?) -> CommandoPositionRepository)? = null,
    locationProvider: DeviceLocationProvider? = null,
    notificationRepositoryFactory: ((() -> String?) -> NotificationRepository)? = null,
    ratingRepositoryFactory: ((() -> String?) -> RatingRepository)? = null,
    paymentRepositoryFactory: ((() -> String?) -> PaymentRepository)? = null,
    chatRepositoryFactory: ((() -> String?) -> OrderChatRepository)? = null,
    publicProfileRepositoryFactory: ((() -> String?) -> PublicProfileRepository)? = null,
    connectivityMonitor: ConnectivityMonitor? = null,
    tripRepositoryFactory: ((() -> String?) -> TripRepository)? = null,
    cachePurger: FirestoreCachePurger? = null,
    negotiation: OrderNegotiationIntegration? = null,
    deliveryFactory: ((() -> String?) -> DeliveryProgressRepository)? = null,
    handoffFactory: ((() -> String?) -> HandoffDetailsRepository)? = null,
    problemFactory: ((() -> String?) -> OrderProblemRepository)? = null,
    receiptFactory: ((() -> String?) -> ReceiptRepository)? = null,
    replacementFactory: ((() -> String?) -> SubstitutionRepository)? = null,
) {
  val context = LocalContext.current
  val clearSessionError = stringResource(R.string.auth_google_clear_error)
  val googleClient =
      googleCredentials
          ?: remember(context) { AndroidGoogleCredentialClient(context.applicationContext) }
  val sessionViewModel: SessionViewModel = viewModel { SessionViewModel(repository) }
  val sessionUiState by sessionViewModel.uiState.collectAsState()
  // Submitted name writes outlive the authenticated graph, just like the activity's monitor.
  val publicNameWrites: PublicNameWritesViewModel = viewModel {
    PublicNameWritesViewModel(
        { repository.currentUser?.uid },
        sessionViewModel.uiState.map { it.user?.uid },
    )
  }
  // One monitor for the activity, kept across rotations and account changes (#393).
  val connectivity =
      connectivityMonitor ?: viewModel { ConnectivityViewModel(context.applicationContext) }.monitor
  // Survives rotation, so a sign-out in progress is not cancelled with the activity (#464). Without
  // a purger (tests, previews), sign-out keeps the cache.
  val cachePurge: CachePurgeViewModel = viewModel { CachePurgeViewModel(cachePurger) }
  val purging by cachePurge.purging.collectAsState()
  val signingOut by cachePurge.signingOut.collectAsState()
  val appContext = context.applicationContext
  // Clears the Google session when a non-campus account switches email (#529).
  val scope = rememberCoroutineScope()

  // Each account gets its own controller and back stack. Signing out removes the whole
  // authenticated graph, rather than leaving protected destinations behind the login screen.
  // Becoming eligible rebuilds the graph, leaving no verification screen behind.
  val user = sessionUiState.user
  val eligible = user?.isEmailVerified == true
  key(user?.uid, eligible) {
    val navController = rememberNavController()
    val signedIn = user != null
    var initialAuthMode by rememberSaveable { mutableStateOf(AuthMode.LOGIN) }
    NavHost(
        navController = navController,
        startDestination =
            when {
              eligible -> CommandoScreens.App.name
              signedIn -> CommandoScreens.VerifyEmail.name
              else -> CommandoScreens.Welcome.name
            },
    ) {
      if (!signedIn) {
        authRoutes(
            navController = navController,
            repository = repository,
            googleClient = googleClient,
            initialAuthMode = { initialAuthMode },
            onAuthModeSelected = { initialAuthMode = it },
        )
      } else if (!eligible) {
        composable(route = CommandoScreens.VerifyEmail.name) {
          VerifyEmailScreen(viewModel { VerifyEmailViewModel(repository) }) {
            scope.launch {
              try {
                googleClient.clearSession()
              } catch (_: ClearCredentialException) {
                Toast.makeText(context, clearSessionError, Toast.LENGTH_LONG).show()
              }
            }
          }
        }
      } else {
        composable(route = CommandoScreens.App.name) {
          // Until the previous account's cache is purged, getInstance() returns the instance being
          // terminated, so the next account's repositories are created only afterwards (#464).
          // The account is durably recorded before its repositories exist, so none can write first
          // (#549). The record is saved off the main thread.
          val admitted by cachePurge.admitted.collectAsState()
          // After every composition, not in a coroutine: a relaunched entry must never wait on an
          // effect that was not started. admit ignores repeated calls.
          SideEffect { if (!purging) cachePurge.admit(user.uid) }
          if (purging || admitted != Admission.Admitted(user.uid)) {
            AdmissionGate(
                purging,
                admitted == Admission.Failed(user.uid),
                onRetry = { cachePurge.admit(user.uid, retry = true) },
                // Auth sign-out queues no Firestore write, so it is safe before admission.
                onSignOut = { sessionViewModel.signOut() },
            )
            return@composable
          }
          val session =
              rememberSessionDependencies(
                  userId = user.uid,
                  authRepository = repository,
                  tripRepository = tripRepository,
                  tripRepositoryFactory = tripRepositoryFactory,
                  orderRepositoryFactory = orderRepositoryFactory,
                  checklistRepositoryFactory = checklistRepositoryFactory,
                  savedSearchRepositoryFactory = savedSearchRepositoryFactory,
                  notificationRepositoryFactory = notificationRepositoryFactory,
                  positionRepositoryFactory = positionRepositoryFactory,
                  publicProfileRepositoryFactory = publicProfileRepositoryFactory,
              )
          AuthenticatedApp(
              repository = repository,
              publicNameWrites = publicNameWrites,
              session = session,
              photoRepository = photoRepository,
              productRepository = productRepository,
              ratingRepositoryFactory =
                  ratingRepositoryFactory ?: { identity -> RatingRepositoryFirestore(identity) },
              paymentRepositoryFactory = paymentRepositoryFactory,
              negotiation = negotiation,
              deliveryFactory = deliveryFactory,
              handoffFactory = handoffFactory,
              problemFactory = problemFactory,
              receiptFactory = receiptFactory,
              replacementFactory = replacementFactory,
              chatRepositoryFactory = chatRepositoryFactory,
              savedSearches = session.savedSearches,
              userId = user.uid,
              onSignOut = {
                // Ends the session identity first, so its repositories enqueue no write while the
                // purge checks pending writes; a failed sign-out restores it (#464). Runs in the
                // ViewModel, so a rotation cannot drop the provider cleanup.
                session.orders.signingOut = true
                cachePurge.signOut(
                    user.uid,
                    {
                      signOutClosing(session.cache, sessionViewModel::signOut).also {
                        session.orders.signingOut = it
                        // Only a completed sign-out forgets this account's stored intents (#728).
                        if (it) session.orders.intents.clearStored()
                      }
                    },
                ) {
                  try {
                    googleClient.clearSession()
                  } catch (_: ClearCredentialException) {
                    Toast.makeText(appContext, clearSessionError, Toast.LENGTH_LONG).show()
                  }
                }
              },
              signOutError = sessionUiState.signOutError,
              signingOut = signingOut,
              onLanguageSelected = onLanguageSelected,
              positions = session.positions,
              locationProvider = locationProvider,
              connectivity = connectivity,
          )
        }
      }
    }
    if (eligible && sessionUiState.tokenRefreshError != null) {
      SessionRefreshDialog(
          isRefreshing = sessionUiState.isRefreshingToken,
          onRetry = sessionViewModel::retryTokenRefresh,
      )
    }
  }
}

/** The outer App entry owns the shared mode and is discarded when the session changes. */
@Composable
private fun AuthenticatedApp(
    repository: AuthRepository,
    publicNameWrites: PublicNameWritesViewModel,
    session: SessionDependencies,
    photoRepository: ProfilePhotoRepository?,
    productRepository: ProductRepository?,
    ratingRepositoryFactory: (() -> String?) -> RatingRepository,
    paymentRepositoryFactory: ((() -> String?) -> PaymentRepository)?,
    negotiation: OrderNegotiationIntegration?,
    deliveryFactory: ((() -> String?) -> DeliveryProgressRepository)?,
    handoffFactory: ((() -> String?) -> HandoffDetailsRepository)?,
    problemFactory: ((() -> String?) -> OrderProblemRepository)?,
    receiptFactory: ((() -> String?) -> ReceiptRepository)?,
    replacementFactory: ((() -> String?) -> SubstitutionRepository)?,
    chatRepositoryFactory: ((() -> String?) -> OrderChatRepository)?,
    savedSearches: SavedTripSearchRepository,
    userId: String,
    onSignOut: () -> Unit,
    signOutError: AuthException?,
    signingOut: Boolean,
    onLanguageSelected: (AppLanguage) -> Unit,
    positions: Lazy<CommandoPositionRepository>,
    locationProvider: DeviceLocationProvider?,
    connectivity: ConnectivityMonitor,
) {
  val orders = session.orders
  val tripRepository = session.trips
  val orderProducts =
      remember(productRepository) { lazy { productRepository ?: ProductRepositoryFirestore() } }
  val myOrders: MyOrdersViewModel = viewModel {
    MyOrdersViewModel(
        orders.repository,
        tripRepository,
        userId,
        loadImmediately = false,
        cache = session.cache,
        online = connectivity.isOnline,
        observeConnectivityAutomatically = false,
    )
  }
  val appViewModel: AppViewModel = viewModel()
  // Routes pass this monitor to the ViewModels that need it; it says nothing about the server.
  // Stops collecting in the background, so the monitor can release its system callback.
  val isOnline by connectivity.isOnline.collectAsStateWithLifecycle()
  // Shared by the trip list and map; this entry is keyed by account, so sign-out clears it.
  val locationFilter: TripLocationFilterViewModel = viewModel()
  val savedSearchViewModel: SavedTripSearchViewModel = viewModel {
    SavedTripSearchViewModel(savedSearches)
  }
  val profileViewModel: ProfileViewModel = viewModel {
    ProfileViewModel(repository, photoRepository)
  }
  // Shared by Profile and the trip list; this entry is keyed by account (#546).
  val usualLocation: UsualDeliveryLocationViewModel = viewModel {
    UsualDeliveryLocationViewModel(session.usualLocation)
  }
  val appUiState by appViewModel.uiState.collectAsState()
  val photoSnackbarHost = remember { SnackbarHostState() }
  val navController = rememberNavController()
  val backStackEntry by navController.currentBackStackEntryAsState()
  val editingOrderId = backStackEntry?.arguments?.getString(CommandoScreens.EDIT_ORDER_ARGUMENT)
  DiscardAbandonedEdit(orders, editingOrderId)
  val currentScreen =
      CommandoScreens.entries.firstOrNull { it.route == backStackEntry?.destination?.route }
          ?: CommandoScreens.Home

  val sharing =
      rememberPositionSharing(
          positions,
          tripRepository,
          orders,
          locationProvider,
          appUiState.mode,
          onSignOut,
          photoSnackbarHost,
      )
  AppScaffold(
      isOnline = isOnline,
      currentScreen = currentScreen,
      mode = appUiState.mode,
      onSwitchMode = { mode ->
        if (currentScreen == CommandoScreens.Profile && mode != appUiState.mode) {
          // Back must not restore a trips list belonging to the previous mode.
          navController.navigate(CommandoScreens.Profile.name) {
            popUpTo(CommandoScreens.Home.name)
            launchSingleTop = true
          }
        }
        if (
            mode != appUiState.mode &&
                (currentScreen == CommandoScreens.AvailableTrips ||
                    currentScreen == CommandoScreens.MyTrips)
        ) {
          navController.navigate(mode.tripsScreen().name) {
            popUpTo(CommandoScreens.Home.name)
            launchSingleTop = true
          }
        }
        appViewModel.switchMode(mode)
      },
      onHome = {
        navController.navigate(CommandoScreens.Home.name) {
          popUpTo(CommandoScreens.Home.name)
          launchSingleTop = true
        }
      },
      onBack = { navController.popBackStack() },
      snackbarHost = { ProfilePhotoSnackbarHost(photoSnackbarHost) },
      onTrips = { navController.openScreen(appUiState.mode.tripsScreen()) },
      onMap = navController::openCampusMap,
      onOrders =
          if (appUiState.mode == AppMode.Requester) {
            { navController.openScreen(CommandoScreens.MyOrders) }
          } else null,
      onProfile = { navController.openScreen(CommandoScreens.Profile) },
  ) { padding ->
    NavHost(
        navController = navController,
        startDestination = CommandoScreens.Home.name,
        modifier = Modifier.padding(padding),
    ) {
      composable(route = CommandoScreens.Home.name) { entry ->
        var tripState: HomeTripUiState = HomeTripUiState.Empty
        var onRetry: () -> Unit = {}
        if (appUiState.mode == AppMode.Commando) {
          val homeViewModel: HomeViewModel = viewModel { HomeViewModel(tripRepository) }
          val state by homeViewModel.uiState.collectAsState()
          tripState = state
          onRetry = homeViewModel::refresh
          RefreshOnResume(homeViewModel, homeViewModel::refresh)
        }
        val requester = appUiState.mode == AppMode.Requester
        if (requester) RefreshMyOrdersWhileVisible(myOrders)
        val requesterOrders =
            if (requester) myOrders.uiState.collectAsStateWithLifecycle().value.forRequester(userId)
            else null
        val ownedTrip =
            (tripState as? HomeTripUiState.Content)?.trip?.takeIf { it.ownerId == userId }
        val incomingOrders =
            if (ownedTrip == null || !isOnline) emptyList()
            else
                key(ownedTrip.id) {
                  val incoming =
                      remember(orders, ownedTrip.id) {
                        orders.repository.observeOrdersForTrip(ownedTrip.id).map { result ->
                          (result as? RepositoryResult.Success)?.data.orEmpty().filter {
                            it.tripId == ownedTrip.id
                          }
                        }
                      }
                  incoming
                      .collectAsStateWithLifecycle(
                          emptyList(),
                          minActiveState = Lifecycle.State.RESUMED,
                      )
                      .value
                }
        val requesterIds = incomingOrders.map { it.requesterId }.distinct()
        val requesterNames by
            androidx.compose.runtime.produceState(
                emptyMap<String, String>(),
                userId,
                requesterIds,
            ) {
              value =
                  requesterIds
                      .mapNotNull { id ->
                        com.commando.app.ui.common.runUiOperation(onFailure = { null }) {
                          session.publicProfiles.value.getDisplayName(id)?.let { id to it }
                        }
                      }
                      .toMap()
            }
        val activeRequesterOrders =
            (requesterOrders as? MyOrdersUiState.Content)
                ?.takeIf { it.confirmedAt == null }
                ?.activeOrders
                .orEmpty()
        val currentOrders =
            if (requester) activeRequesterOrders.map { it.order } else incomingOrders
        // Refresh only on a confirmed change, while Home is actually visible.
        if (requester && isOnline)
            activeRequesterOrders.forEach { row ->
              key(row.order.id) {
                val latest =
                    remember(orders, row.order.id) { orders.repository.observeOrder(row.order.id) }
                        .collectAsStateWithLifecycle(null, minActiveState = Lifecycle.State.RESUMED)
                        .value
                val confirmed = (latest as? RepositoryResult.Success)?.data
                androidx.compose.runtime.LaunchedEffect(confirmed) {
                  if (
                      confirmed != null &&
                          confirmed.id == row.order.id &&
                          confirmed.requesterId == userId &&
                          (confirmed.revision > row.order.revision ||
                              (confirmed.revision == row.order.revision &&
                                  confirmed.status != row.order.status))
                  )
                      myOrders.retry()
                }
              }
            }
        val orderUpdates =
            if (!isOnline || currentOrders.isEmpty()) emptyMap()
            else
                key(userId, requester, currentOrders) {
                  val updates =
                      remember(orders, negotiation, paymentRepositoryFactory, currentOrders) {
                        observeHomeOrderUpdates(
                            currentOrders,
                            userId,
                            requester,
                            negotiation?.repositoryFactory?.invoke(orders::currentUserId),
                            paymentRepositoryFactory?.invoke(orders::currentUserId),
                            if (
                                requester &&
                                    currentOrders.any {
                                      it.status == com.commando.app.model.OrderStatus.ACCEPTED
                                    }
                            )
                                replacementFactory?.invoke(orders::currentUserId)
                            else null,
                        )
                      }
                  updates
                      .collectAsStateWithLifecycle(
                          emptyMap(),
                          minActiveState = Lifecycle.State.RESUMED,
                      )
                      .value
                }
        val trackableOrderId =
            (activeRequesterOrders.firstOrNull { orderUpdates[it.order.id]?.action != null }
                    ?: activeRequesterOrders.firstOrNull())
                ?.takeIf { it.trip?.id == it.order.tripId }
                ?.order
                ?.id
        val orderPosition =
            if (trackableOrderId == null) null
            else
                key(trackableOrderId) {
                  val model =
                      orderTrackingModel(entry, trackableOrderId, orders, tripRepository, positions)
                  (rememberResumedOrderTracking(model) as? OrderTrackingState.Position)?.fix
                }
        val progress = ownedTrip?.let { trip ->
          key(trip.id) {
            rememberOwnerTripProgress(
                navController,
                entry,
                trip,
                tripRepository,
                orders,
                connectivity.isOnline,
                deliveryFactory,
                onRetry,
            )
          }
        }
        HomeScreen(
            tripProgress = progress?.state,
            mode = appUiState.mode,
            requesterOrders = requesterOrders,
            incomingOrders = incomingOrders,
            requesterNames = requesterNames,
            orderUpdates = orderUpdates,
            orderPosition = orderPosition,
            onRetryOrders = myOrders::retry,
            onViewOrder = navController::openOrderDetails,
            tripState = tripState,
            onRetry = onRetry,
            onFindTrip = { navController.navigate(CommandoScreens.AvailableTrips.name) },
            onManageTrip = { tripId ->
              navController.navigate(CommandoScreens.tripDetailsRoute(tripId)) {
                launchSingleTop = true
              }
            },
            onPublishTrip = {
              navController.navigate(CommandoScreens.CreateTrip.name) { launchSingleTop = true }
            },
        )
      }
      tripRoutes(
          navController = navController,
          tripRepository = tripRepository,
          session =
              TripRouteSession(
                  userId = userId,
                  cache = session.cache,
                  mode = { appUiState.mode },
                  ratingRepository = { ratingRepositoryFactory(orders::currentUserId) },
                  orderRepository = orders.repository,
                  publicProfiles = session.publicProfiles,
                  currentUserId = orders::currentUserId,
                  sessionChanges = orders.sessionChanges,
                  ownerProgress = deliveryFactory?.let { OwnerTripProgressIntegration(orders, it) },
              ),
          locationFilter = locationFilter,
          savedSearchViewModel = savedSearchViewModel,
          isOnline = connectivity.isOnline,
          usualLocation = usualLocation,
      )
      ordersRoutes(
          online = connectivity.isOnline,
          navController = navController,
          session = session,
          userId = userId,
          myOrders = myOrders,
          callbacks =
              OrdersRouteCallbacks(
                  products = orderProducts,
                  ratingRepositoryFactory = ratingRepositoryFactory,
                  paymentRepositoryFactory = paymentRepositoryFactory,
                  deliveryFactory = deliveryFactory,
                  problemFactory = problemFactory,
                  receiptFactory = receiptFactory,
                  handoffFactory = handoffFactory,
                  replacementFactory = replacementFactory,
                  onBrowseTrips = {
                    appViewModel.switchMode(AppMode.Requester)
                    navController.openScreen(CommandoScreens.AvailableTrips)
                  },
              ),
          negotiation = negotiation,
      )
      orderFlowRoutes(
          navController = navController,
          orders = orders,
          tripRepository = tripRepository,
          productRepository = productRepository,
          online = connectivity.isOnline,
          cache = session.cache,
      )
      mapRoutes(
          appMode = { appUiState.mode },
          online = connectivity.isOnline,
          deliveryFactory = deliveryFactory,
          paymentFactory = paymentRepositoryFactory,
          negotiation = negotiation,
          replacementFactory = replacementFactory,
          navController = navController,
          tripRepository = tripRepository,
          orders = orders,
          positions = positions,
          locationFilter = locationFilter,
          userId = userId,
          locationProvider = locationProvider,
      )
      composable(
          route = CommandoScreens.OrderChat.route,
          arguments =
              listOf(navArgument(CommandoScreens.ORDER_ID_ARGUMENT) { type = NavType.StringType }),
      ) { entry ->
        val orderId = requireNotNull(entry.arguments?.getString(CommandoScreens.ORDER_ID_ARGUMENT))
        // Retain the draft while visiting the chat from this order details entry.
        val draftOwner =
            remember(entry) { chatDraftOwner(entry, navController.previousBackStackEntry, orderId) }
        val model: OrderChatViewModel =
            viewModel(viewModelStoreOwner = entry) {
              OrderChatViewModel(
                  orderId,
                  orders.repository,
                  tripRepository,
                  chatRepositoryFactory?.invoke(orders::currentUserId)
                      ?: OrderChatRepositoryFirestore(orders::currentUserId),
                  orders::currentUserId,
                  orders.sessionChanges,
                  draftOwner.savedStateHandle,
                  session.cache,
                  connectivity.isOnline,
              )
            }
        OrderChatHost(
            model,
            onBack = {
              if (connectivity.isOnline.value) {
                navController.previousBackStackEntry
                    ?.savedStateHandle
                    ?.set(ORDER_DETAILS_REFRESH_REQUESTED, true)
              }
              navController.popBackStack()
            },
        )
      }

      profileRoutes(
          navController = navController,
          models =
              ProfileRouteModels(profileViewModel, usualLocation, publicNameWrites) {
                ratingRepositoryFactory(orders::currentUserId)
              },
          session = session,
          userId = userId,
          isCommandoMode = { appUiState.mode == AppMode.Commando },
          photoSnackbarHost = photoSnackbarHost,
          actions =
              ProfileRouteActions(
                  signOut = sharing.signOut,
                  signOutError = signOutError,
                  signingOut = signingOut,
                  selectLanguage = onLanguageSelected,
              ),
          locationSharingSettings = {
            PositionSharingCard(
                sharing.state,
                sharing.toggle,
                discovery = sharing.discovery,
                onDiscoveryToggle = sharing.toggleDiscovery,
            )
          },
      )
    }
  }
}

/** Owns the activity's connectivity monitor; its scope stops the callback when cleared. */
private class ConnectivityViewModel(context: Context) : ViewModel() {
  val monitor = AndroidConnectivityMonitor(context, viewModelScope)
}

/**
 * Runs one sign-out at a time, with the cache purge that follows it, in a scope that outlives the
 * activity. [signingOut] is true from the tap until auth sign-out and the purge are done.
 */
private class CachePurgeViewModel(
    private val purger: FirestoreCachePurger?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
  private val running = MutableStateFlow(false)
  val signingOut: StateFlow<Boolean> = running.asStateFlow()
  val purging: StateFlow<Boolean> = purger?.purging ?: MutableStateFlow(false)
  private val admittedUid = MutableStateFlow<Admission>(Admission.Recording)
  private var admission: Job? = null
  private var requested: String? = null

  /** Whether the latest requested account is being recorded, admitted, or failed (#549). */
  val admitted: StateFlow<Admission> = admittedUid.asStateFlow()

  /**
   * Records [uid] on the IO dispatcher before its session starts. Repeated calls are ignored while
   * [uid] is admitted, being recorded, or failed; only an explicit [retry] records it again.
   */
  fun admit(uid: String, retry: Boolean = false) {
    val current = admittedUid.value
    if (current == Admission.Admitted(uid)) return
    if (requested == uid && (current == Admission.Recording || !retry)) return
    requested = uid
    // Only the latest request publishes: a late result for another account must not replace it.
    admission?.cancel()
    admittedUid.value = Admission.Recording
    if (purger == null) {
      admittedUid.value = Admission.Admitted(uid)
      return
    }
    admission = viewModelScope.launch {
      val recorded = withContext(ioDispatcher) { purger.track(uid) }
      admittedUid.value = if (recorded) Admission.Admitted(uid) else Admission.Failed(uid)
    }
  }

  fun signOut(uid: String, signOut: () -> Boolean, onSignedOut: suspend () -> Unit) {
    if (running.value) return
    running.value = true
    viewModelScope.launch {
      val signedOut =
          try {
            purger?.signOut(uid, signOut) ?: signOut()
          } finally {
            running.value = false
          }
      if (signedOut) {
        // The sign-out removed the account from the record: its next session records it again.
        admittedUid.value = Admission.Recording
        requested = null
        onSignedOut()
      }
    }
  }
}

/** Shares drafts only with the matching order details; other entry paths own their draft. */
internal fun chatDraftOwner(
    entry: NavBackStackEntry,
    previous: NavBackStackEntry?,
    orderId: String,
): NavBackStackEntry =
    previous?.takeIf {
      it.destination.route == CommandoScreens.OrderDetails.route &&
          it.arguments?.getString(CommandoScreens.ORDER_ID_ARGUMENT) == orderId
    } ?: entry

/**
 * An account's admission: typed so that no Firebase UID, which may be any string, can be mistaken
 * for a failure (#549 review).
 */
private sealed interface Admission {
  data object Recording : Admission

  data class Admitted(val uid: String) : Admission

  data class Failed(val uid: String) : Admission
}

/** Waits for the purge or the account record; offers a retry when the record failed (#549). */
@Composable
private fun AdmissionGate(
    purging: Boolean,
    failed: Boolean,
    onRetry: () -> Unit,
    onSignOut: () -> Unit,
) {
  // Draws its own themed background, so its text stays readable wherever it is shown.
  Column(
      Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(24.dp),
      verticalArrangement = Arrangement.Center,
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    if (failed) {
      Text(
          stringResource(R.string.session_admission_failed),
          Modifier.semantics { liveRegion = LiveRegionMode.Polite },
          color = MaterialTheme.colorScheme.onBackground,
          textAlign = TextAlign.Center,
      )
      TextButton(onRetry) { Text(stringResource(R.string.session_admission_retry)) }
      TextButton(onSignOut) { Text(stringResource(R.string.nav_sign_out)) }
    } else {
      val label =
          stringResource(if (purging) R.string.sign_out_cache_purge else R.string.session_admission)
      CircularProgressIndicator(Modifier.semantics { contentDescription = label })
    }
  }
}

private fun AppMode.tripsScreen(): CommandoScreens =
    if (this == AppMode.Commando) CommandoScreens.MyTrips else CommandoScreens.AvailableTrips
