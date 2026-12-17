package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex (#232).
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.credentials.Credential
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.FakeCommandoPositionRepository
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.*
import com.commando.app.model.authentication.*
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.catalogue.CatalogueTestTags
import com.commando.app.ui.catalogue.StubProductRepository
import com.commando.app.ui.orders.*
import com.commando.app.ui.theme.CommandoTheme
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h915dp-mdpi")
class EditOrderNavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val now = Instant.now()
  private val spot = Location("Migros EPFL", 46.5, 6.5)
  private val trip =
      Trip(
          "trip",
          "owner",
          spot,
          now.plusSeconds(3600),
          spot,
          TripStatus.PUBLISHED,
          now,
          now,
      )
  private val order =
      Order(
          "saved % order",
          "trip",
          "requester",
          listOf(OrderItem("milk", "Milk", 220, 2)),
          150,
          OrderStatus.PENDING,
          now,
          revision = 3,
      )
  private val auth = FakeAuthRepository(FakeAuthRepository.campusUser("requester"))
  private val trips = FakeTripRepository("owner", initialTrips = listOf(trip))
  private val products =
      StubProductRepository(
          RepositoryResult.Success(listOf(Product("milk", "migros", "Milk", 220)))
      )
  private val repo =
      FakeOrderRepository({ auth.currentUser?.uid }, listOf(order), tripRepository = trips)
  private val credentials =
      object : GoogleCredentialClient {
        override suspend fun request(context: Context): Credential? = null

        override suspend fun clearSession() {}
      }
  private val content: @Composable () -> Unit = {
    CommandoTheme {
      CommandoApp(
          auth,
          trips,
          credentials,
          productRepository = products,
          // The edit journey uses an in-memory signed-in session, including map position access.
          positionRepositoryFactory = { FakeCommandoPositionRepository(MutableStateFlow(it())) },
          orderRepositoryFactory = { repo },
          connectivityMonitor = FakeConnectivityMonitor(),
      )
    }
  }

  private fun click(tag: String) {
    val node = compose.onNodeWithTag(tag)
    if (tag == OrderDetailsTestTags.EDIT) node.performScrollTo()
    node.performClick()
  }

  private fun openEdit() {
    compose.setContent(content)
    compose.onNodeWithTag(AppTestTags.ORDERS_BUTTON).performClick()
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + order.id).performClick()
    click(OrderDetailsTestTags.EDIT)
    click(CatalogueTestTags.CONTINUE)
  }

  @Test
  fun editReusesCatalogueAndReviewThenReloadsDetailsAndHistory() {
    openEdit()
    compose.onNodeWithTag("increase_milk").performScrollTo().performClick()
    compose
        .onNodeWithTag(ReviewOrderTags.COMMISSION)
        .performScrollTo()
        .performTextReplacement("2.00")
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).performClick()
    compose
        .onNodeWithTag(ReviewOrderTags.SUBMIT)
        .assertTextContains("View saved order")
        .performClick()
    compose.onNodeWithTag(OrderDetailsTestTags.EDIT).assertExists()
    val stored = runBlocking { (repo.getOrderById(order.id) as RepositoryResult.Success).data }
    assertEquals(
        order.copy(
            items = order.items.map { it.copy(quantity = 3) },
            commissionCents = 200,
            revision = 4,
        ),
        stored,
    )
    assertEquals(1, runBlocking { (repo.getMyOrders() as RepositoryResult.Success).data.size })
    compose.onNodeWithContentDescription("Back").performClick()
    compose.onNodeWithText("Total: CHF 8.60").assertIsDisplayed()
  }

  @Test
  fun cancellationAfterOpeningDetailsBlocksEntryIntoTheEditBasket() {
    compose.setContent(content)
    compose.onNodeWithTag(AppTestTags.ORDERS_BUTTON).performClick()
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + order.id).performClick()
    compose.onNodeWithTag(OrderDetailsTestTags.EDIT).assertExists()
    runBlocking { repo.cancelOrder(order.id) }
    // The live order now removes the obsolete action before a stale edit can be opened.
    compose.onNodeWithTag(OrderDetailsTestTags.EDIT).assertDoesNotExist()
    compose.onNodeWithText("CANCELLED").assertExists()
    compose.onNodeWithTag(CatalogueTestTags.CONTINUE).assertDoesNotExist()
  }

  @Test
  fun catalogueBackAbandonsTheEditBasket() {
    compose.setContent(content)
    compose.onNodeWithTag(AppTestTags.ORDERS_BUTTON).performClick()
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + order.id).performClick()
    click(OrderDetailsTestTags.EDIT)
    compose.onNodeWithTag(CatalogueTestTags.increase("milk")).performScrollTo().performClick()
    compose.onNodeWithTag(CatalogueTestTags.quantity("milk")).assertTextEquals("3")
    click(CatalogueTestTags.BACK)
    click(OrderDetailsTestTags.EDIT)
    compose.onNodeWithTag(CatalogueTestTags.quantity("milk")).assertTextEquals("2")
    assertEquals(RepositoryResult.Success(order), runBlocking { repo.getOrderById(order.id) })
  }

  @Test
  fun activityRecreationRetainsEditIdentityAndAbandonDoesNotWrite() {
    openEdit()
    compose.onNodeWithTag("increase_milk").performScrollTo().performClick()
    compose.activityRule.scenario.recreate()
    compose.activityRule.scenario.onActivity { it.setContent(content = content) }
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).assertTextContains("Confirm changes")
    compose.onNodeWithContentDescription("Back").performClick()
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.onNodeWithTag(OrderDetailsTestTags.EDIT).performScrollTo().performClick()
    click(CatalogueTestTags.CONTINUE)
    compose.onNodeWithText("2").assertExists()
    assertEquals(RepositoryResult.Success(order), runBlocking { repo.getOrderById(order.id) })
  }
}
