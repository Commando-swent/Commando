package com.commando.app.ui.profile

// AI assistance: OpenAI Codex (#484); step tracker assertions: Claude Code.
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.commando.app.R
import com.commando.app.data.repository.payments.PayoutSetupStatus
import com.commando.app.ui.theme.CommandoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rUS-w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PayoutOnboardingScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun requiredSetupStartsOnboarding() {
    var continued = 0
    show(PayoutOnboardingState(status = PayoutSetupStatus.Required), onContinue = { continued++ })

    text(R.string.payouts_activate).assertIsDisplayed()
    step(1, R.string.payouts_step_details).assertIsDisplayed()
    text(R.string.payment_sandbox_note).performScrollTo().assertIsDisplayed()
    text(R.string.payouts_continue).performScrollTo().performClick()

    compose.runOnIdle { assertEquals(1, continued) }
  }

  @Test
  fun incompleteSetupResumesOnboarding() {
    var resumed = 0
    show(PayoutOnboardingState(status = PayoutSetupStatus.Incomplete), onContinue = { resumed++ })

    text(R.string.payouts_finish).assertIsDisplayed()
    text(R.string.payouts_resume).performScrollTo().performClick()

    compose.runOnIdle { assertEquals(1, resumed) }
  }

  @Test
  fun pendingVerificationCanRefreshStatus() {
    var refreshed = 0
    show(
        PayoutOnboardingState(status = PayoutSetupStatus.VerificationPending),
        onRefresh = { refreshed++ },
    )

    text(R.string.payouts_verification).assertIsDisplayed()
    step(2, R.string.payouts_step_review).assertIsDisplayed()
    text(R.string.payouts_check_status).performScrollTo().performClick()

    compose.runOnIdle { assertEquals(1, refreshed) }
  }

  @Test
  fun trackerFillsDoneSegmentsOnly() {
    show(PayoutOnboardingState(status = PayoutSetupStatus.VerificationPending))

    val bar = compose.onNodeWithTag(PAYOUT_TRACKER_TAG).captureToImage().toPixelMap()
    // mdpi: the bar is the top 6 px; segments are a third of the width minus two 6 px gaps.
    val segment = (bar.width - 12) / 3
    val done = bar[segment / 2, 3].luminance()
    val notStarted = bar[bar.width - segment / 2, 3].luminance()
    assertTrue("done $done should be brighter than not started $notStarted", done > notStarted)
  }

  @Test
  fun readySetupReturnsToProfile() {
    var backed = 0
    show(PayoutOnboardingState(status = PayoutSetupStatus.Ready), onBack = { backed++ })

    text(R.string.payouts_active).assertIsDisplayed()
    text(R.string.payouts_all_done).assertIsDisplayed()
    compose
        .onAllNodesWithContentDescription(compose.activity.getString(R.string.nav_back))
        .assertCountEquals(1)
    compose.onNodeWithTag(ProfileTestTags.SETTINGS_BACK).performClick()

    compose.runOnIdle { assertEquals(1, backed) }
  }

  @Test
  fun initialLoadHidesTheStatusAction() {
    show(PayoutOnboardingState(busy = true))

    text(R.string.payouts_check_status).assertDoesNotExist()
  }

  @Test
  fun refreshingReadyStillAllowsTheSingleBackAction() {
    show(PayoutOnboardingState(status = PayoutSetupStatus.Ready, busy = true))

    compose.onNodeWithTag(ProfileTestTags.SETTINGS_BACK).assertIsEnabled()
  }

  @Test
  fun unavailableSetupOffersRetryAndKeepsLastKnownStatus() {
    var refreshed = 0
    show(
        PayoutOnboardingState(status = PayoutSetupStatus.Ready, unavailable = true),
        onRefresh = { refreshed++ },
    )

    text(R.string.payouts_unavailable).assertIsDisplayed()
    text(R.string.payouts_active).assertIsDisplayed()
    text(R.string.payouts_retry).performScrollTo().performClick()

    compose.runOnIdle { assertEquals(1, refreshed) }
  }

  private fun text(@StringRes id: Int) = compose.onNodeWithText(compose.activity.getString(id))

  private fun step(number: Int, @StringRes label: Int) =
      compose.onNodeWithText(
          compose.activity.getString(
              R.string.payouts_step,
              number,
              3,
              compose.activity.getString(label),
          )
      )

  private fun show(
      state: PayoutOnboardingState,
      onBack: () -> Unit = {},
      onContinue: () -> Unit = {},
      onRefresh: () -> Unit = {},
  ) {
    compose.setContent {
      CommandoTheme { PayoutOnboardingScreen(state, onBack, onContinue, onRefresh) }
    }
  }
}
