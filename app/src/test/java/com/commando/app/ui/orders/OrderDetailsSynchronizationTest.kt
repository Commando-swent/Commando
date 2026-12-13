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
  private val cancellation = CompletableDeferred<OrderResult<Order>>()
  private var pendingRead: CompletableDeferred<Order>? = null
  private var readError: OrderError = OrderError.Unknown
  private var failRead = false
  private var failObservation = false
  private var observers = 0
  private var createdObservers = 0
  private val trips = FakeTripRepository("owner", { now }, listOf(trip))
  private val repository =
      object :
          OrderRepository by FakeOrderRepository({ uid }, listOf(order), tripRepository = trips) {
        override suspend fun getOrderById(orderId: String): OrderResult<Order> {
          if (failRead) {
            failRead = false
            return RepositoryResult.Error(readError)
          }
          return RepositoryResult.Success(pendingRead?.await() ?: order)
        }

        override suspend fun cancelOrder(orderId: String) = cancellation.await()

        override fun observeOrder(orderId: String) = flow {
          observers++
          createdObservers++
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

  @Test
  fun confirmedRemoteUpdateSurvivesFailingOrderRead() = runTest {
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    failRead = true
    order = order.copy(status = OrderStatus.REJECTED)
    updates.value = RepositoryResult.Success(order)
    runCurrent()
    assertEquals(OrderStatus.REJECTED, shown(vm))
    assertTrue(failRead) // The confirmed document must not require a second point read.
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun confirmedRemoteUpdateSurvivesFailingTripRead() = runTest {
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    trips.forcedError = com.commando.app.data.repository.trips.TripError.NetworkError
    order = order.copy(status = OrderStatus.CANCELLED)
    updates.value = RepositoryResult.Success(order)
    runCurrent()
    assertEquals(OrderStatus.CANCELLED, shown(vm))
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun reconnectCreatesOneReplacementSubscription() = runTest {
    val online = MutableStateFlow(true)
    val vm = OrderDetailsViewModel(order.id, repository, trips, { uid }, session, online = online)
    val observer = vm.observeOrderUpdates()
    runCurrent()
    assertEquals(1, createdObservers)
    online.value = false
    runCurrent()
    assertEquals(0, observers)
    online.value = true
    runCurrent()
    assertEquals(1, observers)
    assertEquals(2, createdObservers)
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun initialSnapshotCannotOverwriteANewerCompletedRead() = runTest {
    pendingRead = CompletableDeferred()
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    order = order.copy(status = OrderStatus.ACCEPTED)
    pendingRead!!.complete(order)
    runCurrent()
    assertEquals(OrderStatus.ACCEPTED, shown(vm))
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun deferredSnapshotCannotRollbackNewerReadWhenRefreshFails() = runTest {
    pendingRead = CompletableDeferred()
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    order = order.copy(status = OrderStatus.ACCEPTED)
    failRead = true
    pendingRead!!.complete(order)
    runCurrent()
    assertEquals(OrderStatus.ACCEPTED, shown(vm))
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun observedDeadlineChangesRecalculateExpiredAndFutureStates() = runTest {
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    for (expired in listOf(false, true)) {
      order = order.copy(paymentDueAt = Instant.now().plusSeconds(if (expired) -3600 else 3600))
      updates.value = RepositoryResult.Success(order)
      runCurrent()
      assertEquals(expired, (vm.uiState.value as OrderDetailsUiState.Content).deadlinePassed)
    }
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun confirmedFeedRestoresLiveDetailsAfterCachedOfflineState() = runTest {
    val online = MutableStateFlow(true)
    val cache = com.commando.app.data.cache.SessionCache { uid }
    val vm =
        OrderDetailsViewModel(
            order.id,
            repository,
            trips,
            { uid },
            session,
            cache = cache,
            online = online,
        )
    val observer = vm.observeOrderUpdates()
    runCurrent()
    online.value = false
    runCurrent()
    assertFalse((vm.uiState.value as OrderDetailsUiState.Content).live)
    failRead = true
    online.value = true
    runCurrent()
    assertTrue((vm.uiState.value as OrderDetailsUiState.Content).live)
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun deferredRefreshNetworkFailureKeepsNewerConfirmation() = runTest {
    pendingRead = CompletableDeferred()
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    order = order.copy(status = OrderStatus.ACCEPTED)
    readError = OrderError.NetworkError
    failRead = true
    pendingRead!!.complete(order)
    runCurrent()
    assertEquals(OrderStatus.ACCEPTED, shown(vm))
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun deferredTripNetworkFailureKeepsNewerConfirmation() =
      assertDeferredTripFailure(com.commando.app.data.repository.trips.TripError.NetworkError)

  @Test
  fun deferredTripUnknownFailureKeepsNewerConfirmation() =
      assertDeferredTripFailure(com.commando.app.data.repository.trips.TripError.Unknown)

  private fun assertDeferredTripFailure(error: com.commando.app.data.repository.trips.TripError) =
      runTest {
        var reads = 0
        val tripReads =
            object : com.commando.app.data.repository.trips.TripRepository by trips {
              override suspend fun getTripById(
                  tripId: String
              ): com.commando.app.data.repository.trips.TripResult<Trip> =
                  if (reads++ == 0) RepositoryResult.Success(trip)
                  else RepositoryResult.Error(error)
            }
        pendingRead = CompletableDeferred()
        val vm = OrderDetailsViewModel(order.id, repository, tripReads, { uid }, session)
        val observer = vm.observeOrderUpdates()
        runCurrent()
        order = order.copy(status = OrderStatus.ACCEPTED)
        pendingRead!!.complete(order)
        runCurrent()
        assertEquals(OrderStatus.ACCEPTED, shown(vm))
        assertEquals(2, reads)
        observer.cancelAndJoin()
        vm.viewModelScope.cancel()
      }

  @Test
  fun snapshotDuringCancellationCannotOverwriteTheCommittedDecision() = runTest {
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    vm.cancel()
    runCurrent()
    assertTrue((vm.uiState.value as OrderDetailsUiState.Content).isSaving)
    updates.value = RepositoryResult.Success(order.copy(status = OrderStatus.REJECTED))
    runCurrent()
    assertTrue((vm.uiState.value as OrderDetailsUiState.Content).isSaving)
    order = order.copy(status = OrderStatus.CANCELLED)
    cancellation.complete(RepositoryResult.Success(order))
    runCurrent()
    assertEquals(OrderStatus.CANCELLED, shown(vm))
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun rejectedObservationSurvivesOlderPendingReadAndFailedReconciliation() = runTest {
    pendingRead = CompletableDeferred()
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    updates.value = RepositoryResult.Success(order.copy(status = OrderStatus.REJECTED))
    runCurrent()
    failRead = true
    pendingRead!!.complete(order)
    runCurrent()
    assertEquals(OrderStatus.REJECTED, shown(vm))
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }

  @Test
  fun reconciliationPermissionFailureDoesNotRestoreEitherConfirmation() = runTest {
    pendingRead = CompletableDeferred()
    val vm = model()
    val observer = vm.observeOrderUpdates()
    runCurrent()
    updates.value = RepositoryResult.Success(order.copy(status = OrderStatus.REJECTED))
    runCurrent()
    readError = OrderError.PermissionDenied
    failRead = true
    pendingRead!!.complete(order)
    runCurrent()
    assertEquals(
        OrderDetailsUiState.Error.OrderFailure(OrderError.PermissionDenied),
        vm.uiState.value,
    )
    observer.cancelAndJoin()
    vm.viewModelScope.cancel()
  }
}
