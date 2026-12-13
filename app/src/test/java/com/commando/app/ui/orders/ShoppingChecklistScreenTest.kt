package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. #593 store sections, amounts and accessibility.
// AI assistance: Claude Code; offline states (#621); proposed replacements (#655).
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.model.ReplacementProposal
import com.commando.app.model.ReplacementResponse
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.ShoppingChecklistLine
import com.commando.app.model.ShoppingChecklistProposal
import com.commando.app.model.ShoppingChecklistSkip
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class ShoppingChecklistScreenTest {
  @get:Rule val compose = createComposeRule()

  private fun item(store: String, product: String, name: String, purchased: Boolean) =
      ShoppingChecklistItem(
          key = "$product|$name|150",
          storeId = store,
          productId = product,
          name = name,
          unitPriceCents = 150,
          requiredQuantity = 2,
          purchasedQuantity = if (purchased) 2 else 0,
          lines =
              listOf(
                  ShoppingChecklistLine("order-$product", 2, purchased, if (purchased) 1 else 0)
              ),
      )

  private val milk = item("migros", "migros:milk", "Milk", false)
  private val bread = item("coop", "coop:bread", "Bread", true)
  private var refreshes = 0
  private val toggles = mutableListOf<Pair<String, Boolean>>()

  private fun show(state: ShoppingChecklistUiState) = compose.setContent {
    MaterialTheme {
      ShoppingChecklistScreen(
          state,
          { refreshes++ },
          { row, value -> toggles += row.key to value },
      )
    }
  }

  private fun tag(tag: String) = compose.onNodeWithTag(tag)

  private fun row(item: ShoppingChecklistItem) =
      tag(ShoppingChecklistTestTags.ITEM_PREFIX + item.key)

  @Test
  fun contentGroupsStoresShowsAmountsAndTogglesRows() {
    show(ShoppingChecklistUiState.Content(listOf(bread, milk), totalAmountCents = 900))
    tag(ShoppingChecklistTestTags.STORE_PREFIX + "coop").assertTextEquals("Coop")
    tag(ShoppingChecklistTestTags.STORE_PREFIX + "migros").assertTextEquals("Migros")
    tag(ShoppingChecklistTestTags.TOTAL).assertTextEquals("Confirmed paid total: CHF 9.00")
    row(milk)
        .assertIsOff()
        .assert(hasText("Milk"))
        .assert(hasText("Qty 2 · CHF 1.50 each"))
        .assertContentDescriptionEquals("Milk, quantity 2, CHF 1.50 each, 0 purchased")
        .performClick()
    row(bread).assertIsOn().performClick()
    tag(ShoppingChecklistTestTags.SAVE_ERROR).assertDoesNotExist()
    compose.runOnIdle { assertEquals(listOf(milk.key to true, bread.key to false), toggles) }
  }

  @Test
  fun packageSizeIsVisibleAndAnnouncedForOtherwiseIdenticalRows() {
    val small = milk.copy(key = "small", sizeText = "500 ml")
    val large = milk.copy(key = "large", sizeText = "1 l")
    show(ShoppingChecklistUiState.Content(listOf(small, large), 600))

    row(small)
        .assert(hasText("500 ml"))
        .assertContentDescriptionEquals("Milk · 500 ml, quantity 2, CHF 1.50 each, 0 purchased")
    row(large).assert(hasText("1 l"))
  }

  @Test
  fun saveErrorIsShown() {
    show(ShoppingChecklistUiState.Content(listOf(milk), 300, OrderError.Unknown))
    tag(ShoppingChecklistTestTags.SAVE_ERROR)
        .assertTextEquals("This item could not be saved. Please try again.")
  }

  @Test
  fun loadingStateIsAccessible() {
    show(ShoppingChecklistUiState.Loading)
    tag(ShoppingChecklistTestTags.LOADING)
        .assertContentDescriptionEquals("Loading the shopping list")
  }

  @Test
  fun emptyAndErrorStatesReload() {
    var state by mutableStateOf<ShoppingChecklistUiState>(ShoppingChecklistUiState.Empty)
    compose.setContent {
      MaterialTheme { ShoppingChecklistScreen(state, { refreshes++ }, { _, _ -> }) }
    }
    compose.onNodeWithText("No accepted orders on this trip yet.").assertIsDisplayed()
    tag(ShoppingChecklistTestTags.REFRESH).performClick()
    state = ShoppingChecklistUiState.Error(OrderError.Unknown)
    tag(ShoppingChecklistTestTags.ERROR).assertIsDisplayed()
    tag(ShoppingChecklistTestTags.RETRY).performClick()
    compose.runOnIdle { assertEquals(2, refreshes) }
  }

  @Test
  fun offlineStatesShowTheCopyTheSyncingItemsAndWhatTheServerOverrode() {
    val savedAt = Instant.parse("2026-10-06T12:00:00Z")
    var state by
        mutableStateOf<ShoppingChecklistUiState>(
            ShoppingChecklistUiState.Content(
                listOf(bread, milk),
                700,
                confirmedAt = savedAt,
                syncing = setOf(milk.key),
            )
        )
    compose.setContent {
      MaterialTheme { ShoppingChecklistScreen(state, { refreshes++ }, { _, _ -> }) }
    }
    compose.onNodeWithText("Saved copy", substring = true).assertIsDisplayed()
    // The status is part of the row's description, so screen readers announce it with the item.
    val milkRow = tag(ShoppingChecklistTestTags.ITEM_PREFIX + milk.key)
    milkRow.assert(hasText("Syncing")).assert(hasContentDescription("Syncing", substring = true))
    tag(ShoppingChecklistTestTags.ITEM_PREFIX + bread.key).assert(hasText("Syncing").not())
    tag(ShoppingChecklistTestTags.OVERRIDDEN).assertDoesNotExist()

    state = ShoppingChecklistUiState.Content(listOf(milk), 300, overridden = setOf(milk.key))
    tag(ShoppingChecklistTestTags.OVERRIDDEN).assertIsDisplayed()
    milkRow.assert(hasText("Syncing").not())

    state = ShoppingChecklistUiState.Content(emptyList(), 0, confirmedAt = savedAt)
    tag(ShoppingChecklistTestTags.EMPTY).assertIsDisplayed()
    compose.onNodeWithText("Saved copy", substring = true).assertIsDisplayed()

    state = ShoppingChecklistUiState.OfflineUnavailable
    tag(ShoppingChecklistTestTags.OFFLINE).assertTextEquals("No saved copy is available offline.")
  }

  private fun proposal(orderId: String, name: String, status: ReplacementStatus) =
      ShoppingChecklistProposal(
          orderId,
          1,
          ReplacementProposal(
              "migros:milk",
              name,
              120,
              ReplacementResponse.PENDING,
              Instant.EPOCH,
          ),
          status,
      )

  @Test
  fun proposedReplacementsStayOnTheirRowAndAreNotBought() {
    val proposals =
        listOf(
            proposal("a", "Oat milk", ReplacementStatus.PENDING),
            proposal("b", "Soy milk", ReplacementStatus.DECLINED),
            proposal("c", "Rice milk", ReplacementStatus.EXPIRED),
        )
    // Every line of this row has a proposal or a skip, so it has nothing left to buy.
    val onlyProposed =
        milk.copy(
            requiredQuantity = 0,
            lines = emptyList(),
            proposals = proposals,
            skipped = listOf(ShoppingChecklistSkip("d", 2)),
        )
    val unavailable = mutableListOf<String>()
    compose.setContent {
      MaterialTheme {
        ShoppingChecklistScreen(
            ShoppingChecklistUiState.Content(listOf(bread, onlyProposed), totalAmountCents = 900),
            {},
            { row, value -> toggles += row.key to value },
            onItemUnavailable = { unavailable += it.key },
        )
      }
    }
    fun status(orderId: String) = tag(ShoppingChecklistTestTags.proposal(onlyProposed.key, orderId))
    status("a")
        .assertTextEquals(
            "Oat milk at CHF 1.20 ×1 proposed: waiting for the answer, do not buy yet."
        )
    status("b").assertTextEquals("Soy milk at CHF 1.20 ×1 declined: do not buy.")
    status("c").assertTextEquals("Rice milk at CHF 1.20 ×1: no answer in time, do not buy.")
    tag(ShoppingChecklistTestTags.skip(onlyProposed.key, "d"))
        .assertTextEquals("Skipped ×2: do not buy. The requester is not charged for them.")
    // The row shows no quantity to buy, is neither counted nor checkable, and offers no
    // second proposal.
    row(onlyProposed).assertContentDescriptionEquals("Milk")
    compose.onNodeWithText("Qty 0 · CHF 1.50 each", useUnmergedTree = true).assertDoesNotExist()
    tag(ShoppingChecklistTestTags.PROGRESS).assertTextEquals("1 of 1 purchased")
    row(onlyProposed).performClick()
    assertEquals(emptyList<Pair<String, Boolean>>(), toggles)
    tag(ShoppingChecklistTestTags.UNAVAILABLE_PREFIX + onlyProposed.key).assertDoesNotExist()
    tag(ShoppingChecklistTestTags.UNAVAILABLE_PREFIX + bread.key).performClick()
    assertEquals(listOf(bread.key), unavailable)
  }

  @Test
  @Config(qualifiers = "en-rUS-w412dp-h915dp")
  fun nameStaysReadableNextToTheUnavailableActionOnAPhone() {
    val longName = milk.copy(name = "Organic semi-skimmed milk 1 L")
    compose.setContent {
      MaterialTheme {
        ShoppingChecklistScreen(
            ShoppingChecklistUiState.Content(listOf(longName), totalAmountCents = 300),
            {},
            { _, _ -> },
            onItemUnavailable = {},
        )
      }
    }
    // The quantity and price go under the name, so the action leaves the name its own line.
    fun bounds(text: String) =
        compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    val name = bounds("Organic semi-skimmed milk 1 L")
    val price = bounds("Qty 2 · CHF 1.50 each")
    val action =
        tag(ShoppingChecklistTestTags.UNAVAILABLE_PREFIX + longName.key)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
    assertTrue(price.top >= name.bottom)
    assertEquals(name.left, price.left, 0f)
    assertTrue(name.right <= action.left && price.right <= action.left)
  }
}
