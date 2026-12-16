package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Visible incoming-order subscriptions (#669).
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.*
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.*
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IncomingOrdersSynchronizationTest {
  private val now = Instant.parse("2030-01-01T00:00:00Z")
  private val trip =
      Trip(
          "trip",
          "owner",
          Location("Migros", 0.0, 0.0),
          now.plusSeconds(3600),
          Location("EPFL", 0.0, 0.0),
          TripStatus.PUBLISHED,
          now,
          now,
      )
  private val order =
      Order(
          "order",
          trip.id,
          "requester",
          listOf(OrderItem("apple", "Apple", 100, 1)),
          25,
          OrderStatus.PENDING,
          now,
      )
  private var uid: String? = "owner"
  private val session = MutableStateFlow(uid)
  private var rows = emptyList<Order>()
  private val updates = MutableStateFlow<OrderResult<List<Order>>?>(RepositoryResult.Success(rows))
  private var observers = 0
  private var failRead = false
  private var failObservation = false
  private val trips = FakeTripRepository("owner", { now }, listOf(trip))
  private val repository =
      object : OrderRepository by FakeOrderRepository({ uid }, tripRepository = trips) {
        override suspend fun getOrdersForTrip(tripId: String): OrderResult<List<Order>> {
          if (failRead) {
            failRead = false
            return RepositoryResult.Error(OrderError.Unknown)
          }
          return RepositoryResult.Success(rows)
        }

        override fun observeOrdersForTrip(tripId: String) = flow {
          observers++
          try {
            if (failObservation) {
              failObservation = false
              throw java.io.IOException("offline")
            }
            emitAll(updates)
          } finally {
            observers--
          }
        }
      }

  @Before
  fun setup() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun teardown() {
    Dispatchers.resetMain()
  }

  private fun model(loadImmediately: Boolean = true) =
      IncomingOrdersViewModel(
          repository,
          trip.id,
          loadImmediately = loadImmediately,
          currentUserId = { uid },
          sessionChanges = session,
      )

  private fun shown(vm: IncomingOrdersViewModel) =
      (vm.uiState.value as IncomingOrdersUiState.Content).rows.map { it.order }

  @Test
  fun newOrdersAndRemoteCancellationReplaceRowsWithoutDuplicates() = runTest {
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    assertEquals(IncomingOrdersUiState.Empty, vm.uiState.value)
    rows = listOf(order)
    updates.value = RepositoryResult.Success(rows)
    runCurrent()
    assertEquals(rows, shown(vm))
    updates.value = RepositoryResult.Success(rows.toList())
    runCurrent()
    assertEquals(1, shown(vm).size)
    rows = listOf(order.copy(status = OrderStatus.CANCELLED))
    updates.value = RepositoryResult.Success(rows)
    runCurrent()
    assertEquals(rows, shown(vm))
    observer.cancelAndJoin()
    assertEquals(0, observers)
    vm.viewModelScope.cancel()
  }

  @Test
  fun accountChangeDisposesObservationAndHidesOldRows() = runTest {
    rows = listOf(order)
    updates.value = RepositoryResult.Success(rows)
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    uid = "other-owner"
    session.value = uid
    runCurrent()
    assertEquals(0, observers)
    updates.value = RepositoryResult.Success(emptyList())
    runCurrent()
    assertEquals(IncomingOrdersUiState.Error(OrderError.PermissionDenied), vm.uiState.value)
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun refreshRestartsFailedObservationAndLaterOrdersArrive() = runTest {
    failObservation = true
    val vm = model(false)
    val observer = vm.observeOrderUpdates()
    runCurrent()
    assertEquals(0, observers)
    vm.refresh()
    runCurrent()
    assertEquals(1, observers)
    rows = listOf(order)
    updates.value = RepositoryResult.Success(rows)
    runCurrent()
    assertEquals(rows, shown(vm))
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun leavingStopsUpdatesUntilResuming() = runTest {
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    observer.cancelAndJoin()
    assertEquals(0, observers)
    rows = listOf(order)
    updates.value = RepositoryResult.Success(rows)
    runCurrent()
    assertEquals(IncomingOrdersUiState.Empty, vm.uiState.value)
    val resumed = vm.observeOrderUpdates()
    runCurrent()
    assertEquals(rows, shown(vm))
    resumed.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun quietAccountChangeNeverPublishesOldAccountEvents() = runTest {
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    uid = "other"
    updates.value = RepositoryResult.Error(OrderError.NotFound)
    runCurrent()
    assertEquals(IncomingOrdersUiState.Error(OrderError.PermissionDenied), vm.uiState.value)
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun confirmedEventRecoversAnInitialReadFailureWithoutManualRetry() = runTest {
    failRead = true
    val vm = model()
    runCurrent()
    assertTrue(vm.uiState.value is IncomingOrdersUiState.Error)
    val observer = vm.observeOrderUpdates()
    runCurrent()
    assertEquals(IncomingOrdersUiState.Empty, vm.uiState.value)
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }
}
