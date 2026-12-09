package com.commando.app.ui.profile

// AI assistance: OpenAI Codex. Regression for the compact Profile settings/sign-out layout (#640).
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import com.commando.app.model.authentication.AuthException
import com.commando.app.ui.navigation.*
import com.commando.app.ui.theme.SampleAppTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w320dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfileSignOutLayoutTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun verifySettingsAndSignOut(fontScale: Float, error: Boolean, bottomInset: Dp = 0.dp) {
    var help = 0
    var signOut = 0
    compose.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
        SampleAppTheme {
          AppScaffold(CommandoScreens.Profile, AppMode.Requester, {}, {}, {}) { padding ->
            ProfileScreen(
                ProfileUiState.Content("Alex Morgan", "alex@epfl.ch"),
                {},
                { signOut++ },
                Modifier.padding(padding).padding(bottom = bottomInset),
                signOutError = if (error) AuthException.Network() else null,
                onHelp = { help++ },
                onLanguage = {},
                onNotifications = {},
                onNotificationPreferences = {},
                onOrderHistory = {},
                onMyReviews = {},
                onUsualLocation = {},
                onPayouts = {},
            )
          }
        }
      }
    }
    val button = compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_BUTTON)
    assertWholeButtonVisible(button)
    val last = compose.onNodeWithTag(ProfileTestTags.HELP).performScrollTo().assertIsDisplayed()
    assertWholeButtonVisible(button)
    last.assertIsDisplayed()
    button.assertIsDisplayed()
    val rowBounds = last.fetchSemanticsNode().boundsInRoot
    val buttonBounds = button.fetchSemanticsNode().boundsInRoot
    assertTrue(
        "The last setting is only partially visible",
        rowBounds.height + 1f >= last.fetchSemanticsNode().size.height,
    )
    assertTrue(
        "Sign-out is only partially visible",
        buttonBounds.height + 1f >= button.fetchSemanticsNode().size.height,
    )
    val navigation = compose.onNodeWithTag(AppTestTags.BOTTOM_BAR).fetchSemanticsNode().boundsInRoot
    val output = File("build/reports/profile-layout/profile-$fontScale-$error.png")
    requireNotNull(output.parentFile).mkdirs()
    output.outputStream().use {
      compose
          .onRoot()
          .captureToImage()
          .asAndroidBitmap()
          .compress(Bitmap.CompressFormat.PNG, 100, it)
    }
    assertTrue("Last setting overlaps sign-out", rowBounds.bottom <= buttonBounds.top)
    assertTrue("Sign-out overlaps bottom navigation", buttonBounds.bottom <= navigation.top)
    assertTrue(
        "Sign-out touch target is below 48dp",
        buttonBounds.height >= with(compose.density) { 48.dp.toPx() },
    )
    last.performClick()
    button.performClick()
    assertEquals(1, help)
    assertEquals(1, signOut)
  }

  @Test
  fun compactProfileKeepsLastSettingAndSignOutAccessible() = verifySettingsAndSignOut(1f, false)

  @Test fun maximumTextKeepsLastSettingAndSignOutAccessible() = verifySettingsAndSignOut(2f, false)

  @Test
  fun maximumTextWithSignOutErrorKeepsSettingsAndRetryAccessible() =
      verifySettingsAndSignOut(2f, true)

  @Test
  fun extraBottomInsetWithMaximumTextKeepsSettingsAndRetryFullyVisible() =
      verifySettingsAndSignOut(2f, true, 48.dp)

  private fun assertWholeButtonVisible(button: SemanticsNodeInteraction) {
    button.assertIsDisplayed()
    val node = button.fetchSemanticsNode()
    assertTrue(
        "Fixed sign-out button is clipped",
        node.boundsInRoot.height + 1f >= node.size.height,
    )
  }

  private fun showDynamicError(error: MutableState<AuthException?>) {
    compose.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
        SampleAppTheme {
          AppScaffold(CommandoScreens.Profile, AppMode.Requester, {}, {}, {}) { padding ->
            ProfileScreen(
                ProfileUiState.Content("Alex Morgan", "alex@epfl.ch"),
                {},
                {},
                Modifier.padding(padding),
                signOutError = error.value,
                onHelp = {},
                onLanguage = {},
                onNotifications = {},
                onNotificationPreferences = {},
                onOrderHistory = {},
                onMyReviews = {},
                onUsualLocation = {},
                onPayouts = {},
            )
          }
        }
      }
    }
  }

  private fun scrollToStart() {
    compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) {
      it(0f, -10000f)
    }
    compose.waitForIdle()
  }

  @Test
  fun aNewFailureIsRevealedWithoutManualScrolling() {
    val error = mutableStateOf<AuthException?>(null)
    showDynamicError(error)
    compose.runOnIdle { error.value = AuthException.Network() }
    compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_ERROR).assertIsDisplayed()
    assertWholeButtonVisible(compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_BUTTON))
  }

  @Test
  fun resumingWithTheSameFailurePreservesTheChosenScrollPosition() {
    val error = mutableStateOf<AuthException?>(null)
    showDynamicError(error)
    compose.runOnIdle { error.value = AuthException.Network() }
    compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_ERROR).assertIsDisplayed()
    scrollToStart()
    val scroll = compose.onNode(hasScrollAction())
    val before =
        scroll.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
    compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_ERROR).assertIsNotDisplayed()
    compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    compose.waitForIdle()
    val after =
        scroll.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
    assertEquals("A retained failure must not override scroll restoration", before, after, 1f)
  }

  @Test
  fun aDifferentFailureIsRevealedAgain() {
    val error = mutableStateOf<AuthException?>(null)
    showDynamicError(error)
    compose.runOnIdle { error.value = AuthException.Network() }
    compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_ERROR).assertIsDisplayed()
    scrollToStart()
    compose.runOnIdle { error.value = AuthException.Network() }
    compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_ERROR).assertIsDisplayed()
  }
}
