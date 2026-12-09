package com.commando.app

// AI assistance: OpenAI Codex (fixed-action visibility and one-time failure reveal regressions).
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.commando.app.model.authentication.AuthException
import com.commando.app.ui.navigation.*
import com.commando.app.ui.profile.*
import com.commando.app.ui.theme.SampleAppTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProfileSignOutLayoutAndroidTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun show(
      error: State<AuthException?>,
      onHelp: () -> Unit = {},
      onSignOut: () -> Unit = {},
  ) {
    compose.activityRule.scenario.onActivity { it.enableEdgeToEdge() }
    compose.setContent {
      SampleAppTheme {
        AppScaffold(CommandoScreens.Profile, AppMode.Requester, {}, {}, {}) { padding ->
          ProfileScreen(
              ProfileUiState.Content("Alex Morgan", "alex@epfl.ch"),
              {},
              onSignOut,
              Modifier.padding(padding),
              signOutError = error.value,
              onHelp = onHelp,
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

  private fun assertWholeButtonVisible(button: SemanticsNodeInteraction) {
    button.assertIsDisplayed()
    val node = button.fetchSemanticsNode()
    assertTrue(
        "The fixed sign-out button is clipped",
        node.boundsInRoot.height + 1f >= node.size.height,
    )
  }

  @Test
  fun lastSettingAndSignOutRemainSeparateAndClickable() {
    var help = 0
    var signOut = 0
    show(mutableStateOf<AuthException?>(null), { help++ }, { signOut++ })
    val button = compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_BUTTON)
    assertWholeButtonVisible(button)
    val last = compose.onNodeWithTag(ProfileTestTags.HELP).performScrollTo()
    last.assertIsDisplayed()
    assertWholeButtonVisible(button)
    val rowBounds = last.fetchSemanticsNode().boundsInRoot
    val buttonBounds = button.fetchSemanticsNode().boundsInRoot
    val barBounds = compose.onNodeWithTag(AppTestTags.BOTTOM_BAR).fetchSemanticsNode().boundsInRoot
    assertTrue(rowBounds.bottom <= buttonBounds.top)
    assertTrue(buttonBounds.bottom <= barBounds.top)
    assertTrue(buttonBounds.height >= with(compose.density) { 48.dp.toPx() })
    assertTrue(
        "The last setting is clipped",
        rowBounds.height + 1f >= last.fetchSemanticsNode().size.height,
    )
    val stage = InstrumentationRegistry.getArguments().getString("captureStage")
    if (stage != null) {
      compose.waitForIdle()
      val instrumentation = InstrumentationRegistry.getInstrumentation()
      val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
      val output =
          File(instrumentation.targetContext.getExternalFilesDir(null), "profile640-$stage.png")
      try {
        output.outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
      } finally {
        screenshot.recycle()
      }
    }
    last.performClick()
    button.performClick()
    assertEquals(1, help)
    assertEquals(1, signOut)
  }

  @Test
  fun eachNewFailureIsRevealedOnceAndLaterResumesKeepUserScroll() {
    val error = mutableStateOf<AuthException?>(null)
    show(error)
    compose.runOnIdle { error.value = AuthException.Network() }
    compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_ERROR).assertIsDisplayed()
    compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) {
      it(0f, -10000f)
    }
    compose.waitForIdle()
    val scroll = compose.onNode(hasScrollAction())
    val before =
        scroll.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
    compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    compose.waitForIdle()
    val after =
        scroll.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
    assertEquals("A retained failure must preserve scroll restoration", before, after, 1f)
    compose.runOnIdle { error.value = AuthException.Network() }
    compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_ERROR).assertIsDisplayed()
    assertWholeButtonVisible(compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_BUTTON))
  }
}
