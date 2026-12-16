package com.commando.app.ui.navigation

// AI assistance: Claude Code (characterization tests for session-scoped dependencies, #322;
// session-bound trips, #463).
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.credentials.Credential
import androidx.test.core.app.ApplicationProvider
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.FakeCommandoPositionRepository
import com.commando.app.data.repository.notifications.NotificationRepository
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.FakeShoppingChecklistRepository
import com.commando.app.data.repository.ratings.context
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.SavedTripSearchRepositoryLocal
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepositoryFirestore
import com.commando.app.model.*
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.map.LiveMapTags
import com.commando.app.ui.notifications.NotificationTestTags
import com.commando.app.ui.orders.MyOrdersTestTags
import com.commando.app.ui.orders.OrderDetailsTestTags
import com.commando.app.ui.theme.CommandoTheme
import com.google.firebase.firestore.FirebaseFirestore
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Records every session identity a factory receives, so tests can query each one later. */
private class Recorder<T>(private val create: (() -> String?) -> T) : (() -> String?) -> T {
  val identities = mutableListOf<() -> String?>()

  override fun invoke(identity: () -> String?): T = create(identity).also { identities += identity }

  fun uids() = identities.map { it() }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h917dp-mdpi")
class SessionDependenciesTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val alice = FakeAuthRepository.campusUser("alice", "Alice")
  private val auth = FakeAuthRepository(alice)
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val time = Instant.parse("2030-01-01T12:00:00Z")
  private val epfl = Location("EPFL", 46.5, 6.5)
  private val trip = Trip("trip", "commando", epfl, time, epfl, TripStatus.IN_PROGRESS, time, time)
  private val milk = OrderItem("milk", "Milk", 220, 2)
  private val order = Order("order", trip.id, "alice", listOf(milk), 150, OrderStatus.PENDING, time)
  private val trips = Recorder { _ ->
    FakeTripRepository("alice", { time.minusSeconds(60) }, listOf(trip))
  }
  private val orders = Recorder { id -> FakeOrderRepository(id, listOf(order)) }
  private val checklists = Recorder(::FakeShoppingChecklistRepository)
  private val savedSearches = Recorder { SavedTripSearchRepositoryLocal(context, it) }
  private val notifications = Recorder { _ -> EmptyNotifications }
  private val publicProfiles = Recorder { _ -> PublicProfileTestRepository() }
  private val positions = Recorder { _ ->
    FakeCommandoPositionRepository(MutableStateFlow<String?>("alice"))
  }
  private lateinit var content: @Composable () -> Unit

  private fun show() {
    content = {
      CommandoTheme {
        CommandoApp(
            auth,
            tripRepositoryFactory = trips,
            googleCredentials = NoCredentials,
            orderRepositoryFactory = orders,
            checklistRepositoryFactory = checklists,
            savedSearchRepositoryFactory = savedSearches,
            positionRepositoryFactory = positions,
            notificationRepositoryFactory = notifications,
            publicProfileRepositoryFactory = publicProfiles,
            connectivityMonitor = FakeConnectivityMonitor(),
        )
      }
    }
    compose.setContent(content)
  }

  private fun click(tag: String) = compose.onNodeWithTag(tag).performClick()

  private fun scrollClick(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

  private fun back() = compose.runOnIdle {
    compose.activity.onBackPressedDispatcher.onBackPressed()
  }

  /** Opens both notification destinations from Profile and returns to Profile. */
  private fun visitNotifications() {
    click(AppTestTags.PROFILE_BUTTON)
    scrollClick(NotificationTestTags.INBOX)
    compose.onNodeWithTag(NotificationTestTags.BACK).assertIsDisplayed()
    back()
    scrollClick(NotificationTestTags.PREFERENCES)
    compose.onNodeWithTag(NotificationTestTags.NEW_ORDERS).assertIsDisplayed()
    back()
  }

  private fun assertUids(expected: List<String?>, vararg recorders: Recorder<*>) =
      compose.runOnIdle {
        recorders.forEach { assertEquals(expected, it.uids()) }
      }

  @Test
  fun sessionTripsPreferTheInjectedRepositoryThenTheFactoryThenFirestore() = runTest {
    val auth = FakeAuthRepository(FakeAuthRepository.campusUser("alice"))
    val identity: () -> String? = { null }
    val injected = FakeTripRepository(currentUserId = "alice")
    assertSame(injected, sessionTripRepository(injected, { error("unused") }, auth, identity))
    val made = FakeTripRepository(currentUserId = "alice")
    assertSame(
        made,
        sessionTripRepository(
            null,
            { made.also { _ -> assertSame(identity, it) } },
            auth,
            identity,
        ),
    )
    mockkStatic(FirebaseFirestore::class)
    try {
      every { FirebaseFirestore.getInstance() } returns mockk(relaxed = true)
      // Firestore trips follow the session identity, not the auth user who is still signed in.
      val firestore = sessionTripRepository(null, null, auth, identity)
      assertEquals(RepositoryResult.Error(TripError.PermissionDenied), firestore.getMyTrips())
      // Without a session identity, the repository follows the auth user, here signed out.
      val signedOut = TripRepositoryFirestore(FakeAuthRepository(null))
      assertEquals(RepositoryResult.Error(TripError.PermissionDenied), signedOut.getMyTrips())
    } finally {
      unmockkStatic(FirebaseFirestore::class)
    }
  }

  @Test
  fun accountChangeCreatesNewRepositoriesBoundToTheNewAccountAndEndsTheOldIdentity() = runTest {
    show()
    visitNotifications()
    assertUids(listOf("alice"), trips, orders, checklists, savedSearches, notifications)
    auth.signInWithEmailResult = Result.success(FakeAuthRepository.campusUser("bob"))
    auth.signInWithEmail("", "")
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertIsDisplayed()
    visitNotifications()
    // Alice's identity no longer reports her once Bob's session replaces it.
    assertUids(listOf(null, "bob"), trips, orders, checklists, savedSearches, notifications)
  }

  @Test
  fun sameAccountKeepsRepositoriesAcrossRecompositionAndNavigation() = runTest {
    show()
    visitNotifications()
    // Same UID, new session state: the root recomposes without changing accounts.
    auth.signInWithEmailResult = Result.success(alice.copy(displayName = "Alice updated"))
    auth.signInWithEmail("", "")
    click(AppTestTags.HOME_BUTTON)
    click(AppTestTags.COMMANDO_MODE)
    click(AppTestTags.REQUESTER_MODE)
    click(AppTestTags.ORDERS_BUTTON)
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + order.id).assertIsDisplayed()
    visitNotifications()
    assertUids(listOf("alice"), trips, orders, checklists, savedSearches, notifications)
  }

  @Test
  fun activityRecreationKeepsOrdersButRebuildsRememberedSessionRepositories() {
    show()
    visitNotifications()
    compose.activityRule.scenario.recreate()
    compose.activityRule.scenario.onActivity { it.setContent(content = content) }
    visitNotifications()
    // Orders live in a ViewModel and survive. Checklists, presets and the lazy notification holder
    // are remember(orders), so recreation rebuilds them; reopening notifications reads the new one.
    assertUids(listOf("alice"), trips, orders)
    assertUids(listOf("alice", "alice"), checklists, savedSearches, notifications)
  }

  @Test
  fun trackingReusesThePositionRepositoryOpenedByTheHomePreview() {
    show()
    click(AppTestTags.COMMANDO_MODE)
    click(AppTestTags.REQUESTER_MODE)
    click(AppTestTags.ORDERS_BUTTON)
    click(AppTestTags.PROFILE_BUTTON)
    assertUids(emptyList(), notifications, publicProfiles)
    assertUids(listOf("alice"), positions)
    scrollClick(NotificationTestTags.PREFERENCES)
    compose.onNodeWithTag(NotificationTestTags.NEW_ORDERS).assertIsDisplayed()
    back()
    scrollClick(NotificationTestTags.INBOX)
    compose.onNodeWithTag(NotificationTestTags.BACK).assertIsDisplayed()
    assertUids(listOf("alice"), notifications)
    assertUids(listOf("alice"), positions)
    back()
    click(AppTestTags.ORDERS_BUTTON)
    click(MyOrdersTestTags.ORDER_CARD_PREFIX + order.id)
    click(OrderDetailsTestTags.TRACK)
    compose.onNodeWithTag(LiveMapTags.MARKER + trip.ownerId).assertDoesNotExist()
    assertUids(listOf("alice"), positions)
  }
}

private object NoCredentials : GoogleCredentialClient {
  override suspend fun request(context: Context): Credential? = null

  override suspend fun clearSession() = Unit
}

private object EmptyNotifications : NotificationRepository {
  override suspend fun getNotifications() = RepositoryResult.Success(emptyList<OrderNotification>())

  override suspend fun markAsRead(notificationId: String) = RepositoryResult.Success(Unit)

  override suspend fun getPreferences() = RepositoryResult.Success(NotificationPreferences())

  override suspend fun updatePreferences(newOrders: Boolean?, orderDecisions: Boolean?) =
      RepositoryResult.Success(Unit)
}
