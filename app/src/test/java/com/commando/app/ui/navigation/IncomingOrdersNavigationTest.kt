package com.commando.app.ui.navigation

// AI assistance: Claude Code (incoming orders #147, shopping checklist #193); OpenAI Codex
// (delivery regressions).
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.credentials.Credential
import com.commando.app.R
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.DeliveryProgressRepository
import com.commando.app.data.repository.orders.DeliveryStage
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.FakeShoppingChecklistRepository
import com.commando.app.data.repository.orders.HandoffDetailsRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderProblemRepository
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.ratings.FakeRatingRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.Location
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderProblem
import com.commando.app.model.OrderStatus
import com.commando.app.model.ProblemType
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.orders.HandoffDetailsTestTags
import com.commando.app.ui.orders.IncomingOrdersTestTags
import com.commando.app.ui.orders.ShoppingChecklistTestTags
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.CommandoTripTestTags
import com.commando.app.ui.trips.MyTripsTestTags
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
class IncomingOrdersNavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val auth = FakeAuthRepository(FakeAuthRepository.campusUser("alice"))
  private val time = Instant.parse("2030-01-01T12:00:00Z")
  private val trip =
      Trip(
          "trip-1",
          "alice",
          Location("Migros EPFL", 46.5, 6.5),
          time,
          Location("EPFL", 46.5, 6.5),
          TripStatus.PUBLISHED,
          time,
          time,
      )
  // Placed by bob on alice's trip, so alice can decide on it.
  private val order =
      Order(
          "order-1",
          trip.id,
          "bob",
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
  private var sessions = 0
  private var problemsEnabled = false
  private val reports = MutableStateFlow<OrderResult<OrderProblem?>>(RepositoryResult.Success(null))
  private var reportReads = 0
  private val problems =
      object : OrderProblemRepository {
        override fun observe(
            orderId: String
        ): kotlinx.coroutines.flow.Flow<OrderResult<OrderProblem?>> {
          reportReads++
          return reports
        }

        override suspend fun report(
            orderId: String,
            type: ProblemType,
            description: String,
        ): OrderResult<Unit> {
          assertEquals(order.id, orderId)
          reports.value = RepositoryResult.Success(OrderProblem(orderId, type, description, false))
          return RepositoryResult.Success(Unit)
        }
      }
  private var deliveryEnabled = false
  private var handoffEnabled = false
  private val handoffReaders = mutableListOf<String?>()
  private val handoff: (() -> String?) -> HandoffDetailsRepository = { identity ->
    object : HandoffDetailsRepository {
      override suspend fun get(orderId: String): OrderResult<String> {
        assertEquals(order.id, orderId)
        handoffReaders += identity()
        return RepositoryResult.Success("Room CE 1 515")
      }

      override suspend fun save(orderId: String, instructions: String) =
          RepositoryResult.Error(OrderError.PermissionDenied)
    }
  }
  private var status = OrderStatus.PENDING
  private var progress =
      MutableStateFlow<OrderResult<DeliveryStage?>>(
          RepositoryResult.Success(DeliveryStage.SHOPPING)
      )
  private var progressReads = 0
  private var selected: DeliveryStage? = null
  private val delivery =
      object : DeliveryProgressRepository {
        override fun observe(
            orderId: String
        ): kotlinx.coroutines.flow.Flow<OrderResult<DeliveryStage?>> {
          assertEquals(order.id, orderId)
          progressReads++
          return progress
        }

        override suspend fun update(orderId: String, state: DeliveryStage): OrderResult<Unit> {
          assertEquals(order.id, orderId)
          selected = state
          progress.value = RepositoryResult.Success(state)
          return RepositoryResult.Success(Unit)
        }
      }
  // Each signed-in session gets its own store; only the first one holds bob's order.
  private var factory: (() -> String?) -> OrderRepository = { userId ->
    FakeOrderRepository(
        userId,
        initialOrders = if (sessions++ == 0) listOf(order.copy(status = status)) else emptyList(),
        tripRepository = trips,
    )
  }

  private fun show(availableTrips: FakeTripRepository = trips) {
    compose.setContent {
      CommandoTheme {
        CommandoApp(
            auth,
            availableTrips,
            credentials,
            orderRepositoryFactory = factory,
            problemFactory = if (problemsEnabled) ({ _ -> problems }) else null,
            deliveryFactory = if (deliveryEnabled) ({ _ -> delivery }) else null,
            handoffFactory = handoff.takeIf { handoffEnabled },
            ratingRepositoryFactory = { FakeRatingRepository(it, FakeOrderRepository(it), trips) },
            checklistRepositoryFactory = ::FakeShoppingChecklistRepository,
            connectivityMonitor = FakeConnectivityMonitor(),
        )
      }
    }
  }

  private fun click(tag: String) = compose.onNodeWithTag(tag).performClick()

  private fun back() = compose.runOnIdle {
    compose.activity.onBackPressedDispatcher.onBackPressed()
  }

  private fun card() = compose.onNodeWithTag(IncomingOrdersTestTags.ORDER_CARD_PREFIX + order.id)

  /** My Trips → Trip Details → incoming orders, as the owner in Commando mode. */
  private fun openIncomingOrders() {
    show()
    click(AppTestTags.COMMANDO_MODE)
    click(AppTestTags.TRIPS_BUTTON)
    click(MyTripsTestTags.TRIP_CARD_PREFIX + trip.id)
    compose.onNodeWithText("View orders").performScrollTo().performClick()
  }

  @Test
  fun remoteOrderStatusChangesOnTheAlreadyOpenDetailsRoute() {
    var remote = listOf(order)
    val updates = MutableStateFlow<OrderResult<List<Order>>?>(RepositoryResult.Success(remote))
    val details = MutableStateFlow<OrderResult<Order>?>(RepositoryResult.Success(order))
    factory = { identity ->
      object :
          OrderRepository by FakeOrderRepository(identity, listOf(order), tripRepository = trips) {
        override suspend fun getOrdersForTrip(tripId: String): OrderResult<List<Order>> =
            RepositoryResult.Success(remote)

        override suspend fun getOrderById(orderId: String): OrderResult<Order> =
            RepositoryResult.Success(remote.single())

        override fun observeOrder(orderId: String) = details
      }
    }
    openIncomingOrders()
    card().performClick()
    compose.onNodeWithText("PENDING").assertExists()
    compose.runOnIdle {
      remote = listOf(order.copy(status = OrderStatus.REJECTED))
      details.value = RepositoryResult.Success(remote.single())
    }
    compose.onNodeWithText("REJECTED").assertExists()
  }

  @Test
  fun ownerOpensIncomingOrdersThenDetailsAndBackReturnsToTheSameList() {
    openIncomingOrders()
    compose.onNodeWithText("Incoming orders").assertIsDisplayed()
    card().assertIsDisplayed().assert(hasText("PENDING")).performClick()
    compose.onNodeWithText("Order details").assertIsDisplayed()
    back()
    card().assertIsDisplayed()
    click(AppTestTags.BACK_BUTTON)
    compose.onNodeWithText("View orders").assertExists()
  }

  @Test
  fun decisionInOrderDetailsAppearsWhenReturningToTheList() {
    openIncomingOrders()
    card().performClick()
    compose.onNodeWithText("Accept").performScrollTo().performClick()
    compose.onNodeWithText("Order status updated.").assertExists()
    back()
    card().assert(hasText("ACCEPTED"))
  }

  @Test
  fun acceptedOrderFillsTheShoppingListAndCheckedItemsStayChecked() {
    openIncomingOrders()
    click(IncomingOrdersTestTags.OPEN_CHECKLIST)
    compose.onNodeWithTag(ShoppingChecklistTestTags.EMPTY).assertIsDisplayed()
    back()
    card().performClick()
    compose.onNodeWithText("Accept").performScrollTo().performClick()
    compose.onNodeWithText("Order status updated.").assertExists()
    back()
    click(IncomingOrdersTestTags.OPEN_CHECKLIST)
    val milk = compose.onNodeWithTag(ShoppingChecklistTestTags.ITEM_PREFIX + "milk|Milk|220")
    val expectedQuantity = compose.activity.getString(R.string.shopping_checklist_quantity, 2)
    milk.assertIsOff().assert(hasText(expectedQuantity)).performClick()
    milk.assertIsOn()
    // A new checklist screen restores the saved progress.
    click(AppTestTags.BACK_BUTTON)
    click(IncomingOrdersTestTags.OPEN_CHECKLIST)
    milk.assertIsOn()
  }

  @Test
  fun requesterModeDoesNotOfferTheTripOrders() {
    val other =
        trip.copy(
            id = "other-trip",
            ownerId = "bob",
            store = trip.store.copy(name = "Migros Ecublens"),
        )
    show(
        FakeTripRepository(
            "alice",
            now = { time.minusSeconds(60) },
            initialTrips = listOf(trip, other),
        )
    )
    click(AppTestTags.TRIPS_BUTTON)
    compose.onNodeWithText(trip.store.name).assertDoesNotExist()
    compose.onNodeWithText(other.store.name).performClick()
    compose.onNodeWithText("Add items to this run").assertExists()
    compose.onNodeWithText("View orders").assertDoesNotExist()
  }

  @Test
  fun accountChangeClearsThePreviousAccountsIncomingOrders() {
    openIncomingOrders()
    card().assertIsDisplayed()
    compose.runOnIdle {
      auth.signInWithEmailResult = Result.success(FakeAuthRepository.campusUser("bob"))
    }
    // The fake only swaps its session, so this call does not suspend.
    runBlocking { auth.signInWithEmail("", "") }
    compose.onNodeWithTag(NavigationTestTags.HOME_SCREEN).assertIsDisplayed()
    card().assertDoesNotExist()
    assertEquals(2, sessions)
  }

  @Test
  fun acceptedOrderOwnerReadsThePrivateHandoffInstructionsWithoutEditing() {
    handoffEnabled = true
    status = OrderStatus.ACCEPTED
    openIncomingOrders()
    card().performClick()
    compose.onNodeWithText("Room CE 1 515").performScrollTo().assertIsDisplayed()
    compose.onNodeWithTag(HandoffDetailsTestTags.EDIT).assertDoesNotExist()
    compose.runOnIdle { assertEquals(listOf("alice"), handoffReaders) }
  }

  @Test
  fun ownerMapOpensTripDetailsBeforeChangingProgress() {
    deliveryEnabled = true
    status = OrderStatus.ACCEPTED
    show()
    click(AppTestTags.COMMANDO_MODE)
    click(AppTestTags.MAP_BUTTON)
    val tags = CommandoTripTestTags
    compose.onNodeWithTag(tags.MAP_PILL).assertIsDisplayed()
    compose.onNodeWithText("Route preview").assertDoesNotExist()
    compose.onNodeWithText(trip.store.name).assertIsDisplayed()
    compose.onNodeWithTag(tags.NEXT_ACTION).assertDoesNotExist()
    compose.onNodeWithTag(tags.REPORT_DELAY).assertDoesNotExist()
    compose.onNodeWithText("Manage my trip").performClick()
    compose.onNodeWithText("Close to new orders").performScrollTo().performClick()
    compose.onNodeWithText("Close this trip?").assertExists()
    click(com.commando.app.ui.trips.TripOwnerTestTags.CONFIRM)
    compose.onNodeWithTag(tags.NEXT_ACTION).performScrollTo().performClick()
    compose.runOnIdle { assertEquals(DeliveryStage.ON_THE_WAY, selected) }
  }

  @Test
  fun acceptedOrderOwnerUpdatesConfirmedDeliveryProgress() {
    deliveryEnabled = true
    status = OrderStatus.ACCEPTED
    openIncomingOrders()
    card().performClick()
    compose
        .onNodeWithTag(
            com.commando.app.ui.orders.DeliveryProgressTestTags.stage(DeliveryStage.ON_THE_WAY)
        )
        .performScrollTo()
        .performClick()
    compose.runOnIdle { assertEquals(DeliveryStage.ON_THE_WAY, selected) }
    compose
        .onNodeWithTag(
            com.commando.app.ui.orders.DeliveryProgressTestTags.stage(DeliveryStage.ARRIVED)
        )
        .performScrollTo()
        .performClick()
    compose.runOnIdle { assertEquals(DeliveryStage.ARRIVED, selected) }
    compose.onNode(hasText("Arrived") and !hasClickAction()).assertExists()
  }

  @Test
  fun failedDeliveryReadRefreshesWithoutRepeatingMutation() {
    deliveryEnabled = true
    status = OrderStatus.READY_FOR_HANDOFF
    progress.value = RepositoryResult.Error(OrderError.Unknown)
    openIncomingOrders()
    card().performClick()
    // Home can also observe delivery progress before the details screen opens.
    val readsBeforeRefresh = compose.runOnIdle { progressReads }
    compose.onNodeWithText("Refresh").performScrollTo().performClick()
    compose.runOnIdle {
      assertEquals(readsBeforeRefresh + 1, progressReads)
      assertEquals(null, selected)
      progress.value = RepositoryResult.Success(DeliveryStage.DELAYED)
    }
    compose.onNode(hasText("Delayed") and !hasClickAction()).assertExists()
  }

  @Test
  fun pendingOrderDoesNotDisplayDeliveryControls() {
    deliveryEnabled = true
    openIncomingOrders()
    card().performClick()
    compose
        .onNodeWithTag(
            com.commando.app.ui.orders.DeliveryProgressTestTags.stage(DeliveryStage.ARRIVED)
        )
        .assertDoesNotExist()
  }

  @Test
  fun ownerReportsProblemFromAcceptedOrderDetails() {
    problemsEnabled = true
    status = OrderStatus.ACCEPTED
    openIncomingOrders()
    card().performClick()
    compose
        .onNodeWithTag(com.commando.app.ui.orders.OrderProblemTestTags.EXPAND)
        .performScrollTo()
        .performClick()
    compose
        .onNodeWithTag(com.commando.app.ui.orders.OrderProblemTestTags.DESCRIPTION)
        .performScrollTo()
        .performTextInput("Missing milk")
    compose
        .onNodeWithTag(com.commando.app.ui.orders.OrderProblemTestTags.SUBMIT)
        .performScrollTo()
        .performClick()
    compose
        .onNodeWithTag(com.commando.app.ui.orders.OrderProblemTestTags.REFERENCE)
        .performScrollTo()
        .performClick()
    compose.onNodeWithText("Reference: " + order.id).assertExists()
    compose
        .onNodeWithTag(com.commando.app.ui.orders.OrderProblemTestTags.SUBMIT)
        .assertDoesNotExist()
  }

  @Test
  fun failedReportReadCanBeRefreshedInDetails() {
    problemsEnabled = true
    status = OrderStatus.READY_FOR_HANDOFF
    reports.value = RepositoryResult.Error(OrderError.Unknown)
    openIncomingOrders()
    card().performClick()
    compose.onNodeWithText("Refresh").performScrollTo().performClick()
    compose.runOnIdle { assertEquals(2, reportReads) }
  }

  @Test
  fun pendingOrderHidesReportingForm() {
    problemsEnabled = true
    openIncomingOrders()
    card().performClick()
    compose
        .onNodeWithTag(com.commando.app.ui.orders.OrderProblemTestTags.SUBMIT)
        .assertDoesNotExist()
  }

  @Test
  fun completedOrderRetainsExistingReportReference() {
    problemsEnabled = true
    status = OrderStatus.DELIVERED
    reports.value =
        RepositoryResult.Success(OrderProblem(order.id, ProblemType.OTHER, "Issue", true))
    openIncomingOrders()
    card().performClick()
    compose
        .onNodeWithTag(com.commando.app.ui.orders.OrderProblemTestTags.REFERENCE)
        .performScrollTo()
        .performClick()
    compose.onNodeWithText("Reference: " + order.id).performScrollTo().assertIsDisplayed()
    compose
        .onNodeWithTag(com.commando.app.ui.orders.OrderProblemTestTags.SUBMIT)
        .assertDoesNotExist()
  }

  @Test
  fun remoteSubmissionAndCancellationUpdateTheAlreadyOpenIncomingRoute() {
    var remote = listOf(order)
    val updates = MutableStateFlow<OrderResult<List<Order>>?>(RepositoryResult.Success(remote))
    val details = MutableStateFlow<OrderResult<Order>?>(RepositoryResult.Success(order))
    factory = { identity ->
      object :
          OrderRepository by FakeOrderRepository(identity, listOf(order), tripRepository = trips) {
        override suspend fun getOrdersForTrip(tripId: String): OrderResult<List<Order>> =
            RepositoryResult.Success(remote)

        override suspend fun getOrderById(orderId: String): OrderResult<Order> =
            RepositoryResult.Success(remote.single())

        override fun observeOrdersForTrip(tripId: String) = updates
      }
    }
    openIncomingOrders()
    val newId = "remote-order"
    compose.runOnIdle {
      remote = listOf(order.copy(id = newId))
      updates.value = RepositoryResult.Success(remote)
    }
    compose.onNodeWithTag(IncomingOrdersTestTags.ORDER_CARD_PREFIX + newId).assertExists()
    compose.onNodeWithTag(IncomingOrdersTestTags.ORDER_CARD_PREFIX + order.id).assertDoesNotExist()
    compose.runOnIdle {
      remote = listOf(remote.single().copy(status = OrderStatus.CANCELLED))
      updates.value = RepositoryResult.Success(remote)
    }
    compose
        .onNodeWithTag(IncomingOrdersTestTags.ORDER_CARD_PREFIX + newId)
        .assert(hasText("CANCELLED"))
  }
}
