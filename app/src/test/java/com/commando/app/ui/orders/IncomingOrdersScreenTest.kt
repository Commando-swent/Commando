package com.commando.app.ui.orders

// AI assistance: OpenAI Codex (cancellation regression tests).
// AI assistance: Claude Code (offline copy tests, #621).
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class IncomingOrdersScreenTest {
  @get:Rule val compose = createComposeRule()
  private val time = Instant.parse("2026-10-06T12:00:00Z")
  private val milk = OrderItem("milk", "Milk", unitPriceCents = 220, quantity = 2)
  private val bread = OrderItem("bread", "Bread", unitPriceCents = 180, quantity = 1)
  private val pending =
      Order("order-1", "trip-1", "bob", listOf(milk, bread), 150, OrderStatus.PENDING, time)
  private val accepted =
      Order("order-2", "trip-1", "carol", listOf(bread), 0, OrderStatus.ACCEPTED, time)

  private fun show(
      state: IncomingOrdersUiState,
      onRefresh: () -> Unit = {},
      onOrderClick: (String) -> Unit = {},
  ) {
    compose.setContent { MaterialTheme { IncomingOrdersScreen(state, onRefresh, onOrderClick) } }
  }

  private fun card(order: Order) =
      compose.onNodeWithTag(IncomingOrdersTestTags.ORDER_CARD_PREFIX + order.id)

  @Test
  fun contentShowsEachOrderSummaryAndOpensItsExactId() {
    val opened = mutableListOf<String>()
    val rows = listOf(IncomingOrderRow(pending, "Public Bob"), IncomingOrderRow(accepted))
    show(IncomingOrdersUiState.Content(rows), onOrderClick = { opened += it })
    compose.onNodeWithText("Incoming orders").assertIsDisplayed()
    // 2 x 2.20 + 1 x 1.80 + 1.50 commission.
    card(pending)
        .assertIsDisplayed()
        .assert(hasText("Order 2"))
        .assert(hasText("PENDING"))
        .assert(hasText("From Public Bob"))
        .assert(hasText("3 items · CHF 7.70"))
    card(accepted)
        .assert(hasText("Order 1"))
        .assert(hasText("From Requester"))
        .assert(hasText("ACCEPTED"))
        .assert(hasText("1 item · CHF 1.80"))
    card(accepted).performClick()
    compose.runOnIdle { assertEquals(listOf(accepted.id), opened) }
  }

  @Test
  fun refreshedEditedOrderShowsNewCountAndTotalAndKeepsItsDetailsId() {
    val updates =
        MutableStateFlow<IncomingOrdersUiState>(
            IncomingOrdersUiState.Content(listOf(IncomingOrderRow(pending)))
        )
    val opened = mutableListOf<String>()
    compose.setContent {
      val state = updates.collectAsState()
      MaterialTheme { IncomingOrdersScreen(state.value, {}, opened::add) }
    }
    card(pending).assert(hasText("3 items · CHF 7.70"))
    val edited =
        pending.copy(items = listOf(milk.copy(quantity = 4)), commissionCents = 200, revision = 1)
    compose.runOnIdle {
      updates.value = IncomingOrdersUiState.Content(listOf(IncomingOrderRow(edited)))
    }
    compose.waitUntil {
      compose.onAllNodesWithText("4 items · CHF 10.80").fetchSemanticsNodes().isNotEmpty()
    }
    card(edited).assert(hasText("4 items · CHF 10.80")).performClick()
    compose.runOnIdle { assertEquals(listOf(pending.id), opened) }
  }

  @Test
  fun cancelledOrderStaysVisibleAndCanOpenDetails() {
    assertCancelledHistoryRow("CANCELLED", "3 items · CHF 7.70")
  }

  @Test
  @Config(qualifiers = "fr-rFR-w320dp-h640dp-mdpi")
  fun cancelledOrderUsesFrenchLabelOnNarrowScreen() {
    assertCancelledHistoryRow("ANNULÉE", "3 articles · CHF 7.70")
    card(pending).assert(hasText("Commande 1"))
  }

  private fun assertCancelledHistoryRow(label: String, summary: String) {
    val cancelled = pending.copy(status = OrderStatus.CANCELLED)
    val opened = mutableListOf<String>()
    show(
        IncomingOrdersUiState.Content(listOf(IncomingOrderRow(cancelled))),
        onOrderClick = { opened += it },
    )
    card(cancelled)
        .assertIsDisplayed()
        .assert(hasText(label))
        .assert(hasText(summary))
        .performClick()
    compose.runOnIdle { assertEquals(listOf(cancelled.id), opened) }
  }

  @Test
  fun loadingShowsAnAccessiblePlaceholder() {
    show(IncomingOrdersUiState.Loading)
    compose.onNodeWithTag(IncomingOrdersTestTags.LOADING).assertIsDisplayed()
    compose.onNodeWithContentDescription("Loading incoming orders").assertExists()
  }

  @Test
  fun rejectedOrderCardDisplaysStatus() {
    val rejected = accepted.copy(status = OrderStatus.REJECTED)
    show(IncomingOrdersUiState.Content(listOf(IncomingOrderRow(rejected))))
    card(rejected).assertIsDisplayed().assert(hasText("REJECTED"))
  }

  @Test
  fun readyForHandoffOrderCardDisplaysStatus() {
    val ready = accepted.copy(status = OrderStatus.READY_FOR_HANDOFF)
    show(IncomingOrdersUiState.Content(listOf(IncomingOrderRow(ready))))
    card(ready).assertIsDisplayed().assert(hasText("READY FOR HANDOFF"))
  }

  @Test
  fun deliveredOrderCardDisplaysStatus() {
    val delivered = accepted.copy(status = OrderStatus.DELIVERED)
    show(IncomingOrdersUiState.Content(listOf(IncomingOrderRow(delivered))))
    card(delivered).assertIsDisplayed().assert(hasText("DELIVERED"))
  }

  @Test
  fun unpaidExpiredOrderCardMatchesOrderDetails() {
    val expired = accepted.copy(status = OrderStatus.CANCELLED, expiredUnpaid = true)
    show(IncomingOrdersUiState.Content(listOf(IncomingOrderRow(expired))))
    card(expired).assertIsDisplayed().assert(hasText("Order expired"))
  }

  @Test
  @Config(qualifiers = "fr-rFR")
  fun readyForHandoffOrderCardUsesFrenchLabel() {
    val ready = accepted.copy(status = OrderStatus.READY_FOR_HANDOFF)
    show(IncomingOrdersUiState.Content(listOf(IncomingOrderRow(ready))))
    card(ready).assertIsDisplayed().assert(hasText("PRÊTE À ÊTRE REMISE"))
  }

  @Test
  fun emptyStateRefreshesTheList() {
    var reloads = 0
    show(IncomingOrdersUiState.Empty, onRefresh = { reloads++ })
    compose.onNodeWithText("No orders on this trip yet.").assertIsDisplayed()
    compose.onNodeWithTag(IncomingOrdersTestTags.REFRESH).performClick()
    compose.runOnIdle { assertEquals(1, reloads) }
  }

  @Test
  fun errorStateRetries() {
    var retries = 0
    show(IncomingOrdersUiState.Error(OrderError.Unknown), onRefresh = { retries++ })
    compose.onNodeWithText("Something went wrong while loading the orders.").assertIsDisplayed()
    compose.onNodeWithTag(IncomingOrdersTestTags.RETRY).performClick()
    compose.runOnIdle { assertEquals(1, retries) }
  }

  @Test
  fun sessionCopyIsMarkedNotCurrentAndOfflineWithoutCopySaysSo() {
    var state by
        mutableStateOf<IncomingOrdersUiState>(
            IncomingOrdersUiState.Content(listOf(IncomingOrderRow(pending)), confirmedAt = time)
        )
    compose.setContent { MaterialTheme { IncomingOrdersScreen(state, {}, {}) } }
    compose.onNodeWithText("Saved copy", substring = true).assertIsDisplayed()
    card(pending).assertIsDisplayed()

    state = IncomingOrdersUiState.Content(emptyList(), confirmedAt = time)
    // The same empty card as online, with its Refresh, under the saved-copy label.
    compose.onNodeWithTag(IncomingOrdersTestTags.EMPTY).assertIsDisplayed()
    compose.onNodeWithText("No orders on this trip yet.").assertIsDisplayed()
    compose.onNodeWithText("Saved copy", substring = true).assertIsDisplayed()
    compose.onNodeWithTag(IncomingOrdersTestTags.REFRESH).assertIsDisplayed()

    state = IncomingOrdersUiState.OfflineUnavailable
    compose
        .onNodeWithTag(IncomingOrdersTestTags.OFFLINE)
        .assertIsDisplayed()
        .assert(hasText("No saved copy is available offline."))
    compose.onNodeWithText("Saved copy", substring = true).assertDoesNotExist()
  }
}
