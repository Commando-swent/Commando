// AI assistance: Claude Code (#546); OpenAI Codex (review fixes).
package com.commando.app.ui.navigation

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.credentials.Credential
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.commando.app.R
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.PublicProfileTestRepository
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.profile.UsualDeliveryLocationRepository
import com.commando.app.data.repository.profile.UsualDeliveryLocationRepositoryLocal
import com.commando.app.data.repository.ratings.FakeRatingRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.SavedTripSearchRepositoryLocal
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.Location
import com.commando.app.model.TripLocations
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.catalogue.StubProductRepository
import com.commando.app.ui.home.HomeTestTags
import com.commando.app.ui.profile.ProfileTestTags
import com.commando.app.ui.profile.UsualDeliveryLocationTestTags
import com.commando.app.ui.profile.UsualDeliveryLocationViewModel
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.AvailableTripsScreenTestTags
import com.commando.app.ui.trips.CreateTripScreenTestTags
import com.commando.app.ui.trips.SavedTripSearchViewModel
import com.commando.app.ui.trips.TripLocationFilterViewModel
import com.commando.app.ui.trips.discoveryTrip
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The usual delivery location through the real [CommandoApp] and its default local storage. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rUS-w320dp-h800dp-mdpi")
class UsualDeliveryLocationNavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val prefs = context.getSharedPreferences("usual_delivery_location", Context.MODE_PRIVATE)
  private val alice = FakeAuthRepository.campusUser("alice", "Alice Smith")
  private val bob = FakeAuthRepository.campusUser("bob", "Bob Jones")
  private val rolex = TripLocations.handoffPoints[0]
  private val ce = TripLocations.handoffPoints[4]
  private val time = Instant.parse("2030-01-01T12:00:00Z")
  private val trip =
      discoveryTrip(
          "migros",
          Location("Migros Ecublens", 46.52, 6.63),
          Location("First handoff", 46.52, 6.57),
          time,
          "carol",
      )

  private val credentials =
      object : GoogleCredentialClient {
        override suspend fun request(context: Context): Credential? = null

        override suspend fun clearSession() {}
      }

  @Before
  @After
  fun clear() {
    prefs.edit().clear().commit()
  }

  private fun store(uid: String, point: Location) = runBlocking {
    UsualDeliveryLocationRepositoryLocal(context, { uid }, Dispatchers.Unconfined).set(point)
  }

  private fun show(auth: FakeAuthRepository) {
    val trips =
        FakeTripRepository(alice.uid, now = { time.minusSeconds(60) }, initialTrips = listOf(trip))
    compose.setContent {
      CommandoTheme {
        CommandoApp(
            auth,
            trips,
            credentials,
            productRepository = StubProductRepository(),
            publicProfileRepositoryFactory = { PublicProfileTestRepository() },
            orderRepositoryFactory = { FakeOrderRepository(it, tripRepository = trips) },
            ratingRepositoryFactory = { FakeRatingRepository(it, FakeOrderRepository(it), trips) },
            connectivityMonitor = FakeConnectivityMonitor(),
        )
      }
    }
  }

  private fun string(id: Int) = compose.activity.getString(id)

  private fun click(tag: String) = compose.onNodeWithTag(tag).performClick()

  @Test
  fun myReviewsOpensFromProfileAndBackReturnsToProfile() {
    show(FakeAuthRepository(alice))
    click(AppTestTags.PROFILE_BUTTON)
    compose.onNodeWithTag(ProfileTestTags.MY_REVIEWS).performScrollTo().performClick()
    compose.onNodeWithTag(ProfileTestTags.MY_REVIEWS_SCREEN).assertExists()
    click(ProfileTestTags.SETTINGS_BACK)
    compose.onNodeWithTag(NavigationTestTags.PROFILE_SCREEN).assertExists()
  }

  private fun scrollTo(tag: String) =
      compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))

  private fun pressBack() = compose.runOnIdle {
    compose.activity.onBackPressedDispatcher.onBackPressed()
  }

  private fun profileRow() =
      compose.onNodeWithTag(UsualDeliveryLocationTestTags.ROW).performScrollTo()

  private fun awaitRow(text: String) =
      compose.waitUntil(5_000) {
        compose
            .onAllNodes(hasTestTag(UsualDeliveryLocationTestTags.ROW) and hasText(text))
            .fetchSemanticsNodes()
            .isNotEmpty()
      }

  private fun openTrips() {
    click(AppTestTags.HOME_BUTTON)
    click(HomeTestTags.TRIP_ACTION)
  }

  /** Waits for the location field to show [point], or no point when null. */
  private fun awaitFilter(point: Location?) {
    compose.waitUntil(5_000) {
      val selected =
          compose
              .onAllNodesWithTag(AvailableTripsScreenTestTags.CLEAR_LOCATION)
              .fetchSemanticsNodes()
              .isNotEmpty()
      selected == (point != null)
    }
    if (point != null) {
      scrollTo(AvailableTripsScreenTestTags.LOCATION_FIELD)
      compose.onNodeWithTag(AvailableTripsScreenTestTags.LOCATION_FIELD).assert(hasText(point.name))
    }
  }

  @Test
  fun tripListStartsOnTheUsualPointAndStaysClearedForThatVisit() {
    store(alice.uid, ce)
    show(FakeAuthRepository(alice))
    openTrips()
    awaitFilter(ce)
    scrollTo(AvailableTripsScreenTestTags.CLEAR_LOCATION)
    click(AvailableTripsScreenTestTags.CLEAR_LOCATION)
    awaitFilter(null)
    // Opening a trip and coming back is still the same visit.
    scrollTo(AvailableTripsScreenTestTags.tripCard(trip.id))
    click(AvailableTripsScreenTestTags.tripCard(trip.id))
    pressBack()
    awaitFilter(null)
    // A new visit starts on the usual point again.
    openTrips()
    awaitFilter(ce)
  }

  @Test
  fun pointChosenOnTheTripListIsKeptOnTheNextVisit() {
    store(alice.uid, rolex)
    show(FakeAuthRepository(alice))
    openTrips()
    awaitFilter(rolex)
    scrollTo(AvailableTripsScreenTestTags.LOCATION_FIELD)
    click(AvailableTripsScreenTestTags.LOCATION_FIELD)
    click(CreateTripScreenTestTags.locationOption(ce.name))
    awaitFilter(ce)
    openTrips()
    awaitFilter(ce)
  }

  @Test
  fun anotherAccountOnThisDeviceDoesNotSeeThePoint() = runTest {
    store(alice.uid, ce)
    val auth = FakeAuthRepository(alice)
    show(auth)
    click(AppTestTags.PROFILE_BUTTON)
    awaitRow(ce.name)
    auth.signInWithEmailResult = Result.success(bob)
    auth.signInWithEmail("", "")
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertExists()
    click(AppTestTags.PROFILE_BUTTON)
    compose.onNodeWithText(string(R.string.profile_delivery)).assertExists()
    profileRow().assert(hasText(string(R.string.usual_location_not_set)))
    // Bob's own choice is saved under his account only.
    profileRow().performClick()
    compose.onNodeWithTag(UsualDeliveryLocationTestTags.OPTION_PREFIX + 0).performScrollTo()
    click(UsualDeliveryLocationTestTags.OPTION_PREFIX + 0)
    pressBack()
    awaitRow(rolex.name)
    compose.waitUntil(5_000) { prefs.getString(bob.uid, null) == rolex.name }
    assertEquals(ce.name, prefs.getString(alice.uid, null))
  }

  @Test
  fun clearingAnExistingFilterBeforeTheUsualPointLoadsKeepsItCleared() {
    val loaded = CompletableDeferred<Location?>()
    val usual =
        UsualDeliveryLocationViewModel(
            object : UsualDeliveryLocationRepository {
              override suspend fun get(): TripResult<Location?> =
                  RepositoryResult.Success(loaded.await())

              override suspend fun set(location: Location?): TripResult<Unit> =
                  RepositoryResult.Success(Unit)
            }
        )
    val filter = TripLocationFilterViewModel(SavedStateHandle()).apply { select(rolex) }
    val trips = FakeTripRepository(alice.uid, now = { time.minusSeconds(60) })
    val orders = FakeOrderRepository({ alice.uid }, tripRepository = trips)
    val searches = SavedTripSearchViewModel(SavedTripSearchRepositoryLocal(context, { alice.uid }))
    compose.setContent {
      val nav = rememberNavController()
      CommandoTheme {
        NavHost(nav, startDestination = CommandoScreens.AvailableTrips.name) {
          tripRoutes(
              nav,
              trips,
              TripRouteSession(
                  alice.uid,
                  { AppMode.Requester },
                  { FakeRatingRepository({ alice.uid }, orders, trips) },
                  orders,
                  lazy { PublicProfileTestRepository() },
                  { alice.uid },
                  MutableStateFlow(alice.uid),
              ),
              filter,
              searches,
              MutableStateFlow(true),
              usual,
          )
        }
      }
    }
    awaitFilter(rolex)
    scrollTo(AvailableTripsScreenTestTags.CLEAR_LOCATION)
    click(AvailableTripsScreenTestTags.CLEAR_LOCATION)
    compose.runOnIdle { loaded.complete(ce) }
    compose.waitUntil(5_000) { usual.uiState.value.location == ce }
    compose.waitForIdle()
    awaitFilter(null)
    compose.runOnIdle { assertNull(filter.selected.value) }
  }
}
