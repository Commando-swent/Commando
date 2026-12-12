package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Remote order updates and listener lifetime (#667).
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrderDetailsSynchronizationTest {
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
  private var order =
      Order(
          "order",
          trip.id,
          "requester",
          listOf(OrderItem("apple", "Apple", 100, 1)),
          25,
          OrderStatus.PENDING,
          now,
      )
  private var uid: String? = "requester"
  private val session = MutableStateFlow(uid)
  private val updates = MutableStateFlow<OrderResult<Order>?>(RepositoryResult.Success(order))
  private var failRead = false
  private var failObservation = false
  private var observers = 0
  private val trips = FakeTripRepository("owner", { now }, listOf(trip))
  private val repository =
      object :
          OrderRepository by FakeOrderRepository({ uid }, listOf(order), tripRepository = trips) {
        override suspend fun getOrderById(orderId: String): OrderResult<Order> {
          if (failRead) {
            failRead = false
            return RepositoryResult.Error(OrderError.Unknown)
          }
          return RepositoryResult.Success(order)
        }

        override fun observeOrder(orderId: String) = flow {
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

  private fun model() = OrderDetailsViewModel(order.id, repository, trips, { uid }, session)

  private fun shown(vm: OrderDetailsViewModel) =
      (vm.uiState.value as OrderDetailsUiState.Content).order.status

  @Test
  fun remoteDecisionsUpdateWithoutRetryOrReopening() = runTest {
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    assertEquals(OrderStatus.PENDING, shown(vm))
    for (status in listOf(OrderStatus.ACCEPTED, OrderStatus.REJECTED, OrderStatus.CANCELLED)) {
      order = order.copy(status = status)
      updates.value = RepositoryResult.Success(order)
      runCurrent()
      assertEquals(status, shown(vm))
    }
    observer.cancelAndJoin()
    assertEquals(0, observers)
    vm.viewModelScope.cancel()
  }

  @Test
  fun leavingDisposesListenerAndReturningReadsLatestOrder() = runTest {
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    observer.cancelAndJoin()
    assertEquals(0, observers)
    order = order.copy(status = OrderStatus.CANCELLED)
    updates.value = RepositoryResult.Success(order)
    runCurrent()
    assertEquals(OrderStatus.PENDING, shown(vm))
    val resumed = vm.observeOrderUpdates()
    runCurrent()
    assertEquals(OrderStatus.CANCELLED, shown(vm))
    resumed.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun oldAccountCannotPublishAfterSessionChanges() = runTest {
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    uid = "other"
    updates.value = RepositoryResult.Error(OrderError.NotFound)
    runCurrent()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    session.value = uid
    runCurrent()
    order = order.copy(status = OrderStatus.ACCEPTED)
    updates.value = RepositoryResult.Success(order)
    runCurrent()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    assertEquals(0, observers)
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun retryRestartsFailedSubscriptionAndLaterRemoteChangesStillArrive() = runTest {
    failObservation = true
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    assertEquals(0, observers)
    vm.retry()
    runCurrent()
    assertEquals(1, observers)
    order = order.copy(status = OrderStatus.ACCEPTED)
    updates.value = RepositoryResult.Success(order)
    runCurrent()
    assertEquals(OrderStatus.ACCEPTED, shown(vm))
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun deniedObservationHidesPreviouslyVisibleOrder() = runTest {
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    updates.value = null
    runCurrent()
    assertEquals(OrderDetailsUiState.OfflineUnavailable, vm.uiState.value)
    updates.value = RepositoryResult.Error(OrderError.NotFound)
    runCurrent()
    assertEquals(OrderDetailsUiState.NotFound, vm.uiState.value)
    updates.value = RepositoryResult.Error(OrderError.PermissionDenied)
    runCurrent()
    assertEquals(
        OrderDetailsUiState.Error.OrderFailure(OrderError.PermissionDenied),
        vm.uiState.value,
    )
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun confirmedEventRecoversAnInitialReadFailureWithoutManualRetry() = runTest {
    failRead = true
    val vm = model()
    runCurrent()
    assertTrue(vm.uiState.value is OrderDetailsUiState.Error)
    val observer = vm.observeOrderUpdates()
    runCurrent()
    assertEquals(OrderStatus.PENDING, shown(vm))
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }
}
