package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex.
import android.Manifest
import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.credentials.Credential
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.location.DeviceLocationProvider
import com.commando.app.data.location.DeviceLocationResult
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.CommandoPositionRepository
import com.commando.app.data.repository.location.FakeCommandoPositionRepository
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.orders.ReceiptRepository
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.data.repository.payments.FakePaymentRepository
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.ratings.FakeRatingRepository
import com.commando.app.data.repository.ratings.RatingRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.*
import com.commando.app.model.ReplacementProposal
import com.commando.app.model.ReplacementResponse
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.home.HomeTestTags
import com.commando.app.ui.map.LiveMapTags
import com.commando.app.ui.map.MapTestTags
import com.commando.app.ui.map.PositionSharingTestTags
import com.commando.app.ui.orders.MyOrdersTestTags
import com.commando.app.ui.orders.OrderDetailsTestTags
import com.commando.app.ui.orders.RatingDialogTestTags
import com.commando.app.ui.orders.ReplacementAnswerTestTags
import com.commando.app.ui.theme.CommandoTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h917dp-mdpi")
class OrderNavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val alice = FakeAuthRepository.campusUser("alice", "Alice")
  private val auth = FakeAuthRepository(alice)
  private val time = Instant.parse("2030-01-01T12:00:00Z")
  private val trip =
      Trip(
          "trip / % 雪",
          "alice",
          Location("Migros EPFL", 46.5, 6.5),
          time,
          Location("EPFL", 46.5, 6.5),
          TripStatus.IN_PROGRESS,
          time,
          time,
      )
  private val order =
      Order(
          "order / % 雪",
          trip.id,
          "alice",
          listOf(OrderItem("milk", "Milk", 220, 2)),
          150,
          OrderStatus.PENDING,
          time,
      )
  private val trips =
      FakeTripRepository("alice", now = { time.minusSeconds(60) }, initialTrips = listOf(trip))
  private val credentials =
      object : GoogleCredentialClient {
        override suspend fun request(context: Context): Credential? = null

        override suspend fun clearSession() {}
      }
  private var factoryCalls = 0
  private lateinit var orders: FakeOrderRepository
  private var decorate: (OrderRepository) -> OrderRepository = { it }
  private val factory: (() -> String?) -> OrderRepository = { userId ->
    factoryCalls++
    orders =
        FakeOrderRepository(
            userId,
            initialOrders = if (factoryCalls == 1) listOf(order) else emptyList(),
        )
    decorate(orders)
  }

  private val connectivity = FakeConnectivityMonitor()
  private lateinit var content: @Composable () -> Unit

  private fun show(
      tripRepository: TripRepository = trips,
      positions: CommandoPositionRepository? = null,
      source: DeviceLocationProvider? = null,
      ratings: ((() -> String?) -> RatingRepository) = {
        error("Order navigation must not initialize ratings")
      },
      payments: ((() -> String?) -> PaymentRepository)? = null,
      receipts: ((() -> String?) -> ReceiptRepository)? = null,
      replacements: ((() -> String?) -> SubstitutionRepository)? = null,
  ) {
    content = {
      CommandoTheme {
        CommandoApp(
            auth,
            tripRepository,
            credentials,
            orderRepositoryFactory = factory,
            ratingRepositoryFactory = ratings,
            paymentRepositoryFactory = payments,
            receiptFactory = receipts,
            replacementFactory = replacements,
            positionRepositoryFactory = {
              positions ?: FakeCommandoPositionRepository(MutableStateFlow(auth.currentUser?.uid))
            },
            locationProvider = source,
            connectivityMonitor = connectivity,
        )
      }
    }
    compose.setContent(content)
  }

  private fun click(tag: String) = compose.onNodeWithTag(tag).performClick()

  private fun back() = compose.runOnIdle {
    compose.activity.onBackPressedDispatcher.onBackPressed()
  }

  private fun card() = compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + order.id)

  @Test
  fun homeRefreshesOnceWhileTheListStillLagsBehindTheOrderDetails() {
    var reads = 0
    decorate = { delegate ->
      object : OrderRepository by delegate {
        override suspend fun getMyOrders(): OrderResult<List<Order>> {
          reads++
          check(reads <= 3) { "Home repeatedly refreshed an unchanged order update" }
          return RepositoryResult.Success(listOf(order))
        }

        override fun observeOrder(orderId: String) =
            kotlinx.coroutines.flow.flowOf(
                RepositoryResult.Success(order.copy(revision = order.revision + 1))
            )
      }
    }
    show()
    compose.onNodeWithText("Manage my order").assertExists()
    compose.runOnIdle { assertEquals(2, reads) }
  }

  @Test
  fun orderDetailsLoadsThePrivateReceiptThroughTheSessionFactory() {
    var identity: (() -> String?)? = null
    var loaded: String? = null
    val receipt =
        object : ReceiptRepository {
          override suspend fun load(orderId: String): OrderResult<ByteArray?> {
            loaded = orderId
            return RepositoryResult.Success(null)
          }

          override suspend fun save(
              tripId: String,
              orderIds: List<String>,
              photo: ByteArray,
          ): OrderResult<Unit> = error("Read only")
        }
    show(
        receipts = { supplied ->
          identity = supplied
          receipt
        }
    )
    click(AppTestTags.ORDERS_BUTTON)
    card().performClick()
    compose
        .onNodeWithText(compose.activity.getString(com.commando.app.R.string.receipt_title))
        .performScrollTo()
        .assertExists()
    assertEquals(order.id, loaded)
    assertEquals(alice.uid, identity?.invoke())
  }

  @Test
  fun offlineHistoryOpensCachedDetailsAndRevalidatesOnReturn() {
    show()
    click(AppTestTags.ORDERS_BUTTON)
    card().performClick()
    compose.onNodeWithText("Order details").assertExists()
    compose.runOnIdle { connectivity.setOnline(false) }
    compose.onNodeWithText("Saved copy", substring = true).assertExists()
    back()
    compose.onNodeWithText("Saved copy", substring = true).assertExists()
    card().performClick()
    compose.onNodeWithText("Saved copy", substring = true).assertExists()
    compose.runOnIdle { connectivity.setOnline(true) }
    compose.onNodeWithText("Saved copy", substring = true).assertDoesNotExist()
  }

  @Test
  fun failedCleanupBlocksSignOutAndRoleExitRequiresFreshSharingConsent() {
    shadowOf(ApplicationProvider.getApplicationContext<Application>())
        .grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
    val storage = MutableStateFlow<Map<String, CommandoPosition>>(emptyMap())
    val transport = FakeCommandoPositionRepository(MutableStateFlow("alice"), positions = storage)
    var failDelete = true
    val positions =
        object : CommandoPositionRepository by transport {
          override suspend fun stopSharing() {
            check(!failDelete)
            transport.stopSharing()
          }
        }
    val owned = FakeTripRepository("alice", initialTrips = listOf(trip.copy(id = "sharing-trip")))
    val source = DeviceLocationProvider {
      DeviceLocationResult.Available(
          DeviceLocation(46.521, 6.566, 20f, SystemClock.elapsedRealtime())
      )
    }
    show(owned, positions, source)
    click(AppTestTags.COMMANDO_MODE)
    click(AppTestTags.PROFILE_BUTTON)
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).performScrollTo().performClick()
    compose.waitUntil(5_000) { storage.value.isNotEmpty() }
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    compose.waitForIdle()
    assertNotNull(auth.currentUser)
    assertTrue(storage.value.isNotEmpty())
    compose.runOnIdle { failDelete = false }
    click(AppTestTags.REQUESTER_MODE)
    compose.waitUntil(5_000) { storage.value.isEmpty() }
    click(AppTestTags.COMMANDO_MODE)
    compose
        .onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE)
        .performScrollTo()
        .assertIsOff()
        .performClick()
    compose.waitUntil(5_000) { storage.value.isNotEmpty() }
    // The previous cleanup-error snackbar can overlap this button; activate its accessible action.
    compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_BUTTON).performSemanticsAction(
        SemanticsActions.OnClick
    ) {
      it()
    }
    compose.waitUntil(5_000) { auth.currentUser == null }
    assertTrue(storage.value.isEmpty())
  }

  @Test
  fun selectedOrderOpensItsCommandoAndMarkerDisappearsWhenSharingStops() {
    val fixes =
        MutableStateFlow<CommandoPosition?>(CommandoPosition(46.521, 6.566, 30.0, Instant.now()))
    var witness: Pair<String, String?>? = null
    val positions =
        object : CommandoPositionRepository {
          override suspend fun publish(tripId: String, position: CommandoPosition) = Unit

          override suspend fun stopSharing() = Unit

          override fun observe(ownerId: String, orderId: String?) = flow {
            witness = ownerId to orderId
            emitAll(fixes)
          }
        }
    show(
        object : TripRepository by trips {
          override suspend fun getTripById(tripId: String) =
              RepositoryResult.Success(trip.copy(ownerId = "commando"))
        },
        positions,
    )
    click(AppTestTags.ORDERS_BUTTON)
    card().performClick()
    click(OrderDetailsTestTags.TRACK)
    compose.onNodeWithTag(LiveMapTags.MARKER + "commando").assertExists()
    assertEquals("commando" to order.id, witness)
    compose.runOnIdle { fixes.value = null }
    compose.onNodeWithTag(LiveMapTags.MARKER + "commando").assertDoesNotExist()
    back()
    compose.onNodeWithTag(OrderDetailsTestTags.TRACK).assertExists()
    compose.runOnIdle { assertEquals(0, fixes.subscriptionCount.value) }
  }

  @Test
  fun ordersOpenExactOpaqueIdAndBothBackActionsReturnToTheListWithoutDuplicates() {
    show()
    repeat(2) { click(AppTestTags.ORDERS_BUTTON) }
    card().assertIsDisplayed()
    card().performClick()
    compose.onNodeWithText("Order details").assertIsDisplayed()
    compose
        .onNodeWithTag(com.commando.app.ui.orders.OrderDetailsTestTags.ITEMS)
        .performScrollTo()
        .performClick()
    compose.onNodeWithText("Milk", substring = true).assertExists()
    compose.onNodeWithContentDescription("Back").performClick()
    card().assertIsDisplayed().performClick()
    back()
    card().assertIsDisplayed()
    assertEquals(1, factoryCalls)
    back()
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertIsDisplayed()
  }

  @Test
  fun orderDetailsReadsPaymentStatusThroughTheSessionBoundRepository() {
    var identity: (() -> String?)? = null
    show(
        payments = { currentUserId ->
          identity = currentUserId
          FakePaymentRepository(currentUserId, listOf(order), mapOf(trip.id to trip.ownerId))
        }
    )
    click(AppTestTags.ORDERS_BUTTON)
    card().performClick()
    compose.onNodeWithTag(OrderDetailsTestTags.PAYMENT_STATUS).assertExists()
    compose.onNodeWithTag(OrderDetailsTestTags.PAY).assertDoesNotExist()
    assertEquals(alice.uid, identity?.invoke())
  }

  @Test
  fun listRefreshesOnReturnAndRepositorySurvivesActivityRecreation() = runTest {
    show()
    click(AppTestTags.ORDERS_BUTTON)
    card().assertIsDisplayed()
    click(AppTestTags.PROFILE_BUTTON)
    val saved =
        orders.createOrder(OrderDraft(trip.id, listOf(OrderItem("apple", "Apple", 100, 1))))
            as RepositoryResult.Success
    back()
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + saved.data.id).assertExists()
    compose.activityRule.scenario.recreate()
    compose.activityRule.scenario.onActivity { activity -> activity.setContent(content = content) }
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + saved.data.id).assertExists()
    assertEquals(1, factoryCalls)
  }

  @Test
  fun accountChangeDiscardsOrdersAndDelayedDetailsCannotAppearInNewSession() = runTest {
    val late = CompletableDeferred<OrderResult<Order>>()
    decorate = { delegate ->
      object : OrderRepository by delegate {
        override suspend fun getOrderById(orderId: String): OrderResult<Order> = late.await()
      }
    }
    show()
    click(AppTestTags.ORDERS_BUTTON)
    card().performClick()
    compose.onNodeWithText("Order details").assertIsDisplayed()
    compose.runOnIdle {
      auth.signInWithEmailResult = Result.success(FakeAuthRepository.campusUser("bob"))
    }
    auth.signInWithEmail("", "")
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertIsDisplayed()
    late.complete(RepositoryResult.Success(order))
    click(AppTestTags.ORDERS_BUTTON)
    compose.onNodeWithTag(MyOrdersTestTags.EMPTY).assertIsDisplayed()
    card().assertDoesNotExist()
    compose.onNodeWithText("Milk", substring = true).assertDoesNotExist()
    assertEquals(2, factoryCalls)
    back()
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertIsDisplayed()
  }

  @Test
  fun signOutAndSameAccountSignInCreateAFreshOrderStore() = runTest {
    show()
    click(AppTestTags.ORDERS_BUTTON)
    card().assertIsDisplayed()
    click(AppTestTags.PROFILE_BUTTON)
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    compose.onNodeWithTag(com.commando.app.ui.auth.WelcomeTestTags.SCREEN).assertIsDisplayed()
    auth.signInWithEmailResult = Result.success(alice)
    auth.signInWithEmail("", "")
    click(AppTestTags.ORDERS_BUTTON)
    compose.onNodeWithTag(MyOrdersTestTags.EMPTY).assertIsDisplayed()
    assertEquals(2, factoryCalls)
  }

  @Test
  fun emptyMapHasNoSyntheticMarkersOrTripLookupsAndReturnsToList() {
    factoryCalls = 1 // This scenario has no active orders; active tracking has its own tests.
    val lookups = mutableListOf<String>()
    show(
        object : TripRepository by trips {
          override suspend fun getTripById(tripId: String): TripResult<Trip> {
            lookups.add(tripId)
            return trips.getTripById(tripId)
          }
        }
    )
    click(AppTestTags.TRIPS_BUTTON)
    click(NavigationTestTags.OPEN_MAP)
    compose.onNodeWithTag(LiveMapTags.SUMMARY).assertIsDisplayed()
    compose.onNodeWithTag(MapTestTags.MARKER_PREFIX + "sample-migros").assertDoesNotExist()
    compose.onNodeWithTag(MapTestTags.DETAILS).assertDoesNotExist()
    assertTrue(lookups.isEmpty())
    back()
    compose.onNodeWithTag(NavigationTestTags.OPEN_MAP).assertIsDisplayed()
    back()
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertIsDisplayed()
  }

  @Test
  fun emptyOrdersBrowseTripsAndTabSwitchingDoNotDuplicateDestinations() {
    factoryCalls = 1 // Start this session without seeded orders.
    show()
    click(AppTestTags.ORDERS_BUTTON)
    click(MyOrdersTestTags.BROWSE_TRIPS)
    compose.onNodeWithTag(NavigationTestTags.OPEN_MAP).assertIsDisplayed()
    click(AppTestTags.ORDERS_BUTTON)
    compose.onNodeWithTag(MyOrdersTestTags.EMPTY).assertIsDisplayed()
    back()
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertIsDisplayed()
    click(AppTestTags.COMMANDO_MODE)
    compose.onNodeWithTag(AppTestTags.ORDERS_BUTTON).assertDoesNotExist()
  }

  @Test
  fun ordersRefreshOnHomeMyOrdersAndReturnFromDetails() {
    var reads = 0
    decorate = { delegate ->
      object : OrderRepository by delegate {
        override suspend fun getMyOrders(): OrderResult<List<Order>> {
          reads++
          return delegate.getMyOrders()
        }
      }
    }
    show()
    click(AppTestTags.ORDERS_BUTTON)
    card().assertIsDisplayed()
    compose.runOnIdle { assertEquals(2, reads) }
    card().performClick()
    compose.onNodeWithText("Order details").assertIsDisplayed()
    back()
    card().assertIsDisplayed()
    compose.runOnIdle { assertEquals(3, reads) }
  }

  @Test
  @Config(qualifiers = "h917dp-mdpi")
  fun receiptCallbackUsesExistingDetailsRouteAndShowsConfirmedDelivery() {
    val ready = order.copy(status = OrderStatus.READY_FOR_HANDOFF)
    val confirmedIds = mutableListOf<String>()
    decorate = { delegate ->
      object : OrderRepository by delegate {
        override suspend fun getOrderById(orderId: String) = RepositoryResult.Success(ready)

        // The scripted point read and live feed must describe the same confirmed order.
        override fun observeOrder(orderId: String) = flow { emit(getOrderById(orderId)) }

        override suspend fun confirmReceipt(orderId: String): OrderResult<Order> {
          confirmedIds += orderId
          return RepositoryResult.Success(ready.copy(status = OrderStatus.DELIVERED))
        }
      }
    }
    show(
        tripRepository =
            FakeTripRepository("owner", initialTrips = listOf(trip.copy(ownerId = "owner")))
    )
    click(AppTestTags.ORDERS_BUTTON)
    card().performClick()
    compose.onNodeWithTag(OrderDetailsTestTags.CONFIRM_RECEIPT).performScrollTo().performClick()
    compose.onNodeWithTag(RatingDialogTestTags.DIALOG).assertExists()
    Espresso.pressBack() // Dispatch Back to the foreground dialog window.
    compose.onNodeWithTag(RatingDialogTestTags.DIALOG).assertDoesNotExist()
    compose.onNodeWithText("Order details").assertIsDisplayed()
    compose.onNodeWithText("DELIVERED").assertIsDisplayed()
    compose.onNodeWithTag(OrderDetailsTestTags.CONFIRM_RECEIPT).assertDoesNotExist()
    compose.runOnIdle { assertEquals(listOf(order.id), confirmedIds) }
    back()
    card().assertExists()
  }

  @Test
  fun repositoryFailureIsVisibleAndRetryUsesTheSameSessionStore() {
    show()
    compose.runOnIdle { orders.forcedError = OrderError.Unknown }
    click(AppTestTags.ORDERS_BUTTON)
    compose.onNodeWithTag(MyOrdersTestTags.ERROR).assertIsDisplayed()
    compose.runOnIdle { orders.forcedError = null }
    click(MyOrdersTestTags.RETRY)
    card().assertIsDisplayed()
    assertEquals(1, factoryCalls)
  }

  @Test
  fun commandoCanOpenHisPublishedTripFromHomeAndReturn() {
    show(ratings = { FakeRatingRepository(it, FakeOrderRepository(it), trips) })
    click(AppTestTags.COMMANDO_MODE)
    click(HomeTestTags.MANAGE_TRIP)
    compose.onNodeWithText("Migros EPFL").assertIsDisplayed()
    compose.onNodeWithText("Add items to this run").assertDoesNotExist()
    back()
    compose.onNodeWithTag(HomeTestTags.CURRENT_TRIP).assertIsDisplayed()
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsSelected()
  }

  @Test fun requesterAnswersAReplacementFromOrderDetails() = answerReplacement(false)

  @Test fun requesterAnswersAReplacementFromHome() = answerReplacement(true)

  private fun answerReplacement(fromHome: Boolean) {
    val accepted = order.copy(status = OrderStatus.ACCEPTED)
    decorate = { delegate ->
      object : OrderRepository by delegate {
        override suspend fun getMyOrders() = RepositoryResult.Success(listOf(accepted))

        override suspend fun getOrderById(orderId: String) = RepositoryResult.Success(accepted)

        // The scripted point read and live feed must describe the same confirmed order.
        override fun observeOrder(orderId: String) = flow { emit(getOrderById(orderId)) }
      }
    }
    val substitutions = mockk<SubstitutionRepository>()
    val proposal =
        ReplacementProposal("milk", "Oat milk", 210, ReplacementResponse.PENDING, Instant.now())
    coEvery { substitutions.getReplacements(order.id) } returns
        RepositoryResult.Success(mapOf("milk" to proposal))
    coEvery { substitutions.loadReplacementPhoto(order.id, "milk") } returns
        RepositoryResult.Success(null)
    coEvery { substitutions.respondToReplacement(order.id, "milk", true) } returns
        RepositoryResult.Success(ReplacementStatus.ACCEPTED)
    var identity: (() -> String?)? = null
    show(
        tripRepository =
            FakeTripRepository("owner", initialTrips = listOf(trip.copy(ownerId = "owner"))),
        replacements = { supplied ->
          identity = supplied
          substitutions
        },
    )
    if (fromHome) {
      compose.onNodeWithText("Manage my order").performClick()
      compose.onNodeWithText("Order details").assertExists()
    } else {
      click(AppTestTags.ORDERS_BUTTON)
      card().performClick()
    }
    compose.onNodeWithText("Oat milk").performScrollTo().assertIsDisplayed()
    compose.onNodeWithTag(ReplacementAnswerTestTags.accept("milk")).performScrollTo().performClick()
    compose
        .onNodeWithTag(ReplacementAnswerTestTags.status("milk"))
        .assertTextEquals("Accepted: your Commando buys this replacement.")
    coVerify(exactly = 1) { substitutions.respondToReplacement(order.id, "milk", true) }
    assertEquals(alice.uid, identity?.invoke())
  }
}
