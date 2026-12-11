package com.commando.app.ui.profile

// AI assistance: OpenAI Codex (#571).
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.commando.app.R
import com.commando.app.data.repository.payments.EarningsStatus
import com.commando.app.data.repository.payments.OrderEarnings
import com.commando.app.ui.orders.money
import com.commando.app.ui.theme.CommandoTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EarningsScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun settledOrderShowsFinalAmountAndOpensItsDetails() {
    val row = OrderEarnings("test-123456", 975, EarningsStatus.SENT, Instant.EPOCH)
    val pending = OrderEarnings("pending-order", 250, EarningsStatus.PENDING, Instant.EPOCH)
    val noPayout = OrderEarnings("zero-order", 0, EarningsStatus.NO_PAYOUT, Instant.EPOCH)
    var opened: String? = null
    compose.setContent {
      CommandoTheme {
        EarningsScreen(
            EarningsState.Content(listOf(row, pending, noPayout)),
            {},
            {},
            { opened = it },
        )
      }
    }
    val context = compose.activity
    compose
        .onNodeWithText(context.getString(R.string.earnings_total, money(1225L)))
        .assertIsDisplayed()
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
        .assertIsDisplayed()
    compose.onNodeWithText(context.getString(R.string.earnings_order, "123456")).performClick()
    compose.runOnIdle { assertEquals(row.orderId, opened) }
  }

  @Test
  fun screenShowsLoadingThenErrorWithRetryAndEmptyHistory() {
    val state = mutableStateOf<EarningsState>(EarningsState.Loading)
    compose.setContent {
      CommandoTheme {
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
}
