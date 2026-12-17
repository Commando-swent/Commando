package com.commando.app.ui.orders

// AI assistance: Claude Code (independent tests, #620).
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.model.Location
import com.commando.app.model.OrderItem
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.ui.theme.CommandoTheme
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp-mdpi")
class ReviewOrderOfflineScreenTest {
  @get:Rule val compose = createComposeRule()
  private val time = Instant.parse("2030-01-01T12:00:00Z")
  private val trip =
      Trip(
          "trip-1",
          "owner",
          Location("Migros", 46.52, 6.57),
          time,
          Location("EPFL", 46.52, 6.56),
          TripStatus.PUBLISHED,
          time,
          time,
      )
  private val shared = OrderDraftState("trip-1")
  private val fake = FakeOrderRepository({ "alice" }, newId = { "order-1" })
  private val online = MutableStateFlow(true)
  private val politeLiveRegion =
      SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

  private var browsed = false

  private fun show(withItems: Boolean = true) {
    if (withItems) {
      shared.addItem(OrderItem("milk", "Milk", 220, 2))
      shared.updateCommission(150)
    }
    val vm =
        ReviewOrderViewModel(fake, shared, null, OrderIntents(SavedStateHandle(), "alice"), online)
    compose.setContent {
      CommandoTheme { ReviewOrderRoute(vm, trip, {}, {}, {}, onBrowseTrips = { browsed = true }) }
    }
  }

  @Test fun ownTripCanBrowseOffline() = checkOfflineBrowse(OrderError.OwnTrip)

  @Test fun unavailableTripCanBrowseOffline() = checkOfflineBrowse(OrderError.TripUnavailable)

  private fun checkOfflineBrowse(error: OrderError) {
    fake.forcedError = error
    show()
    submit().performClick()
    compose.waitForIdle()
    online.value = false
    compose.waitForIdle()
    help().assertTextContains("You are offline", substring = true)
    compose.onNodeWithTag(ReviewOrderTags.BROWSE).assertIsEnabled().performClick()
    compose.runOnIdle { assertEquals(true, browsed) }
  }

  private fun help() = compose.onNodeWithTag(ReviewOrderTags.HELP)

  private fun submit() = compose.onNodeWithTag(ReviewOrderTags.SUBMIT)

  @Test
  fun offlineBasketCannotBeSentAndSaysWhy() {
    online.value = false
    show()
    submit().assertIsNotEnabled()
    help().assertTextContains("You are offline", substring = true).assert(politeLiveRegion)
    online.value = true
    compose.waitForIdle()
    submit().assertIsEnabled()
    help().assertTextEquals("Orders are saved to your account.")
  }

  @Test
  fun offlineEmptyBasketStillOffersAddProducts() {
    online.value = false
    show(withItems = false)
    submit().assertIsEnabled().assertTextContains("Add products")
    help().assertTextEquals("Orders are saved to your account.")
  }

  @Test
  fun uncertainOrderShowsRetryHelpWithoutAnErrorAndRetriesOnce() {
    fake.forcedError = OrderError.NetworkError
    show()
    submit().performClick()
    compose.waitForIdle()
    help().assertTextContains("We could not confirm", substring = true).assert(politeLiveRegion)
    compose.onNodeWithTag(ReviewOrderTags.ERROR).assertDoesNotExist()
    submit().assertIsEnabled().assertTextContains("Retry saving")
    online.value = false
    compose.waitForIdle()
    submit().assertIsNotEnabled()
    help().assertTextContains("We could not confirm", substring = true)
    online.value = true
    fake.forcedError = null
    compose.waitForIdle()
    submit().performClick()
    compose.onNodeWithText("Your order is sent").assertExists()
    val orders = runBlocking { (fake.getMyOrders() as RepositoryResult.Success).data }
    assertEquals(listOf("order-1"), orders.map { it.id })
  }
}
