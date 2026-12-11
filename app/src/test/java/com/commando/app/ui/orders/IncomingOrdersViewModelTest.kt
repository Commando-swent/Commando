package com.commando.app.ui.orders

// AI assistance: Claude Code; OpenAI Codex (cancellation regression tests).
import com.commando.app.data.repository.PublicProfileTestRepository
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.Location
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IncomingOrdersViewModelTest {
  private val now = Instant.parse("2026-10-06T12:00:00Z")
  private val trip =
      Trip(
          id = "trip-1",
          ownerId = "owner",
          store = Location("Migros", 46.52, 6.63),
          scheduledAt = now.plusSeconds(3600),
          handoffLocation = Location("EPFL", 46.52, 6.57),
          status = TripStatus.PUBLISHED,
          createdAt = now,
          updatedAt = now,
      )
  private val apples = OrderItem("apple", "Apples", unitPriceCents = 150, quantity = 2)
  private val milk = OrderItem("milk", "Milk", unitPriceCents = 190, quantity = 1)

  private fun order(id: String, tripId: String = trip.id, createdAt: Instant = now) =
      Order(id, tripId, "requester", listOf(apples, milk), 200, OrderStatus.PENDING, createdAt)

  private val newer = order("newer", createdAt = now.plusSeconds(60))
  private val older = order("older")
  private val elsewhere = order("elsewhere", tripId = "trip-2")

  private var sessionUser: String? = "owner"
  private val trips = FakeTripRepository("owner", now = { now }, initialTrips = listOf(trip))
  private val orders =
      FakeOrderRepository({ sessionUser }, listOf(older, elsewhere, newer), tripRepository = trips)

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun rowIds(state: IncomingOrdersUiState) =
      (state as IncomingOrdersUiState.Content).rows.map { it.order.id }

  @Test
  fun refreshAfterRequesterCancellationRetainsCancelledOrderAndOtherPendingOrders() = runTest {
    val vm = IncomingOrdersViewModel(orders, trip.id)
    advanceUntilIdle()
    sessionUser = newer.requesterId
    val cancelled = newer.copy(status = OrderStatus.CANCELLED)
    assertEquals(RepositoryResult.Success(cancelled), orders.cancelOrder(newer.id))
    sessionUser = trip.ownerId
    vm.refresh()
    advanceUntilIdle()
    val rows = (vm.uiState.value as IncomingOrdersUiState.Content).rows
    assertEquals(listOf(cancelled, older), rows.map { it.order })
    assertEquals(3L, rows.first().itemCount)
    assertEquals(690L, rows.first().totalCents)
    val reopened = IncomingOrdersViewModel(orders, trip.id)
    advanceUntilIdle()
    assertEquals(rows, (reopened.uiState.value as IncomingOrdersUiState.Content).rows)
  }

  @Test
  fun ownerSeesOnlyThisTripsOrdersNewestFirstWithTheirSummary() = runTest {
    val viewModel = IncomingOrdersViewModel(orders, trip.id)
    assertEquals(IncomingOrdersUiState.Loading, viewModel.uiState.value)
    advanceUntilIdle()
    assertEquals(listOf("newer", "older"), rowIds(viewModel.uiState.value))
    val row = (viewModel.uiState.value as IncomingOrdersUiState.Content).rows.first()
    assertEquals(3L, row.itemCount)
    // 2 x 1.50 + 1 x 1.90 + 2.00 commission.
    assertEquals(690L, row.totalCents)
  }

  @Test
  fun tripWithoutOrdersIsEmpty() = runTest {
    val viewModel =
        IncomingOrdersViewModel(
            FakeOrderRepository({ sessionUser }, tripRepository = trips),
            trip.id,
        )
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.Empty, viewModel.uiState.value)
  }

  @Test
  fun missingTripBlankIdAndNonOwnersShowErrors() = runTest {
    val missing = IncomingOrdersViewModel(orders, "missing-trip")
    val blank = IncomingOrdersViewModel(orders, " ")
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.Error(OrderError.PermissionDenied), missing.uiState.value)
    assertEquals(IncomingOrdersUiState.Error(OrderError.InvalidData), blank.uiState.value)
    sessionUser = "requester"
    val requester = IncomingOrdersViewModel(orders, trip.id)
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.Error(OrderError.PermissionDenied), requester.uiState.value)
  }

  @Test
  fun retryAfterAFailureShowsTheOrders() = runTest {
    orders.forcedError = OrderError.Unknown
    val viewModel = IncomingOrdersViewModel(orders, trip.id)
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.Error(OrderError.Unknown), viewModel.uiState.value)
    orders.forcedError = null
    viewModel.refresh()
    assertEquals(IncomingOrdersUiState.Loading, viewModel.uiState.value)
    advanceUntilIdle()
    assertEquals(listOf("newer", "older"), rowIds(viewModel.uiState.value))
  }

  @Test
  fun accountChangeClearsRowsAndTheNewSessionCannotReadThem() = runTest {
    val viewModel = IncomingOrdersViewModel(orders, trip.id)
    advanceUntilIdle()
    assertEquals(listOf("newer", "older"), rowIds(viewModel.uiState.value))
    sessionUser = "someone-else"
    viewModel.refresh()
    assertEquals(IncomingOrdersUiState.Loading, viewModel.uiState.value)
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.Error(OrderError.PermissionDenied), viewModel.uiState.value)
    sessionUser = null
    viewModel.refresh()
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.Error(OrderError.NotAuthenticated), viewModel.uiState.value)
  }

  @Test
  fun lateReplyOfASupersededLoadIsDiscarded() = runTest {
    val repository = GatedOrderRepository()
    val viewModel = IncomingOrdersViewModel(repository, trip.id)
    runCurrent()
    viewModel.refresh()
    runCurrent()
    repository.gates[0].complete(RepositoryResult.Success(listOf(older)))
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.Loading, viewModel.uiState.value)
    repository.gates[1].complete(RepositoryResult.Success(listOf(newer)))
    advanceUntilIdle()
    assertEquals(listOf("newer"), rowIds(viewModel.uiState.value))
    assertEquals(listOf(trip.id, trip.id), repository.tripIds)
  }

  @Test
  fun repositoryExceptionBecomesARetryableError() = runTest {
    val throwing =
        object : OrderRepository by orders {
          override suspend fun getOrdersForTrip(tripId: String): OrderResult<List<Order>> =
              error("Unexpected failure")
        }
    val viewModel = IncomingOrdersViewModel(throwing, trip.id)
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.Error(OrderError.Unknown), viewModel.uiState.value)
  }

  @Test
  fun deferredFirstLoadWaitsForRefresh() = runTest {
    val viewModel = IncomingOrdersViewModel(orders, trip.id, loadImmediately = false)
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.Loading, viewModel.uiState.value)
    viewModel.refresh()
    advanceUntilIdle()
    assertEquals(listOf("newer", "older"), rowIds(viewModel.uiState.value))
  }

  /** Each trip query waits on its own gate and ignores cancellation, like a late network reply. */
  private inner class GatedOrderRepository : OrderRepository by orders {
    val gates = mutableListOf<CompletableDeferred<OrderResult<List<Order>>>>()
    val tripIds = mutableListOf<String>()

    override suspend fun getOrdersForTrip(tripId: String): OrderResult<List<Order>> {
      tripIds += tripId
      val gate = CompletableDeferred<OrderResult<List<Order>>>().also { gates += it }
      return withContext(NonCancellable) { gate.await() }
    }
  }

  private val profiles = PublicProfileTestRepository()

  private fun publicOrders(
      repository: OrderRepository = orders,
      currentUserId: () -> String? = { sessionUser },
      sessionChanges: Flow<String?> = emptyFlow(),
  ) =
      IncomingOrdersViewModel(
          repository,
          trip.id,
          publicProfiles = lazyOf(profiles),
          currentUserId = currentUserId,
          sessionChanges = sessionChanges,
      )

  private fun names(model: IncomingOrdersViewModel) =
      (model.uiState.value as IncomingOrdersUiState.Content).rows.map { it.requesterName }

  @Test
  fun publicNamesUseDistinctStoredRequestersAndDeduplicateRows() = runTest {
    val distinct = newer.copy(requesterId = "second")
    val repository =
        FakeOrderRepository(
            { sessionUser },
            listOf(older, distinct, older.copy(id = "copy")),
            tripRepository = trips,
        )
    profiles.read = { "Public $it" }
    val model = publicOrders(repository)
    runCurrent()
    assertEquals(setOf("requester", "second"), profiles.reads.toSet())
    assertEquals(2, profiles.reads.size)
    assertEquals(listOf("Public second", "Public requester", "Public requester"), names(model))
  }

  @Test
  fun refreshInvalidatesPreviouslyLoadedRequesterNames() = runTest {
    profiles.name = "Original"
    val model = publicOrders()
    runCurrent()
    assertEquals(listOf("Original", "Original"), names(model))
    profiles.name = "Updated"
    model.refresh()
    runCurrent()
    assertEquals(listOf("requester", "requester"), profiles.reads)
    assertEquals(listOf("Updated", "Updated"), names(model))
  }

  @Test
  fun missingAndFailedRequesterNamesPreserveOrderRows() = runTest {
    profiles.read = { error("Offline") }
    val model = publicOrders()
    runCurrent()
    assertEquals(listOf("newer", "older"), rowIds(model.uiState.value))
    assertEquals(listOf(null, null), names(model))
    profiles.read = { null }
    model.refresh()
    runCurrent()
    assertEquals(listOf(null, null), names(model))
  }

  @Test
  fun refreshDiscardsLateRequesterNameFromPreviousLoad() = runTest {
    val response = profiles.deferRead()
    val model = publicOrders()
    runCurrent()
    profiles.read = { "Current" }
    model.refresh()
    runCurrent()
    response.complete("Stale")
    runCurrent()
    assertEquals(listOf("Current", "Current"), names(model))
  }

  @Test
  fun sessionChangeClearsRowsAndRejectsLateRequesterName() = runTest {
    val user = MutableStateFlow<String?>(sessionUser)
    val response = profiles.deferRead()
    val model = publicOrders(currentUserId = { user.value }, sessionChanges = user)
    runCurrent()
    user.value = "other"
    runCurrent()
    response.complete("Stale")
    runCurrent()
    assertEquals(IncomingOrdersUiState.Error(OrderError.PermissionDenied), model.uiState.value)
    model.refresh()
    runCurrent()
    assertEquals(1, profiles.reads.size)
  }

  @Test
  fun sessionSnapshotChangeDuringOrderFetchCannotPublishRowsOrStartNameQueries() = runTest {
    val repository =
        object : OrderRepository by orders {
          override suspend fun getOrdersForTrip(tripId: String): OrderResult<List<Order>> {
            sessionUser = null
            return RepositoryResult.Success(listOf(newer))
          }
        }
    val model = publicOrders(repository)
    runCurrent()
    assertEquals(IncomingOrdersUiState.Loading, model.uiState.value)
    assertEquals(emptyList<String>(), profiles.reads)
    model.refresh()
    assertEquals(IncomingOrdersUiState.Error(OrderError.PermissionDenied), model.uiState.value)
  }

  @Test
  fun requesterReplyAfterSnapshotSessionEndsCannotExposeName() = runTest {
    profiles.read = {
      sessionUser = null
      "Stale"
    }
    val model = publicOrders()
    runCurrent()
    assertEquals(listOf(null, null), names(model))
    model.refresh()
    assertEquals(IncomingOrdersUiState.Error(OrderError.PermissionDenied), model.uiState.value)
  }
}
