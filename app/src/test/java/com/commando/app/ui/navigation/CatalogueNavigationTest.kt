package com.commando.app.ui.navigation

// AI assistance: Claude; review and regression tests: OpenAI Codex.
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.credentials.Credential
import com.commando.app.R
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.FakeCommandoPositionRepository
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.model.*
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.catalogue.CatalogueTestTags
import com.commando.app.ui.catalogue.SEARCH_DEBOUNCE_MILLIS
import com.commando.app.ui.catalogue.StubProductRepository
import com.commando.app.ui.orders.MyOrdersTestTags
import com.commando.app.ui.orders.ReviewOrderTags
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.AvailableTripsScreenTestTags
import com.commando.app.ui.trips.RecordingRatings
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Requester journey from an available trip to a submitted order. The Catalogue and Review share one
 * draft and one session order store; fixtures are deterministic and stay in memory.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h917dp-mdpi")
class CatalogueNavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val ratingIds = mutableListOf<String>()
  private val alice = FakeAuthRepository.campusUser("alice", "Alice")
  private val auth = FakeAuthRepository(alice)
  private val time = Instant.parse("2030-01-01T12:00:00Z")
  private val migrosTrip = publishedTrip("trip / % 雪", "Migros EPFL", 3600)
  private val alternative = publishedTrip("alternative-migros", "Migros Renens", 5400)
  // The Coop store a trip owner picks when creating the trip.
  private val coopTrip =
      publishedTrip("trip-coop", "Coop Ecublens", 7200)
          .copy(store = TripLocations.stores.single { it.name == "Coop Ecublens" })
  private val oat = Product("migros:oat", "migros", "Oat drink", 220)
  private val bread = Product("migros:bread", "migros", "Wholemeal bread", 340)
  private val coopMilk = Product("coop:milk", "coop", "Coop milk", 180)
  private val trips =
      FakeTripRepository(
          "alice",
          now = { time },
          initialTrips = listOf(migrosTrip, coopTrip, alternative),
      )
  // The ViewModel keeps only the chain of the selected trip, so one stub serves both catalogues.
  private val products =
      StubProductRepository(RepositoryResult.Success(listOf(oat, bread, coopMilk)))
  private val credentials =
      object : GoogleCredentialClient {
        override suspend fun request(context: Context): Credential? = null

        override suspend fun clearSession() {}
      }
  private val publicProfiles = PublicProfileTestRepository()
  private var factoryCalls = 0
  private var createdOrders = 0
  private var orders: OrderRepository? = null
  private val factory: (() -> String?) -> OrderRepository = { userId ->
    factoryCalls++
    FakeOrderRepository(userId, now = { time }, newId = { "order-${++createdOrders}" }).also {
      orders = it
    }
  }

  private fun publishedTrip(id: String, store: String, inSeconds: Long) =
      Trip(
          id = id,
          ownerId = "commando",
          store = Location(store, 46.52, 6.57),
          scheduledAt = time.plusSeconds(inSeconds),
          handoffLocation = Location("EPFL", 46.52, 6.56),
          status = TripStatus.PUBLISHED,
          createdAt = time,
          updatedAt = time,
      )

  private lateinit var content: @Composable () -> Unit

  private fun show() {
    content = {
      CommandoTheme {
        CommandoApp(
            auth,
            trips,
            credentials,
            productRepository = products,
            positionRepositoryFactory = { FakeCommandoPositionRepository(MutableStateFlow(it())) },
            publicProfileRepositoryFactory = { publicProfiles },
            ratingRepositoryFactory = { RecordingRatings(it, ratingIds) },
            orderRepositoryFactory = factory,
            connectivityMonitor = FakeConnectivityMonitor(),
        )
      }
    }
    compose.setContent(content)
  }

  private fun recreate() {
    compose.activityRule.scenario.recreate()
    compose.activityRule.scenario.onActivity { it.setContent(content = content) }
  }

  private fun click(tag: String) = compose.onNodeWithTag(tag).performClick()

  private fun back() = compose.runOnIdle {
    compose.activity.onBackPressedDispatcher.onBackPressed()
  }

  private fun selectTrip(trip: Trip) {
    val tag = AvailableTripsScreenTestTags.tripCard(trip.id)
    compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))
    click(tag)
  }

  /** Home to Catalogue through the list and Trip Details, the way a requester reaches it. */
  private fun openCatalogue(trip: Trip) {
    click(AppTestTags.TRIPS_BUTTON)
    selectTrip(trip)
    compose.onNodeWithText("Add items to this run").performScrollTo().performClick()
  }

  @Test
  fun ownTripRejectionReturnsToDiscoveryWithTheBasketRetained() = runTest {
    show()
    openCatalogue(migrosTrip)
    click(CatalogueTestTags.add(oat.id))
    click(CatalogueTestTags.increase(oat.id))
    click(CatalogueTestTags.CONTINUE)
    compose
        .onNodeWithTag(ReviewOrderTags.COMMISSION)
        .performScrollTo()
        .performTextReplacement("1.50")
    compose.runOnIdle { (orders as FakeOrderRepository).forcedError = OrderError.OwnTrip }
    click(ReviewOrderTags.SUBMIT)
    compose.onNodeWithTag(ReviewOrderTags.ERROR).assertExists()
    compose.onNodeWithTag(ReviewOrderTags.BROWSE).assertIsDisplayed().performClick()
    compose.onNodeWithTag(NavigationTestTags.OPEN_MAP).assertExists()
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).assertDoesNotExist()
    selectTrip(alternative)
    compose.onNodeWithText("Add items to this run").performScrollTo().performClick()
    compose
        .onNodeWithTag(CatalogueTestTags.SUMMARY)
        .assertTextContains("CHF 4.40", substring = true)
    click(CatalogueTestTags.CONTINUE)
    compose.onNodeWithTag(ReviewOrderTags.COMMISSION).performScrollTo().assertTextContains("1.50")
    compose
        .onNodeWithTag(ReviewOrderTags.TOTAL)
        .performScrollTo()
        .assertTextContains("CHF 5.90", substring = true)
    compose.runOnIdle { (orders as FakeOrderRepository).forcedError = null }
    // The rejected attempt reserved an intent ID but stored nothing (#620).
    assertTrue((requireNotNull(orders).getMyOrders() as RepositoryResult.Success).data.isEmpty())
    click(ReviewOrderTags.SUBMIT)
    compose.onNodeWithText("Your order is sent").assertIsDisplayed()
    val submitted = (requireNotNull(orders).getMyOrders() as RepositoryResult.Success).data.single()
    assertEquals(alternative.id, submitted.tripId)
    assertEquals(listOf(OrderItem(oat.id, oat.name, 220, 2)), submitted.items)
    assertEquals(150, submitted.commissionCents)
  }

  @Test
  fun requesterSelectsProductsReviewsThemAndSubmitsTheOrderOnce() {
    show()
    openCatalogue(migrosTrip)
    compose.onNodeWithTag(CatalogueTestTags.CONTINUE).assertIsNotEnabled()
    click(CatalogueTestTags.add(oat.id))
    click(CatalogueTestTags.increase(oat.id))
    click(CatalogueTestTags.add(bread.id))
    compose
        .onNodeWithTag(CatalogueTestTags.SUMMARY)
        .assertTextContains("CHF 7.80", substring = true)
    click(CatalogueTestTags.CONTINUE)
    compose.runOnIdle {
      assertEquals(listOf(migrosTrip.ownerId), ratingIds)
      assertEquals(listOf(migrosTrip.ownerId), publicProfiles.reads)
    }
    // Review opens on the same draft, priced by the catalogue, with the trip it belongs to.
    compose.onNodeWithText(migrosTrip.store.name).assertIsDisplayed()
    compose.onNodeWithText(oat.name).assertIsDisplayed()
    compose.onNodeWithText(bread.name).assertIsDisplayed()
    compose.onNodeWithTag(ReviewOrderTags.COMMISSION).performScrollTo()
    compose.onNodeWithTag(ReviewOrderTags.COMMISSION).performTextReplacement("1,50")
    compose
        .onNodeWithTag(ReviewOrderTags.TOTAL)
        .performScrollTo()
        .assertTextContains("CHF 9.30", substring = true)
    click(ReviewOrderTags.SUBMIT)
    compose.onNodeWithText("Your order is sent").assertIsDisplayed()
    compose.onNodeWithTag(ReviewOrderTags.ERROR).assertDoesNotExist()
    click(ReviewOrderTags.SUBMIT)
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + "order-1").assertIsDisplayed()
    click(MyOrdersTestTags.ORDER_CARD_PREFIX + "order-1")
    compose
        .onNodeWithTag(com.commando.app.ui.orders.OrderDetailsTestTags.ITEMS)
        .performScrollTo()
        .performClick()
    compose.onNodeWithText("2 × ${oat.name}").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("1 × ${bread.name}").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("CHF 1.50").performScrollTo().assertIsDisplayed()
    back()
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + "order-1").assertIsDisplayed()
    // The submitted draft's screens left the back stack, so Back cannot resubmit the order.
    back()
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertIsDisplayed()
    compose.runOnIdle {
      assertEquals(listOf(migrosTrip.ownerId), ratingIds)
      assertEquals(1, factoryCalls)
      assertEquals(1, createdOrders)
    }
  }

  @Test
  fun recreationRetainsDraftCommissionAndConfirmationWithoutResubmission() {
    show()
    openCatalogue(migrosTrip)
    click(CatalogueTestTags.add(oat.id))
    recreate()
    compose.onNodeWithTag(CatalogueTestTags.quantity(oat.id)).assertTextEquals("1")
    click(CatalogueTestTags.CONTINUE)
    compose
        .onNodeWithTag(ReviewOrderTags.COMMISSION)
        .performScrollTo()
        .performTextReplacement("1.50")
    recreate()
    compose.onNodeWithTag(ReviewOrderTags.COMMISSION).assertTextContains("1.50")
    click(ReviewOrderTags.SUBMIT)
    compose.onNodeWithText("Your order is sent").assertIsDisplayed()
    recreate()
    compose.onNodeWithText("Your order is sent").assertIsDisplayed()
    // System Back from confirmation must also remove Catalogue and Review.
    back()
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + "order-1").assertIsDisplayed()
    back()
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertIsDisplayed()
    openCatalogue(migrosTrip)
    compose.onNodeWithTag(CatalogueTestTags.CONTINUE).assertIsNotEnabled()
    compose.runOnIdle {
      assertEquals(1, factoryCalls)
      assertEquals(1, createdOrders)
    }
  }

  @Test
  fun rotationKeepsTheCategoryQueryAndBasket() {
    val drinks = "Boissons, café & thé"
    val bakery = "Boulangerie, pâtisserie & petit déjeuner"
    products.result =
        RepositoryResult.Success(
            listOf(oat.copy(category = drinks, sizeText = "1 l"), bread.copy(category = bakery))
        )
    products.categories = RepositoryResult.Success(listOf(drinks, bakery))
    show()
    openCatalogue(migrosTrip)
    click(CatalogueTestTags.add(oat.id))
    click(CatalogueTestTags.increase(oat.id))
    click(CatalogueTestTags.category(bakery))

    RuntimeEnvironment.setQualifiers("w917dp-h412dp-land")
    recreate()
    compose.onNodeWithTag(CatalogueTestTags.category(bakery)).assertIsSelected()
    // Landscape leaves little room under the header, so the list scrolls to its rows.
    compose
        .onNodeWithTag(CatalogueTestTags.PRODUCT_LIST)
        .performScrollToNode(hasTestTag(CatalogueTestTags.row(bread.id)))
    compose.onNodeWithTag(CatalogueTestTags.row(bread.id)).assertIsDisplayed()
    compose.onNodeWithTag(CatalogueTestTags.row(oat.id)).assertDoesNotExist()
    compose
        .onNodeWithTag(CatalogueTestTags.PRODUCT_LIST)
        .performScrollToNode(hasTestTag(CatalogueTestTags.SEARCH))
    compose.onNodeWithTag(CatalogueTestTags.SEARCH).performTextReplacement("oat")
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(SEARCH_DEBOUNCE_MILLIS))
    compose
        .onNodeWithTag(CatalogueTestTags.PRODUCT_LIST)
        .performScrollToNode(hasText("Search all categories"))
    compose.onNodeWithText("Search all categories").performClick()
    compose
        .onNodeWithTag(CatalogueTestTags.PRODUCT_LIST)
        .performScrollToNode(hasTestTag(CatalogueTestTags.quantity(oat.id)))
    compose.onNodeWithTag(CatalogueTestTags.quantity(oat.id)).assertTextEquals("2")

    RuntimeEnvironment.setQualifiers("w412dp-h917dp-port")
    recreate()
    compose.onNodeWithTag(CatalogueTestTags.CATEGORY_ALL).assertIsSelected()
    compose.onNodeWithTag(CatalogueTestTags.SEARCH).assertTextContains("oat")
    compose.onNodeWithTag(CatalogueTestTags.quantity(oat.id)).assertTextEquals("2")
    assertEquals(
        StubProductRepository.Request("migros", "oat", null, 50, null),
        products.requests.last(),
    )
    click(CatalogueTestTags.CONTINUE)
    compose.onNodeWithText("1 l", substring = true).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun toolbarBackFromConfirmationAlsoLeavesTheSubmittedFlow() {
    show()
    openCatalogue(migrosTrip)
    click(CatalogueTestTags.add(oat.id))
    click(CatalogueTestTags.CONTINUE)
    click(ReviewOrderTags.SUBMIT)
    compose.onNodeWithContentDescription("Back").performClick()
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + "order-1").assertIsDisplayed()
    back()
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertIsDisplayed()
  }

  @Test
  fun backAndAddProductsBothReturnToTheCatalogueWithTheSameDraft() {
    show()
    openCatalogue(migrosTrip)
    click(CatalogueTestTags.add(oat.id))
    click(CatalogueTestTags.CONTINUE)
    back()
    // The Catalogue entry waited behind Review, so the selection is still the same draft.
    compose.onNodeWithTag(CatalogueTestTags.quantity(oat.id)).assertTextEquals("1")
    click(CatalogueTestTags.CONTINUE)
    // Emptying the draft in Review turns its action into Add products.
    compose.onNodeWithTag("decrease_${oat.id}").performScrollTo().performClick()
    compose.onNodeWithText("Your order is empty").assertIsDisplayed()
    click(ReviewOrderTags.SUBMIT)
    compose.onNodeWithTag(CatalogueTestTags.CONTINUE).assertIsNotEnabled()
    compose.onNodeWithTag(CatalogueTestTags.SUMMARY).assertDoesNotExist()
    compose.runOnIdle { assertEquals(0, createdOrders) }
  }

  @Test
  fun anotherTripStartsAnEmptyDraftAndKeepsItsOwnChainProducts() {
    show()
    openCatalogue(migrosTrip)
    click(CatalogueTestTags.add(oat.id))
    click(CatalogueTestTags.BACK)
    back()
    selectTrip(coopTrip)
    compose.onNodeWithText("Add items to this run").performScrollTo().performClick()
    compose.onNodeWithTag(CatalogueTestTags.SUMMARY).assertDoesNotExist()
    compose.onNodeWithText(oat.name).assertDoesNotExist()
    click(CatalogueTestTags.add(coopMilk.id))
    click(CatalogueTestTags.CONTINUE)
    compose.onNodeWithText(coopMilk.name).assertIsDisplayed()
    compose.onNodeWithText(oat.name).assertDoesNotExist()
  }

  @Test
  fun coopOrderKeepsTheCoopProductQuantityPriceAndTrip() = runTest {
    show()
    openCatalogue(coopTrip)
    compose.onNodeWithText(oat.name).assertDoesNotExist()
    click(CatalogueTestTags.add(coopMilk.id))
    click(CatalogueTestTags.increase(coopMilk.id))
    click(CatalogueTestTags.CONTINUE)
    compose.onNodeWithText(coopTrip.store.name).assertIsDisplayed()
    compose.onNodeWithTag(ReviewOrderTags.COMMISSION).performScrollTo()
    compose.onNodeWithTag(ReviewOrderTags.COMMISSION).performTextReplacement("1,00")
    compose
        .onNodeWithTag(ReviewOrderTags.TOTAL)
        .performScrollTo()
        .assertTextContains("CHF 4.60", substring = true)
    click(ReviewOrderTags.SUBMIT)
    compose.onNodeWithText("Your order is sent").assertIsDisplayed()
    compose.waitForIdle()

    val submitted = (requireNotNull(orders).getMyOrders() as RepositoryResult.Success).data.single()
    assertEquals(coopTrip.id, submitted.tripId)
    assertEquals(listOf(OrderItem(coopMilk.id, coopMilk.name, 180, 2)), submitted.items)
    assertEquals(100, submitted.commissionCents)
  }

  @Test
  fun reviewReportsAFailedTripLookupInsteadOfShowingAnOrderWithoutItsTrip() {
    show()
    openCatalogue(migrosTrip)
    click(CatalogueTestTags.add(oat.id))
    compose.runOnIdle { trips.forcedError = TripError.NetworkError }
    click(CatalogueTestTags.CONTINUE)
    compose
        .onNodeWithText(compose.activity.getString(R.string.trip_details_error_network))
        .assertIsDisplayed()
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).assertDoesNotExist()
    back()
    // The draft survives the failed lookup, so nothing selected is lost.
    compose.onNodeWithTag(CatalogueTestTags.quantity(oat.id)).assertTextEquals("1")
  }

  @Test
  fun signOutDiscardsTheDraftAndTheSessionOrderStore() = runTest {
    show()
    openCatalogue(migrosTrip)
    click(CatalogueTestTags.add(oat.id))
    click(CatalogueTestTags.CONTINUE)
    click(ReviewOrderTags.SUBMIT)
    compose.onNodeWithText("Your order is sent").assertIsDisplayed()
    compose.runOnIdle { auth.signOut() }
    compose.onNodeWithTag(com.commando.app.ui.auth.WelcomeTestTags.SCREEN).assertIsDisplayed()
    auth.signInWithEmailResult = Result.success(alice)
    auth.signInWithEmail("", "")
    click(AppTestTags.ORDERS_BUTTON)
    compose.onNodeWithTag(MyOrdersTestTags.EMPTY).assertIsDisplayed()
    openCatalogue(migrosTrip)
    compose.onNodeWithTag(CatalogueTestTags.SUMMARY).assertDoesNotExist()
    compose.onNodeWithTag(CatalogueTestTags.CONTINUE).assertIsNotEnabled()
    compose.runOnIdle { assertEquals(2, factoryCalls) }
  }
}
