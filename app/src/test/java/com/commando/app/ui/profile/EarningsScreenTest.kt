package com.commando.app.ui.profile

// AI assistance: OpenAI Codex (#571); Claude Code for the French wording test (#681).
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.commando.app.R
import com.commando.app.data.repository.payments.EarningsStatus
import com.commando.app.data.repository.payments.OrderEarnings
import com.commando.app.ui.orders.money
import com.commando.app.ui.theme.CommandoTheme
import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h915dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EarningsScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun settledOrderShowsFinalAmountAndOpensItsDetails() {
    val row = OrderEarnings("test-123456", 975, EarningsStatus.SENT, Instant.EPOCH)
    val pending = OrderEarnings("pending-order", 250, EarningsStatus.PENDING, Instant.EPOCH)
    val noPayout = OrderEarnings("zero-order", 0, EarningsStatus.NO_PAYOUT, Instant.EPOCH)
    var opened: String? = null
    compose.setContent {
      TestPage {
        EarningsScreen(
            EarningsState.Content(listOf(row, pending, noPayout)),
            {},
            {},
            { opened = it },
        )
      }
    }
    val context = compose.activity
    compose.onNodeWithText(money(1225L), useUnmergedTree = true).assertIsDisplayed()
    screenshot("earnings-test-mode-en")
    compose.onNodeWithText(context.getString(R.string.earnings_total_label)).assertIsDisplayed()
    compose
        .onNodeWithText(context.getString(R.string.earnings_total_pending, money(250L)))
        .assertIsDisplayed()
    for ((amount, status) in
        listOf(250L to R.string.earnings_pending, 0L to R.string.earnings_no_payout)) {
      compose
          .onNodeWithText(
              context.getString(
                  R.string.earnings_amount_status,
                  money(amount),
                  context.getString(status),
              ),
              useUnmergedTree = true,
          )
          .assertExists()
    }
    compose
        .onNodeWithText(
            context.getString(
                R.string.earnings_amount_status,
                money(975L),
                context.getString(R.string.earnings_sent),
            ),
            useUnmergedTree = true,
        )
        .performScrollTo()
        .assertIsDisplayed()
    compose
        .onNodeWithText(context.getString(R.string.earnings_order, "123456"))
        .performScrollTo()
        .performClick()
    compose.runOnIdle { assertEquals(row.orderId, opened) }
  }

  @Test
  fun screenShowsLoadingThenErrorWithRetryAndEmptyHistory() {
    val state = mutableStateOf<EarningsState>(EarningsState.Loading)
    compose.setContent {
      TestPage {
        EarningsScreen(state.value, {}, { state.value = EarningsState.Content(emptyList()) }, {})
      }
    }
    compose.onNodeWithTag(EarningsTestTags.LOADING).assertIsDisplayed()
    compose.runOnIdle { state.value = EarningsState.Unavailable }
    val context = compose.activity
    compose.onNodeWithText(context.getString(R.string.earnings_unavailable)).assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.earnings_refresh)).performClick()
    compose.onNodeWithText(context.getString(R.string.earnings_empty)).assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "fr-rFR-w412dp-h915dp-mdpi")
  fun frenchTestModeNoticeStaysVisibleWhenHistoryFailsOrIsEmpty() {
    val state = mutableStateOf<EarningsState>(EarningsState.Loading)
    compose.setContent { TestPage { EarningsScreen(state.value, {}, {}, {}) } }
    for (next in
        listOf(
            EarningsState.Loading,
            EarningsState.Unavailable,
            EarningsState.Content(emptyList()),
        )) {
      compose.runOnIdle { state.value = next }
      compose.onNodeWithTag(EarningsTestTags.SANDBOX_NOTICE).assertIsDisplayed()
      compose
          .onNodeWithText(compose.activity.getString(R.string.earnings_sandbox_body))
          .assertIsDisplayed()
    }
    screenshot("earnings-test-mode-fr-empty")
  }

  // The transferred amount is the settled order total, not only the commission (#681).
  @Test
  @Config(qualifiers = "fr-rFR-w412dp-h915dp-mdpi")
  fun frenchEmptyHistoryUsesVousAndExplainsWhatEachAmountCovers() {
    compose.setContent {
      TestPage { EarningsScreen(EarningsState.Content(emptyList()), {}, {}, {}) }
    }
    compose.onNodeWithText("Vous n’avez pas encore de commande réglée.").assertIsDisplayed()
    compose
        .onNodeWithText(
            "Les transferts utilisent des fonds de test. Chaque montant couvre les courses " +
                "achetées et votre commission. Aucun argent n’est envoyé sur un compte bancaire."
        )
        .assertIsDisplayed()
  }

  @Composable
  private fun TestPage(content: @Composable () -> Unit) {
    CommandoTheme { Surface(Modifier.fillMaxSize(), content = content) }
  }

  private fun screenshot(name: String) {
    val file = File("build/reports/bota-polish/$name.png")
    checkNotNull(file.parentFile).mkdirs()
    file.outputStream().use {
      compose
          .onRoot()
          .captureToImage()
          .asAndroidBitmap()
          .compress(Bitmap.CompressFormat.PNG, 100, it)
    }
  }
}
