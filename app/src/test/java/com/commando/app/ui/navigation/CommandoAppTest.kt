package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex (real-trip map integration). Claude Code: connectivity banner (#393),
// cache purge on sign-out (#464); password reset (#397); durable write admission (#549).
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.credentials.Credential
import androidx.credentials.CustomCredential
import androidx.credentials.exceptions.ClearCredentialUnknownException
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.commando.app.R
import com.commando.app.data.cache.ControlledPreferences
import com.commando.app.data.cache.FirestoreCachePurger
import com.commando.app.data.connectivity.ConnectivityMonitor
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.PublicProfileTestRepository
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.FakeCommandoPositionRepository
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.ratings.RatingError
import com.commando.app.data.repository.ratings.RatingRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.SavedTripSearchRepository
import com.commando.app.data.repository.trips.SavedTripSearchRepositoryLocal
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.Location
import com.commando.app.model.SavedTripSearch
import com.commando.app.model.StoreFilter
import com.commando.app.model.Trip
import com.commando.app.model.TripSearchCriteria
import com.commando.app.model.TripStatus
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthRepository
import com.commando.app.model.authentication.AuthRepositoryProvider
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.model.authentication.ProfileUpdateResult
import com.commando.app.ui.auth.AuthTestTags
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.auth.GoogleSignInNotConfiguredException
import com.commando.app.ui.auth.PasswordResetTestTags
import com.commando.app.ui.auth.VerifyEmailTestTags
import com.commando.app.ui.auth.WelcomeTestTags
import com.commando.app.ui.catalogue.CatalogueTestTags
import com.commando.app.ui.catalogue.StubProductRepository
import com.commando.app.ui.components.ConnectivityBannerTestTags
import com.commando.app.ui.home.HomeTestTags
import com.commando.app.ui.map.LiveMapTags
import com.commando.app.ui.map.MapTestTags
import com.commando.app.ui.map.TripMapTestTags
import com.commando.app.ui.profile.ProfileEditTestTags
import com.commando.app.ui.profile.ProfileTestTags
import com.commando.app.ui.session.SessionRefreshTestTags
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.AvailableTripsScreenTestTags
import com.commando.app.ui.trips.CreateTripScreenTestTags
import com.commando.app.ui.trips.MyTripsTestTags
import com.commando.app.ui.trips.RecordingRatings
import com.commando.app.ui.trips.SavedTripSearchTestTags
import com.commando.app.ui.trips.ScriptedTripRepository
import com.commando.app.ui.trips.TripRatingTestTags
import com.commando.app.ui.trips.TripReliabilityTestTags
import com.commando.app.ui.trips.TripSearchTestTags
import com.commando.app.ui.trips.assertTripCard
import com.commando.app.ui.trips.discoveryTrip
import com.commando.app.ui.trips.onTripCard
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.HttpsCallableResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast

private const val SEEDED_TRIP_ID = "known-trip"

@RunWith(RobolectricTestRunner::class)
class CommandoAppTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val ratingIds = mutableListOf<String>()
  private val alice = FakeAuthRepository.campusUser("alice", "Alice Smith")
  private val bob = FakeAuthRepository.campusUser("bob", "Bob Jones")

  @Test
  fun exhaustedSessionRefreshCanRecoverFromTheAppWithoutSigningOut() {
    val fake = FakeAuthRepository(alice)
    val retry = CompletableDeferred<Unit>()
    var calls = 0
    val repository =
        object : AuthRepository by fake {
          override suspend fun reloadCurrentUser(): Result<AuthUser?> {
            calls++
            if (calls <= 3) return Result.failure(AuthException.Network())
            retry.await()
            return Result.success(alice)
          }
        }
    show(repository)
    compose.onNodeWithTag(AppTestTags.PROFILE_BUTTON).performClick()
    ShadowLooper.idleMainLooper(3_000)
    compose.onNodeWithTag(SessionRefreshTestTags.DIALOG).assertIsDisplayed()
    assertEquals(3, calls)
    compose.onNodeWithTag(SessionRefreshTestTags.RETRY).performClick()
    compose.onNodeWithText("Retrying…").assertIsDisplayed()
    compose.onNodeWithTag(SessionRefreshTestTags.RETRY).assertIsNotEnabled()
    compose.onNodeWithTag(SessionRefreshTestTags.DIALOG).assertIsDisplayed()
    compose.runOnIdle { retry.complete(Unit) }
    compose.onNodeWithTag(SessionRefreshTestTags.DIALOG).assertDoesNotExist()
    assertScreen(NavigationTestTags.PROFILE_SCREEN)
    compose.runOnIdle {
      assertEquals(4, calls)
      assertEquals(alice, fake.currentUser)
    }
  }

  @Test
  fun failedRecoveryStaysVisibleAndCanBeRetriedAgain() {
    val repository = FakeAuthRepository(alice)
    repository.reloadCurrentUserResult = Result.failure(AuthException.Network())
    show(repository)
    ShadowLooper.idleMainLooper(3_000)
    compose.onNodeWithTag(SessionRefreshTestTags.RETRY).performClick()
    ShadowLooper.idleMainLooper(3_000)
    compose.onNodeWithTag(SessionRefreshTestTags.DIALOG).assertIsDisplayed()
    compose.onNodeWithTag(SessionRefreshTestTags.RETRY).assertIsEnabled()
    compose.runOnIdle { repository.reloadCurrentUserResult = Result.success(alice) }
    compose.onNodeWithTag(SessionRefreshTestTags.RETRY).performClick()
    compose.onNodeWithTag(SessionRefreshTestTags.DIALOG).assertDoesNotExist()
    assertScreen(NavigationTestTags.HOME_SCREEN)
  }

  @Test
  @Config(qualifiers = "en-rUS-w412dp-h917dp-mdpi")
  fun tripDetailsRemainsReadableAndOrderingRequiresRevalidation() {
    val network = FakeConnectivityMonitor()
    val base = twoTrips(alice.uid)
    var failRead = false
    val trips =
        object : TripRepository by base {
          override suspend fun getTripById(tripId: String): TripResult<Trip> =
              if (failRead) RepositoryResult.Error(TripError.NetworkError)
              else base.getTripById(tripId)
        }
    val addItems = compose.activity.getString(R.string.trip_details_add_items)
    val saved = compose.activity.getString(R.string.offline_confirmed_time, "").trimEnd()
    show(FakeAuthRepository(alice), trips, connectivity = network)
    click(HomeTestTags.TRIP_ACTION)
    compose.onTripCard(firstTrip.id).performClick()
    compose.onNodeWithText(addItems).assertIsEnabled()
    compose.runOnIdle { network.setOnline(false) }
    compose.onNodeWithText(saved, substring = true).assertExists()
    compose.onNodeWithText(firstTrip.store.name).assertExists()
    compose.onNodeWithText(addItems).assertIsNotEnabled()
    compose.runOnIdle {
      failRead = true
      network.setOnline(true)
    }
    compose.onNodeWithText(saved, substring = true).assertExists()
    compose.onNodeWithText(addItems).assertIsNotEnabled()
    compose.runOnIdle { failRead = false }
    compose
        .onNodeWithText(compose.activity.getString(R.string.trips_retry))
        .performScrollTo()
        .performClick()
    compose.onNodeWithText(saved, substring = true).assertDoesNotExist()
    compose.onNodeWithText(addItems).assertIsEnabled()
  }

  @Test
  @Config(qualifiers = "en-rUS-w412dp-h830dp-mdpi")
  fun profileKeepsItsScrollPositionAfterReturningFromEveryMenuCategory() {
    show(FakeAuthRepository(alice))
    compose.onNodeWithTag(AppTestTags.ORDERS_BUTTON).performClick()
    compose.onNodeWithTag(AppTestTags.PROFILE_BUTTON).performClick()
    val scroll =
        compose.onNode(
            hasScrollAction() and hasAnyAncestor(hasTestTag(NavigationTestTags.PROFILE_SCREEN))
        )
    for (category in
        listOf(ProfileTestTags.HELP, ProfileTestTags.LANGUAGE, ProfileTestTags.ORDER_HISTORY)) {
      compose.onNodeWithTag(ProfileTestTags.HELP).performScrollTo()
      val before =
          scroll.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
      assertTrue("The profile must be scrolled before opening a category", before > 0f)
      compose.onNodeWithTag(category).performClick()
      if (category == ProfileTestTags.ORDER_HISTORY) {
        compose.onNodeWithTag(AppTestTags.PROFILE_BUTTON).performClick()
      } else {
        compose.onNodeWithTag(ProfileTestTags.SETTINGS_BACK).performClick()
      }
      val after =
          scroll.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
      assertEquals("Returning from $category must restore the profile position", before, after, 1f)
    }
  }

  @Test
  @Config(qualifiers = "en-rUS-w412dp-h830dp-mdpi")
  fun commandoCanOpenStripeAndReturnFromPayoutSetup() {
    mockkStatic(FirebaseAuth::class)
    mockkObject(FirebaseFunctions.Companion)
    val auth = mockk<FirebaseAuth>()
    val functions = mockk<FirebaseFunctions>()
    val status = mockk<HttpsCallableResult>()
    val link = mockk<HttpsCallableResult>()
    val url = "https://connect.stripe.com/setup/test"
    every { FirebaseAuth.getInstance() } returns auth
    every { FirebaseFunctions.getInstance("europe-west6") } returns functions
    every { auth.currentUser } returns mockk { every { uid } returns alice.uid }
    every { status.getData() } returns emptyMap<String, Any>()
    every { link.getData() } returns mapOf("started" to true, "onboardingUrl" to url)
    every { functions.getHttpsCallable("getStripeOnboardingStatus").call() } returns
        Tasks.forResult(status)
    every { functions.getHttpsCallable("startStripeOnboarding").call() } returns
        Tasks.forResult(link)

    show(FakeAuthRepository(alice))
    click(AppTestTags.PROFILE_BUTTON)
    compose.onNodeWithText("Payouts").assertDoesNotExist()
    click(AppTestTags.COMMANDO_MODE)
    compose.onNodeWithText("Payouts").performScrollTo().performClick()
    compose.onNodeWithText("Continue to Stripe").performScrollTo().performClick()
    compose.runOnIdle {
      val launched = shadowOf(compose.activity).nextStartedActivity
      assertEquals(Intent.ACTION_VIEW, launched.action)
      assertEquals(url, launched.dataString)
    }
    click(ProfileTestTags.SETTINGS_BACK)
    assertScreen(NavigationTestTags.PROFILE_SCREEN)
  }

  @Test
  fun profileHistoryReusesMyOrdersAndBackReturnsToProfile() {
    show(FakeAuthRepository(alice))
    compose.onNodeWithTag(AppTestTags.PROFILE_BUTTON).performClick()
    compose.onNodeWithTag(ProfileTestTags.ORDER_HISTORY).performScrollTo().performClick()
    compose.onNodeWithText("My Orders").assertIsDisplayed()
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.onNodeWithTag(ProfileTestTags.FULL_NAME).assertTextEquals("Alice Smith")
  }

  // AI assistance: OpenAI Codex (#571).
  @Test
  @Config(qualifiers = "en-rUS-w412dp-h830dp-mdpi")
  fun commandoCanOpenEarningsAndFollowAnOrderFromProfile() {
    val orderId = "settled-order"
    val payout =
        mockk<DocumentSnapshot> {
          every { id } returns orderId
          every { getString("orderId") } returns orderId
          every { getString("commandoId") } returns alice.uid
          every { getString("status") } returns "SENT"
          every { getLong("amountCents") } returns 975L
          every { getTimestamp("updatedAt") } returns Timestamp(1, 0)
        }
    val snapshot =
        mockk<QuerySnapshot> {
          every { metadata } returns mockk(relaxed = true)
          every { documents } returns listOf(payout)
        }
    val auth = mockk<FirebaseAuth>()
    val firestore = mockk<FirebaseFirestore>()
    mockkStatic(FirebaseAuth::class, FirebaseFirestore::class)
    every { FirebaseAuth.getInstance() } returns auth
    every { FirebaseFirestore.getInstance() } returns firestore
    every { auth.currentUser } returns mockk { every { uid } returns alice.uid }
    every {
      firestore.collection("orderPayouts").whereEqualTo("commandoId", alice.uid).get(Source.SERVER)
    } returns Tasks.forResult(snapshot)

    fun label(id: Int) = compose.activity.getString(id)
    val requestedOrders = mutableListOf<String>()
    show(
        FakeAuthRepository(alice),
        FakeTripRepository(alice.uid),
        orderRead = { requestedOrders += it },
    )
    click(AppTestTags.PROFILE_BUTTON)
    compose.onNodeWithText(label(R.string.earnings_title)).assertDoesNotExist()
    click(AppTestTags.COMMANDO_MODE)
    compose.onNodeWithText(label(R.string.earnings_title)).performScrollTo().performClick()
    compose.onNodeWithText(label(R.string.earnings_refresh)).performScrollTo().performClick()
    compose
        .onNodeWithText(compose.activity.getString(R.string.earnings_order, "-order"))
        .performScrollTo()
        .performClick()
    compose.onNodeWithText(label(R.string.order_details_title)).assertIsDisplayed()
    compose.runOnIdle { assertEquals(setOf(orderId), requestedOrders.toSet()) }
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.onNodeWithTag(ProfileTestTags.SETTINGS_BACK).performClick()
    assertScreen(NavigationTestTags.PROFILE_SCREEN)
  }

  @Test
  fun commandoCanReadHistoryAndBrowseTripsInRequesterMode() {
    show(FakeAuthRepository(alice))
    compose.onNodeWithTag(AppTestTags.PROFILE_BUTTON).performClick()
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).performClick()
    compose.onNodeWithTag(ProfileTestTags.ORDER_HISTORY).performScrollTo().performClick()
    compose.onNodeWithText("My Orders").assertIsDisplayed()
    compose.onNodeWithText("Browse trips").performClick()
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertIsSelected()
    compose.onNodeWithText("Available runs").assertIsDisplayed()
  }

  @Test
  fun helpBackReturnsToProfileAndSignOutClearsTheHelpDestination() {
    val repository = FakeAuthRepository(alice)
    show(repository)
    compose.onNodeWithTag(AppTestTags.PROFILE_BUTTON).performClick()
    compose.onNodeWithTag(ProfileTestTags.HELP).performScrollTo().performClick()
    compose.onNodeWithTag(ProfileTestTags.HELP_SCREEN).assertIsDisplayed()
    compose.onNodeWithTag(ProfileTestTags.SETTINGS_BACK).performClick()
    compose.onNodeWithTag(ProfileTestTags.FULL_NAME).assertTextEquals("Alice Smith")
    compose.onNodeWithTag(ProfileTestTags.HELP).performScrollTo().performClick()
    compose.runOnIdle { repository.signOut() }
    compose.onNodeWithTag(com.commando.app.ui.auth.WelcomeTestTags.SCREEN).assertIsDisplayed()
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.onNodeWithTag(ProfileTestTags.HELP_SCREEN).assertDoesNotExist()
  }

  @Test
  fun signedInScreensShowTheOfflineBannerThenBackOnline() {
    val connectivity = FakeConnectivityMonitor(online = false)
    show(FakeAuthRepository(alice), connectivity = connectivity)
    compose.onNodeWithTag(ConnectivityBannerTestTags.OFFLINE).assertIsDisplayed()
    compose.onNodeWithTag(AppTestTags.PROFILE_BUTTON).performClick()
    compose.onNodeWithTag(ConnectivityBannerTestTags.OFFLINE).assertIsDisplayed()
    compose.mainClock.autoAdvance = false
    connectivity.setOnline(true)
    compose.waitForIdle()
    compose.mainClock.advanceTimeByFrame()
    compose.mainClock.advanceTimeByFrame()
    compose.onNodeWithTag(ConnectivityBannerTestTags.OFFLINE).assertDoesNotExist()
    compose.onNodeWithTag(ConnectivityBannerTestTags.BACK_ONLINE).assertIsDisplayed()
  }

  @Test
  fun stoppedAppReleasesConnectivityCallbackAndRefreshesOnReturn() {
    val manager = compose.activity.application.getSystemService(ConnectivityManager::class.java)
    show(FakeAuthRepository(alice), connectivity = null)
    compose.onNodeWithTag(ConnectivityBannerTestTags.OFFLINE).assertIsDisplayed()
    compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    ShadowLooper.idleMainLooper(6_000)
    assertEquals(0, shadowOf(manager).networkCallbacks.size)
    mockkObject(manager)
    every { manager.getNetworkCapabilities(any()) } returns
        mockk { every { hasCapability(any()) } returns true }
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    assertEquals(1, shadowOf(manager).networkCallbacks.size)
    compose.onNodeWithTag(ConnectivityBannerTestTags.OFFLINE).assertDoesNotExist()
  }

  @Test
  fun signedInOnlineSessionShowsNoConnectivityBanner() {
    show(FakeAuthRepository(alice), connectivity = FakeConnectivityMonitor(online = true))
    compose.onNodeWithTag(AppTestTags.APP_SCAFFOLD).assertIsDisplayed()
    compose.onNodeWithTag(ConnectivityBannerTestTags.OFFLINE).assertDoesNotExist()
    compose.onNodeWithTag(ConnectivityBannerTestTags.BACK_ONLINE).assertDoesNotExist()
  }

  @Test
  fun welcomeAndLoginNeverShowTheConnectivityBanner() {
    show(
        FakeAuthRepository(),
        openForm = false,
        connectivity = FakeConnectivityMonitor(online = false),
    )
    assertScreen(WelcomeTestTags.SCREEN)
    compose.onNodeWithTag(ConnectivityBannerTestTags.OFFLINE).assertDoesNotExist()
    compose.onNodeWithTag(WelcomeTestTags.LOGIN).performScrollTo().performClick()
    assertScreen(NavigationTestTags.LOGIN_SCREEN)
    compose.onNodeWithTag(ConnectivityBannerTestTags.OFFLINE).assertDoesNotExist()
  }

  @Test
  fun unverifiedCampusUserVerifiesBeforeEnteringAndStateIsPerAccount() = runTest {
    val auth = FakeAuthRepository(alice.copy(isEmailVerified = false))
    show(auth)
    assertScreen(VerifyEmailTestTags.SCREEN)
    click(VerifyEmailTestTags.CHECK)
    compose.onNodeWithText("We couldn’t confirm alice@epfl.ch", substring = true).assertExists()
    auth.signInWithEmailResult = Result.success(bob.copy(isEmailVerified = false))
    auth.signInWithEmail("bob@epfl.ch", "password")
    compose.onNodeWithText("bob@epfl.ch").assertIsDisplayed()
    compose.onNodeWithText("We couldn’t confirm", substring = true).assertDoesNotExist()
    auth.reloadCurrentUserResult = Result.success(bob)
    click(VerifyEmailTestTags.CHECK)
    assertScreen(NavigationTestTags.HOME_SCREEN)
  }

  @Test
  fun verifiedNonEpflAccountEntersTheApp() {
    show(FakeAuthRepository(AuthUser("g", email = "g@gmail.com", isEmailVerified = true)))
    assertScreen(NavigationTestTags.HOME_SCREEN)
  }

  @Test
  fun unverifiedNonEpflAccountVerifiesAndCanSwitchAccount() {
    val picker = Picker().apply { clearError = ClearCredentialUnknownException() }
    show(FakeAuthRepository(AuthUser("g", email = "g@gmail.com")), picker)
    assertScreen(VerifyEmailTestTags.SCREEN)
    compose.onNodeWithTag(VerifyEmailTestTags.CHECK).assertExists()
    click(VerifyEmailTestTags.OTHER_EMAIL)
    assertScreen(WelcomeTestTags.SCREEN)
    compose.runOnIdle { assertEquals(1, picker.clearCalls) }
  }

  private class Picker : GoogleCredentialClient {
    var credential: Credential? = null
    var error: Exception? = null
    var clearError: Exception? = null
    var clearCalls = 0
    var clearGate: CompletableDeferred<Unit>? = null

    override suspend fun request(context: Context): Credential? {
      error?.let { throw it }
      return credential
    }

    override suspend fun clearSession() {
      clearCalls++
      clearGate?.await()
      clearError?.let { throw it }
    }
  }

  // These fixtures use unsupported store names, so the catalogue never queries this stub.
  private val products = StubProductRepository()
  private var sessionsStarted = 0 // Order repositories created by show().

  private val publicProfiles = PublicProfileTestRepository()

  private fun show(
      repository: AuthRepository,
      picker: Picker = Picker(),
      openForm: Boolean = true,
      connectivity: ConnectivityMonitor? = FakeConnectivityMonitor(),
  ) {
    show(
        repository,
        FakeTripRepository(currentUserId = "alice"),
        picker,
        openForm,
        connectivity = connectivity,
    )
  }

  private fun show(
      repository: AuthRepository,
      trips: TripRepository,
      picker: Picker = Picker(),
      openForm: Boolean = true,
      ratings: ((() -> String?) -> RatingRepository)? = null,
      connectivity: ConnectivityMonitor? = FakeConnectivityMonitor(),
      cachePurger: FirestoreCachePurger? = null,
      orderRead: ((String) -> Unit)? = null,
  ) {
    compose.setContent {
      CommandoTheme {
        CommandoApp(
            repository,
            trips,
            picker,
            productRepository = products,
            publicProfileRepositoryFactory = { publicProfiles },
            ratingRepositoryFactory = ratings ?: { RecordingRatings(it, ratingIds) },
            orderRepositoryFactory = {
              sessionsStarted++
              val orders = FakeOrderRepository(it, tripRepository = trips)
              if (orderRead == null) orders
              else
                  object : OrderRepository by orders {
                    override suspend fun getOrderById(orderId: String) =
                        orders.getOrderById(orderId).also { orderRead(orderId) }
                  }
            },
            positionRepositoryFactory = {
              FakeCommandoPositionRepository(MutableStateFlow(repository.currentUser?.uid))
            },
            connectivityMonitor = connectivity,
            cachePurger = cachePurger,
        )
      }
    }
    // Existing form tests explicitly enter through the new public welcome destination.
    if (openForm && repository.currentUser == null) {
      compose.onNodeWithTag(WelcomeTestTags.LOGIN).performScrollTo().performClick()
    }
  }

  private fun seededTrips(uid: String, storeName: String): TripRepository {
    val trip =
        discoveryTrip(
            SEEDED_TRIP_ID,
            Location(storeName, 46.52, 6.63),
            Location("Known handoff", 46.52, 6.57),
            tripTime.plusSeconds(3600),
            ownerId = "trip-owner",
            createdAt = tripTime,
        )
    return FakeTripRepository(uid, now = { tripTime }, initialTrips = listOf(trip))
  }

  private fun assertScreen(tag: String) {
    compose.onNodeWithTag(tag).assertIsDisplayed()
  }

  /** With a purger, the account is recorded on the IO dispatcher before its session starts. */
  private fun awaitScreen(tag: String) {
    compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    assertScreen(tag)
  }

  private fun click(tag: String) {
    compose.onNodeWithTag(tag).performClick()
  }

  private fun pressBack() {
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
  }

  private fun assertProfile(fullName: String, email: String, initials: String) {
    assertScreen(NavigationTestTags.PROFILE_SCREEN)
    compose.onNodeWithTag(NavigationTestTags.SCREEN_TITLE).assertTextEquals("Profile")
    compose.onNodeWithTag(ProfileTestTags.FULL_NAME).assertTextEquals(fullName)
    compose.onNodeWithTag(ProfileTestTags.EMAIL).assertTextEquals(email)
    compose.onNodeWithTag(ProfileTestTags.INITIALS).assertTextEquals(initials)
  }

  private val tripTime = Instant.parse("2026-10-07T12:00:00Z")
  private val firstTrip =
      discoveryTrip(
          "trip-a",
          Location("First store", 46.52, 6.63),
          Location("First handoff", 46.52, 6.57),
          tripTime.plusSeconds(3600),
          ownerId = "owner-a",
          createdAt = tripTime,
      )
  private val secondTrip =
      firstTrip.copy(
          id = " /%2F ?#雪 e\u0301 é% trip / ",
          store = Location("Second store", 46.53, 6.64),
          scheduledAt = tripTime.plusSeconds(7200),
          handoffLocation = Location("Second handoff", 46.53, 6.58),
      )

  private fun twoTrips(uid: String): TripRepository =
      FakeTripRepository(uid, now = { tripTime }, initialTrips = listOf(firstTrip, secondTrip))

  private fun assertTripDetails(trip: Trip) {
    compose.onNodeWithTag(AppTestTags.TOP_BAR).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.BOTTOM_BAR).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.BACK_BUTTON).assertIsDisplayed()
    compose.onAllNodes(hasText("Back") or hasContentDescription("Back")).assertCountEquals(1)
    compose.onNodeWithText(trip.store.name).assertIsDisplayed()
    val expectedTime =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(compose.activity.resources.configuration.locales[0])
            .withZone(ZoneId.systemDefault())
            .format(trip.scheduledAt)
    compose.onNodeWithText(expectedTime).assertIsDisplayed()
    compose.onNodeWithText(trip.handoffLocation.name).assertIsDisplayed()
  }

  private fun assertTripScaffoldHidden() {
    compose.onNodeWithTag(AppTestTags.TOP_BAR).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.BOTTOM_BAR).assertDoesNotExist()
  }

  private fun assertCatalogue() {
    compose.onNodeWithText("Add items").assertIsDisplayed().assertTextEquals("Add items")
    compose.onNodeWithTag(CatalogueTestTags.BACK).assertIsDisplayed()
    // An unsupported chain has nothing to select, so the trip cannot be continued either.
    compose.onNodeWithTag(CatalogueTestTags.CONTINUE).assertIsDisplayed().assertIsNotEnabled()
    compose.onNodeWithText("Add items to this run").assertDoesNotExist()
    assertTripScaffoldHidden()
  }

  private fun assertAvailableTripsRestored() {
    compose.onNodeWithText("Back").assertDoesNotExist()
    compose.assertTripCard(firstTrip)
    compose.assertTripCard(secondTrip)
    compose.onNodeWithTag(AppTestTags.TOP_BAR).assertIsDisplayed()
    assertScreen(AppTestTags.BOTTOM_BAR)
  }

  @Test
  @Config(qualifiers = "en-rUS-w412dp-h917dp-mdpi")
  fun ratingRetryDoesNotReloadTripAndFailureStillAllowsCatalogueNavigation() {
    publicProfiles.name = "Public owner"
    val trips = ScriptedTripRepository(twoTrips(alice.uid))
    val ratings = RecordingRatings()
    ratings.load = { RepositoryResult.Error(RatingError.Unknown) }
    ratings.loadReliability = { RepositoryResult.Error(RatingError.Unknown) }
    show(FakeAuthRepository(alice), trips, ratings = { ratings })
    click(HomeTestTags.TRIP_ACTION)
    compose.onTripCard(firstTrip.id).performClick()
    compose.onNodeWithText("Public owner").performScrollTo().assertIsDisplayed()
    compose.onNodeWithTag(TripReliabilityTestTags.RETRY).performScrollTo().performClick()
    compose.runOnIdle {
      assertEquals(listOf(firstTrip.ownerId), ratings.ids)
      assertEquals(List(2) { firstTrip.ownerId }, ratings.reliabilityIds)
    }
    compose.onNodeWithTag(TripRatingTestTags.RETRY).performScrollTo().performClick()
    compose.runOnIdle {
      assertEquals(listOf(firstTrip.id), trips.requestedIds)
      assertEquals(List(2) { firstTrip.ownerId }, ratings.ids)
    }
    compose.onNodeWithText("Ratings unavailable. Try again.").assertExists()
    compose.onNodeWithText("Add items to this run").performScrollTo().performClick()
    assertCatalogue()
    compose.runOnIdle { assertEquals(List(2) { firstTrip.ownerId }, ratings.ids) }
  }

  @Test
  fun selectedOpaqueTripIsLoadedExactlyAndBothBackActionsRestoreTheExistingList() {
    val trips = ScriptedTripRepository(twoTrips(alice.uid))
    val requestedIds = trips.requestedIds
    show(FakeAuthRepository(alice), trips)
    click(HomeTestTags.TRIP_ACTION)
    assertAvailableTripsRestored()
    compose.runOnIdle { assertTrue(ratingIds.isEmpty()) }
    compose.onTripCard(secondTrip.id).performClick()
    assertTripDetails(secondTrip)
    compose.runOnIdle { assertEquals(listOf(secondTrip.id), requestedIds) }
    compose.runOnIdle { assertEquals(listOf(secondTrip.ownerId), ratingIds) }
    compose.onNodeWithText(firstTrip.store.name).assertDoesNotExist()
    compose.onNodeWithText(firstTrip.handoffLocation.name).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.TOP_BAR).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.BOTTOM_BAR).assertDoesNotExist()
    compose
        .onNodeWithText("Add items to this run")
        .performScrollTo()
        .assertIsDisplayed()
        .assertIsEnabled()
        .performClick()
    assertCatalogue()
    compose.runOnIdle { assertEquals(List(2) { secondTrip.id }, requestedIds) }
    compose.runOnIdle { assertEquals(listOf(secondTrip.ownerId), ratingIds) }
    click(CatalogueTestTags.BACK)
    assertTripDetails(secondTrip)
    compose.runOnIdle { assertEquals(List(2) { secondTrip.ownerId }, ratingIds) }
    compose.onNodeWithText("Add items").assertDoesNotExist()
    // The retained Details model refreshes on resume; Catalogue owns its separate header read.
    compose.runOnIdle { assertEquals(List(3) { secondTrip.id }, requestedIds) }
    compose
        .onNodeWithText("Add items to this run")
        .performScrollTo()
        .assertIsEnabled()
        .performClick()
    assertCatalogue()
    pressBack()
    assertTripDetails(secondTrip)
    compose.onNodeWithText("Add items").assertDoesNotExist()
    // Reopening Catalogue reads its header once, then returning refreshes the same trip again.
    compose.runOnIdle { assertEquals(List(5) { secondTrip.id }, requestedIds) }
    click(AppTestTags.BACK_BUTTON)
    assertAvailableTripsRestored()

    compose.onTripCard(firstTrip.id).performClick()
    assertTripDetails(firstTrip)
    compose.onNodeWithText(secondTrip.store.name).assertDoesNotExist()
    click(AppTestTags.BACK_BUTTON)
    assertAvailableTripsRestored()
    compose.onTripCard(secondTrip.id).performClick()
    assertTripDetails(secondTrip)
    pressBack()
    assertAvailableTripsRestored()
    compose.runOnIdle {
      // Five reads cover Details, both Catalogue headers and both resumed Details refreshes.
      assertEquals(List(5) { secondTrip.id } + listOf(firstTrip.id, secondTrip.id), requestedIds)
      // The list reloads on every resume: one load on entry plus one per return from Details.
      assertEquals(List(5) { secondTrip.ownerId }, ratingIds)
      assertEquals(4, trips.upcomingLoads)
    }
  }

  @Test
  fun detailsBackRestoresAvailableTripsWhileLoadingAndAfterAnError() {
    var detailLoads = 0
    val trips =
        ScriptedTripRepository(
            twoTrips(alice.uid),
            details = {
              detailLoads++
              if (detailLoads == 1) awaitCancellation()
              RepositoryResult.Error(TripError.NetworkError)
            },
        )
    show(FakeAuthRepository(alice), trips)
    click(HomeTestTags.TRIP_ACTION)
    compose.onTripCard(firstTrip.id).performClick()
    compose.onNodeWithText("Loading trip details").assertIsDisplayed()
    compose.onNodeWithTag(AppTestTags.BACK_BUTTON).performClick()
    assertAvailableTripsRestored()
    compose.onTripCard(secondTrip.id).performClick()
    compose.onNodeWithText(string(R.string.trip_details_error_network)).assertIsDisplayed()
    click(AppTestTags.BACK_BUTTON)
    assertAvailableTripsRestored()
    compose.runOnIdle { assertTrue(ratingIds.isEmpty()) }
  }

  @Test
  fun accountReplacementFromCatalogueStartsNewAccountOnHomeAndBackCannotRestoreProtectedScreens() =
      runTest {
        val repository = FakeAuthRepository(alice)
        showCatalogueForSession(repository)
        repository.signInWithEmailResult = Result.success(bob)
        repository.signInWithEmail("", "")
        assertScreen(NavigationTestTags.HOME_SCREEN)
        compose.runOnIdle { assertEquals(bob, repository.currentUser) }
        assertTripScreensAbsent()
        pressBack()
        compose.runOnIdle { assertTrue(compose.activity.isFinishing) }
        assertTripScreensAbsent()
      }

  @Test
  fun signOutFromCatalogueShowsLoginAndBackCannotRestoreProtectedScreens() {
    val repository = FakeAuthRepository(alice)
    showCatalogueForSession(repository)
    compose.runOnIdle { repository.signOut() }
    assertScreen(com.commando.app.ui.auth.WelcomeTestTags.SCREEN)
    compose.runOnIdle { assertNull(repository.currentUser) }
    assertTripScreensAbsent()
    pressBack()
    compose.runOnIdle { assertTrue(compose.activity.isFinishing) }
    assertTripScreensAbsent()
  }

  private fun showCatalogueForSession(repository: FakeAuthRepository) {
    show(repository, twoTrips(requireNotNull(repository.currentUser).uid))
    assertScreen(NavigationTestTags.HOME_SCREEN)
    click(HomeTestTags.TRIP_ACTION)
    compose.onTripCard(secondTrip.id).performClick()
    assertTripDetails(secondTrip)
    compose.onNodeWithText("Add items to this run").performScrollTo().performClick()
    assertCatalogue()
  }

  private fun assertTripScreensAbsent() {
    compose.onNodeWithText("Add items").assertDoesNotExist()
    compose.onNodeWithTag(CatalogueTestTags.CONTINUE).assertDoesNotExist()
    compose.onNodeWithText("Add items to this run").assertDoesNotExist()
    compose.onNodeWithText(secondTrip.store.name).assertDoesNotExist()
  }

  @Test
  fun sameUidKeepsDetailsButAccountReplacementAndSignOutClearTheDetailsStack() = runTest {
    val repository = FakeAuthRepository(alice)
    val trips = ScriptedTripRepository(twoTrips(alice.uid))
    val requestedIds = trips.requestedIds
    show(repository, trips)
    click(HomeTestTags.TRIP_ACTION)
    compose.onTripCard(secondTrip.id).performClick()
    assertTripDetails(secondTrip)
    repository.signInWithEmailResult = Result.success(alice.copy(displayName = "Alice updated"))
    repository.signInWithEmail("", "")
    assertTripDetails(secondTrip)
    compose.runOnIdle { assertEquals(listOf(secondTrip.id), requestedIds) }

    repository.signInWithEmailResult = Result.success(bob)
    repository.signInWithEmail("", "")
    assertScreen(NavigationTestTags.HOME_SCREEN)
    compose.onNodeWithText("Back").assertDoesNotExist()
    click(HomeTestTags.TRIP_ACTION)
    compose.onTripCard(firstTrip.id).performClick()
    assertTripDetails(firstTrip)
    compose.runOnIdle { repository.signOut() }
    assertScreen(com.commando.app.ui.auth.WelcomeTestTags.SCREEN)
    compose.onNodeWithText(firstTrip.store.name).assertDoesNotExist()
    repository.signInWithEmailResult = Result.success(alice)
    repository.signInWithEmail("", "")
    assertScreen(NavigationTestTags.HOME_SCREEN)
    compose.onNodeWithText("Back").assertDoesNotExist()
    compose.runOnIdle { assertEquals(listOf(secondTrip.id, firstTrip.id), requestedIds) }
    pressBack()
    compose.runOnIdle { assertTrue(compose.activity.isFinishing) }
  }

  @Test
  fun findTripRendersInjectedTripsAndKeepsRepositoryAcrossRecompositionAndNavigation() = runTest {
    val repository = FakeAuthRepository(alice)
    val scripted = ScriptedTripRepository(seededTrips(alice.uid, "Injected store"))
    val requestedIds = scripted.requestedIds
    var homeLoads = 0
    val trips =
        object : TripRepository by scripted {
          override suspend fun getMyTrips(): TripResult<List<Trip>> {
            homeLoads++
            return RepositoryResult.Success(
                listOf(firstTrip.copy(ownerId = alice.uid, status = TripStatus.IN_PROGRESS))
            )
          }
        }
    show(repository, trips)
    assertScreen(NavigationTestTags.HOME_SCREEN)
    compose.onNodeWithTag(HomeTestTags.TRIP_ACTION).assertTextEquals("Find a trip").performClick()
    compose
        .assertTripCard(SEEDED_TRIP_ID, "Injected store")
        .assert(hasText("Known handoff \u00b7 Handoff point"))
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.TOP_BAR).assertIsDisplayed()
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertIsSelected()
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsNotSelected()
    assertScreen(AppTestTags.BOTTOM_BAR)
    compose.runOnIdle { assertEquals(1, scripted.upcomingLoads) }
    compose.onTripCard(SEEDED_TRIP_ID).performClick()
    compose.onNodeWithText("Back").assertIsDisplayed()
    compose.onNodeWithText("Known handoff").assertIsDisplayed()
    compose.runOnIdle { assertEquals(listOf(SEEDED_TRIP_ID), requestedIds) }
    click(AppTestTags.BACK_BUTTON)

    // Updating session state with the same UID recomposes the root without changing accounts.
    repository.signInWithEmailResult = Result.success(alice.copy(displayName = "Alice updated"))
    repository.signInWithEmail("", "")
    compose.assertTripCard(SEEDED_TRIP_ID, "Injected store")
    click(AppTestTags.PROFILE_BUTTON)
    assertScreen(NavigationTestTags.PROFILE_SCREEN)
    pressBack()
    compose.assertTripCard(SEEDED_TRIP_ID, "Injected store")
    click(AppTestTags.HOME_BUTTON)
    assertScreen(NavigationTestTags.HOME_SCREEN)
    click(AppTestTags.COMMANDO_MODE)
    compose.onNodeWithTag(HomeTestTags.CURRENT_TRIP).assertIsDisplayed()
    compose.onNodeWithText(firstTrip.store.name).assertIsDisplayed()
    click(AppTestTags.REQUESTER_MODE)
    click(HomeTestTags.TRIP_ACTION)
    compose.assertTripCard(SEEDED_TRIP_ID, "Injected store")
    compose.runOnIdle {
      // The list reloads on every resume: one load on entry plus one per return (Details, Profile).
      assertEquals(4, scripted.upcomingLoads)
      assertTrue(homeLoads > 0)
      // Commando Home also observes the current trip for its order menu.
      assertEquals(listOf(SEEDED_TRIP_ID, firstTrip.id), requestedIds)
    }
  }

  @Test
  fun locationFilterSurvivesNavigationReloadsOnReturnAndResetsOnSignOut() = runTest {
    val repository = FakeAuthRepository(alice)
    val trips = ScriptedTripRepository(twoTrips(alice.uid))
    show(repository, trips)
    click(HomeTestTags.TRIP_ACTION)
    compose.assertTripCard(secondTrip)
    compose.runOnIdle { assertEquals(1, trips.upcomingLoads) }
    // CE building is about 60 m from the first handoff and over 1 km from the second.
    click(AvailableTripsScreenTestTags.LOCATION_FIELD)
    click(CreateTripScreenTestTags.locationOption("CE building"))
    val assertFiltered = {
      compose
          .onNodeWithTag(AvailableTripsScreenTestTags.LOCATION_FIELD)
          .assert(hasText("CE building"))
      compose.assertTripCard(firstTrip)
      compose.onNodeWithText(secondTrip.store.name).assertDoesNotExist()
    }
    assertFiltered()
    compose.onNodeWithTag(NavigationTestTags.OPEN_MAP).assertIsDisplayed().performClick()
    compose
        .onNodeWithTag(TripMapTestTags.CLEAR_FILTER)
        .assert(hasText("CE building", substring = true))
    compose.onNodeWithTag(LiveMapTags.SUMMARY).assertIsDisplayed()
    compose.onNodeWithTag(MapTestTags.MARKER_PREFIX + secondTrip.id).assertDoesNotExist()
    pressBack()
    assertFiltered()
    compose.onTripCard(firstTrip.id).performClick()
    assertTripDetails(firstTrip)
    click(AppTestTags.BACK_BUTTON)
    assertFiltered()
    click(AppTestTags.PROFILE_BUTTON)
    assertScreen(NavigationTestTags.PROFILE_SCREEN)
    pressBack()
    assertFiltered()
    compose.runOnIdle { assertEquals(4, trips.upcomingLoads) }

    compose.runOnIdle { repository.signOut() }
    assertScreen(com.commando.app.ui.auth.WelcomeTestTags.SCREEN)
    repository.signInWithEmailResult = Result.success(alice)
    repository.signInWithEmail("", "")
    click(HomeTestTags.TRIP_ACTION)
    compose
        .onNodeWithTag(AvailableTripsScreenTestTags.LOCATION_FIELD)
        .assert(hasText(compose.activity.getString(R.string.trips_location_placeholder)))
    compose.assertTripCard(secondTrip)
    compose.onNodeWithTag(AvailableTripsScreenTestTags.CLEAR_LOCATION).assertDoesNotExist()
  }

  @Test
  fun storeFilterAppliesToListAndMapSurvivesNavigationAndClears() {
    val migros =
        discoveryTrip(
            "migros-trip",
            Location("Migros Ecublens", 46.52, 6.63),
            Location("First handoff", 46.52, 6.57),
            tripTime.plusSeconds(3600),
            createdAt = tripTime,
        )
    val coop =
        migros.copy(
            id = "coop-trip",
            store = Location("Coop Renens", 46.53, 6.64),
            storeIds = listOf("coop"),
            scheduledAt = tripTime.plusSeconds(7200),
        )
    // Expanded filters push later cards below the fold, so scroll the list before asserting.
    val assertListedTripCard = { trip: Trip ->
      compose
          .onNode(hasScrollToNodeAction())
          .performScrollToNode(hasTestTag(AvailableTripsScreenTestTags.tripCard(trip.id)))
      compose.assertTripCard(trip)
    }
    show(
        FakeAuthRepository(alice),
        FakeTripRepository(alice.uid, now = { tripTime }, initialTrips = listOf(migros, coop)),
    )
    click(HomeTestTags.TRIP_ACTION)
    assertListedTripCard(migros)
    assertListedTripCard(coop)
    compose.onNodeWithTag(TripSearchTestTags.CLEAR).assertDoesNotExist()
    click(TripSearchTestTags.TOGGLE)
    click(TripSearchTestTags.store(StoreFilter.MIGROS))
    val assertMigrosOnly = {
      compose
          .onNodeWithTag(TripSearchTestTags.TOGGLE)
          .assert(
              hasText(
                  compose.activity.getString(
                      R.string.trips_filters_active,
                      compose.activity.getString(R.string.trips_store_migros),
                  )
              )
          )
      assertListedTripCard(migros)
      compose.onTripCard(coop.id).assertDoesNotExist()
    }
    assertMigrosOnly()
    compose.onNodeWithTag(NavigationTestTags.OPEN_MAP).assertIsDisplayed().performClick()
    compose.onNodeWithTag(LiveMapTags.SUMMARY).assertIsDisplayed()
    compose.onNodeWithTag(MapTestTags.MARKER_PREFIX + coop.id).assertDoesNotExist()
    pressBack()
    assertMigrosOnly()
    compose
        .onNode(hasScrollToNodeAction())
        .performScrollToNode(hasTestTag(TripSearchTestTags.CLEAR))
    click(TripSearchTestTags.CLEAR)
    compose
        .onNodeWithTag(TripSearchTestTags.TOGGLE)
        .assert(hasText(compose.activity.getString(R.string.trips_filters)))
    compose.onNodeWithTag(TripSearchTestTags.CLEAR).assertDoesNotExist()
    assertListedTripCard(migros)
    assertListedTripCard(coop)
  }

  @Test
  fun mapStaysOpenWhenSwitchingRolesAndTripsOpensTheNewRoleList() {
    show(FakeAuthRepository(alice), twoTrips(alice.uid))
    click(HomeTestTags.TRIP_ACTION)
    compose.onNodeWithTag(NavigationTestTags.OPEN_MAP).assertIsDisplayed().performClick()
    compose.onNodeWithTag(AppTestTags.TOP_BAR).assertIsDisplayed()
    compose.onNodeWithTag(AppTestTags.BOTTOM_BAR).assertIsDisplayed()
    click(AppTestTags.COMMANDO_MODE)
    compose.onNodeWithTag(TripMapTestTags.NEARBY_MODE).assertDoesNotExist()
    compose.onNodeWithTag(TripMapTestTags.DELIVERIES_MODE).assertDoesNotExist()
    compose.onNodeWithTag(TripMapTestTags.SURFACE).assertIsDisplayed()
    compose.onNodeWithTag(AppTestTags.MAP_BUTTON).assertIsSelected()
    click(AppTestTags.TRIPS_BUTTON)
    assertScreen(MyTripsTestTags.SCREEN)
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsSelected()
    click(AppTestTags.HOME_BUTTON)
    assertScreen(NavigationTestTags.HOME_SCREEN)
    compose.onNodeWithTag(TripMapTestTags.NEARBY_MODE).assertDoesNotExist()
  }

  @Test
  fun nearbyMapReturnsToTheTripListAndKeepsDetailsAccessible() {
    show(FakeAuthRepository(alice), twoTrips(alice.uid))
    click(HomeTestTags.TRIP_ACTION)
    compose.onNodeWithTag(NavigationTestTags.OPEN_MAP).assertIsDisplayed().performClick()
    compose.onNodeWithTag(LiveMapTags.SUMMARY).assertIsDisplayed()
    compose.onNodeWithTag(LiveMapTags.TRIP + secondTrip.id).assertDoesNotExist()
    compose.onNodeWithTag(TripMapTestTags.NEARBY_MODE).assertIsSelected()
    pressBack()
    for (trip in listOf(firstTrip, secondTrip)) {
      compose
          .onNode(hasScrollAction())
          .performScrollToNode(hasTestTag(AvailableTripsScreenTestTags.tripCard(trip.id)))
      compose.assertTripCard(trip)
    }
    compose.onTripCard(secondTrip.id).performClick()
    assertTripDetails(secondTrip)
  }

  @Test
  fun tripListsAreNotLoadedWhileSignedOutAndAreReloadedForNewSessions() = runTest {
    val repository = FakeAuthRepository()
    val requestedUids = mutableListOf<String>()
    val trips =
        ScriptedTripRepository(
            seededTrips(alice.uid, "alice store"),
            upcoming = {
              val uid = requireNotNull(repository.currentUser).uid
              requestedUids.add(uid)
              seededTrips(uid, "$uid store").getUpcomingTrips()
            },
        )
    show(repository, trips)
    assertScreen(NavigationTestTags.LOGIN_SCREEN)
    compose.runOnIdle { assertTrue(requestedUids.isEmpty()) }
    repository.signInWithEmailResult = Result.success(alice)
    repository.signInWithEmail("", "")
    assertScreen(NavigationTestTags.HOME_SCREEN)
    click(HomeTestTags.TRIP_ACTION)
    compose.assertTripCard(SEEDED_TRIP_ID, "alice store")

    repository.signInWithEmailResult = Result.success(bob)
    repository.signInWithEmail("", "")
    assertScreen(NavigationTestTags.HOME_SCREEN)
    click(HomeTestTags.TRIP_ACTION)
    compose.assertTripCard(SEEDED_TRIP_ID, "bob store")
    compose.onNodeWithText("alice store").assertDoesNotExist()
    compose.runOnIdle { assertEquals(listOf(alice.uid, bob.uid), requestedUids) }

    click(AppTestTags.PROFILE_BUTTON)
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    assertScreen(com.commando.app.ui.auth.WelcomeTestTags.SCREEN)
    compose.onNodeWithText("bob store").assertDoesNotExist()
    compose.runOnIdle { assertEquals(listOf(alice.uid, bob.uid), requestedUids) }
    repository.signInWithEmail("", "")
    assertScreen(NavigationTestTags.HOME_SCREEN)
    click(HomeTestTags.TRIP_ACTION)
    compose.assertTripCard(SEEDED_TRIP_ID, "bob store")
    compose.runOnIdle { assertEquals(listOf(alice.uid, bob.uid, bob.uid), requestedUids) }
  }

  @Test
  fun authDoesNotDisplaySharedBars() {
    show(FakeAuthRepository())
    compose.onNodeWithTag(AppTestTags.APP_SCAFFOLD).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.TOP_BAR).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.BOTTOM_BAR).assertDoesNotExist()
  }

  @Test
  fun tripsBottomBarOpensAvailableTripsAndRepeatedClicksKeepOneDestination() {
    show(FakeAuthRepository(alice), twoTrips(alice.uid))
    click(AppTestTags.TRIPS_BUTTON)
    assertAvailableTripsRestored()
    compose.onNodeWithTag(AppTestTags.TRIPS_BUTTON).assertIsSelected()
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertIsSelected()
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsEnabled()
    click(AppTestTags.COMMANDO_MODE)
    assertScreen(MyTripsTestTags.SCREEN)
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsSelected()
    click(AppTestTags.REQUESTER_MODE)
    assertAvailableTripsRestored()
    click(AppTestTags.TRIPS_BUTTON)
    pressBack()
    assertScreen(NavigationTestTags.HOME_SCREEN)
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertIsSelected()
    click(AppTestTags.PROFILE_BUTTON)
    click(AppTestTags.TRIPS_BUTTON)
    assertAvailableTripsRestored()
    click(AppTestTags.HOME_BUTTON)
    assertScreen(NavigationTestTags.HOME_SCREEN)
  }

  private val aliceTrip =
      firstTrip.copy(
          id = "alice-trip",
          ownerId = "alice",
          store = Location("Alice store", 46.5, 6.6),
      )

  /** Includes another owner's trip; My Trips must only display the signed-in commando's. */
  private fun aliceTrips(): TripRepository =
      FakeTripRepository("alice", now = { tripTime }, initialTrips = listOf(aliceTrip, firstTrip))

  private fun openMyTrips() {
    click(AppTestTags.COMMANDO_MODE)
    compose.onNodeWithTag(AppTestTags.TRIPS_BUTTON).assertIsEnabled().performClick()
    assertScreen(MyTripsTestTags.SCREEN)
  }

  @Test
  fun tripsOpensMyTripsInCommandoModeAndAvailableTripsForRequester() {
    show(FakeAuthRepository(alice), aliceTrips())
    openMyTrips()
    compose.onNodeWithText("My Trips").assertIsDisplayed()
    compose.onNodeWithText(aliceTrip.store.name).assertIsDisplayed()
    compose.onNodeWithText(firstTrip.store.name).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.TRIPS_BUTTON).assertIsSelected()
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsSelected()
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertIsEnabled().performClick()
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertIsSelected()
    compose.onNodeWithTag(MyTripsTestTags.SCREEN).assertDoesNotExist()
    compose.assertTripCard(firstTrip)
    pressBack()
    assertScreen(NavigationTestTags.HOME_SCREEN)
  }

  @Test
  fun myTripsSelectionOpensTripDetailsAndPublishOpensCreateTrip() {
    show(FakeAuthRepository(alice), aliceTrips())
    openMyTrips()
    click(MyTripsTestTags.TRIP_CARD_PREFIX + aliceTrip.id)
    assertTripDetails(aliceTrip)
    pressBack()
    assertScreen(MyTripsTestTags.SCREEN)
    click(MyTripsTestTags.PUBLISH_TRIP)
    assertScreen(CreateTripScreenTestTags.STORE_FIELD)
    pressBack()
    assertScreen(MyTripsTestTags.SCREEN)
  }

  @Test
  fun emptyMyTripsPublishOpensCreateTrip() {
    show(FakeAuthRepository(alice), FakeTripRepository("alice", now = { tripTime }))
    openMyTrips()
    assertScreen(MyTripsTestTags.EMPTY)
    click(MyTripsTestTags.PUBLISH_TRIP)
    assertScreen(CreateTripScreenTestTags.STORE_FIELD)
  }

  @Test
  fun changingAccountClearsThePreviousAccountsTrips() = runTest {
    val repository = FakeAuthRepository(alice)
    // The shared fake keeps answering with Alice's trips after Bob signs in.
    show(repository, aliceTrips())
    openMyTrips()
    compose.onNodeWithText(aliceTrip.store.name).assertIsDisplayed()
    repository.signInWithEmailResult = Result.success(bob)
    repository.signInWithEmail("", "")
    assertScreen(NavigationTestTags.HOME_SCREEN)
    openMyTrips()
    assertScreen(MyTripsTestTags.EMPTY)
    compose.onNodeWithText(aliceTrip.store.name).assertDoesNotExist()
  }

  @Test
  fun bottomBarTracksDestinationAndHomeReturnsWithoutDuplicatingTheStack() {
    show(FakeAuthRepository(alice))
    compose.onNodeWithTag(AppTestTags.HOME_BUTTON).assertIsSelected()
    compose.onNodeWithTag(AppTestTags.ORDERS_BUTTON).assertIsEnabled()
    compose.onNodeWithText("Orders").assertIsDisplayed()
    compose.onNodeWithTag(AppTestTags.MAP_BUTTON).assertIsDisplayed()
    assertScreen(NavigationTestTags.HOME_SCREEN)
    click(AppTestTags.COMMANDO_MODE)
    click(AppTestTags.PROFILE_BUTTON)
    assertProfile("Alice Smith", "alice@epfl.ch", "AS")
    compose.onNodeWithTag(AppTestTags.PROFILE_BUTTON).assertIsSelected()
    compose.onNodeWithTag(AppTestTags.TOP_BAR).assertIsDisplayed()
    click(AppTestTags.PROFILE_BUTTON)
    click(AppTestTags.HOME_BUTTON)
    assertScreen(NavigationTestTags.HOME_SCREEN)
    compose.onNodeWithTag(NavigationTestTags.PROFILE_SCREEN).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsSelected()
    compose.onNodeWithTag(AppTestTags.HOME_BUTTON).assertIsSelected()
    pressBack()
    compose.runOnIdle { assertTrue(compose.activity.isFinishing) }
  }

  @Test
  fun switchingModeKeepsTheAccountAndProfileBackKeepsTheMode() {
    val repository = FakeAuthRepository(alice)
    show(repository)
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertIsSelected()
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsNotSelected()
    click(AppTestTags.COMMANDO_MODE)
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertIsNotSelected()
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsSelected()
    compose
        .onNodeWithTag(HomeTestTags.EMPTY_STATE_TITLE)
        .assertTextEquals("Heading to the shop soon?")
    assertEquals(alice, repository.currentUser)
    click(AppTestTags.PROFILE_BUTTON)
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsSelected()
    click(AppTestTags.REQUESTER_MODE)
    pressBack()
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertIsSelected()
    compose.onNodeWithTag(HomeTestTags.EMPTY_STATE_TITLE).assertTextEquals("Need a few things?")
    assertEquals(alice, repository.currentUser)
  }

  @Test
  fun profileModeChangeDoesNotRestoreThePreviousModesTripsList() {
    show(FakeAuthRepository(alice))
    click(AppTestTags.COMMANDO_MODE)
    click(AppTestTags.TRIPS_BUTTON)
    click(AppTestTags.PROFILE_BUTTON)
    click(AppTestTags.REQUESTER_MODE)
    assertProfile("Alice Smith", "alice@epfl.ch", "AS")
    pressBack()
    assertScreen(NavigationTestTags.HOME_SCREEN)
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertIsSelected()
    click(AppTestTags.TRIPS_BUTTON)
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertIsSelected()
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsEnabled()
  }

  @Test
  fun signingOutAndBackIntoTheSameAccountResetsTheMode() = runTest {
    val repository = FakeAuthRepository(alice)
    show(repository)
    click(AppTestTags.COMMANDO_MODE)
    click(AppTestTags.PROFILE_BUTTON)
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    assertScreen(com.commando.app.ui.auth.WelcomeTestTags.SCREEN)
    repository.signInWithEmailResult = Result.success(alice)
    repository.signInWithEmail("", "")
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertIsSelected()
  }

  @Test
  fun changingAccountResetsHomeMode() = runTest {
    val repository = FakeAuthRepository(alice)
    show(repository)
    click(AppTestTags.COMMANDO_MODE)
    repository.signInWithEmailResult = Result.success(bob)
    repository.signInWithEmail("", "")
    compose.onNodeWithTag(AppTestTags.REQUESTER_MODE).assertIsSelected()
    assertEquals(bob, repository.currentUser)
  }

  @Test
  fun signedOutUserSeesAuthAndCanSwitchForms() {
    show(FakeAuthRepository())
    assertScreen(NavigationTestTags.LOGIN_SCREEN)
    click("auth_tab_signup")
    assertScreen(NavigationTestTags.SIGN_UP_SCREEN)
    click("auth_tab_login")
    assertScreen(NavigationTestTags.LOGIN_SCREEN)
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertDoesNotExist()
  }

  @Test
  fun forgotPasswordRequestsResetAndReturnsToLoginWithoutSigningIn() {
    val repository = FakeAuthRepository()
    show(repository)
    compose.onNodeWithTag("auth_email").performTextInput("alex@")
    click(AuthTestTags.FORGOT_PASSWORD)
    assertScreen(PasswordResetTestTags.SCREEN)
    compose.onNodeWithTag(PasswordResetTestTags.EMAIL).assertTextEquals("alex@")
    click(PasswordResetTestTags.SUBMIT)
    compose.onNodeWithText(string(R.string.auth_invalid_email)).assertIsDisplayed()
    compose.onNodeWithTag(PasswordResetTestTags.EMAIL).performTextReplacement(" alex@epfl.ch ")
    click(PasswordResetTestTags.SUBMIT)
    compose.onNodeWithText(string(R.string.auth_reset_sent_title)).assertIsDisplayed()
    compose.onNodeWithTag(PasswordResetTestTags.CONFIRMATION).assertIsDisplayed()
    click(PasswordResetTestTags.BACK_TO_LOGIN)
    assertScreen(NavigationTestTags.LOGIN_SCREEN)
    compose.onNodeWithTag("auth_email").assertTextEquals("alex@")
    assertNull(repository.currentUser)
  }

  @Test
  fun existingSessionStartsOnHomeAndProfileHeaderReturnsHome() {
    show(FakeAuthRepository(alice))
    assertScreen(NavigationTestTags.HOME_SCREEN)
    click(AppTestTags.PROFILE_BUTTON)
    assertProfile("Alice Smith", "alice@epfl.ch", "AS")
    click(NavigationTestTags.BACK_BUTTON)
    assertScreen(NavigationTestTags.HOME_SCREEN)
    compose.onNodeWithTag(AppTestTags.HOME_BUTTON).assertIsSelected()
    compose.onNodeWithTag(NavigationTestTags.PROFILE_SCREEN).assertDoesNotExist()
    compose.onNodeWithTag(NavigationTestTags.LOGIN_SCREEN).assertDoesNotExist()
  }

  @Test
  fun signingInRemovesAuthFromBackStack() = runTest {
    val repository = FakeAuthRepository()
    show(repository)
    click("auth_tab_signup")
    repository.signInWithEmailResult = Result.success(alice)
    repository.signInWithEmail("", "")
    assertScreen(NavigationTestTags.HOME_SCREEN)
    pressBack()
    compose.runOnIdle { assertTrue(compose.activity.isFinishing) }
    compose.onNodeWithTag(NavigationTestTags.SIGN_UP_SCREEN).assertDoesNotExist()
  }

  @Test
  fun signingOutFromProfilePreventsBackToProtectedScreens() {
    val repository = FakeAuthRepository(alice)
    show(repository)
    click(AppTestTags.PROFILE_BUTTON)
    assertProfile("Alice Smith", "alice@epfl.ch", "AS")
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    assertScreen(com.commando.app.ui.auth.WelcomeTestTags.SCREEN)
    compose.onNodeWithTag(NavigationTestTags.SIGN_UP_SCREEN).assertDoesNotExist()
    assertNull(repository.currentUser)
    pressBack()
    compose.runOnIdle { assertTrue(compose.activity.isFinishing) }
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertDoesNotExist()
    compose.onNodeWithTag(NavigationTestTags.PROFILE_SCREEN).assertDoesNotExist()
    compose.onNodeWithText("Alice Smith").assertDoesNotExist()
    compose.onNodeWithText("alice@epfl.ch").assertDoesNotExist()
    compose.onNodeWithText("AS").assertDoesNotExist()
  }

  @Test
  fun externalSignOutAlsoRemovesProtectedScreens() {
    val repository = FakeAuthRepository(alice)
    show(repository)
    click(AppTestTags.PROFILE_BUTTON)
    compose.runOnIdle { repository.signOut() }
    assertScreen(com.commando.app.ui.auth.WelcomeTestTags.SCREEN)
    compose.onNodeWithTag(NavigationTestTags.PROFILE_SCREEN).assertDoesNotExist()
  }

  @Test
  fun failedSignOutKeepsProfileAndAllowsRetry() {
    val repository = FakeAuthRepository(alice)
    repository.signOutResult = Result.failure(AuthException.Network())
    val picker = Picker()
    show(repository, picker)
    click(AppTestTags.PROFILE_BUTTON)
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    assertScreen(NavigationTestTags.PROFILE_SCREEN)
    compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_ERROR).assertIsDisplayed()
    assertEquals(alice, repository.currentUser)
    compose.runOnIdle { assertEquals(0, picker.clearCalls) }
    repository.signOutResult = Result.success(Unit)
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    assertScreen(com.commando.app.ui.auth.WelcomeTestTags.SCREEN)
    compose.runOnIdle { assertEquals(1, picker.clearCalls) }
  }

  @Test
  fun disabledPurgeSignOutAndNextSessionDoNotNeedADestructivePurge() = runTest {
    val repository = FakeAuthRepository(alice)
    show(
        repository,
        FakeTripRepository(currentUserId = "alice"),
        cachePurger =
            FirestoreCachePurger(
                { error("A disabled purger must not purge") },
                preferences(),
                destructivePurgeEnabled = false,
            ),
    )
    awaitScreen(NavigationTestTags.HOME_SCREEN)
    click(AppTestTags.PROFILE_BUTTON)
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    assertScreen(WelcomeTestTags.SCREEN)
    repository.signInWithEmailResult = Result.success(bob)
    repository.signInWithEmail("", "")
    awaitScreen(NavigationTestTags.HOME_SCREEN)
    compose.onNodeWithContentDescription(string(R.string.sign_out_cache_purge)).assertDoesNotExist()
  }

  @Test
  fun nextAccountStartsOnlyOnceThePreviousCacheIsPurged() = runTest {
    val cleared = TaskCompletionSource<Void>()
    val firestore =
        mockk<FirebaseFirestore> {
          every { firestoreSettings } returns FirebaseFirestoreSettings.Builder().build()
          every { waitForPendingWrites() } returns Tasks.forResult(null)
          every { terminate() } returns Tasks.forResult(null)
          every { clearPersistence() } returns cleared.task
        }
    val repository = FakeAuthRepository(alice)
    show(
        repository,
        FakeTripRepository(currentUserId = "alice"),
        cachePurger =
            FirestoreCachePurger({ firestore }, preferences(), destructivePurgeEnabled = true),
    )
    awaitScreen(NavigationTestTags.HOME_SCREEN)
    click(AppTestTags.PROFILE_BUTTON)
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    assertScreen(WelcomeTestTags.SCREEN)
    repository.signInWithEmailResult = Result.success(bob)
    repository.signInWithEmail("", "")
    compose.waitForIdle()
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertDoesNotExist()
    compose.onNodeWithContentDescription(string(R.string.sign_out_cache_purge)).assertIsDisplayed()
    compose.runOnIdle { cleared.setResult(null) }
    awaitScreen(NavigationTestTags.HOME_SCREEN)
  }

  @Test
  fun homeAndSessionRepositoriesWaitUntilTheAccountIsRecorded() {
    val release = CountDownLatch(1)
    val preferences =
        ControlledPreferences(preferences()).apply {
          admits = { release.await(5, TimeUnit.SECONDS) }
        }
    show(
        FakeAuthRepository(alice),
        FakeTripRepository(currentUserId = "alice"),
        cachePurger = FirestoreCachePurger({ error("No sign-out here") }, preferences),
    )
    compose.onNodeWithContentDescription(string(R.string.session_admission)).assertIsDisplayed()
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertDoesNotExist()
    assertEquals(0, sessionsStarted)
    release.countDown()
    awaitScreen(NavigationTestTags.HOME_SCREEN)
    assertEquals(setOf("alice"), preferences.getStringSet("unconfirmed_uids", null))
  }

  @Test
  fun aUidThatSpellsTheOldFailureMarkerIsNotAdmittedWithoutARecord() {
    // Firebase accepts any UID string, including the text the failure state once used (#549).
    val odd = AuthUser("admission failed", "Odd", "odd@epfl.ch", isEmailVerified = true)
    val preferences = ControlledPreferences(preferences()).apply { admits = { false } }
    show(
        FakeAuthRepository(odd),
        FakeTripRepository(currentUserId = "admission failed"),
        cachePurger = FirestoreCachePurger({ error("No sign-out here") }, preferences),
    )
    val failed = string(R.string.session_admission_failed)
    compose.waitUntil(5_000) {
      compose.onAllNodesWithText(failed).fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertDoesNotExist()
    assertEquals(0, sessionsStarted)
  }

  @Test
  fun recordThatReachesNoDiskOffersARetryInsteadOfHome() {
    val preferences = ControlledPreferences(preferences()).apply { admits = { false } }
    show(
        FakeAuthRepository(alice),
        FakeTripRepository(currentUserId = "alice"),
        cachePurger = FirestoreCachePurger({ error("No sign-out here") }, preferences),
    )
    val failed = string(R.string.session_admission_failed)
    compose.waitUntil(5_000) {
      compose.onAllNodesWithText(failed).fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertDoesNotExist()
    assertEquals(0, sessionsStarted)
    preferences.admits = { true } // The storage recovers.
    compose.onNodeWithText(string(R.string.session_admission_retry)).performClick()
    awaitScreen(NavigationTestTags.HOME_SCREEN)
  }

  @Test
  fun signingBackInWithTheSameAccountRecordsItAgain() = runTest {
    val firestore =
        mockk<FirebaseFirestore> {
          every { firestoreSettings } returns FirebaseFirestoreSettings.Builder().build()
          every { waitForPendingWrites() } returns Tasks.forResult(null)
          every { terminate() } returns Tasks.forResult(null)
          every { clearPersistence() } returns Tasks.forResult(null)
        }
    val preferences = preferences()
    val repository = FakeAuthRepository(alice)
    show(
        repository,
        FakeTripRepository(currentUserId = "alice"),
        cachePurger = FirestoreCachePurger({ firestore }, preferences),
    )
    awaitScreen(NavigationTestTags.HOME_SCREEN)
    click(AppTestTags.PROFILE_BUTTON)
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    assertScreen(WelcomeTestTags.SCREEN)
    assertEquals(emptySet<String>(), preferences.getStringSet("unconfirmed_uids", null))
    repository.signInWithEmailResult = Result.success(alice)
    repository.signInWithEmail("", "")
    awaitScreen(NavigationTestTags.HOME_SCREEN)
    assertEquals(setOf("alice"), preferences.getStringSet("unconfirmed_uids", null))
  }

  @Test
  fun secondSignOutTapIsIgnoredWhileTheFirstRuns() {
    val checked = TaskCompletionSource<Void>()
    val firestore =
        mockk<FirebaseFirestore> {
          every { firestoreSettings } returns FirebaseFirestoreSettings.Builder().build()
          every { waitForPendingWrites() } returns checked.task
          every { terminate() } returns Tasks.forResult(null)
          every { clearPersistence() } returns Tasks.forResult(null)
        }
    val fake = FakeAuthRepository(alice)
    var signOuts = 0
    val repository =
        object : AuthRepository by fake {
          override fun signOut() = fake.signOut().also { signOuts++ }
        }
    show(
        repository,
        FakeTripRepository(currentUserId = "alice"),
        cachePurger =
            FirestoreCachePurger({ firestore }, preferences(), destructivePurgeEnabled = true),
    )
    awaitScreen(NavigationTestTags.HOME_SCREEN)
    click(AppTestTags.PROFILE_BUTTON)
    val button = compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_BUTTON)
    val tap = button.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
    compose.runOnUiThread {
      tap()
      tap() // Before the button can be disabled.
    }
    button.assertIsNotEnabled()
    compose.runOnIdle { checked.setResult(null) }
    assertScreen(WelcomeTestTags.SCREEN)
    assertEquals(1, signOuts)
  }

  @Test
  fun changingAccountClearsPreviousProfileAndStartsAtHome() = runTest {
    val repository = FakeAuthRepository(alice)
    show(repository)
    click(AppTestTags.PROFILE_BUTTON)
    assertProfile("Alice Smith", "alice@epfl.ch", "AS")
    repository.signInWithEmailResult = Result.success(bob)
    repository.signInWithEmail("", "")
    assertScreen(NavigationTestTags.HOME_SCREEN)
    compose.onNodeWithTag(NavigationTestTags.PROFILE_SCREEN).assertDoesNotExist()
    compose.onNodeWithText("Alice Smith").assertDoesNotExist()
    compose.onNodeWithText("alice@epfl.ch").assertDoesNotExist()
    click(AppTestTags.PROFILE_BUTTON)
    assertProfile("Bob Jones", "bob@epfl.ch", "BJ")
    compose.onNodeWithText("Alice Smith").assertDoesNotExist()
    compose.onNodeWithText("alice@epfl.ch").assertDoesNotExist()
  }

  @Test
  fun profileUpdateRefreshesFieldsAndKeepsNavigationForTheSameAccount() = runTest {
    val repository = FakeAuthRepository(alice)
    show(repository)
    click(AppTestTags.COMMANDO_MODE)
    click(AppTestTags.PROFILE_BUTTON)
    assertProfile("Alice Smith", "alice@epfl.ch", "AS")
    repository.signInWithEmailResult =
        Result.success(alice.copy(displayName = "Alice Brown", email = "alice.brown@epfl.ch"))
    repository.signInWithEmail("", "")
    assertProfile("Alice Brown", "alice.brown@epfl.ch", "AB")
    compose.onNodeWithTag(AppTestTags.PROFILE_BUTTON).assertIsSelected()
    compose.onNodeWithText("Alice Smith").assertDoesNotExist()
    compose.onNodeWithText("alice@epfl.ch").assertDoesNotExist()
    click(NavigationTestTags.BACK_BUTTON)
    assertScreen(NavigationTestTags.HOME_SCREEN)
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsSelected()
  }

  @Test
  fun signingOutRecreatesLoginAndNextAccountDoesNotRestorePreviousProfile() = runTest {
    val repository = FakeAuthRepository()
    show(repository)
    click("auth_tab_signup")
    repository.signInWithEmailResult = Result.success(alice)
    repository.signInWithEmail("", "")
    assertScreen(NavigationTestTags.HOME_SCREEN)
    click(AppTestTags.PROFILE_BUTTON)
    assertProfile("Alice Smith", "alice@epfl.ch", "AS")
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    assertScreen(com.commando.app.ui.auth.WelcomeTestTags.SCREEN)
    compose.onNodeWithTag(NavigationTestTags.SIGN_UP_SCREEN).assertDoesNotExist()
    compose.onNodeWithTag(NavigationTestTags.PROFILE_SCREEN).assertDoesNotExist()
    compose.onNodeWithText("Alice Smith").assertDoesNotExist()
    compose.onNodeWithText("alice@epfl.ch").assertDoesNotExist()
    compose.onNodeWithText("AS").assertDoesNotExist()
    assertNull(repository.currentUser)

    repository.signInWithEmailResult = Result.success(bob)
    repository.signInWithEmail("", "")
    assertScreen(NavigationTestTags.HOME_SCREEN)
    compose.onNodeWithTag(NavigationTestTags.LOGIN_SCREEN).assertDoesNotExist()
    compose.onNodeWithTag(NavigationTestTags.PROFILE_SCREEN).assertDoesNotExist()
    click(AppTestTags.PROFILE_BUTTON)
    assertProfile("Bob Jones", "bob@epfl.ch", "BJ")
    compose.onNodeWithText("Alice Smith").assertDoesNotExist()
    compose.onNodeWithText("alice@epfl.ch").assertDoesNotExist()
    compose.onNodeWithText("AS").assertDoesNotExist()
  }

  @Test
  fun profileEditingValidatesCancelsAndShowsConfirmedValuesAfterSave() {
    val repository = FakeAuthRepository(alice)
    show(repository)
    click(AppTestTags.PROFILE_BUTTON)
    click(ProfileTestTags.EDIT)
    compose.onNodeWithTag(ProfileEditTestTags.FULL_NAME).assertTextEquals(alice.displayName!!)
    compose.onNodeWithTag(ProfileEditTestTags.EMAIL).assertTextEquals(alice.email!!)
    compose.onNodeWithTag(ProfileEditTestTags.FULL_NAME).performTextReplacement("")
    compose.onNodeWithText("Please enter your full name.").assertIsDisplayed()
    compose.onNodeWithTag(ProfileEditTestTags.EMAIL).performTextReplacement("bad")
    compose.onNodeWithText("Please enter a valid email address.").assertIsDisplayed()
    compose.onNodeWithTag(ProfileEditTestTags.SAVE).assertIsNotEnabled()
    click(ProfileEditTestTags.CANCEL)
    assertProfile("Alice Smith", "alice@epfl.ch", "AS")
    click(ProfileTestTags.EDIT)
    compose.onNodeWithTag(ProfileEditTestTags.FULL_NAME).performTextReplacement("Alice Brown")
    click(ProfileEditTestTags.SAVE)
    compose.onNodeWithText("Your profile has been updated.").assertIsDisplayed()
    click(ProfileEditTestTags.SAVE)
    assertProfile("Alice Brown", "alice@epfl.ch", "AB")
  }

  @Test
  fun publicNameActionsUseInjectedRepositoryAndKeepPrivateProfile() {
    show(FakeAuthRepository(alice))
    click(AppTestTags.PROFILE_BUTTON)
    click(ProfileTestTags.EDIT)
    compose.runOnIdle { assertTrue(publicProfiles.reads.isEmpty()) }
    compose.onNodeWithTag(ProfileEditTestTags.PUBLIC_MANAGE).performScrollTo().performClick()
    compose
        .onNodeWithTag(ProfileEditTestTags.PUBLIC_CONFIRMED)
        .assertTextEquals("No public name published.")
    compose
        .onNodeWithTag(ProfileEditTestTags.PUBLIC_NAME)
        .performTextReplacement("  Public alias  ")
    compose.runOnIdle { assertTrue(publicProfiles.writes.isEmpty()) }
    compose.onNodeWithText("Publish name").performScrollTo().performClick()
    compose
        .onNodeWithTag(ProfileEditTestTags.PUBLIC_CONFIRMED)
        .assertTextEquals("Published name:   Public alias  ")
    compose.onNodeWithTag(ProfileEditTestTags.PUBLIC_NAME).performTextReplacement("Updated alias")
    compose.onNodeWithText("Update public name").performScrollTo().performClick()
    compose
        .onNodeWithTag(ProfileEditTestTags.PUBLIC_CONFIRMED)
        .assertTextEquals("Published name: Updated alias")
    compose.onNodeWithText("Remove public name").performScrollTo().performClick()
    compose
        .onNodeWithTag(ProfileEditTestTags.PUBLIC_CONFIRMED)
        .assertTextEquals("No public name published.")
    compose.runOnIdle {
      assertEquals(listOf(alice.uid), publicProfiles.reads)
      assertEquals(listOf("  Public alias  ", "Updated alias", null), publicProfiles.writes)
    }
    compose.onNodeWithTag(ProfileEditTestTags.FULL_NAME).assertTextEquals(alice.displayName!!)
  }

  @Test
  fun failedProfileSaveCanRetryAndPendingEmailIsNotShownAsConfirmed() {
    val repository = FakeAuthRepository(alice)
    repository.updateProfileResult = Result.failure(AuthException.RequiresRecentLogin())
    show(repository)
    click(AppTestTags.PROFILE_BUTTON)
    click(ProfileTestTags.EDIT)
    compose.onNodeWithTag(ProfileEditTestTags.EMAIL).performTextReplacement("new@example.com")
    click(ProfileEditTestTags.SAVE)
    compose
        .onNodeWithText("Please sign out and sign in again before saving your profile.")
        .assertIsDisplayed()
    compose.runOnIdle { repository.updateProfileResult = null }
    click(ProfileEditTestTags.SAVE)
    compose
        .onNodeWithTag(ProfileEditTestTags.FEEDBACK)
        .assertTextEquals(
            "A verification link was sent to new@example.com. Your current email stays unchanged until you verify the new address."
        )
    pressBack()
    assertProfile("Alice Smith", "alice@epfl.ch", "AS")
  }

  @Test
  fun backWhileProfileSaveIsPendingKeepsEditProfileOpen() {
    val pending = CompletableDeferred<Result<ProfileUpdateResult>>()
    val fake = FakeAuthRepository(alice)
    show(
        object : AuthRepository by fake {
          override suspend fun updateProfile(fullName: String, email: String) = pending.await()
        }
    )
    click(AppTestTags.PROFILE_BUTTON)
    click(ProfileTestTags.EDIT)
    compose.onNodeWithTag(ProfileEditTestTags.FULL_NAME).performTextReplacement("Alice Brown")
    click(ProfileEditTestTags.SAVE)
    pressBack()
    compose.onNodeWithTag(ProfileEditTestTags.FULL_NAME).assertIsDisplayed()
    compose.runOnIdle {
      pending.complete(Result.success(ProfileUpdateResult(alice.copy(displayName = "Alice Brown"))))
    }
    pressBack()
    assertScreen(NavigationTestTags.PROFILE_SCREEN)
  }

  @After
  fun resetProvider() {
    AuthRepositoryProvider.reset()
    unmockkAll()
  }

  private fun fillEmailForm() {
    compose.onNodeWithTag("auth_email").performTextInput("student@epfl.ch")
    compose.onNodeWithTag("auth_password").performTextInput("secret123")
  }

  @Test
  fun welcomeOpensBothFormsAndSystemBackReturnsWithoutFinishing() {
    show(FakeAuthRepository(), openForm = false)
    assertScreen(WelcomeTestTags.SCREEN)
    compose.onNodeWithTag(WelcomeTestTags.LOGIN).performScrollTo().performClick()
    assertScreen(NavigationTestTags.LOGIN_SCREEN)
    pressBack()
    assertScreen(WelcomeTestTags.SCREEN)
    compose.runOnIdle { assertTrue(!compose.activity.isFinishing) }
    compose.onNodeWithTag(WelcomeTestTags.CREATE_ACCOUNT).performScrollTo().performClick()
    assertScreen(NavigationTestTags.SIGN_UP_SCREEN)
    click("auth_back")
    assertScreen(WelcomeTestTags.SCREEN)
    compose.onNodeWithTag(WelcomeTestTags.LOGIN).performScrollTo().performClick()
    assertScreen(NavigationTestTags.LOGIN_SCREEN)
  }

  @Test
  fun repeatedWelcomeActionsKeepOnlyOneAuthEntry() {
    show(FakeAuthRepository(), openForm = false)
    for ((tag, screen) in
        listOf(
            WelcomeTestTags.LOGIN to NavigationTestTags.LOGIN_SCREEN,
            WelcomeTestTags.CREATE_ACCOUNT to NavigationTestTags.SIGN_UP_SCREEN,
        )) {
      compose.onNodeWithTag(tag).performScrollTo().performSemanticsAction(
          SemanticsActions.OnClick
      ) {
        it()
        it()
      }
      assertScreen(screen)
      pressBack()
      assertScreen(WelcomeTestTags.SCREEN)
      compose.runOnIdle { assertTrue(!compose.activity.isFinishing) }
    }
  }

  @Test
  fun defaultAppUsesProviderAndEmailLoginReachesHome() {
    val repository = FakeAuthRepository()
    repository.signInWithEmailResult = Result.success(alice)
    AuthRepositoryProvider.repository = repository
    val trips = FakeTripRepository(currentUserId = alice.uid)
    val picker = Picker()
    compose.setContent {
      CommandoTheme {
        CommandoApp(
            tripRepository = trips,
            googleCredentials = picker,
            connectivityMonitor = FakeConnectivityMonitor(),
        )
      }
    }
    compose.onNodeWithTag(WelcomeTestTags.LOGIN).performScrollTo().performClick()
    fillEmailForm()
    click("auth_submit")
    assertScreen(NavigationTestTags.HOME_SCREEN)
    assertEquals(alice, repository.currentUser)
    click(AppTestTags.PROFILE_BUTTON)
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    assertScreen(com.commando.app.ui.auth.WelcomeTestTags.SCREEN)
    compose.onNodeWithTag(WelcomeTestTags.LOGIN).performScrollTo().performClick()
    compose.onNodeWithTag("auth_email").assertTextEquals("", "Your email")
    pressBack()
    assertScreen(WelcomeTestTags.SCREEN)
    pressBack()
    compose.runOnIdle { assertTrue(compose.activity.isFinishing) }
  }

  @Test
  fun signupThroughFormReachesHome() {
    val repository = FakeAuthRepository()
    repository.signUpWithEmailResult = Result.success(alice)
    show(repository)
    click("auth_tab_signup")
    compose.onNodeWithTag("auth_full_name").performTextInput("Alice Example")
    fillEmailForm()
    compose.onNodeWithTag("auth_confirmation").performTextInput("secret123")
    click("auth_submit")
    assertScreen(NavigationTestTags.HOME_SCREEN)
    assertEquals(alice, repository.currentUser)
    pressBack()
    compose.runOnIdle { assertTrue(compose.activity.isFinishing) }
  }

  @Test
  fun failedEmailLoginKeepsFormAndCanRetry() {
    val repository = FakeAuthRepository()
    repository.signInWithEmailResult = Result.failure(AuthException.InvalidCredentials())
    show(repository)
    fillEmailForm()
    click("auth_submit")
    compose.onNodeWithText("Incorrect email or password. Please try again.").assertIsDisplayed()
    assertNull(repository.currentUser)
    compose.runOnIdle { repository.signInWithEmailResult = Result.success(alice) }
    click("auth_submit")
    assertScreen(NavigationTestTags.HOME_SCREEN)
  }

  @Test
  fun missingGoogleConfigurationShowsFeedbackAndEmailStillWorks() {
    val repository = FakeAuthRepository()
    repository.signInWithGoogleResult = Result.success(alice)
    show(repository, Picker().apply { error = GoogleSignInNotConfiguredException() })
    click("auth_google")
    compose.runOnIdle {
      assertEquals(
          "Google sign-in needs Firebase configuration. Please use email and password for now.",
          ShadowToast.getTextOfLatestToast(),
      )
      assertNull(repository.currentUser)
    }
    assertScreen(NavigationTestTags.LOGIN_SCREEN)
    fillEmailForm()
    repository.signInWithEmailResult = Result.success(alice)
    click("auth_submit")
    assertScreen(NavigationTestTags.HOME_SCREEN)
  }

  @Test
  fun googleCredentialAuthenticatesAndSignOutClearsPickerSession() {
    val repository = FakeAuthRepository()
    repository.signInWithGoogleResult = Result.success(alice)
    val picker = Picker().apply { credential = CustomCredential("google", Bundle()) }
    show(repository, picker)
    click("auth_google")
    assertScreen(NavigationTestTags.HOME_SCREEN)
    assertEquals(alice, repository.currentUser)
    click(AppTestTags.PROFILE_BUTTON)
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    assertScreen(com.commando.app.ui.auth.WelcomeTestTags.SCREEN)
    compose.runOnIdle { assertEquals(1, picker.clearCalls) }
  }

  @Test
  fun dismissingPickerDoesNotAuthenticateAndSignupGoogleCanRetry() {
    val repository = FakeAuthRepository()
    repository.signInWithGoogleResult = Result.success(alice)
    val picker = Picker()
    show(repository, picker)
    click("auth_tab_signup")
    // The sign-up form shows the EPFL hint, so Google sits below the fold on this screen.
    compose.onNodeWithTag("auth_google").performScrollTo().performClick()
    assertScreen(NavigationTestTags.SIGN_UP_SCREEN)
    compose.runOnIdle {
      assertNull(repository.currentUser)
      picker.credential = CustomCredential("google", Bundle())
    }
    compose.onNodeWithTag("auth_google").performScrollTo().performClick()
    assertScreen(NavigationTestTags.HOME_SCREEN)
  }

  @Test
  fun pickerFailureShowsSafeErrorAndAllowsRetry() {
    val repository = FakeAuthRepository()
    repository.signInWithGoogleResult = Result.success(alice)
    val picker = Picker().apply { error = AuthException.InvalidGoogleCredential() }
    show(repository, picker)
    click("auth_google")
    compose.onNodeWithText("Google sign-in failed. Please try again.").assertIsDisplayed()
    compose.runOnIdle {
      assertNull(repository.currentUser)
      picker.error = null
      picker.credential = CustomCredential("google", Bundle())
    }
    click("auth_google")
    assertScreen(NavigationTestTags.HOME_SCREEN)
  }

  @Test
  fun providerCleanupFailureStillSignsOutOfFirebase() {
    val repository = FakeAuthRepository(alice)
    val picker = Picker().apply { clearError = ClearCredentialUnknownException() }
    show(repository, picker)
    click(AppTestTags.PROFILE_BUTTON)
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    assertScreen(com.commando.app.ui.auth.WelcomeTestTags.SCREEN)
    assertNull(repository.currentUser)
    compose.runOnIdle { assertEquals(1, picker.clearCalls) }
  }

  @Test
  fun suspendedProviderCleanupDoesNotDelaySignOutOrPreserveProtectedScreens() {
    val repository = FakeAuthRepository(alice)
    val gate = CompletableDeferred<Unit>()
    val picker = Picker().apply { clearGate = gate }
    show(repository, picker)
    click(AppTestTags.PROFILE_BUTTON)
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    try {
      assertScreen(com.commando.app.ui.auth.WelcomeTestTags.SCREEN)
      compose.runOnIdle {
        assertNull(repository.currentUser)
        assertEquals(1, picker.clearCalls)
        assertTrue(!gate.isCompleted)
      }
      compose.onNodeWithTag(NavigationTestTags.PROFILE_SCREEN).assertDoesNotExist()
      pressBack()
      compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertDoesNotExist()
    } finally {
      compose.runOnIdle { gate.complete(Unit) }
    }
  }

  // Saved trip searches (#191). AI assistance: Claude Code.
  // These run 320dp wide: from about 360dp wide, a Material3 AlertDialog holding an
  // OutlinedTextField never lets Compose idle under Robolectric (reproduced with a bare dialog,
  // independent of Command'o code). 800dp tall keeps Home's trip button above the bottom bar.

  private fun showWithPresets(
      repository: FakeAuthRepository,
      trips: TripRepository,
      savedSearches: ((() -> String?) -> SavedTripSearchRepository)?,
  ) {
    compose.setContent {
      CommandoTheme {
        CommandoApp(
            repository,
            trips,
            Picker(),
            productRepository = products,
            publicProfileRepositoryFactory = { publicProfiles },
            orderRepositoryFactory = { FakeOrderRepository(it, tripRepository = trips) },
            savedSearchRepositoryFactory = savedSearches,
            connectivityMonitor = FakeConnectivityMonitor(),
        )
      }
    }
  }

  private fun storeTrips(uid: String): Pair<TripRepository, Pair<Trip, Trip>> {
    val migros =
        discoveryTrip(
            "migros-trip",
            Location("Migros Ecublens", 46.52, 6.63),
            Location("First handoff", 46.52, 6.57),
            tripTime.plusSeconds(3600),
            createdAt = tripTime,
        )
    val coop =
        migros.copy(
            id = "coop-trip",
            store = Location("Coop Renens", 46.53, 6.64),
            storeIds = listOf("coop"),
            scheduledAt = tripTime.plusSeconds(7200),
        )
    return FakeTripRepository(uid, now = { tripTime }, initialTrips = listOf(migros, coop)) to
        (migros to coop)
  }

  private fun scrollTo(tag: String) {
    val target = compose.onNodeWithTag(tag)
    val list = compose.onNode(hasScrollToNodeAction())
    if (!target.isDisplayed()) {
      list.performScrollToNode(hasTestTag(tag))
      target.performScrollTo()
    }
    val map =
        compose.onAllNodesWithTag(NavigationTestTags.OPEN_MAP).fetchSemanticsNodes().singleOrNull()
    val bounds = target.fetchSemanticsNode().boundsInRoot
    if (map != null && map.boundsInRoot.contains(bounds.center)) {
      // A visible control can still be behind the floating action.
      list.performSemanticsAction(SemanticsActions.ScrollBy) {
        it(0f, bounds.bottom - map.boundsInRoot.top + 1f)
      }
      target.assertIsDisplayed()
    }
  }

  private fun scrollAndClick(tag: String) {
    scrollTo(tag)
    click(tag)
  }

  private fun nameAndConfirm(name: String) {
    compose.onNodeWithTag(SavedTripSearchTestTags.NAME_FIELD).performTextReplacement(name)
    click(SavedTripSearchTestTags.CONFIRM)
  }

  private fun preferences() =
      compose.activity.getSharedPreferences("purge", Context.MODE_PRIVATE).also {
        FirestoreCachePurger.startTracking(it, freshInstall = true)
      }

  private fun string(id: Int, vararg args: Any) = compose.activity.getString(id, *args)

  private fun activeFilters(store: Int) = string(R.string.trips_filters_active, string(store))

  private fun waitForText(text: String) =
      compose.waitUntil(5_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
      }

  private fun waitForTag(tag: String) =
      compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

  @Test
  @Config(qualifiers = "en-rUS-w320dp-h800dp-mdpi")
  fun savedSearchIsSavedRenamedAppliedKeepingThePointAndDeleted() {
    val (trips, pair) = storeTrips(alice.uid)
    val (migros, coop) = pair
    // The real local repository, run inline so each change is visible on the next frame.
    val presets =
        SavedTripSearchRepositoryLocal(
            ApplicationProvider.getApplicationContext(),
            { alice.uid },
            now = { tripTime },
            ioDispatcher = Dispatchers.Unconfined,
        )
    showWithPresets(FakeAuthRepository(alice), trips) { uid ->
      assertEquals(alice.uid, uid())
      presets
    }
    click(HomeTestTags.TRIP_ACTION)
    scrollAndClick(AvailableTripsScreenTestTags.LOCATION_FIELD)
    click(CreateTripScreenTestTags.locationOption("CE building"))
    scrollAndClick(TripSearchTestTags.TOGGLE)
    scrollAndClick(TripSearchTestTags.store(StoreFilter.MIGROS))
    scrollTo(SavedTripSearchTestTags.EMPTY)
    compose
        .onNodeWithTag(SavedTripSearchTestTags.EMPTY)
        .assertTextEquals(string(R.string.trips_presets_empty))
    scrollAndClick(SavedTripSearchTestTags.SAVE)
    nameAndConfirm("  Mine ")
    val saved = compose.runOnIdle { runBlocking { presets.getSavedSearches() } }
    val preset = (saved as RepositoryResult.Success).data.single()
    assertEquals(
        SavedTripSearch(preset.id, "Mine", TripSearchCriteria(StoreFilter.MIGROS), tripTime),
        preset,
    )
    val id = preset.id
    scrollTo(SavedTripSearchTestTags.apply(id))
    compose.onNodeWithTag(SavedTripSearchTestTags.apply(id)).assertTextEquals("Mine")

    scrollAndClick(SavedTripSearchTestTags.rename(id))
    compose.onNodeWithTag(SavedTripSearchTestTags.NAME_FIELD).assert(hasText("Mine"))
    nameAndConfirm("Migros only")
    scrollTo(SavedTripSearchTestTags.apply(id))
    compose.onNodeWithTag(SavedTripSearchTestTags.apply(id)).assertTextEquals("Migros only")
    compose.onNodeWithText("Mine").assertDoesNotExist()

    scrollAndClick(TripSearchTestTags.CLEAR)
    compose.onNodeWithTag(TripSearchTestTags.TOGGLE).assert(hasText(string(R.string.trips_filters)))
    compose.onNodeWithTag(TripSearchTestTags.CLEAR).assertDoesNotExist()
    scrollTo(AvailableTripsScreenTestTags.tripCard(coop.id))
    compose.assertTripCard(coop)

    scrollAndClick(SavedTripSearchTestTags.apply(id))
    scrollTo(TripSearchTestTags.TOGGLE)
    compose
        .onNodeWithTag(TripSearchTestTags.TOGGLE)
        .assert(hasText(activeFilters(R.string.trips_store_migros)))
    scrollTo(AvailableTripsScreenTestTags.tripCard(migros.id))
    compose.assertTripCard(migros)
    compose.onTripCard(coop.id).assertDoesNotExist()
    scrollTo(AvailableTripsScreenTestTags.LOCATION_FIELD)
    compose
        .onNodeWithTag(AvailableTripsScreenTestTags.LOCATION_FIELD)
        .assert(hasText("CE building"))
    compose.onNodeWithTag(AvailableTripsScreenTestTags.CLEAR_LOCATION).assertExists()

    scrollAndClick(SavedTripSearchTestTags.delete(id))
    scrollTo(SavedTripSearchTestTags.EMPTY)
    compose
        .onNodeWithTag(SavedTripSearchTestTags.EMPTY)
        .assertTextEquals(string(R.string.trips_presets_empty))
    compose.onNodeWithTag(SavedTripSearchTestTags.apply(id)).assertDoesNotExist()
    // Deleting a preset does not touch the active criteria.
    compose
        .onNodeWithTag(TripSearchTestTags.TOGGLE)
        .assert(hasText(activeFilters(R.string.trips_store_migros)))
  }

  @Test
  @Config(qualifiers = "en-rUS-w320dp-h800dp-mdpi")
  fun defaultLocalPresetsPersistPerAccountAcrossSessions() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = context.getSharedPreferences("saved_trip_searches", Context.MODE_PRIVATE)
    prefs.edit().clear().commit()
    try {
      val repository = FakeAuthRepository(alice)
      // No factory: CommandoApp's default SavedTripSearchRepositoryLocal is used.
      showWithPresets(repository, storeTrips(alice.uid).first, null)
      val openPresets = {
        click(HomeTestTags.TRIP_ACTION)
        scrollAndClick(TripSearchTestTags.TOGGLE)
        scrollTo(SavedTripSearchTestTags.SAVE)
      }
      openPresets()
      waitForTag(SavedTripSearchTestTags.EMPTY)
      scrollAndClick(SavedTripSearchTestTags.SAVE)
      nameAndConfirm("Alice preset")
      waitForText("Alice preset")

      repository.signInWithEmailResult = Result.success(bob)
      repository.signInWithEmail("", "")
      assertScreen(NavigationTestTags.HOME_SCREEN)
      openPresets()
      waitForTag(SavedTripSearchTestTags.EMPTY)
      compose.onNodeWithText("Alice preset").assertDoesNotExist()
      scrollAndClick(SavedTripSearchTestTags.SAVE)
      nameAndConfirm("Bob preset")
      waitForText("Bob preset")
      compose.onNodeWithText("Alice preset").assertDoesNotExist()

      repository.signInWithEmailResult = Result.success(alice)
      repository.signInWithEmail("", "")
      assertScreen(NavigationTestTags.HOME_SCREEN)
      openPresets()
      waitForText("Alice preset")
      compose.onNodeWithText("Bob preset").assertDoesNotExist()
      compose.onNodeWithTag(SavedTripSearchTestTags.EMPTY).assertDoesNotExist()

      // A fresh repository (as after an app restart) reads the same per-account lists.
      val names = { uid: String ->
        val result = runBlocking {
          SavedTripSearchRepositoryLocal(context, { uid }).getSavedSearches()
        }
        (result as RepositoryResult.Success).data.map { it.name to it.criteria }
      }
      assertEquals(listOf("Alice preset" to TripSearchCriteria()), names(alice.uid))
      assertEquals(listOf("Bob preset" to TripSearchCriteria()), names(bob.uid))
    } finally {
      prefs.edit().clear().commit()
    }
  }

  @Test
  @Config(qualifiers = "en-rUS-w320dp-h800dp-mdpi")
  fun presetsStoredBeforeLaunchAreListedForTheirAccountOnly() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = context.getSharedPreferences("saved_trip_searches", Context.MODE_PRIVATE)
    prefs.edit().clear().commit()
    try {
      SavedTripSearchRepositoryLocal(context, { alice.uid })
          .saveSearch("Earlier run", TripSearchCriteria(StoreFilter.COOP))
      SavedTripSearchRepositoryLocal(context, { bob.uid }).saveSearch("Bob's", TripSearchCriteria())
      val (trips, pair) = storeTrips(alice.uid)
      showWithPresets(FakeAuthRepository(alice), trips, null)
      click(HomeTestTags.TRIP_ACTION)
      scrollAndClick(TripSearchTestTags.TOGGLE)
      scrollTo(SavedTripSearchTestTags.SAVE)
      waitForText("Earlier run")
      compose.onNodeWithText("Bob's").assertDoesNotExist()
      compose.onNodeWithText("Earlier run").performScrollTo().performClick()
      scrollTo(TripSearchTestTags.TOGGLE)
      compose
          .onNodeWithTag(TripSearchTestTags.TOGGLE)
          .assert(hasText(activeFilters(R.string.trips_store_coop)))
      scrollTo(AvailableTripsScreenTestTags.tripCard(pair.second.id))
      compose.assertTripCard(pair.second)
      compose.onTripCard(pair.first.id).assertDoesNotExist()
    } finally {
      prefs.edit().clear().commit()
    }
  }
}
