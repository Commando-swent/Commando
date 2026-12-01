package com.commando.app.ui.profile

// AI assistance: OpenAI Codex (#484).
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.commando.app.R
import com.commando.app.data.repository.PayoutSetupStatus
import com.commando.app.ui.theme.SampleAppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rUS-w360dp-h640dp-mdpi")
class PayoutOnboardingScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun anInterruptedSetupOffersResumeAndPendingVerificationOffersRefresh() {
    val state = mutableStateOf(PayoutOnboardingState(status = PayoutSetupStatus.Incomplete))
    var resumed = 0
    var refreshed = 0
    compose.setContent {
      SampleAppTheme {
        PayoutOnboardingScreen(
            state.value,
            onBack = {},
            onContinue = { resumed += 1 },
            onRefresh = { refreshed += 1 },
        )
      }
    }

    compose.onNodeWithText(compose.activity.getString(R.string.payouts_finish)).assertIsDisplayed()
    compose.onNodeWithText(compose.activity.getString(R.string.payouts_resume)).performClick()
    compose.runOnIdle {
      assertEquals(1, resumed)
      state.value = PayoutOnboardingState(status = PayoutSetupStatus.VerificationPending)
    }
    compose
        .onNodeWithText(compose.activity.getString(R.string.payouts_verification))
        .assertIsDisplayed()
    compose.onNodeWithText(compose.activity.getString(R.string.payouts_check_status)).performClick()
    compose.runOnIdle { assertEquals(1, refreshed) }
  }
}
