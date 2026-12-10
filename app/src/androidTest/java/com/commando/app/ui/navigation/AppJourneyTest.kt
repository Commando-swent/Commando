package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex.
import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.*
import com.commando.app.data.repository.catalogue.ProductRepository
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.CommandoPositionRepository
import com.commando.app.data.repository.location.FakeCommandoPositionRepository
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.ratings.FakeRatingRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.*
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.AuthTestTags
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.catalogue.CatalogueTestTags
import com.commando.app.ui.home.HomeTestTags
import com.commando.app.ui.map.LiveMapTags
import com.commando.app.ui.map.TripMapTestTags
import com.commando.app.ui.orders.MyOrdersTestTags
import com.commando.app.ui.orders.ReviewOrderTags
import com.commando.app.ui.profile.ProfileEditTestTags
import com.commando.app.ui.profile.ProfileTestTags
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.AvailableTripsScreenTestTags
import com.commando.app.ui.trips.CreateTripScreenTestTags
import com.commando.app.ui.trips.MyTripsTestTags
import com.commando.app.ui.trips.discoveryTrip
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device-level UI journey through the real app graph, screens and ViewModels. Authentication, trips
 * and products and orders use explicitly injected, deterministic in-memory fixtures. This tests the
 * demo user flow, not Firebase authentication or backend persistence.
 */
@RunWith(AndroidJUnit4::class)
class AppJourneyTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun signInOrderEditProfilePublishTripAndSignOut() {
    val alice = FakeAuthRepository.campusUser("alice", "Alice")
    val auth = FakeAuthRepository().apply { signInWithEmailResult = Result.success(alice) }
    val now = Instant.now()
    val trip =
        discoveryTrip(
            "trip / % 雪",
            store = Location("Migros EPFL", 46.52, 6.57),
            handoff = Location("EPFL", 46.52, 6.56),
            scheduledAt = now.plusSeconds(3600),
            ownerId = "commando",
            createdAt = now,
        )
    val trips = FakeTripRepository(alice.uid, now = { now }, initialTrips = listOf(trip))
    val oat = Product("migros:oat", "migros", "Oat drink", 220)
    val products =
        object : ProductRepository {
          override suspend fun getProducts(storeId: String, limit: Int) =
              RepositoryResult.Success(listOf(oat).filter { it.storeId == storeId }.take(limit))

          override suspend fun searchProducts(
              storeId: String,
              query: String,
              cursor: String?,
              limit: Int,
              category: String?,
          ) =
              RepositoryResult.Success(
                  ProductPage(listOf(oat).filter { it.storeId == storeId }, null)
              )

          override suspend fun getFavouriteProducts(storeId: String) =
              RepositoryResult.Success(FavouriteProducts(emptyList(), emptyList()))

          override suspend fun getCategories(storeId: String) =
              RepositoryResult.Success(emptyList<String>())

          override suspend fun setFavourite(
              storeId: String,
              productId: String,
              favourite: Boolean,
          ) = RepositoryResult.Success(Unit)
        }
    val google =
        object : GoogleCredentialClient {
          override suspend fun request(context: Context) = null

          override suspend fun clearSession() {}
        }
    compose.setContent {
      CommandoTheme {
        CommandoApp(
            auth,
            trips,
            google,
            connectivityMonitor = FakeConnectivityMonitor(),
            productRepository = products,
            positionRepositoryFactory = {
              object :
                  CommandoPositionRepository by FakeCommandoPositionRepository(
                      MutableStateFlow(alice.uid)
                  ) {
                override fun observeDiscovery(ownerId: String, tripId: String) =
                    flowOf(CommandoPosition(46.521, 6.566, 20.0, Instant.now()))
              }
            },
            ratingRepositoryFactory = {
              FakeRatingRepository(it, FakeOrderRepository(it), FakeTripRepository("rating-owner"))
            },
            orderRepositoryFactory = { FakeOrderRepository(it, tripRepository = trips) },
        )
      }
    }

    // Start signed out and enter through the real login form.
    compose
        .onNodeWithTag(com.commando.app.ui.auth.WelcomeTestTags.LOGIN)
        .performScrollTo()
        .performClick()
    compose.onNodeWithTag(NavigationTestTags.LOGIN_SCREEN).assertIsDisplayed()
    compose.onNodeWithTag(AuthTestTags.EMAIL).performTextInput("alice@epfl.ch")
    compose.onNodeWithTag(AuthTestTags.PASSWORD).performTextInput("demo-password")
    compose.onNodeWithTag(AuthTestTags.SUBMIT).performScrollTo().performClick()
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertIsDisplayed()
    click(AppTestTags.TRIPS_BUTTON)
    // From the handoff (46.52, 6.56): SV building is about 240 m away, Rolex about 660 m.
    // The list is lazy, so scroll it to each node first: small screens show only the header.
    val tripCard = hasTestTag(AvailableTripsScreenTestTags.tripCard(trip.id))
    pickLocation("SV building")
    scrollTripsTo(tripCard).assertIsDisplayed()
    pickLocation("Rolex Learning Center")
    scrollTripsTo(hasTestTag(AvailableTripsScreenTestTags.NO_MATCHES)).assertIsDisplayed()
    compose.onNode(tripCard).assertDoesNotExist()
    scrollTripsTo(hasTestTag(AvailableTripsScreenTestTags.CLEAR_LOCATION)).performClick()
    scrollTripsTo(tripCard).assertIsDisplayed()
    scrollTripsTo(hasTestTag(NavigationTestTags.OPEN_MAP))
    click(NavigationTestTags.OPEN_MAP)
    compose.onNodeWithTag(TripMapTestTags.REFRESH).assertIsEnabled().performClick()
    compose.waitUntil(timeoutMillis = 15_000) {
      compose.onNodeWithTag(LiveMapTags.MARKER + trip.ownerId).isDisplayed()
    }
    compose.onNodeWithTag(LiveMapTags.MARKER + trip.ownerId).assertIsDisplayed()
    captureMap("live-map-discovery")
    compose.onNodeWithTag(LiveMapTags.MARKER + trip.ownerId).performClick()
    compose.onNodeWithTag(LiveMapTags.TRIP + trip.id).performScrollTo().assertIsDisplayed()
    compose.onNodeWithTag(LiveMapTags.TRIP + trip.id).performClick()
    compose.onNodeWithText(trip.handoffLocation.name).assertIsDisplayed()
    back()
    compose.onNodeWithTag(NavigationTestTags.MAP_LIST).assertIsDisplayed().performClick()
    compose.onNode(tripCard).performClick()
    compose.onNodeWithText("Add items to this run").performScrollTo().performClick()

    click(CatalogueTestTags.add(oat.id))
    click(CatalogueTestTags.increase(oat.id))
    click(CatalogueTestTags.CONTINUE)
    compose.onNodeWithText(oat.name).assertIsDisplayed()
    // Back preserves the shared cart, including quantities.
    back()
    compose.onNodeWithTag(CatalogueTestTags.quantity(oat.id)).assertTextEquals("2")
    click(CatalogueTestTags.CONTINUE)
    compose.onNodeWithTag(ReviewOrderTags.TOTAL).performScrollTo().assertTextContains("CHF 4.40")
    click(ReviewOrderTags.SUBMIT)
    compose.onNodeWithText("Your order is sent").assertIsDisplayed()
    click(ReviewOrderTags.SUBMIT)

    // The default order store generates its own ID; select the actual saved row via the UI.
    val orderCard = hasTestTagPrefix(MyOrdersTestTags.ORDER_CARD_PREFIX)
    compose.onAllNodes(orderCard).assertCountEquals(1)
    compose.onNode(orderCard).performClick()
    compose.onNodeWithText("2 × ${oat.name}").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText(trip.store.name).performScrollTo().assertIsDisplayed()
    back()
    compose.onAllNodes(orderCard).assertCountEquals(1)
    back()
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertIsDisplayed()

    click(AppTestTags.PROFILE_BUTTON)
    click(ProfileTestTags.EDIT)
    compose.onNodeWithTag(ProfileEditTestTags.FULL_NAME).performTextReplacement("Alice Updated")
    click(ProfileEditTestTags.SAVE)
    // Save presents feedback; Done returns to the shared profile state.
    click(ProfileEditTestTags.SAVE)
    compose.onNodeWithTag(ProfileTestTags.FULL_NAME).assertTextEquals("Alice Updated")
    click(AppTestTags.COMMANDO_MODE)
    click(AppTestTags.HOME_BUTTON)
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsSelected()
    captureMap("discovery-consent-off")
    compose.onNodeWithTag(HomeTestTags.TRIP_ACTION).performScrollTo().performClick()
    publishTrip()
    compose.waitUntil(timeoutMillis = 15_000) {
      compose.onAllNodesWithTag(HomeTestTags.CURRENT_TRIP).fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertIsDisplayed()
    click(AppTestTags.TRIPS_BUTTON)
    val ownTripCard = hasTestTagPrefix(MyTripsTestTags.TRIP_CARD_PREFIX)
    compose.onAllNodes(ownTripCard).assertCountEquals(1)
    compose.onNode(ownTripCard).performClick()
    compose.onNodeWithText(TripLocations.stores[0].name).assertIsDisplayed()
    compose.onNodeWithText("Add items to this run").assertIsNotEnabled()
    back()
    compose.onNodeWithTag(MyTripsTestTags.SCREEN).assertIsDisplayed()
    click(AppTestTags.PROFILE_BUTTON)
    compose.onNodeWithTag(ProfileTestTags.FULL_NAME).assertTextEquals("Alice Updated")
    click(AppTestTags.REQUESTER_MODE)
    click(AppTestTags.ORDERS_BUTTON)
    compose.onAllNodes(orderCard).assertCountEquals(1)
    click(AppTestTags.PROFILE_BUTTON)
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    compose.onNodeWithTag(com.commando.app.ui.auth.WelcomeTestTags.SCREEN).assertIsDisplayed()
    compose.onAllNodes(orderCard).assertCountEquals(0)
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertDoesNotExist()
  }

  private fun publishTrip() {
    compose.onNodeWithTag(CreateTripScreenTestTags.STORE_FIELD).performScrollTo().performClick()
    click(CreateTripScreenTestTags.locationOption(TripLocations.stores[0].name))
    compose.onNodeWithTag(CreateTripScreenTestTags.DATE_FIELD).performScrollTo().performClick()
    compose.onNodeWithContentDescription("Switch to text input mode").performClick()
    compose
        .onNode(
            hasSetTextAction() and hasAnyAncestor(hasTestTag(CreateTripScreenTestTags.DATE_PICKER)),
            useUnmergedTree = true,
        )
        .performTextReplacement(
            LocalDate.now().plusDays(2).format(DateTimeFormatter.ofPattern("MMddyyyy"))
        )
    compose.onNodeWithText("OK").performClick()
    compose.onNodeWithTag(CreateTripScreenTestTags.TIME_FIELD).performScrollTo().performClick()
    compose.onNodeWithText("OK").performClick()
    compose
        .onNodeWithTag(CreateTripScreenTestTags.CAPACITY_FIELD)
        .performScrollTo()
        .performTextInput("1")
    compose
        .onNodeWithTag(CreateTripScreenTestTags.HANDOFF_LOCATION_FIELD)
        .performScrollTo()
        .performClick()
    click(CreateTripScreenTestTags.locationOption(TripLocations.handoffPoints[0].name))
    compose.onNodeWithTag(CreateTripScreenTestTags.PUBLISH_BUTTON).assertIsEnabled().performClick()
  }

  private fun click(tag: String) = compose.onNodeWithTag(tag).performClick()

  private fun scrollTripsTo(matcher: SemanticsMatcher): SemanticsNodeInteraction {
    compose.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
    return compose.onNode(matcher)
  }

  private fun pickLocation(name: String) {
    scrollTripsTo(hasTestTag(AvailableTripsScreenTestTags.LOCATION_FIELD)).performClick()
    click(CreateTripScreenTestTags.locationOption(name))
  }

  private fun back() = compose.runOnUiThread {
    compose.activity.onBackPressedDispatcher.onBackPressed()
  }

  private fun captureMap(name: String) {
    java.io.File(compose.activity.cacheDir, "$name.png").outputStream().use {
      compose
          .onRoot()
          .captureToImage()
          .asAndroidBitmap()
          .compress(Bitmap.CompressFormat.PNG, 100, it)
    }
  }

  private fun hasTestTagPrefix(prefix: String) =
      SemanticsMatcher("Test tag starts with $prefix") {
        it.config
            .getOrElse(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { "" }
            .startsWith(prefix)
      }
}
