package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex (#323). Claude Code: sign-out in progress (#464).
// AI assistance: Claude Code (#546); OpenAI Codex (review fixes).
import androidx.activity.compose.BackHandler
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import com.commando.app.data.repository.notifications.NotificationRepository
import com.commando.app.data.repository.payments.FirebaseEarningsRepository
import com.commando.app.data.repository.payments.FirebasePayoutOnboardingRepository
import com.commando.app.data.repository.ratings.RatingRepository
import com.commando.app.model.authentication.AuthException
import com.commando.app.ui.notifications.NotificationInboxScreen
import com.commando.app.ui.notifications.NotificationPreferencesScreen
import com.commando.app.ui.notifications.NotificationsViewModel
import com.commando.app.ui.orders.SessionOrderViewModel
import com.commando.app.ui.profile.AppLanguage
import com.commando.app.ui.profile.EarningsScreen
import com.commando.app.ui.profile.EarningsViewModel
import com.commando.app.ui.profile.EditProfileScreen
import com.commando.app.ui.profile.MyReviewsScreen
import com.commando.app.ui.profile.MyReviewsViewModel
import com.commando.app.ui.profile.PayoutOnboardingScreen
import com.commando.app.ui.profile.PayoutOnboardingViewModel
import com.commando.app.ui.profile.ProfileEditTestTags
import com.commando.app.ui.profile.ProfileHelpScreen
import com.commando.app.ui.profile.ProfileLanguageScreen
import com.commando.app.ui.profile.ProfileScreen
import com.commando.app.ui.profile.ProfileUiState
import com.commando.app.ui.profile.ProfileViewModel
import com.commando.app.ui.profile.PublicNameEditor
import com.commando.app.ui.profile.PublicNameViewModel
import com.commando.app.ui.profile.PublicNameWritesViewModel
import com.commando.app.ui.profile.UsualDeliveryLocationScreen
import com.commando.app.ui.profile.UsualDeliveryLocationViewModel
import com.commando.app.ui.profile.rememberProfilePhotoActions
import com.commando.app.ui.trips.localizedPlaceName

/**
 * The app-level account actions Profile triggers: [signOut] reports a failure through
 * [signOutError] and is disabled while [signingOut], and [selectLanguage] applies the chosen app
 * language.
 */
internal class ProfileRouteActions(
    val signOut: () -> Unit,
    val signOutError: AuthException?,
    val signingOut: Boolean,
    val selectLanguage: (AppLanguage) -> Unit,
    val locationSharingSettings: (@Composable () -> Unit)? = null,
)

/** App-owned models shared by Profile and its settings destinations. */
internal data class ProfileRouteModels(
    val profile: ProfileViewModel,
    val usualLocation: UsualDeliveryLocationViewModel,
    val publicNameWrites: PublicNameWritesViewModel,
    val ratingRepository: () -> RatingRepository,
)

/** Registers Profile and its settings pages around the app-owned shared Profile ViewModel. */
internal fun NavGraphBuilder.profileRoutes(
    navController: NavHostController,
    models: ProfileRouteModels,
    session: SessionDependencies,
    userId: String,
    isCommandoMode: () -> Boolean,
    photoSnackbarHost: SnackbarHostState,
    actions: ProfileRouteActions,
) {
  val (profileViewModel, usualLocation, publicNameWrites) = models
  composable(route = CommandoScreens.Profile.name) {
    val profileUiState by profileViewModel.uiState.collectAsState()
    val (photo, onPhotoClick) = rememberProfilePhotoActions(profileViewModel, photoSnackbarHost)
    val usual by usualLocation.uiState.collectAsState()
    ProfileScreen(
        uiState = profileUiState,
        onBack = { navController.popBackStack() },
        onSignOut = actions.signOut,
        signOutError = actions.signOutError,
        signingOut = actions.signingOut,
        photo = photo,
        onPhotoClick = onPhotoClick,
        onOrderHistory = {
          // History is a child of Profile even when My Orders was opened earlier from a tab.
          navController.navigate(CommandoScreens.MyOrders.name) { launchSingleTop = true }
        },
        onMyReviews = { navController.openScreen(CommandoScreens.MyReviews) },
        onHelp = { navController.openScreen(CommandoScreens.ProfileHelp) },
        onLanguage = { navController.openScreen(CommandoScreens.ProfileLanguage) },
        onNotifications = { navController.openScreen(CommandoScreens.Notifications) },
        onNotificationPreferences = {
          navController.openScreen(CommandoScreens.NotificationPreferences)
        },
        onEarnings =
            if (isCommandoMode()) {
              { navController.openScreen(CommandoScreens.Earnings) }
            } else null,
        onPayouts =
            if (isCommandoMode()) {
              { navController.openScreen(CommandoScreens.PayoutOnboarding) }
            } else null,
        onEdit = {
          profileViewModel.beginEditing()
          navController.navigate(CommandoScreens.EditProfile.name) { launchSingleTop = true }
        },
        usualLocation = usual.location?.let { localizedPlaceName(it) },
        onUsualLocation = { navController.openScreen(CommandoScreens.UsualDeliveryLocation) },
        locationSharingSettings = actions.locationSharingSettings.takeIf { isCommandoMode() },
    )
  }
  composable(route = CommandoScreens.MyReviews.name) {
    val model = viewModel {
      MyReviewsViewModel(
          session.trips,
          session.orders.repository,
          models.ratingRepository(),
          session.publicProfiles,
          session.orders::currentUserId,
          session.orders.sessionChanges,
      )
    }
    val state by model.uiState.collectAsState()
    MyReviewsScreen(state, { navController.popBackStack() }, model::refresh)
  }
  composable(route = CommandoScreens.UsualDeliveryLocation.name) {
    val state by usualLocation.uiState.collectAsState()
    UsualDeliveryLocationScreen(state, usualLocation::select) { navController.popBackStack() }
  }
  composable(route = CommandoScreens.Earnings.name) { entry ->
    val model: EarningsViewModel =
        viewModel(viewModelStoreOwner = entry, key = userId) {
          EarningsViewModel(FirebaseEarningsRepository(userId))
        }
    val state by model.uiState.collectAsState()
    RefreshOnResume(model, model::refresh)
    EarningsScreen(
        state,
        { navController.popBackStack() },
        model::refresh,
        { orderId ->
          navController.navigate(CommandoScreens.orderDetailsRoute(orderId)) {
            launchSingleTop = true
          }
        },
    )
  }
  composable(route = CommandoScreens.PayoutOnboarding.name) { entry ->
    val model: PayoutOnboardingViewModel =
        viewModel(viewModelStoreOwner = entry) {
          PayoutOnboardingViewModel(FirebasePayoutOnboardingRepository(userId))
        }
    val state by model.uiState.collectAsState()
    val uriHandler = LocalUriHandler.current
    RefreshOnResume(model, model::refresh)
    LaunchedEffect(state.onboardingUrl) {
      state.onboardingUrl?.let { url ->
        val opened = runCatching { uriHandler.openUri(url) }.isSuccess
        model.linkHandled(opened)
      }
    }
    PayoutOnboardingScreen(
        state,
        { navController.popBackStack() },
        model::startOrResume,
        model::refresh,
    )
  }
  composable(route = CommandoScreens.Notifications.name) { entry ->
    val model = notificationsViewModel(session.notifications, session.orders)
    RefreshOnResume(model, model::refreshInbox)
    val state by model.inbox.collectAsState()
    NotificationInboxScreen(
        state,
        { navController.popBackStack() },
        { navController.openScreen(CommandoScreens.NotificationPreferences) },
        model::refreshInbox,
        model::markAsRead,
        model::retryReadUpdate,
        rememberNotificationOrderOpener(entry, navController, model),
    )
  }
  composable(route = CommandoScreens.NotificationPreferences.name) {
    val model = notificationsViewModel(session.notifications, session.orders)
    RefreshOnResume(model, model::refreshPreferences)
    val state by model.preferences.collectAsState()
    NotificationPreferencesScreen(
        state,
        { navController.popBackStack() },
        model::refreshPreferences,
        model::updatePreferences,
        model::retryPreferenceUpdate,
    )
  }
  composable(route = CommandoScreens.ProfileHelp.name) {
    ProfileHelpScreen(onBack = { navController.popBackStack() })
  }
  composable(route = CommandoScreens.ProfileLanguage.name) {
    ProfileLanguageScreen(
        selected = AppLanguage.fromLanguage(LocalConfiguration.current.locales[0].language),
        onSelectLanguage = actions.selectLanguage,
        onBack = { navController.popBackStack() },
    )
  }
  composable(route = CommandoScreens.EditProfile.name) { entry ->
    val names: PublicNameViewModel =
        viewModel(viewModelStoreOwner = entry) {
          PublicNameViewModel(
              session.publicProfiles,
              publicNameWrites,
              session.orders::currentUserId,
              session.orders.sessionChanges,
          )
        }
    val draft by profileViewModel.editState.collectAsState()
    val publicName by names.publicName.collectAsState()
    val profile by profileViewModel.uiState.collectAsState()
    LaunchedEffect(profile, draft == null) {
      if (profile is ProfileUiState.Content) profileViewModel.beginEditing()
    }
    val onCancel = {
      if (profileViewModel.editState.value?.isSaving != true) {
        profileViewModel.cancelEditing()
        navController.popBackStack()
      }
      Unit
    }
    BackHandler { onCancel() }
    val (photo, onPhotoClick) = rememberProfilePhotoActions(profileViewModel, photoSnackbarHost)
    draft?.let {
      EditProfileScreen(
          it,
          profileViewModel::updateFullName,
          profileViewModel::updateEmail,
          profileViewModel::saveProfile,
          onCancel,
          (profile as? ProfileUiState.Content)?.fullName,
          photo = photo,
          onPhotoClick = onPhotoClick,
          publicNameEditor = {
            PublicNameEditor(
                publicName,
                names::loadPublicName,
                names::editPublicName,
                names::savePublicName,
                Modifier.testTag(ProfileEditTestTags.PUBLIC_SECTION),
            )
          },
      )
    } ?: CircularProgressIndicator()
  }
}

/** Remembers an opener with live state reads; writes never retain its navigation callback. */
@Composable
private fun rememberNotificationOrderOpener(
    entry: NavBackStackEntry,
    navController: NavHostController,
    model: NotificationsViewModel,
): (String) -> Unit {
  var navigated by remember(entry) { mutableStateOf(false) }
  DisposableEffect(entry) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) navigated = false
    }
    entry.lifecycle.addObserver(observer)
    onDispose { entry.lifecycle.removeObserver(observer) }
  }
  return remember(entry, navController, model) {
    opener@{ notificationId ->
      if (navigated || entry.lifecycle.currentState != Lifecycle.State.RESUMED) return@opener
      model.openNotification(notificationId) { orderId ->
        if (
            !navigated &&
                navController.currentBackStackEntry == entry &&
                entry.lifecycle.currentState == Lifecycle.State.RESUMED
        ) {
          navigated = true
          navController.navigate(CommandoScreens.orderDetailsRoute(orderId)) {
            launchSingleTop = true
          }
        }
      }
    }
  }
}

/** Scopes a notifications ViewModel to the current entry and the order session's identity. */
@Composable
private fun notificationsViewModel(
    notifications: Lazy<NotificationRepository>,
    orders: SessionOrderViewModel,
): NotificationsViewModel = viewModel {
  NotificationsViewModel(notifications.value, orders::currentUserId, orders.sessionChanges)
}
