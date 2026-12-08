package com.commando.app

// AI assistance: OpenAI Codex. Device layout checks and before/after captures for #640.
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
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

  @Test
  fun lastSettingAndSignOutRemainSeparateAndClickable() {
    var help = 0
    var signOut = 0
    compose.activityRule.scenario.onActivity { it.enableEdgeToEdge() }
    compose.setContent {
      SampleAppTheme {
        AppScaffold(CommandoScreens.Profile, AppMode.Requester, {}, {}, {}) { padding ->
          ProfileScreen(
              ProfileUiState.Content("Alex Morgan", "alex@epfl.ch"),
              {},
              { signOut++ },
              Modifier.padding(padding),
              signOutError = AuthException.Network(),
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
    val last = compose.onNodeWithTag(ProfileTestTags.HELP).performScrollTo()
    val button = compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_BUTTON)
    if (!button.isDisplayed()) button.performScrollTo()
    last.assertIsDisplayed()
    button.assertIsDisplayed()
    val rowBounds = last.fetchSemanticsNode().boundsInRoot
    val buttonBounds = button.fetchSemanticsNode().boundsInRoot
    val barBounds = compose.onNodeWithTag(AppTestTags.BOTTOM_BAR).fetchSemanticsNode().boundsInRoot
    assertTrue(rowBounds.bottom <= buttonBounds.top)
    assertTrue(buttonBounds.bottom <= barBounds.top)
    assertTrue(buttonBounds.height >= with(compose.density) { 48.dp.toPx() })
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
    assertTrue(
        "The last setting is only partially visible",
        rowBounds.height + 1f >= last.fetchSemanticsNode().size.height,
    )
    assertTrue(
        "Sign-out is only partially visible",
        buttonBounds.height + 1f >= button.fetchSemanticsNode().size.height,
    )
    last.performClick()
    button.performClick()
    assertEquals(1, help)
    assertEquals(1, signOut)
  }
}
