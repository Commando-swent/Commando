package com.commando.app.ui.profile

// AI assistance: OpenAI Codex (notification menu entries). Claude Code: sign-out in progress
// (#464).
// AI assistance: Claude Code (#546); OpenAI Codex (review fixes).
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.Credential
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.commando.app.R
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.navigation.AppMode
import com.commando.app.ui.navigation.AppScaffold
import com.commando.app.ui.navigation.CommandoApp
import com.commando.app.ui.navigation.CommandoScreens
import com.commando.app.ui.navigation.NavigationTestTags
import com.commando.app.ui.theme.CommandoTheme

/** Displays repository-backed state; navigation and sign-out remain owned by the app root. */
@Composable
fun ProfileScreen(
    uiState: ProfileUiState,
    onBack: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
    signOutError: AuthException? = null,
    signingOut: Boolean = false,
    onEdit: (() -> Unit)? = null,
    photo: PhotoUiState? = null,
    onPhotoClick: (() -> Unit)? = null,
    onOrderHistory: (() -> Unit)? = null,
    onHelp: (() -> Unit)? = null,
    onLanguage: (() -> Unit)? = null,
    onNotifications: (() -> Unit)? = null,
    onNotificationPreferences: (() -> Unit)? = null,
    usualLocation: String? = null,
    onUsualLocation: (() -> Unit)? = null,
    onPayouts: (() -> Unit)? = null,
    onMyReviews: (() -> Unit)? = null,
    onEarnings: (() -> Unit)? = null,
) {
  val settingsScroll = rememberProfileScrollState()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  var errorRevealed by rememberSaveable(signOutError) { mutableStateOf(false) }
  LaunchedEffect(signOutError, settingsScroll, lifecycle) {
    if (signOutError != null) {
      lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        if (!errorRevealed) {
          // Reveal each new failure once; later resumes preserve the user's chosen offset.
          withFrameNanos {}
          settingsScroll.scrollTo(settingsScroll.maxValue)
          errorRevealed = true
        }
      }
    }
  }
  Column(
      modifier
          .fillMaxSize()
          .background(MaterialTheme.colorScheme.background)
          .testTag(NavigationTestTags.PROFILE_SCREEN)
          .padding(horizontal = 36.dp)
          .padding(top = 4.dp, bottom = 24.dp),
  ) {
    Row(
        Modifier.fillMaxWidth().height(40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
          stringResource(R.string.nav_profile),
          modifier = Modifier.weight(1f).testTag(NavigationTestTags.SCREEN_TITLE),
          style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.5.sp),
      )
      TextButton(onClick = onBack, modifier = Modifier.testTag(NavigationTestTags.BACK_BUTTON)) {
        Text(stringResource(R.string.nav_back), style = MaterialTheme.typography.labelSmall)
      }
    }
    Column(
        Modifier.weight(1f).fillMaxWidth().clipToBounds().verticalScroll(settingsScroll),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      when (uiState) {
        ProfileUiState.Loading -> {
          Column(
              Modifier.fillMaxWidth().padding(vertical = 48.dp).testTag(ProfileTestTags.LOADING),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(16.dp),
          ) {
            CircularProgressIndicator(Modifier.size(32.dp))
            Text(
                stringResource(R.string.profile_loading),
                style = MaterialTheme.typography.bodyMedium,
            )
          }
        }
        ProfileUiState.MissingUser -> {
          Text(
              stringResource(R.string.profile_missing_user),
              modifier = Modifier.padding(vertical = 48.dp).testTag(ProfileTestTags.MISSING_USER),
              style = MaterialTheme.typography.bodyMedium,
              textAlign = TextAlign.Center,
          )
        }
        is ProfileUiState.Content -> {
          ProfileInformation(uiState, onEdit = onEdit, photo = photo, onPhotoClick = onPhotoClick)
          onUsualLocation?.let {
            ProfileMenuSection(R.string.profile_delivery) {
              ProfileMenuRow(
                  R.string.usual_location_title,
                  it,
                  Modifier.testTag(UsualDeliveryLocationTestTags.ROW),
                  R.drawable.ic_trip_map_pin,
                  usualLocation ?: stringResource(R.string.usual_location_not_set),
                  // The trip pin is drawn dark; the Profile icons use the primary color.
                  iconTint = MaterialTheme.colorScheme.primary,
              )
            }
          }
          ProfileMenuSection(R.string.profile_account) {
            ProfileMenuRow(
                R.string.profile_order_history,
                onOrderHistory,
                Modifier.testTag(ProfileTestTags.ORDER_HISTORY),
                R.drawable.profile_order_history,
            )
            if (onMyReviews != null) {
              HorizontalDivider()
              ProfileMenuRow(
                  R.string.profile_my_reviews,
                  onMyReviews,
                  Modifier.testTag(ProfileTestTags.MY_REVIEWS),
                  R.drawable.profile_my_reviews,
                  iconTint = MaterialTheme.colorScheme.primary,
              )
            }
            if (onEarnings != null) {
              HorizontalDivider()
              ProfileMenuRow(R.string.earnings_title, onEarnings)
            }
            if (onPayouts != null) {
              HorizontalDivider()
              ProfileMenuRow(R.string.payouts_title, onPayouts)
            }
          }
          ProfileMenuSection(R.string.profile_preferences) {
            ProfileMenuRow(
                R.string.notifications_title,
                onNotifications,
                Modifier.testTag(com.commando.app.ui.notifications.NotificationTestTags.INBOX),
                R.drawable.profile_notifications,
                iconTint = MaterialTheme.colorScheme.primary,
            )
            ProfileMenuRow(
                R.string.notifications_preferences,
                onNotificationPreferences,
                Modifier.testTag(
                    com.commando.app.ui.notifications.NotificationTestTags.PREFERENCES
                ),
                R.drawable.profile_notification_preferences,
                iconTint = MaterialTheme.colorScheme.primary,
            )
            ProfileMenuRow(
                R.string.profile_language,
                onLanguage,
                Modifier.testTag(ProfileTestTags.LANGUAGE),
                R.drawable.profile_language,
                stringResource(
                    AppLanguage.fromLanguage(LocalConfiguration.current.locales[0].language).label
                ),
            )
          }
          ProfileMenuSection(R.string.profile_support) {
            ProfileMenuRow(
                R.string.profile_help,
                onHelp,
                Modifier.testTag(ProfileTestTags.HELP),
                R.drawable.profile_help,
            )
          }
          Spacer(Modifier.height(16.dp))
        }
      }
      if (signOutError != null) {
        // Provider details are never displayed, even when an exception contains a private cause.
        Text(
            stringResource(R.string.nav_sign_out_error),
            modifier =
                Modifier.padding(vertical = 12.dp).testTag(NavigationTestTags.SIGN_OUT_ERROR),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
      }
    }
    // Keep the fixed action outside a clipped viewport, with a non-scrolling separation.
    Spacer(Modifier.height(12.dp))
    OutlinedButton(
        onClick = onSignOut,
        enabled = !signingOut,
        modifier =
            Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag(NavigationTestTags.SIGN_OUT_BUTTON),
        shape = CircleShape,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
        colors =
            ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
    ) {
      Text(stringResource(R.string.nav_sign_out), style = MaterialTheme.typography.labelSmall)
    }
  }
}

/** Keeps transition-time scaffold resizing from overwriting the last visible profile offset. */
@Composable
private fun rememberProfileScrollState(): ScrollState {
  var offset by rememberSaveable { mutableIntStateOf(0) }
  val state = remember { ScrollState(offset) }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(lifecycle, state) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      state.scrollTo(offset)
      snapshotFlow { state.value }.collect { offset = it }
    }
  }
  return state
}

@Preview(name = "Home / Profile · demo account", widthDp = 412, heightDp = 830)
@Composable
internal fun ProfilePreview() {
  val demoUser = remember {
    AuthUser("profile-preview", "Alex Morgan", "alex@epfl.ch", isEmailVerified = true)
  }
  CommandoTheme {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
      if (LocalInspectionMode.current) {
        // The editor renders state directly because ViewModels are unavailable in static previews.
        AppScaffold(
            currentScreen = CommandoScreens.Profile,
            mode = AppMode.Requester,
            onSwitchMode = {},
            onHome = {},
            onProfile = {},
        ) { padding ->
          ProfileScreen(
              uiState = ProfileUiState.Content(demoUser.displayName, demoUser.email),
              onBack = {},
              onSignOut = {},
              modifier = Modifier.padding(padding),
          )
        }
      } else {
        // Running this Preview on a device uses real navigation with a demo session only.
        val previewRepository = remember { FakeAuthRepository(demoUser) }
        val previewTrips = remember { FakeTripRepository(currentUserId = demoUser.uid) }
        val previewCredentials = remember {
          object : GoogleCredentialClient {
            override suspend fun request(context: Context): Credential? = null

            override suspend fun clearSession() {
              // The isolated demo preview has no Google credential session to clear.
            }
          }
        }
        CommandoApp(
            repository = previewRepository,
            tripRepository = previewTrips,
            googleCredentials = previewCredentials,
            orderRepositoryFactory = { FakeOrderRepository(it, tripRepository = previewTrips) },
        )
      }
    }
  }
}
