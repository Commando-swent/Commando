package com.commando.app.ui.orders

// AI assistance: OpenAI Codex; trip-owner query tests (#147), Commando cancellation (#401, #402):
// Claude Code.
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.catalogue.ProductRepository
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.confirmedPayment
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.ratings.RatingError
import com.commando.app.data.repository.ratings.RatingRepository
import com.commando.app.data.repository.ratings.RatingResult
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.Location
import com.commando.app.model.NewRating
import com.commando.app.model.NewTrip
import com.commando.app.model.Order
import com.commando.app.model.OrderDecision
import com.commando.app.model.OrderDraft
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.PaymentMethod
import com.commando.app.model.Product
import com.commando.app.model.Rating
import com.commando.app.model.RatingSummary
import com.commando.app.model.ReliabilitySummary
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.model.TripTransition
import com.commando.app.ui.catalogue.StubProductRepository
import java.io.IOException
import java.time.Instant
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrderDetailsViewModelTest {
  private val now = Instant.parse("2026-10-13T12:00:00Z")
  private val trip =
      Trip(
          id = " trip/opaque ?#%+ ID ",
          ownerId = "commando",
          store = Location("Migros", 46.52, 6.63),
          scheduledAt = now.minusSeconds(60),
          handoffLocation = Location("EPFL", 46.51, 6.57),
          status = TripStatus.COMPLETED,
          createdAt = now.minusSeconds(3600),
          updatedAt = now,
      )
  private val order =
      Order(
          id = " order/opaque ?#%+ ID ",
          tripId = trip.id,
          requesterId = "requester",
          items =
              listOf(
                  OrderItem("apple", "Stored apples", 151, 2),
                  OrderItem("milk", "Milk", 190, 1),
              ),
          commissionCents = 203,
          status = OrderStatus.PENDING,
          createdAt = now.minusSeconds(120),
      )
  private val orders = RecordingOrders()
  private val trips = RecordingTrips()

  @Test
  fun itemPhotosReuseLoadedProductsAndRetryMissingOnes() = runTest {
    val apple = Product("apple", "migros", "Apple", 151, "https://example.org/apple.jpg")
    val milk = Product("milk", "migros", "Milk", 190, "https://example.org/milk.jpg")
    val catalogue = StubProductRepository(RepositoryResult.Success(listOf(apple)))
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders,
            trips,
            { order.requesterId },
            productRepository = lazyOf(catalogue),
        )
    advanceUntilIdle()
    vm.loadItemPhotos()
    advanceUntilIdle()
    assertEquals(mapOf(apple.id to apple), vm.productPhotos.value)

    catalogue.result = RepositoryResult.Success(listOf(apple, milk))
    vm.loadItemPhotos()
    advanceUntilIdle()
    vm.loadItemPhotos()
    advanceUntilIdle()
    assertEquals(listOf(listOf("apple", "milk"), listOf("milk")), catalogue.orderProductRequests)
    assertEquals(mapOf(apple.id to apple, milk.id to milk), vm.productPhotos.value)
  }

  @Test
  fun itemPhotoRequestsWaitForConnectivityAndShareAnInFlightLookup() = runTest {
    val online = MutableStateFlow(false)
    val gate = CompletableDeferred<List<Product>>()
    var reads = 0
    val catalog =
        object : ProductRepository by StubProductRepository() {
          override suspend fun getOrderProducts(productIds: List<String>): List<Product> {
            reads++
            return gate.await()
          }
        }
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders,
            trips,
            { order.requesterId },
            online = online,
            productRepository = lazyOf(catalog),
        )
    vm.loadItemPhotos()
    runCurrent()
    assertEquals(0, reads)
    online.value = true
    advanceUntilIdle()
    vm.loadItemPhotos()
    vm.loadItemPhotos()
    runCurrent()
    assertEquals(1, reads)
    gate.complete(listOf(Product("unrelated", "migros", "Other", 100)))
    advanceUntilIdle()
    assertTrue(vm.productPhotos.value.isEmpty())
  }

  @Test
  fun photoReadsCanRetryAndTheSessionDropsTheirCacheOnSignOut() = runTest {
    val account = MutableStateFlow<String?>(order.requesterId)
    val photo = Product("apple", "migros", "Apple", 151, "https://example.org/apple.jpg")
    var fail = true
    val catalog =
        object : ProductRepository by StubProductRepository() {
          override suspend fun getOrderProducts(productIds: List<String>): List<Product> {
            if (fail) error("Catalogue unavailable")
            return listOf(photo)
          }
        }
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders,
            trips,
            { account.value },
            account,
            productRepository = lazyOf(catalog),
        )
    advanceUntilIdle()
    vm.loadItemPhotos()
    advanceUntilIdle()
    assertTrue(vm.productPhotos.value.isEmpty())
    fail = false
    vm.loadItemPhotos()
    advanceUntilIdle()
    assertEquals(mapOf(photo.id to photo), vm.productPhotos.value)

    account.value = null
    advanceUntilIdle()
    assertTrue(vm.productPhotos.value.isEmpty())
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun inFlightPhotoReadCancelsOnSignOut() = runTest {
    val account = MutableStateFlow<String?>(order.requesterId)
    val started = CompletableDeferred<Unit>()
    val gate = CompletableDeferred<List<Product>>()
    val catalog =
        object : ProductRepository by StubProductRepository() {
          override suspend fun getOrderProducts(productIds: List<String>): List<Product> {
            started.complete(Unit)
            return gate.await()
          }
        }
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders,
            trips,
            { account.value },
            account,
            productRepository = lazyOf(catalog),
        )
    vm.loadItemPhotos()
    runCurrent()
    vm.loadItemPhotos()
    started.await()
    account.value = null
    runCurrent()
    gate.complete(listOf(Product("apple", "migros", "Apple", 151)))
    advanceUntilIdle()
    vm.loadItemPhotos()
    assertTrue(vm.productPhotos.value.isEmpty())
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun replacedDeadlineCancelsStaleTimer() = runTest {
    val state = kotlinx.coroutines.flow.MutableStateFlow<Instant?>(Instant.EPOCH.plusMillis(100))
    val reached = mutableListOf<Instant?>()
    val timer = launch {
      state.onDeadline({ Instant.EPOCH.plusMillis(testScheduler.currentTime) }, { it }) {
        reached += it
        null
      }
    }
    runCurrent()
    state.value = Instant.EPOCH.plusMillis(200)
    runCurrent()
    testScheduler.advanceTimeBy(100)
    runCurrent()
    assertTrue(reached.isEmpty())
    testScheduler.advanceTimeBy(100)
    runCurrent()
    assertEquals(listOf(Instant.EPOCH.plusMillis(200)), reached)
    timer.cancel()
  }

  private fun TestScope.deadlineViewModel(stored: Order): OrderDetailsViewModel {
    orders.lookup = { RepositoryResult.Success(stored) }
    return OrderDetailsViewModel(
        stored.id,
        orders,
        trips,
        { trip.ownerId },
        now = { now.plusMillis(testScheduler.currentTime) },
    )
  }

  // Capture before the deadline coroutine can correct an incorrectly initialized snapshot.
  private suspend fun TestScope.firstContent(
      vm: OrderDetailsViewModel
  ): OrderDetailsUiState.Content {
    val first =
        backgroundScope.async(UnconfinedTestDispatcher(testScheduler)) {
          vm.uiState.first { it is OrderDetailsUiState.Content } as OrderDetailsUiState.Content
        }
    runCurrent()
    return first.await()
  }

  private fun OrderDetailsViewModel.content() = uiState.value as OrderDetailsUiState.Content

  @Test
  fun initialDeadlineBeforeCutoffUsesInjectedTime() = runTest {
    val vm = deadlineViewModel(accepted.copy(paymentDueAt = now.plusMillis(100)))
    assertFalse(firstContent(vm).deadlinePassed)
    vm.viewModelScope.cancel()
  }

  @Test
  fun initialDeadlineAtCutoffIsElapsed() = runTest {
    val vm = deadlineViewModel(accepted.copy(paymentDueAt = now))
    assertTrue(firstContent(vm).deadlinePassed)
    vm.viewModelScope.cancel()
  }

  @Test
  fun initialDeadlineAfterCutoffIsElapsed() = runTest {
    val vm = deadlineViewModel(accepted.copy(paymentDueAt = now.minusMillis(1)))
    assertTrue(firstContent(vm).deadlinePassed)
    vm.viewModelScope.cancel()
  }

  @Test
  fun deadlineWaitPublishesExactlyAtTheInjectedCutoff() = runTest {
    val vm = deadlineViewModel(accepted.copy(paymentDueAt = now.plusMillis(100)))
    runCurrent()
    testScheduler.advanceTimeBy(99)
    runCurrent()
    assertFalse(vm.content().deadlinePassed)
    testScheduler.advanceTimeBy(1)
    runCurrent()
    assertTrue(vm.content().deadlinePassed)
    vm.viewModelScope.cancel()
  }

  @Test
  fun refreshingAfterCutoffKeepsDeadlineElapsed() = runTest {
    val vm = deadlineViewModel(accepted.copy(paymentDueAt = now.plusMillis(100)))
    runCurrent()
    testScheduler.advanceTimeBy(101)
    runCurrent()
    vm.retry()
    assertTrue(firstContent(vm).deadlinePassed)
    vm.viewModelScope.cancel()
  }

  @Test
  fun refreshedDeadlineCancelsThePreviousWait() = runTest {
    val vm = deadlineViewModel(accepted.copy(paymentDueAt = now.plusMillis(100)))
    runCurrent()
    orders.lookup = { RepositoryResult.Success(accepted.copy(paymentDueAt = now.plusMillis(200))) }
    vm.retry()
    runCurrent()
    testScheduler.advanceTimeBy(100)
    runCurrent()
    assertFalse(vm.content().deadlinePassed)
    testScheduler.advanceTimeBy(100)
    runCurrent()
    assertTrue(vm.content().deadlinePassed)
    vm.viewModelScope.cancel()
  }

  @Test
  fun removingDeadlineCancelsThePreviousWait() = runTest {
    val vm = deadlineViewModel(accepted.copy(paymentDueAt = now.plusMillis(100)))
    runCurrent()
    orders.lookup = { RepositoryResult.Success(accepted.copy(paymentDueAt = null)) }
    vm.retry()
    runCurrent()
    testScheduler.advanceTimeBy(100)
    runCurrent()
    assertFalse(vm.content().deadlinePassed)
    assertNull(vm.content().order.paymentDueAt)
    vm.viewModelScope.cancel()
  }

  @Test
  fun historicalOrderWithoutDeadlineStaysUndated() = runTest {
    val vm = deadlineViewModel(accepted.copy(paymentDueAt = null))
    advanceUntilIdle()
    assertFalse(vm.content().deadlinePassed)
    vm.viewModelScope.cancel()
  }

  @Test
  fun cachedDeadlineUsesInjectedTime() = runTest {
    val cache = com.commando.app.data.cache.SessionCache { trip.ownerId }
    cache.put(
        orderDetailsKey(order.id),
        accepted.copy(paymentDueAt = now.plusMillis(100)) to trip,
        now,
    )
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders,
            trips,
            { trip.ownerId },
            cache = cache,
            online = kotlinx.coroutines.flow.MutableStateFlow(false),
            now = { now.plusMillis(testScheduler.currentTime) },
        )
    runCurrent()
    assertFalse(vm.content().live)
    assertFalse(vm.content().deadlinePassed)
    vm.viewModelScope.cancel()
  }

  @Test
  fun successfulDecisionRecomputesDeadlineForPersistedOrder() = runTest {
    val vm = deadlineViewModel(order.copy(paymentDueAt = now.minusMillis(1)))
    runCurrent()
    orders.decision = {
      RepositoryResult.Success(accepted.copy(paymentDueAt = now.plusMillis(100)))
    }
    vm.decide(OrderDecision.ACCEPT)
    runCurrent()
    assertFalse(vm.content().deadlinePassed)
    assertEquals(OrderMutationState.Saved, vm.content().mutation)
    vm.viewModelScope.cancel()
  }

  @Test
  fun staleDecisionRecomputesDeadlineForPersistedOrder() = runTest {
    val vm = deadlineViewModel(order.copy(paymentDueAt = now.minusMillis(1)))
    runCurrent()
    orders.decision = {
      RepositoryResult.Error(
          OrderError.AlreadyDecided(accepted.copy(paymentDueAt = now.plusMillis(100)))
      )
    }
    vm.decide(OrderDecision.ACCEPT)
    runCurrent()
    assertFalse(vm.content().deadlinePassed)
    assertTrue(vm.content().mutation is OrderMutationState.Failed)
    vm.viewModelScope.cancel()
  }

  @Test
  fun scopeCancellationStopsDeadlineUpdates() = runTest {
    val vm = deadlineViewModel(accepted.copy(paymentDueAt = now.plusMillis(100)))
    runCurrent()
    vm.viewModelScope.cancel()
    testScheduler.advanceTimeBy(100)
    runCurrent()
    assertFalse(vm.content().deadlinePassed)
  }

  @Test
  fun sessionEndCannotBeOverwrittenByDeadlineWait() = runTest {
    val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(trip.ownerId)
    orders.lookup = { RepositoryResult.Success(accepted.copy(paymentDueAt = now.plusMillis(100))) }
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders,
            trips,
            { session.value },
            session,
            now = { now.plusMillis(testScheduler.currentTime) },
        )
    runCurrent()
    session.value = "another-account"
    runCurrent()
    testScheduler.advanceTimeBy(100)
    runCurrent()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    vm.viewModelScope.cancel()
  }

  @Test
  fun ratingSubmissionChecksSessionEvenBeforeTheNextStateUpdate() = runTest {
    var viewer = order.requesterId
    val vm = OrderDetailsViewModel(order.id, orders, trips, { viewer })
    vm.submitRating()
    assertEquals(OrderDetailsUiState.Loading, vm.uiState.value)
    advanceUntilIdle()
    assertTrue(vm.uiState.value is OrderDetailsUiState.Content)
    viewer = "other-requester"
    vm.submitRating()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
  }

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun viewModel() = OrderDetailsViewModel(order.id, orders, trips)

  @Test
  fun reconnectDuringCancellationRefreshesAfterTheServerDecision() = runTest {
    val online = kotlinx.coroutines.flow.MutableStateFlow(true)
    val gate = CompletableDeferred<OrderResult<Order>>()
    var persisted = order
    orders.lookup = { RepositoryResult.Success(persisted) }
    orders.decision = { gate.await() }
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders,
            trips,
            { order.requesterId },
            online = online,
            cache = com.commando.app.data.cache.SessionCache { order.requesterId },
        )
    advanceUntilIdle()
    vm.cancel()
    runCurrent()
    online.value = false
    advanceUntilIdle()
    vm.submitRating()
    online.value = true
    advanceUntilIdle()
    persisted = order.copy(status = OrderStatus.CANCELLED)
    gate.complete(RepositoryResult.Success(persisted))
    advanceUntilIdle()
    assertEquals(persisted, (vm.uiState.value as OrderDetailsUiState.Content).order)
    assertTrue((vm.uiState.value as OrderDetailsUiState.Content).live)
    assertEquals(1, orders.cancellations)
  }

  @Test
  fun successfulCancellationInvalidatesHistoryAndDetailsForOfflineReopening() = runTest {
    val cache = com.commando.app.data.cache.SessionCache { order.requesterId }
    val online = kotlinx.coroutines.flow.MutableStateFlow(true)
    cache.put(historyKey(order.requesterId), listOf(MyOrderRow(order, trip)))
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders,
            trips,
            { order.requesterId },
            cache = cache,
            online = online,
        )
    advanceUntilIdle()
    orders.decision = { RepositoryResult.Success(order.copy(status = OrderStatus.CANCELLED)) }
    vm.cancel()
    advanceUntilIdle()
    assertNull(cache.get(historyKey(order.requesterId)))
    online.value = false
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.OfflineUnavailable, vm.uiState.value)
  }

  @Test
  fun expiryEligibilityRequiresLiveOwnerAndDefinitiveUnpaidEvidence() {
    val due = accepted.copy(paymentDueAt = Instant.EPOCH)
    val eligible =
        OrderDetailsUiState.Content(
            due,
            trip,
            trip.ownerId,
            payment = RepositoryResult.Success(null),
        )
    assertTrue(eligible.canExpire)
    for (status in com.commando.app.model.PaymentStatus.entries) {
      val content =
          eligible.copy(
              payment = RepositoryResult.Success(OrderPaymentFixture.payment(status)),
              providerCheckout = true,
          )
      assertEquals(status == com.commando.app.model.PaymentStatus.FAILED, content.canExpire)
      assertEquals(
          status in
              listOf(
                  com.commando.app.model.PaymentStatus.PENDING,
                  com.commando.app.model.PaymentStatus.UNCERTAIN,
              ),
          content.paymentUnresolved,
      )
    }
    for (blocked in
        listOf(
            eligible.copy(live = false),
            eligible.copy(viewerId = due.requesterId),
            eligible.copy(deadlinePassed = false),
            eligible.copy(payment = null),
            eligible.copy(order = due.copy(status = OrderStatus.CANCELLED)),
        )) {
      assertFalse(blocked.canExpire)
    }
  }

  @Test
  fun elapsedDeadlineDoesNotAuthorizeExpiryWithoutPaymentEvidence() = runTest {
    val vm = deadlineViewModel(accepted.copy(paymentDueAt = now.plusMillis(100)))
    advanceUntilIdle()
    val expired = vm.uiState.value as OrderDetailsUiState.Content
    assertTrue(expired.deadlinePassed)
    vm.expireUnpaidOrder()
    advanceUntilIdle()
    assertEquals(expired, vm.uiState.value)
    vm.viewModelScope.cancel()
  }

  @Test
  fun staleStatusNeverGrantsLiveActionsForEitherParticipant() {
    for (status in OrderStatus.entries) {
      for (viewer in listOf(null, "", " ", order.requesterId, trip.ownerId)) {
        val stale =
            OrderDetailsUiState.Content(order.copy(status = status), trip, viewer, live = false)
        assertFalse(stale.canCancel || stale.canCancelAccepted || stale.canDecide)
        assertFalse(stale.canConfirmReceipt || stale.canRate || stale.canPay)
        assertFalse(stale.canEdit || stale.canTrack || stale.canMarkReadyForHandoff)
        if (viewer.isNullOrBlank()) {
          val live = stale.copy(live = true)
          assertFalse(live.canRate || live.canPay || live.canConfirmReceipt)
        }
      }
    }
  }

  @Test
  fun coldOfflineRetryAndRatingSubmitNeverStartRepositoryCalls() = runTest {
    val online = kotlinx.coroutines.flow.MutableStateFlow(false)
    val vm = OrderDetailsViewModel(order.id, orders, trips, { order.requesterId }, online = online)
    vm.retry()
    vm.submitRating()
    vm.cancel()
    advanceUntilIdle()
    assertTrue(orders.ids.isEmpty())
    assertEquals(0, orders.cancellations)
    online.value = true
    advanceUntilIdle()
    assertEquals(listOf(order.id), orders.ids)
  }

  @Test
  fun transientOrderAndTripFailuresKeepOnlyAnExistingConfirmation() = runTest {
    val cache = com.commando.app.data.cache.SessionCache { order.requesterId }
    val online = kotlinx.coroutines.flow.MutableStateFlow(true)
    fun model() =
        OrderDetailsViewModel(
            order.id,
            orders,
            trips,
            { order.requesterId },
            cache = cache,
            online = online,
        )
    val vm = model()
    advanceUntilIdle()
    orders.lookup = { RepositoryResult.Error(OrderError.Unknown) }
    vm.retry()
    advanceUntilIdle()
    val stale = vm.uiState.value as OrderDetailsUiState.Content
    assertTrue(stale.cachedAt != null)
    vm.cancel()
    vm.submitRating()
    assertEquals(0, orders.cancellations)
    orders.lookup = { RepositoryResult.Success(order) }
    for (error in listOf(TripError.NetworkError, TripError.Unknown)) {
      trips.lookup = { RepositoryResult.Error(error) }
      vm.retry()
      advanceUntilIdle()
      assertEquals(stale, vm.uiState.value)
    }
    trips.lookup = { RepositoryResult.Error(TripError.NotFound) }
    vm.retry()
    advanceUntilIdle()
    trips.lookup = { RepositoryResult.Error(TripError.NetworkError) }
    vm.retry()
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.Error.TripFailure(TripError.NetworkError), vm.uiState.value)
    online.value = false
    advanceUntilIdle()
    vm.retry()
    assertEquals(OrderDetailsUiState.OfflineUnavailable, vm.uiState.value)
    cache.close()
    trips.lookup = { RepositoryResult.Success(trip) }
    online.value = true
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun offlineDetailsReopenAtOriginalTimeAndDisappearAfterAccessIsRevoked() = runTest {
    val cache = com.commando.app.data.cache.SessionCache { order.requesterId }
    val online = kotlinx.coroutines.flow.MutableStateFlow(true)
    fun model() =
        OrderDetailsViewModel(
            order.id,
            orders,
            trips,
            { order.requesterId },
            cache = cache,
            online = online,
        )
    val first = model()
    advanceUntilIdle()
    online.value = false
    advanceUntilIdle()
    val stale = first.uiState.value as OrderDetailsUiState.Content
    assertFalse(stale.live)
    assertEquals(order, stale.order)
    assertTrue(stale.cachedAt != null)
    val reopened = model()
    assertEquals(stale, reopened.uiState.value)
    orders.lookup = { RepositoryResult.Error(OrderError.PermissionDenied) }
    online.value = true
    advanceUntilIdle()
    online.value = false
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.OfflineUnavailable, reopened.uiState.value)
  }

  @Test
  fun losingConnectivityBlocksCancellationUntilServerRevalidation() = runTest {
    val online = kotlinx.coroutines.flow.MutableStateFlow(true)
    val vm = OrderDetailsViewModel(order.id, orders, trips, { order.requesterId }, online = online)
    advanceUntilIdle()
    assertTrue((vm.uiState.value as OrderDetailsUiState.Content).canCancel)
    online.value = false
    vm.cancel()
    advanceUntilIdle()
    assertEquals(0, orders.cancellations)
    online.value = true
    val response = CompletableDeferred<OrderResult<Order>>()
    orders.lookup = { response.await() }
    runCurrent()
    vm.cancel()
    assertEquals(0, orders.cancellations)
    response.complete(RepositoryResult.Success(order))
    advanceUntilIdle()
    assertTrue((vm.uiState.value as OrderDetailsUiState.Content).canCancel)
  }

  @Test
  fun cancellationKeepsConfirmedContentWhileSavingThenDisplaysPersistedSuccess() = runTest {
    val gate = CompletableDeferred<OrderResult<Order>>()
    orders.decision = { gate.await() }
    val vm = OrderDetailsViewModel(order.id, orders, trips, { order.requesterId })
    advanceUntilIdle()
    val initial = vm.uiState.value as OrderDetailsUiState.Content
    assertTrue(initial.canCancel)
    vm.cancel()
    runCurrent()
    val saving = vm.uiState.value as OrderDetailsUiState.Content
    assertEquals(order, saving.order)
    assertEquals(OrderMutationState.Saving, saving.mutation)
    assertTrue(saving.isSaving)
    val persisted = order.copy(status = OrderStatus.CANCELLED)
    gate.complete(RepositoryResult.Success(persisted))
    advanceUntilIdle()
    val saved = vm.uiState.value as OrderDetailsUiState.Content
    assertEquals(persisted, saved.order)
    assertEquals(initial.trip, saved.trip)
    assertEquals(OrderMutationState.Saved, saved.mutation)
    assertTrue(!saved.canCancel && !saved.isSaving)
    vm.cancel()
    advanceUntilIdle()
    assertEquals(1, orders.cancellations)
    assertEquals(listOf(order.id), orders.ids)
  }

  @Test
  fun cancellationFailurePreservesPendingOrderAndAnotherCancelRetriesSuccessfully() = runTest {
    for (throws in listOf(false, true)) {
      orders.cancellations = 0
      orders.decision = {
        if (throws) throw IllegalStateException("offline")
        RepositoryResult.Error(OrderError.Unknown)
      }
      val vm = OrderDetailsViewModel(order.id, orders, trips, { order.requesterId })
      advanceUntilIdle()
      vm.cancel()
      advanceUntilIdle()
      val failed = vm.uiState.value as OrderDetailsUiState.Content
      assertEquals(order, failed.order)
      assertEquals(OrderMutationState.Failed(OrderError.Unknown), failed.mutation)
      assertTrue(failed.canCancel && !failed.isSaving)
      val persisted = order.copy(status = OrderStatus.CANCELLED)
      orders.decision = { RepositoryResult.Success(persisted) }
      vm.cancel()
      advanceUntilIdle()
      val recovered = vm.uiState.value as OrderDetailsUiState.Content
      assertEquals(persisted, recovered.order)
      assertEquals(OrderMutationState.Saved, recovered.mutation)
      assertTrue(!recovered.canCancel && !recovered.isSaving)
      assertEquals(2, orders.cancellations)
    }
  }

  private val accepted = order.copy(status = OrderStatus.ACCEPTED)

  /** Loads [shown] for [viewer] and returns its ViewModel once idle. */
  private fun TestScope.loaded(shown: Order, viewer: String): OrderDetailsViewModel {
    orders.lookup = { RepositoryResult.Success(shown) }
    return OrderDetailsViewModel(order.id, orders, trips, { viewer }).also { advanceUntilIdle() }
  }

  @Test
  fun ownerCancelsAnAcceptedOrderThroughTheCommandoOperation() = runTest {
    val cancelled = accepted.copy(status = OrderStatus.CANCELLED)
    orders.decision = { RepositoryResult.Success(cancelled) }
    val vm = loaded(accepted, trip.ownerId)
    val initial = vm.uiState.value as OrderDetailsUiState.Content
    assertTrue(initial.canCancelAccepted && !initial.canCancel)
    vm.cancel()
    advanceUntilIdle()
    val saved = vm.uiState.value as OrderDetailsUiState.Content
    assertEquals(cancelled, saved.order)
    assertEquals(OrderMutationState.Saved, saved.mutation)
    assertFalse(saved.canCancelAccepted)
    assertEquals(1 to 0, orders.acceptedCancellations to orders.cancellations)
  }

  @Test
  fun ownerCancellationKeepsTheOrderOnFailureAndShowsAPersistedConflict() = runTest {
    orders.decision = { throw IllegalStateException("offline") }
    val vm = loaded(accepted, trip.ownerId)
    vm.cancel()
    advanceUntilIdle()
    val failed = vm.uiState.value as OrderDetailsUiState.Content
    assertEquals(OrderMutationState.Failed(OrderError.Unknown), failed.mutation)
    assertTrue(failed.order == accepted && failed.canCancelAccepted)
    val ready = accepted.copy(status = OrderStatus.READY_FOR_HANDOFF)
    orders.decision = { RepositoryResult.Error(OrderError.AlreadyDecided(ready)) }
    vm.cancel()
    advanceUntilIdle()
    val conflict = vm.uiState.value as OrderDetailsUiState.Content
    assertTrue(conflict.order == ready && !conflict.canCancelAccepted)
  }

  @Test
  fun onlyTheTripOwnerMayCancelAnAcceptedOrder() = runTest {
    val requesterView = loaded(accepted, accepted.requesterId)
    assertFalse((requesterView.uiState.value as OrderDetailsUiState.Content).canCancelAccepted)
    requesterView.cancel()
    val ready = loaded(accepted.copy(status = OrderStatus.READY_FOR_HANDOFF), trip.ownerId)
    assertFalse((ready.uiState.value as OrderDetailsUiState.Content).canCancelAccepted)
    ready.cancel()
    advanceUntilIdle()
    assertEquals(0 to 0, orders.acceptedCancellations to orders.cancellations)
  }

  @Test
  fun accountChangeDuringOwnerCancellationDiscardsTheLateResult() = runTest {
    val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(trip.ownerId)
    val gate = CompletableDeferred<OrderResult<Order>>()
    orders.lookup = { RepositoryResult.Success(accepted) }
    orders.decision = { gate.await() }
    val vm = OrderDetailsViewModel(order.id, orders, trips, { session.value }, session)
    advanceUntilIdle()
    vm.cancel()
    runCurrent()
    session.value = "another-commando"
    runCurrent()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    gate.complete(RepositoryResult.Success(accepted.copy(status = OrderStatus.CANCELLED)))
    advanceUntilIdle()
    vm.cancel()
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    assertEquals(1, orders.acceptedCancellations)
    vm.viewModelScope.cancel()
  }

  @Test
  fun accountChangeDuringCancellationDiscardsLateSuccessAndPreventsRetry() = runTest {
    val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(order.requesterId)
    val gate = CompletableDeferred<OrderResult<Order>>()
    orders.decision = { gate.await() }
    val vm = OrderDetailsViewModel(order.id, orders, trips, { session.value }, session)
    advanceUntilIdle()
    vm.cancel()
    runCurrent()
    session.value = "another-requester"
    runCurrent()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    gate.complete(RepositoryResult.Success(order.copy(status = OrderStatus.CANCELLED)))
    advanceUntilIdle()
    vm.cancel()
    vm.retry()
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    assertEquals(1, orders.cancellations)
    vm.viewModelScope.cancel()
  }

  @Test
  fun cancellationPreventsDuplicateSubmissionAndShowsPersistedConflict() = runTest {
    for (status in listOf(OrderStatus.ACCEPTED, OrderStatus.REJECTED)) {
      orders.cancellations = 0
      orders.ids.clear()
      val gate = CompletableDeferred<OrderResult<Order>>()
      orders.decision = { gate.await() }
      val vm = OrderDetailsViewModel(order.id, orders, trips, { order.requesterId })
      advanceUntilIdle()
      vm.cancel()
      vm.cancel()
      runCurrent()
      assertEquals(1, orders.cancellations)
      assertTrue((vm.uiState.value as OrderDetailsUiState.Content).isSaving)
      val persisted = order.copy(status = status)
      gate.complete(RepositoryResult.Error(OrderError.AlreadyDecided(persisted)))
      advanceUntilIdle()
      val content = vm.uiState.value as OrderDetailsUiState.Content
      assertEquals(persisted, content.order)
      assertEquals(
          OrderMutationState.Failed(OrderError.AlreadyDecided(persisted)),
          content.mutation,
      )
      assertEquals(listOf(order.id), orders.ids)
      assertTrue(!content.canCancel)
      assertTrue(!content.isSaving)
    }
  }

  @Test
  fun automaticallyLoadsExactIdsInSequenceAndPreservesBothOriginalObjects() = runTest {
    val orderGate = CompletableDeferred<OrderResult<Order>>()
    val tripGate = CompletableDeferred<TripResult<Trip>>()
    orders.lookup = { orderGate.await() }
    trips.lookup = { tripGate.await() }
    val vm = viewModel()
    val states = mutableListOf<OrderDetailsUiState>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      vm.uiState.collect { states += it }
    }
    assertEquals(OrderDetailsUiState.Loading, vm.uiState.value)
    assertTrue(orders.ids.isEmpty())
    runCurrent()
    assertEquals(listOf(order.id), orders.ids)
    assertTrue(trips.ids.isEmpty())
    assertEquals(OrderDetailsUiState.Loading, vm.uiState.value)
    orderGate.complete(RepositoryResult.Success(order))
    runCurrent()
    assertEquals(listOf(order.tripId), trips.ids)
    assertEquals(listOf(OrderDetailsUiState.Loading), states)
    tripGate.complete(RepositoryResult.Success(trip))
    advanceUntilIdle()
    val content = vm.uiState.value as OrderDetailsUiState.Content
    assertSame(order, content.order)
    assertSame(trip, content.trip)
    assertEquals(
        listOf(OrderDetailsUiState.Loading, OrderDetailsUiState.Content(order, trip)),
        states,
    )
  }

  @Test
  fun everyOrderErrorPreventsTripLookupAndCanRecoverOnRetry() = runTest {
    for (error in
        listOf(
            OrderError.NotFound,
            OrderError.NotAuthenticated,
            OrderError.PermissionDenied,
            OrderError.InvalidData,
            OrderError.Unknown,
        )) {
      orders.ids.clear()
      trips.ids.clear()
      orders.lookup = { RepositoryResult.Error(error) }
      val vm = viewModel()
      advanceUntilIdle()
      val expected =
          if (error == OrderError.NotFound) OrderDetailsUiState.NotFound
          else OrderDetailsUiState.Error.OrderFailure(error)
      assertEquals(expected, vm.uiState.value)
      assertTrue(trips.ids.isEmpty())
      orders.lookup = { RepositoryResult.Success(order) }
      vm.retry()
      assertEquals(OrderDetailsUiState.Loading, vm.uiState.value)
      advanceUntilIdle()
      assertEquals(listOf(order.id, order.id), orders.ids)
      assertEquals(listOf(trip.id), trips.ids)
      assertEquals(OrderDetailsUiState.Content(order, trip), vm.uiState.value)
    }
  }

  @Test
  fun everyTripErrorRetainsItsTypeWithoutPublishingIncompleteContentAndRetryRestartsOrder() =
      runTest {
        for (error in
            listOf(
                TripError.NotFound,
                TripError.PermissionDenied,
                TripError.NetworkError,
                TripError.InvalidData,
                TripError.Unknown,
            )) {
          orders.ids.clear()
          trips.ids.clear()
          trips.lookup = { RepositoryResult.Error(error) }
          val vm = viewModel()
          val states = mutableListOf<OrderDetailsUiState>()
          val collector =
              backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect { states += it }
              }
          advanceUntilIdle()
          assertEquals(
              listOf(OrderDetailsUiState.Loading, OrderDetailsUiState.Error.TripFailure(error)),
              states,
          )
          trips.lookup = { RepositoryResult.Success(trip) }
          vm.retry()
          advanceUntilIdle()
          assertEquals(listOf(order.id, order.id), orders.ids)
          assertEquals(listOf(trip.id, trip.id), trips.ids)
          assertEquals(OrderDetailsUiState.Content(order, trip), vm.uiState.value)
          collector.cancel()
        }
      }

  @Test
  fun orderExceptionBecomesUnknownAndReleasesGuardForRetry() = runTest {
    orders.lookup = { throw IllegalStateException("order failure") }
    val vm = viewModel()
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.Error.OrderFailure(OrderError.Unknown), vm.uiState.value)
    assertTrue(trips.ids.isEmpty())
    orders.lookup = { RepositoryResult.Success(order) }
    vm.retry()
    advanceUntilIdle()
    assertEquals(listOf(order.id, order.id), orders.ids)
    assertEquals(OrderDetailsUiState.Content(order, trip), vm.uiState.value)
  }

  @Test
  fun tripExceptionBecomesUnknownAndReleasesGuardForRetry() = runTest {
    trips.lookup = { throw IllegalArgumentException("trip failure") }
    val vm = viewModel()
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.Error.TripFailure(TripError.Unknown), vm.uiState.value)
    trips.lookup = { RepositoryResult.Success(trip) }
    vm.retry()
    advanceUntilIdle()
    assertEquals(listOf(order.id, order.id), orders.ids)
    assertEquals(listOf(trip.id, trip.id), trips.ids)
    assertEquals(OrderDetailsUiState.Content(order, trip), vm.uiState.value)
  }

  @Test
  fun rapidRetriesDuringEitherLookupAreIgnoredAndCompletedLoadCanRefresh() = runTest {
    val orderGate = CompletableDeferred<OrderResult<Order>>()
    val tripGate = CompletableDeferred<TripResult<Trip>>()
    orders.lookup = { orderGate.await() }
    trips.lookup = { tripGate.await() }
    val vm = viewModel()
    repeat(5) { vm.retry() }
    runCurrent()
    repeat(5) { vm.retry() }
    runCurrent()
    assertEquals(listOf(order.id), orders.ids)
    orderGate.complete(RepositoryResult.Success(order))
    runCurrent()
    repeat(5) { vm.retry() }
    runCurrent()
    assertEquals(listOf(order.id), orders.ids)
    assertEquals(listOf(trip.id), trips.ids)
    tripGate.complete(RepositoryResult.Success(trip))
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.Content(order, trip), vm.uiState.value)
    val refreshed = trip.copy(status = TripStatus.CANCELLED, updatedAt = now.plusSeconds(10))
    trips.lookup = { RepositoryResult.Success(refreshed) }
    vm.retry()
    assertEquals(OrderDetailsUiState.Loading, vm.uiState.value)
    repeat(5) { vm.retry() }
    advanceUntilIdle()
    assertEquals(listOf(order.id, order.id), orders.ids)
    assertEquals(listOf(trip.id, trip.id), trips.ids)
    assertEquals(OrderDetailsUiState.Content(order, refreshed), vm.uiState.value)
  }

  @Test
  fun repositoryThrownCancellationAtEitherStageBecomesUnknownAndAllowsRetry() = runTest {
    // An independently thrown exception is distinct from actual cancellation of the calling job.
    for (atOrder in listOf(true, false)) {
      orders.ids.clear()
      trips.ids.clear()
      orders.lookup = {
        assertTrue(currentCoroutineContext().isActive)
        if (atOrder) throw CancellationException("internal cancellation")
        else RepositoryResult.Success(order)
      }
      trips.lookup = {
        assertTrue(currentCoroutineContext().isActive)
        throw CancellationException("internal cancellation")
      }
      val vm = viewModel()
      advanceUntilIdle()
      val expected =
          if (atOrder) OrderDetailsUiState.Error.OrderFailure(OrderError.Unknown)
          else OrderDetailsUiState.Error.TripFailure(TripError.Unknown)
      assertEquals(expected, vm.uiState.value)
      assertEquals(if (atOrder) emptyList<String>() else listOf(trip.id), trips.ids)
      orders.lookup = { RepositoryResult.Success(order) }
      trips.lookup = { RepositoryResult.Success(trip) }
      vm.retry()
      assertEquals(OrderDetailsUiState.Loading, vm.uiState.value)
      advanceUntilIdle()
      assertEquals(listOf(order.id, order.id), orders.ids)
      assertEquals(if (atOrder) listOf(trip.id) else listOf(trip.id, trip.id), trips.ids)
      assertEquals(OrderDetailsUiState.Content(order, trip), vm.uiState.value)
    }
  }

  @Test
  fun actualScopeCancellationWhileOrderPendingPreventsTripAndContent() = runTest {
    val gate = CompletableDeferred<OrderResult<Order>>()
    orders.lookup = { gate.await() }
    val vm = viewModel()
    runCurrent()
    vm.viewModelScope.cancel()
    gate.complete(RepositoryResult.Success(order))
    advanceUntilIdle()
    assertEquals(listOf(order.id), orders.ids)
    assertTrue(trips.ids.isEmpty())
    assertEquals(OrderDetailsUiState.Loading, vm.uiState.value)
  }

  @Test
  fun actualScopeCancellationWhileTripPendingPreventsContentAndVisibleError() = runTest {
    val gate = CompletableDeferred<TripResult<Trip>>()
    trips.lookup = { gate.await() }
    val vm = viewModel()
    runCurrent()
    assertEquals(listOf(trip.id), trips.ids)
    vm.viewModelScope.cancel()
    gate.complete(RepositoryResult.Success(trip))
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.Loading, vm.uiState.value)
  }

  @Test
  fun lateOrderResultReturnedToCancelledCallerCannotTriggerTripOrPublishState() = runTest {
    val gate = LateResult<OrderResult<Order>>()
    orders.lookup = { gate.await() }
    val vm = viewModel()
    runCurrent()
    vm.viewModelScope.cancel()
    gate.complete(RepositoryResult.Success(order))
    advanceUntilIdle()
    assertEquals(1, gate.returns)
    assertTrue(trips.ids.isEmpty())
    assertEquals(OrderDetailsUiState.Loading, vm.uiState.value)
  }

  @Test
  fun lateTripResultReturnedToCancelledCallerCannotPublishContentOrError() = runTest {
    for (result in
        listOf(RepositoryResult.Success(trip), RepositoryResult.Error(TripError.Unknown))) {
      val gate = LateResult<TripResult<Trip>>()
      trips.lookup = { gate.await() }
      val vm = viewModel()
      runCurrent()
      vm.viewModelScope.cancel()
      gate.complete(result)
      advanceUntilIdle()
      assertEquals(1, gate.returns)
      assertEquals(OrderDetailsUiState.Loading, vm.uiState.value)
    }
  }

  @Test
  fun lateOrderExceptionAfterActualCancellationPublishesNoStateAndNeverRequestsTrip() = runTest {
    val gate = LateResult<Unit>()
    orders.lookup = {
      gate.await()
      assertTrue(!currentCoroutineContext().isActive)
      throw IllegalStateException("late order failure")
    }
    val vm = viewModel()
    val states = mutableListOf<OrderDetailsUiState>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      vm.uiState.collect { states += it }
    }
    runCurrent()
    assertEquals(listOf(order.id), orders.ids)
    assertEquals(0, gate.returns)
    vm.viewModelScope.cancel()
    runCurrent()
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(1, gate.returns)
    assertTrue(trips.ids.isEmpty())
    assertEquals(listOf(OrderDetailsUiState.Loading), states)
    assertEquals(OrderDetailsUiState.Loading, vm.uiState.value)
  }

  @Test
  fun lateTripExceptionAfterActualCancellationPublishesNoContentOrUnknown() = runTest {
    val gate = LateResult<Unit>()
    trips.lookup = {
      gate.await()
      assertTrue(!currentCoroutineContext().isActive)
      throw IllegalArgumentException("late trip failure")
    }
    val vm = viewModel()
    val states = mutableListOf<OrderDetailsUiState>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      vm.uiState.collect { states += it }
    }
    runCurrent()
    assertEquals(listOf(order.id), orders.ids)
    assertEquals(listOf(trip.id), trips.ids)
    assertEquals(0, gate.returns)
    vm.viewModelScope.cancel()
    runCurrent()
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(1, gate.returns)
    assertEquals(listOf(OrderDetailsUiState.Loading), states)
    assertEquals(OrderDetailsUiState.Loading, vm.uiState.value)
  }

  @Test
  fun authorizedRepositoryResultsNeedNoRequesterRoleOrPresentationArgument() = runTest {
    // These are authorized repository responses, not tests of the fake's access policy.
    // In particular this does not claim the shared fake supports Commando authorization yet.
    for (authorizedOrder in listOf(order, order.copy(requesterId = "another-requester"))) {
      orders.lookup = { RepositoryResult.Success(authorizedOrder) }
      val vm = OrderDetailsViewModel(order.id, orders, trips)
      advanceUntilIdle()
      assertEquals(OrderDetailsUiState.Content(authorizedOrder, trip), vm.uiState.value)
    }
  }

  @Test
  fun authorizationFailureAfterContentClearsProtectedDataAndDoesNotReloadTrip() = runTest {
    for (error in listOf(OrderError.PermissionDenied, OrderError.NotAuthenticated)) {
      orders.lookup = { RepositoryResult.Success(order) }
      val vm = viewModel()
      advanceUntilIdle()
      assertEquals(OrderDetailsUiState.Content(order, trip), vm.uiState.value)
      val tripCalls = trips.ids.size
      orders.lookup = { RepositoryResult.Error(error) }
      vm.retry()
      assertEquals(OrderDetailsUiState.Loading, vm.uiState.value)
      advanceUntilIdle()
      assertEquals(OrderDetailsUiState.Error.OrderFailure(error), vm.uiState.value)
      assertEquals(tripCalls, trips.ids.size)
    }
  }

  @Test
  fun decisionEligibilityExcludesOtherUsersFinalOrdersSelfOrdersAndMismatchedTrips() = runTest {
    for ((viewer, candidate, associatedTrip) in
        listOf(
            Triple("requester", order, trip),
            Triple("stranger", order, trip),
            Triple(null, order, trip),
            Triple(trip.ownerId, order.copy(status = OrderStatus.ACCEPTED), trip),
            Triple(trip.ownerId, order.copy(status = OrderStatus.REJECTED), trip),
            Triple(trip.ownerId, order.copy(requesterId = trip.ownerId), trip),
            Triple(trip.ownerId, order, trip.copy(id = "wrong-trip")),
        )) {
      orders.lookup = { RepositoryResult.Success(candidate) }
      trips.lookup = { RepositoryResult.Success(associatedTrip) }
      val vm = OrderDetailsViewModel(order.id, orders, trips, { viewer })
      advanceUntilIdle()
      assertTrue(!(vm.uiState.value as OrderDetailsUiState.Content).canDecide)
      vm.decide(OrderDecision.ACCEPT)
      advanceUntilIdle()
      assertTrue(orders.decisions.isEmpty())
    }
  }

  @Test
  fun staleDecisionShowsChangedContentAndTheNextAttemptUsesItsRevision() = runTest {
    val edited = order.copy(commissionCents = 8000, revision = 1)
    orders.decision = { RepositoryResult.Error(OrderError.AlreadyDecided(edited)) }
    val vm = OrderDetailsViewModel(order.id, orders, trips, { trip.ownerId })
    advanceUntilIdle()
    vm.decide(OrderDecision.ACCEPT)
    advanceUntilIdle()
    assertEquals(edited, (vm.uiState.value as OrderDetailsUiState.Content).order)
    orders.decision = { RepositoryResult.Success(edited.copy(status = OrderStatus.ACCEPTED)) }
    vm.decide(OrderDecision.ACCEPT)
    advanceUntilIdle()
    assertEquals(listOf(0, 1), orders.revisions)
  }

  @Test
  fun bothDecisionsUsePersistedResultAndBlockRepeatedTapsAndRetryWhileSaving() = runTest {
    for ((decision, status) in
        listOf(
            OrderDecision.ACCEPT to OrderStatus.ACCEPTED,
            OrderDecision.REJECT to OrderStatus.REJECTED,
        )) {
      orders.decisions.clear()
      val gate = CompletableDeferred<OrderResult<Order>>()
      orders.decision = { gate.await() }
      val vm = OrderDetailsViewModel(order.id, orders, trips, { trip.ownerId })
      advanceUntilIdle()
      assertTrue((vm.uiState.value as OrderDetailsUiState.Content).canDecide)
      vm.decide(decision)
      assertTrue((vm.uiState.value as OrderDetailsUiState.Content).isSaving)
      repeat(3) {
        vm.decide(decision)
        vm.retry()
      }
      runCurrent()
      assertEquals(listOf(order.id to decision), orders.decisions)
      val persisted = order.copy(status = status, commissionCents = 999)
      gate.complete(RepositoryResult.Success(persisted))
      advanceUntilIdle()
      val content = vm.uiState.value as OrderDetailsUiState.Content
      assertEquals(persisted, content.order)
      assertTrue(
          content.mutation == OrderMutationState.Saved && !content.canDecide && !content.isSaving
      )
      vm.decide(decision)
      advanceUntilIdle()
      assertEquals(1, orders.decisions.size)
    }
  }

  @Test
  fun conflictSynchronizesAuthoritativeOrderWithoutAnotherLookup() = runTest {
    val persisted = order.copy(status = OrderStatus.REJECTED)
    orders.decision = { RepositoryResult.Error(OrderError.AlreadyDecided(persisted)) }
    val vm = OrderDetailsViewModel(order.id, orders, trips, { trip.ownerId })
    advanceUntilIdle()
    vm.decide(OrderDecision.ACCEPT)
    advanceUntilIdle()
    val content = vm.uiState.value as OrderDetailsUiState.Content
    assertEquals(persisted, content.order)
    assertEquals(OrderMutationState.Failed(OrderError.AlreadyDecided(persisted)), content.mutation)
    assertTrue(!content.canDecide && !content.isSaving)
    assertEquals(1, orders.ids.size)
  }

  @Test
  fun failuresClearProtectedDataOrAllowRetryAsAppropriate() = runTest {
    for (error in
        listOf(
            OrderError.NotFound,
            OrderError.NotAuthenticated,
            OrderError.PermissionDenied,
            OrderError.Unknown,
        )) {
      orders.decision = { RepositoryResult.Error(error) }
      val vm = OrderDetailsViewModel(order.id, orders, trips, { trip.ownerId })
      advanceUntilIdle()
      vm.decide(OrderDecision.REJECT)
      advanceUntilIdle()
      when (error) {
        OrderError.NotFound -> assertEquals(OrderDetailsUiState.NotFound, vm.uiState.value)
        OrderError.Unknown -> {
          val content = vm.uiState.value as OrderDetailsUiState.Content
          assertEquals(OrderMutationState.Failed(error), content.mutation)
          assertTrue(content.canDecide && !content.isSaving)
          orders.decision = { RepositoryResult.Success(order.copy(status = OrderStatus.REJECTED)) }
          vm.decide(OrderDecision.REJECT)
          advanceUntilIdle()
          assertEquals(
              OrderMutationState.Saved,
              (vm.uiState.value as OrderDetailsUiState.Content).mutation,
          )
        }
        else -> assertEquals(OrderDetailsUiState.Error.OrderFailure(error), vm.uiState.value)
      }
    }
  }

  @Test
  fun signOutPermanentlyEndsSessionDespiteOriginalAccountReturningAndLateDecision() = runTest {
    val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(trip.ownerId)
    val gate = CompletableDeferred<OrderResult<Order>>()
    orders.decision = { gate.await() }
    val vm = OrderDetailsViewModel(order.id, orders, trips, { session.value }, session)
    advanceUntilIdle()
    vm.decide(OrderDecision.ACCEPT)
    runCurrent()
    assertTrue((vm.uiState.value as OrderDetailsUiState.Content).isSaving)
    session.value = null
    runCurrent()
    val expected = OrderDetailsUiState.SessionEnded
    assertEquals(expected, vm.uiState.value)
    session.value = trip.ownerId
    runCurrent()
    vm.retry()
    vm.decide(OrderDecision.REJECT)
    runCurrent()
    assertEquals(expected, vm.uiState.value)
    gate.complete(RepositoryResult.Success(order.copy(status = OrderStatus.ACCEPTED)))
    advanceUntilIdle()
    assertEquals(expected, vm.uiState.value)
    vm.decide(OrderDecision.REJECT)
    vm.retry()
    advanceUntilIdle()
    assertEquals(1, orders.decisions.size)
    assertEquals(1, orders.ids.size)
    assertEquals(expected, vm.uiState.value)
    vm.viewModelScope.cancel()
  }

  @Test
  fun accountSwitchDuringLoadCannotBeUndoneByReturningOrLateContent() = runTest {
    val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(trip.ownerId)
    val gate = CompletableDeferred<OrderResult<Order>>()
    orders.lookup = { gate.await() }
    val vm = OrderDetailsViewModel(order.id, orders, trips, { session.value }, session)
    runCurrent()
    session.value = "another-owner"
    runCurrent()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    session.value = trip.ownerId
    runCurrent()
    gate.complete(RepositoryResult.Success(order))
    advanceUntilIdle()
    vm.retry()
    vm.decide(OrderDecision.ACCEPT)
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    assertEquals(1, orders.ids.size)
    assertTrue(orders.decisions.isEmpty())
    vm.viewModelScope.cancel()
  }

  @Test
  fun thrownDecisionFailureAllowsRetryAndCancelledDestinationIgnoresLateResult() = runTest {
    orders.decision = { throw IllegalStateException("offline") }
    val vm = OrderDetailsViewModel(order.id, orders, trips, { trip.ownerId })
    advanceUntilIdle()
    vm.decide(OrderDecision.ACCEPT)
    advanceUntilIdle()
    val content = vm.uiState.value as OrderDetailsUiState.Content
    assertEquals(OrderMutationState.Failed(OrderError.Unknown), content.mutation)
    assertTrue(content.canDecide && !content.isSaving)
    val gate = LateResult<OrderResult<Order>>()
    orders.decision = { gate.await() }
    vm.decide(OrderDecision.ACCEPT)
    runCurrent()
    val saving = vm.uiState.value
    vm.viewModelScope.cancel()
    gate.complete(RepositoryResult.Success(order.copy(status = OrderStatus.ACCEPTED)))
    advanceUntilIdle()
    assertEquals(saving, vm.uiState.value)
  }

  @Test
  fun sessionSnapshotChangeBeforeTapPreventsRepositoryCall() = runTest {
    var viewer: String? = trip.ownerId
    val vm = OrderDetailsViewModel(order.id, orders, trips, { viewer })
    advanceUntilIdle()
    viewer = null
    vm.decide(OrderDecision.ACCEPT)
    assertEquals(
        OrderDetailsUiState.SessionEnded,
        vm.uiState.value,
    )
    assertTrue(orders.decisions.isEmpty())
  }

  @Test
  fun readinessEligibilitySavingRecoveryAndSessionLossUseConfirmedContent() = runTest {
    val accepted = order.copy(status = OrderStatus.ACCEPTED)
    val payment = confirmedPayment(accepted)
    fun paid(order: Order, mutation: OrderMutationState = OrderMutationState.Idle) =
        OrderDetailsUiState.Content(
            order,
            trip,
            trip.ownerId,
            mutation,
            payment = RepositoryResult.Success(payment),
            refund = RefundUiState.Content(payment, null),
        )
    for (status in OrderStatus.entries) for (viewer in
        listOf(trip.ownerId, "requester", "stranger", null)) {
      val content =
          OrderDetailsUiState.Content(
              order.copy(status = status),
              trip,
              viewer,
              payment = RepositoryResult.Success(payment),
          )
      assertEquals(
          viewer == trip.ownerId && status == OrderStatus.ACCEPTED,
          content.canMarkReadyForHandoff,
      )
    }
    orders.lookup = { RepositoryResult.Success(accepted) }
    val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(trip.ownerId)
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders,
            trips,
            { session.value },
            session,
            // The fixture's opaque IDs are not document IDs, so stub the confirmed reads.
            paymentRepositoryFactory = {
              object : PaymentRepository {
                override suspend fun getPayment(orderId: String) = RepositoryResult.Success(payment)

                override suspend fun processPayment(orderId: String, method: PaymentMethod) =
                    error("unused")

                override suspend fun getRefund(orderId: String) = RepositoryResult.Success(null)

                override suspend fun refundForCancellation(orderId: String) = error("unused")
              }
            },
        )
    advanceUntilIdle()
    for (error in
        listOf(
            OrderError.Unknown,
            OrderError.AlreadyDecided(accepted.copy(status = OrderStatus.REJECTED)),
        )) {
      orders.decision = { RepositoryResult.Error(error) }
      vm.markReadyForHandoff()
      advanceUntilIdle()
      val confirmed = if (error is OrderError.AlreadyDecided) error.persistedOrder else accepted
      assertEquals(
          paid(confirmed, OrderMutationState.Failed(error)),
          vm.uiState.value,
      )
    }
    vm.retry()
    advanceUntilIdle()
    val gate = CompletableDeferred<OrderResult<Order>>()
    orders.decision = { gate.await() }
    vm.markReadyForHandoff()
    val saving = vm.uiState.value as OrderDetailsUiState.Content
    assertEquals(OrderMutationState.Saving, saving.mutation)
    assertEquals(accepted, saving.order)
    repeat(3) {
      vm.markReadyForHandoff()
      vm.decide(OrderDecision.REJECT)
      vm.retry()
    }
    runCurrent()
    assertEquals(listOf(order.id, order.id, order.id), orders.readyIds)
    assertTrue(orders.decisions.isEmpty())
    val ready = accepted.copy(status = OrderStatus.READY_FOR_HANDOFF)
    gate.complete(RepositoryResult.Success(ready))
    advanceUntilIdle()
    assertEquals(
        paid(ready, OrderMutationState.Saved),
        vm.uiState.value,
    )
    vm.markReadyForHandoff()
    assertEquals(3, orders.readyIds.size)
    for (error in listOf(OrderError.NotAuthenticated, OrderError.PermissionDenied)) {
      vm.retry()
      advanceUntilIdle()
      orders.decision = { RepositoryResult.Error(error) }
      vm.markReadyForHandoff()
      advanceUntilIdle()
      assertEquals(OrderDetailsUiState.Error.OrderFailure(error), vm.uiState.value)
    }
    orders.lookup = { RepositoryResult.Success(accepted) }
    vm.retry()
    advanceUntilIdle()
    val late = CompletableDeferred<OrderResult<Order>>()
    orders.decision = { late.await() }
    vm.markReadyForHandoff()
    runCurrent()
    session.value = "another-owner"
    runCurrent()
    late.complete(RepositoryResult.Success(ready))
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    vm.viewModelScope.cancel()
  }

  @Test
  fun receiptEligibilityRejectsWrongViewerStatusAndTrip() = runTest {
    val ready = order.copy(status = OrderStatus.READY_FOR_HANDOFF)
    assertTrue(OrderDetailsUiState.Content(ready, trip, order.requesterId).canConfirmReceipt)
    for (content in
        listOf(
            OrderDetailsUiState.Content(ready, trip, trip.ownerId),
            OrderDetailsUiState.Content(ready, trip, "stranger"),
            OrderDetailsUiState.Content(ready, trip),
            OrderDetailsUiState.Content(ready, trip.copy(id = "wrong"), order.requesterId),
        ) +
            listOf(
                    OrderStatus.PENDING,
                    OrderStatus.ACCEPTED,
                    OrderStatus.REJECTED,
                    OrderStatus.DELIVERED,
                )
                .map {
                  OrderDetailsUiState.Content(order.copy(status = it), trip, order.requesterId)
                }) assertTrue(!content.canConfirmReceipt)
    orders.lookup = { RepositoryResult.Success(ready) }
    val vm = OrderDetailsViewModel(order.id, orders, trips, { trip.ownerId })
    advanceUntilIdle()
    vm.confirmReceipt()
    advanceUntilIdle()
    assertTrue(orders.receiptIds.isEmpty())
  }

  @Test
  fun receiptRetriesFailuresBlocksDuplicateSubmissionsAndUsesConfirmedResults() = runTest {
    val ready = order.copy(status = OrderStatus.READY_FOR_HANDOFF)
    orders.lookup = { RepositoryResult.Success(ready) }
    val vm = OrderDetailsViewModel(order.id, orders, trips, { order.requesterId })
    advanceUntilIdle()
    orders.decision = { RepositoryResult.Error(OrderError.Unknown) }
    vm.confirmReceipt()
    advanceUntilIdle()
    assertEquals(
        OrderDetailsUiState.Content(
            ready,
            trip,
            order.requesterId,
            OrderMutationState.Failed(OrderError.Unknown),
        ),
        vm.uiState.value,
    )
    val gate = CompletableDeferred<OrderResult<Order>>()
    orders.decision = { gate.await() }
    vm.confirmReceipt()
    repeat(3) {
      vm.confirmReceipt()
      vm.retry()
      vm.markReadyForHandoff()
    }
    runCurrent()
    assertEquals(2, orders.receiptIds.size)
    assertEquals(
        OrderDetailsUiState.Content(ready, trip, order.requesterId, OrderMutationState.Saving),
        vm.uiState.value,
    )
    val delivered = ready.copy(status = OrderStatus.DELIVERED)
    gate.complete(RepositoryResult.Success(delivered))
    advanceUntilIdle()
    assertEquals(
        OrderDetailsUiState.Content(delivered, trip, order.requesterId, OrderMutationState.Saved),
        vm.uiState.value,
    )
    vm.confirmReceipt()
    assertEquals(2, orders.receiptIds.size)
  }

  @Test
  fun receiptConflictsAndSessionChangesCannotLeaveStaleActionsOrResults() = runTest {
    val ready = order.copy(status = OrderStatus.READY_FOR_HANDOFF)
    val delivered = ready.copy(status = OrderStatus.DELIVERED)
    orders.lookup = { RepositoryResult.Success(ready) }
    orders.decision = { RepositoryResult.Error(OrderError.AlreadyDecided(delivered)) }
    val vm = OrderDetailsViewModel(order.id, orders, trips, { order.requesterId })
    advanceUntilIdle()
    vm.confirmReceipt()
    advanceUntilIdle()
    assertEquals(
        OrderDetailsUiState.Content(
            delivered,
            trip,
            order.requesterId,
            OrderMutationState.Failed(OrderError.AlreadyDecided(delivered)),
        ),
        vm.uiState.value,
    )
    for (nextUser in listOf(null, "another-requester")) {
      val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(order.requesterId)
      val late = CompletableDeferred<OrderResult<Order>>()
      orders.decision = { late.await() }
      val pending = OrderDetailsViewModel(order.id, orders, trips, { session.value }, session)
      advanceUntilIdle()
      pending.confirmReceipt()
      runCurrent()
      session.value = nextUser
      runCurrent()
      late.complete(RepositoryResult.Success(delivered))
      advanceUntilIdle()
      assertEquals(OrderDetailsUiState.SessionEnded, pending.uiState.value)
      pending.viewModelScope.cancel()
    }
  }

  @Test
  fun ratingOnlyFollowsSuccessfulMatchingReceiptAndDismissalCannotReopenIt() = runTest {
    val delivered = order.copy(status = OrderStatus.DELIVERED)
    for (result in
        listOf(
            RepositoryResult.Error(OrderError.Unknown),
            RepositoryResult.Error(OrderError.AlreadyDecided(delivered)),
            RepositoryResult.Success(delivered.copy(id = "wrong")),
            RepositoryResult.Success(delivered.copy(tripId = "wrong")),
            RepositoryResult.Success(delivered.copy(requesterId = trip.ownerId)),
            RepositoryResult.Success(order),
            RepositoryResult.Success(delivered),
        )) {
      val vm = ratingVm(TestRatings())
      advanceUntilIdle()
      assertTrue(!vm.ratingState.value.visible)
      orders.decision = { result }
      vm.confirmReceipt()
      advanceUntilIdle()
      assertEquals(result == RepositoryResult.Success(delivered), vm.ratingState.value.visible)
      vm.dismissRating()
      vm.confirmReceipt()
      vm.retry()
      advanceUntilIdle()
      assertTrue(!vm.ratingState.value.visible)
      vm.viewModelScope.cancel()
    }
    orders.lookup = { RepositoryResult.Success(delivered) }
    val initial = OrderDetailsViewModel(order.id, orders, trips, { order.requesterId })
    advanceUntilIdle()
    assertTrue(!initial.ratingState.value.visible)
  }

  @Test fun ratingRequiresSelectedScore() = assertInvalidRatingInput(0, "")

  @Test fun ratingRejectsCommentOver250Utf16Units() = assertInvalidRatingInput(1, "x".repeat(251))

  @Test fun ratingRejects126SurrogatePairEmoji() = assertInvalidRatingInput(5, "😀".repeat(126))

  @Test fun ratingAcceptsEmptyComment() = assertValidRatingComment("")

  @Test fun ratingAcceptsLongBlankComment() = assertValidRatingComment(" ".repeat(251))

  @Test fun ratingAccepts250CharacterComment() = assertValidRatingComment("x".repeat(250))

  @Test fun ratingAccepts125SurrogatePairEmoji() = assertValidRatingComment("😀".repeat(125))

  @Test
  fun ratingScoreSelectionIgnoresOutOfRangeValues() = runTest {
    val vm = confirmedRatingVm(TestRatings())
    vm.selectScore(5)
    for (invalid in listOf(-1, 0, 6)) {
      vm.selectScore(invalid)
      assertEquals("Invalid score: $invalid", 5, vm.ratingState.value.score)
    }
    vm.viewModelScope.cancel()
  }

  @Test
  fun ratingSubmissionRetainsInputAcrossPendingFailure() = runTest {
    val ratings = TestRatings()
    val vm = confirmedRatingVm(ratings)
    vm.selectScore(5)
    vm.updateComment(" preserved ")
    val gate = CompletableDeferred<RatingResult<Rating>>()
    ratings.save = { gate.await() }
    vm.submitRating()
    vm.dismissRating()
    vm.selectScore(1)
    vm.updateComment("lost")
    vm.retry()
    runCurrent()
    assertEquals(listOf(NewRating(order.id, 5, " preserved ")), ratings.inputs)
    assertTrue(vm.ratingState.value.submitting)
    assertEquals(" preserved ", vm.ratingState.value.comment)
    assertEquals(5, vm.ratingState.value.score)
    gate.complete(RepositoryResult.Error(RatingError.Unknown))
    advanceUntilIdle()
    assertEquals(" preserved ", vm.ratingState.value.comment)
    assertTrue(vm.ratingState.value.visible && !vm.ratingState.value.submitting)
    vm.viewModelScope.cancel()
  }

  @Test
  fun lateRatingFailureAfterDisconnectCannotBlockRevalidation() =
      assertLateRatingFailureKeepsDetailsUsable(reconnectFirst = false)

  @Test
  fun lateRatingFailureAfterReconnectionCannotReopenTheDialog() =
      assertLateRatingFailureKeepsDetailsUsable(reconnectFirst = true)

  private fun assertLateRatingFailureKeepsDetailsUsable(reconnectFirst: Boolean) = runTest {
    val online = kotlinx.coroutines.flow.MutableStateFlow(true)
    val cache = com.commando.app.data.cache.SessionCache { order.requesterId }
    val ratings = TestRatings()
    val pendingRating = CompletableDeferred<RatingResult<Rating>>()
    ratings.save = { pendingRating.await() }
    var persisted = order.copy(status = OrderStatus.READY_FOR_HANDOFF)
    orders.lookup = { RepositoryResult.Success(persisted) }
    orders.decision = {
      persisted = persisted.copy(status = OrderStatus.DELIVERED)
      RepositoryResult.Success(persisted)
    }
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders,
            trips,
            { order.requesterId },
            ratingRepositoryFactory = { ratings },
            cache = cache,
            online = online,
        )
    advanceUntilIdle()
    vm.confirmReceipt()
    advanceUntilIdle()
    vm.selectScore(4)
    vm.submitRating()
    runCurrent()
    assertEquals(1, ratings.inputs.size)

    online.value = false
    runCurrent()
    assertEquals(OrderDetailsUiState.OfflineUnavailable, vm.uiState.value)
    if (reconnectFirst) {
      online.value = true
      advanceUntilIdle()
    }
    pendingRating.complete(RepositoryResult.Error(RatingError.Unknown))
    advanceUntilIdle()
    assertEquals(RatingDialogState(), vm.ratingState.value)

    online.value = true
    advanceUntilIdle()
    val reloaded = vm.uiState.value as OrderDetailsUiState.Content
    assertTrue(reloaded.live)
    assertEquals(OrderStatus.DELIVERED, reloaded.order.status)
    assertFalse(vm.ratingState.value.visible)
    assertEquals(1, ratings.inputs.size)
    vm.viewModelScope.cancel()
  }

  @Test
  fun ratingSubmissionIgnoresDuplicateClicksWhilePending() = runTest {
    val ratings = TestRatings()
    val vm = confirmedRatingVm(ratings)
    vm.selectScore(5)
    vm.updateComment(" preserved ")
    val gate = CompletableDeferred<RatingResult<Rating>>()
    ratings.save = { gate.await() }
    vm.submitRating()
    vm.submitRating()
    runCurrent()
    assertEquals(listOf(NewRating(order.id, 5, " preserved ")), ratings.inputs)
    assertTrue(vm.ratingState.value.submitting)
    gate.complete(RepositoryResult.Success(ratings.saved))
    advanceUntilIdle()
    vm.viewModelScope.cancel()
  }

  @Test
  fun ratingRetryRetainsFailedInputAndClosesAfterSuccess() = runTest {
    val ratings = TestRatings()
    val vm = confirmedRatingVm(ratings)
    vm.selectScore(5)
    vm.updateComment(" preserved ")
    ratings.save = { RepositoryResult.Error(RatingError.Unknown) }
    vm.submitRating()
    advanceUntilIdle()
    assertEquals(" preserved ", vm.ratingState.value.comment)
    assertTrue(vm.ratingState.value.visible && !vm.ratingState.value.submitting)
    ratings.save = { RepositoryResult.Success(ratings.saved) }
    vm.submitRating()
    advanceUntilIdle()
    assertTrue(vm.ratingState.value.submitted && !vm.ratingState.value.visible)
    vm.submitRating()
    assertEquals(2, ratings.inputs.size)
    assertEquals(
        OrderStatus.DELIVERED,
        (vm.uiState.value as OrderDetailsUiState.Content).order.status,
    )
    vm.viewModelScope.cancel()
  }

  @Test
  fun uncertainWritesReconcileAbsenceExistingFeedbackAndReadFailuresBeforeRetry() = runTest {
    for (existing in
        listOf(
            RepositoryResult.Success(null),
            RepositoryResult.Success(TestRatings().saved),
            RepositoryResult.Error(RatingError.Unknown),
        )) {
      val ratings = TestRatings()
      val vm = ratingVm(ratings)
      advanceUntilIdle()
      vm.confirmReceipt()
      advanceUntilIdle()
      vm.selectScore(4)
      ratings.save = { RepositoryResult.Error(RatingError.Unknown) }
      vm.submitRating()
      advanceUntilIdle()
      ratings.read = { existing }
      ratings.save = { RepositoryResult.Error(RatingError.AlreadyRated) }
      vm.submitRating()
      advanceUntilIdle()
      // AlreadyRated after an absent reconciliation read triggers a lookup of the winning rating.
      assertEquals(if (existing == RepositoryResult.Success(null)) 2 else 1, ratings.reads)
      assertEquals(if (existing == RepositoryResult.Success(null)) 2 else 1, ratings.inputs.size)
      assertEquals(existing is RepositoryResult.Error, vm.ratingState.value.visible)
      assertEquals(
          existing == RepositoryResult.Success(ratings.saved),
          vm.ratingState.value.submitted,
      )
      if (existing == RepositoryResult.Success(null))
          assertEquals(RatingError.AlreadyRated, vm.ratingState.value.error)
      vm.dismissRating()
      vm.submitRating()
      assertTrue(!vm.ratingState.value.visible)
      vm.viewModelScope.cancel()
    }
  }

  @Test fun uncertainRatingReconcilesEmptyComment() = assertMatchingRatingReconciles("", null)

  @Test
  fun uncertainRatingReconcilesWhitespaceOnlyComment() =
      assertMatchingRatingReconciles(" \t\n", null)

  @Test
  fun uncertainRatingReconcilesLongBlankComment() =
      assertMatchingRatingReconciles(" ".repeat(251), null)

  @Test
  fun uncertainRatingReconcilesVerbatimNonblankComment() =
      assertMatchingRatingReconciles(" exact ", " exact ")

  @Test
  fun uncertainRatingRejectsDifferentOrder() = assertMismatchedRatingRejected {
    it.copy(orderId = "other")
  }

  @Test
  fun uncertainRatingRejectsDifferentScore() = assertMismatchedRatingRejected { it.copy(score = 1) }

  @Test
  fun uncertainRatingRejectsDifferentComment() = assertMismatchedRatingRejected {
    it.copy(comment = "other")
  }

  @Test
  fun uncertainRatingRejectsTrimmedComment() = assertMismatchedRatingRejected {
    it.copy(comment = "exact")
  }

  @Test
  fun uncertainRatingRejectsMissingComment() = assertMismatchedRatingRejected {
    it.copy(comment = null)
  }

  @Test
  fun ratingIdentityStaysInvalidAfterOriginalAccountReturns() = runTest {
    val ratings = TestRatings()
    val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(order.requesterId)
    val vm = confirmedRatingVm(ratings, session)
    vm.selectScore(4)
    vm.submitRating()
    advanceUntilIdle()
    assertEquals(order.requesterId, ratings.identity())
    session.value = null
    runCurrent()
    session.value = order.requesterId
    runCurrent()
    assertEquals(null, ratings.identity())
    assertEquals(RatingDialogState(), vm.ratingState.value)
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    vm.viewModelScope.cancel()
  }

  @Test
  fun lateRatingSubmissionCannotRestoreStateAfterOriginalAccountReturns() =
      assertLateRatingResultIgnored(duringRead = false)

  @Test
  fun lateRatingReconciliationCannotRestoreStateAfterOriginalAccountReturns() =
      assertLateRatingResultIgnored(duringRead = true)

  @Test
  fun terminalRatingErrorsBlockEditsAndResubmissionButAllowDismissal() = runTest {
    for (error in
        listOf(
            RatingError.PermissionDenied,
            RatingError.NotFound,
            RatingError.OrderNotDelivered,
            RatingError.InvalidData,
            RatingError.AlreadyRated,
        )) {
      val ratings = TestRatings().apply { save = { RepositoryResult.Error(error) } }
      val vm = ratingVm(ratings)
      advanceUntilIdle()
      vm.confirmReceipt()
      advanceUntilIdle()
      vm.selectScore(4)
      vm.submitRating()
      advanceUntilIdle()
      val failed = vm.ratingState.value
      vm.selectScore(1)
      vm.updateComment("ignored")
      vm.submitRating()
      assertEquals(failed, vm.ratingState.value)
      assertEquals(1, ratings.inputs.size)
      vm.dismissRating()
      assertTrue(!vm.ratingState.value.visible)
      vm.viewModelScope.cancel()
    }
  }

  @Test
  fun deliveredRequesterLoadsExistingRatingWithoutOpeningDialog() = runTest {
    val ratings = TestRatings()
    val gate = CompletableDeferred<RatingResult<Rating?>>()
    ratings.read = { gate.await() }
    val vm = ratingVm(ratings, status = OrderStatus.DELIVERED)
    runCurrent()
    val initial = vm.uiState.value as OrderDetailsUiState.Content
    assertEquals(OrderStatus.DELIVERED, initial.order.status)
    assertEquals(null, initial.submittedRating)
    gate.complete(RepositoryResult.Success(ratings.saved))
    advanceUntilIdle()
    assertEquals(initial.copy(submittedRating = ratings.saved), vm.uiState.value)
    assertEquals(listOf(order.id), ratings.readIds)
    assertEquals(RatingDialogState(), vm.ratingState.value)
    vm.viewModelScope.cancel()
  }

  @Test
  fun absentOrFailedHistoricalRatingPreservesDeliveredDetails() = runTest {
    for (read in
        listOf<suspend () -> RatingResult<Rating?>>(
            { RepositoryResult.Success(null) },
            { RepositoryResult.Error(RatingError.Unknown) },
            { throw IllegalStateException("offline") },
        )) {
      val ratings = TestRatings().apply { this.read = read }
      val vm = ratingVm(ratings, status = OrderStatus.DELIVERED)
      advanceUntilIdle()
      assertEquals(
          OrderDetailsUiState.Content(
              order.copy(status = OrderStatus.DELIVERED),
              trip,
              order.requesterId,
          ),
          vm.uiState.value,
      )
      assertEquals(listOf(order.id), ratings.readIds)
      assertEquals(RatingDialogState(), vm.ratingState.value)
      vm.viewModelScope.cancel()
    }
  }

  @Test
  fun nonDeliveredOrdersNeverInitializeOrQueryRatings() = runTest {
    for (status in OrderStatus.entries.filter { it != OrderStatus.DELIVERED }) {
      val ratings = TestRatings()
      val vm = ratingVm(ratings, status = status)
      advanceUntilIdle()
      assertEquals(status, (vm.uiState.value as OrderDetailsUiState.Content).order.status)
      assertEquals(0, ratings.reads)
      assertTrue(!ratings.initialized)
      assertTrue(ratings.inputs.isEmpty())
      vm.viewModelScope.cancel()
    }
  }

  @Test
  fun ineligibleDeliveredOrdersNeverInitializeOrQueryRatings() = runTest {
    val delivered = order.copy(status = OrderStatus.DELIVERED)
    for ((viewer, candidate, associatedTrip) in
        listOf(
            Triple(trip.ownerId, delivered, trip),
            Triple("outsider", delivered, trip),
            Triple(null, delivered, trip),
            Triple(trip.ownerId, delivered.copy(requesterId = trip.ownerId), trip),
            Triple(order.requesterId, delivered, trip.copy(id = "wrong-trip")),
            Triple(order.requesterId, delivered.copy(id = "wrong-order"), trip),
        )) {
      val ratings = TestRatings()
      val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(viewer)
      val vm = ratingVm(ratings, session, OrderStatus.DELIVERED)
      orders.lookup = { RepositoryResult.Success(candidate) }
      trips.lookup = { RepositoryResult.Success(associatedTrip) }
      advanceUntilIdle()
      assertEquals(
          OrderDetailsUiState.Content(candidate, associatedTrip, viewer),
          vm.uiState.value,
      )
      assertTrue(!ratings.initialized)
      assertEquals(0, ratings.reads)
      assertTrue(ratings.readIds.isEmpty())
      assertTrue(ratings.inputs.isEmpty())
      vm.viewModelScope.cancel()
    }
  }

  @Test
  fun changedIdentitySnapshotDiscardsHistoricalRatingBeforeAuthEventArrives() = runTest {
    val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(order.requesterId)
    var userId: String? = order.requesterId
    val gate = CompletableDeferred<RatingResult<Rating?>>()
    val ratings = TestRatings().apply { read = { gate.await() } }
    val vm = ratingVm(ratings, session, OrderStatus.DELIVERED, { userId })
    runCurrent()
    assertEquals(listOf(order.id), ratings.readIds)
    assertEquals(null, (vm.uiState.value as OrderDetailsUiState.Content).submittedRating)
    userId = "another-requester"
    assertEquals(order.requesterId, session.value)
    gate.complete(RepositoryResult.Success(ratings.saved))
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    assertEquals(RatingDialogState(), vm.ratingState.value)
    userId = order.requesterId
    vm.retry()
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    assertEquals(listOf(order.id), ratings.readIds)
    vm.viewModelScope.cancel()
  }

  @Test
  fun changedIdentitySnapshotPreventsQueuedHistoricalLookupWithoutAuthEvent() = runTest {
    val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(order.requesterId)
    var userId: String? = order.requesterId
    val ratings = TestRatings()
    trips.lookup = {
      // Queue the account change before the rating coroutine, without notifying session observers.
      backgroundScope.launch { userId = "another-requester" }
      RepositoryResult.Success(trip)
    }
    val vm = ratingVm(ratings, session, OrderStatus.DELIVERED, { userId })
    runCurrent()
    assertEquals("another-requester", userId)
    assertEquals(order.requesterId, session.value)
    assertEquals(listOf(trip.id), trips.ids)
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    assertTrue(!ratings.initialized)
    assertTrue(ratings.readIds.isEmpty())
    assertTrue(ratings.inputs.isEmpty())
    assertEquals(RatingDialogState(), vm.ratingState.value)
    vm.viewModelScope.cancel()
  }

  @Test
  fun accountChangeClearsLoadedRatingAndOriginalAccountCannotRestoreIt() = runTest {
    val ratings = TestRatings().apply { read = { RepositoryResult.Success(saved) } }
    val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(order.requesterId)
    val vm = ratingVm(ratings, session, OrderStatus.DELIVERED)
    advanceUntilIdle()
    assertEquals(ratings.saved, (vm.uiState.value as OrderDetailsUiState.Content).submittedRating)
    session.value = "another-requester"
    runCurrent()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    session.value = order.requesterId
    runCurrent()
    vm.retry()
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    assertEquals(RatingDialogState(), vm.ratingState.value)
    assertEquals(1, ratings.reads)
    vm.viewModelScope.cancel()
  }

  @Test
  fun lateHistoricalRatingCannotRestorePreviousAccountContent() = runTest {
    val late = LateResult<RatingResult<Rating?>>()
    val ratings = TestRatings().apply { read = { late.await() } }
    val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(order.requesterId)
    val vm = ratingVm(ratings, session, OrderStatus.DELIVERED)
    runCurrent()
    assertEquals(1, ratings.reads)
    session.value = null
    runCurrent()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    session.value = order.requesterId
    runCurrent()
    late.complete(RepositoryResult.Success(ratings.saved))
    advanceUntilIdle()
    assertEquals(1, late.returns)
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    assertEquals(RatingDialogState(), vm.ratingState.value)
    vm.viewModelScope.cancel()
  }

  @Test
  fun successfulSubmissionPublishesRepositoryFeedbackWithoutReloading() = runTest {
    val ratings = TestRatings()
    val vm = confirmedRatingVm(ratings)
    val saved = ratings.saved.copy(comment = " preserved feedback ")
    ratings.save = { RepositoryResult.Success(saved) }
    vm.selectScore(saved.score)
    vm.updateComment(saved.comment!!)
    vm.submitRating()
    advanceUntilIdle()
    assertEquals(saved, (vm.uiState.value as OrderDetailsUiState.Content).submittedRating)
    assertEquals(
        OrderMutationState.Saved,
        (vm.uiState.value as OrderDetailsUiState.Content).mutation,
    )
    assertTrue(vm.ratingState.value.submitted && !vm.ratingState.value.visible)
    assertEquals(0, ratings.reads)
    assertEquals(listOf(NewRating(order.id, saved.score, saved.comment)), ratings.inputs)
    vm.viewModelScope.cancel()
  }

  @Test
  fun cancelledHistoricalReadCannotOverwriteNewlySubmittedRating() = runTest {
    val late = LateResult<RatingResult<Rating?>>()
    val ratings = TestRatings().apply { read = { late.await() } }
    val vm = ratingVm(ratings, status = OrderStatus.DELIVERED)
    runCurrent()
    assertEquals(1, ratings.reads)
    // A refreshed order can still be ready while an older feedback lookup is in flight.
    orders.lookup = { RepositoryResult.Success(order.copy(status = OrderStatus.READY_FOR_HANDOFF)) }
    vm.retry()
    runCurrent()
    vm.confirmReceipt()
    runCurrent()
    assertTrue(vm.ratingState.value.visible)
    vm.selectScore(ratings.saved.score)
    vm.submitRating()
    runCurrent()
    assertEquals(ratings.saved, (vm.uiState.value as OrderDetailsUiState.Content).submittedRating)
    late.complete(RepositoryResult.Success(ratings.saved.copy(score = RATING_SCORE_RANGE.first)))
    advanceUntilIdle()
    assertEquals(1, late.returns)
    assertEquals(ratings.saved, (vm.uiState.value as OrderDetailsUiState.Content).submittedRating)
    assertTrue(vm.ratingState.value.submitted && !vm.ratingState.value.visible)
    vm.viewModelScope.cancel()
  }

  @Test
  fun thrownRatingSavePreservesDeliveryAndReconcilesBeforeRetrying() = runTest {
    val ratings = TestRatings().apply { save = { throw IOException("Response lost") } }
    val vm = confirmedRatingVm(ratings)
    val persisted = ratings.saved.copy(comment = "Useful delivery")
    vm.selectScore(persisted.score)
    vm.updateComment(persisted.comment!!)
    vm.submitRating()
    advanceUntilIdle()
    assertEquals(RatingError.Unknown, vm.ratingState.value.error)
    assertTrue(vm.ratingState.value.visible)
    assertTrue(!vm.ratingState.value.submitting)
    assertEquals(persisted.comment, vm.ratingState.value.comment)
    val content = vm.uiState.value as OrderDetailsUiState.Content
    assertEquals(OrderStatus.DELIVERED, content.order.status)
    assertEquals(OrderMutationState.Saved, content.mutation)
    ratings.read = { RepositoryResult.Success(persisted) }
    vm.submitRating()
    advanceUntilIdle()
    assertTrue(vm.ratingState.value.submitted)
    assertEquals(persisted, (vm.uiState.value as OrderDetailsUiState.Content).submittedRating)
    assertEquals(1, ratings.inputs.size)
    vm.viewModelScope.cancel()
  }

  private fun TestScope.confirmedRatingVm(
      ratings: TestRatings,
      session: kotlinx.coroutines.flow.MutableStateFlow<String?> =
          kotlinx.coroutines.flow.MutableStateFlow(order.requesterId),
  ): OrderDetailsViewModel {
    val vm = ratingVm(ratings, session)
    advanceUntilIdle()
    vm.confirmReceipt()
    advanceUntilIdle()
    return vm
  }

  private fun assertInvalidRatingInput(score: Int, comment: String) = runTest {
    val ratings = TestRatings()
    val vm = confirmedRatingVm(ratings)
    vm.selectScore(score)
    vm.updateComment(comment)
    vm.submitRating()
    advanceUntilIdle()
    assertTrue(ratings.inputs.isEmpty())
    vm.viewModelScope.cancel()
  }

  private fun assertValidRatingComment(comment: String) = runTest {
    val vm = confirmedRatingVm(TestRatings())
    vm.selectScore(1)
    vm.updateComment(comment)
    assertTrue(vm.ratingState.value.valid)
    vm.viewModelScope.cancel()
  }

  private fun assertMatchingRatingReconciles(comment: String, savedComment: String?) = runTest {
    val ratings = TestRatings()
    val vm = confirmedRatingVm(ratings)
    vm.selectScore(4)
    vm.updateComment(comment)
    ratings.save = { RepositoryResult.Error(RatingError.Unknown) }
    vm.submitRating()
    advanceUntilIdle()
    ratings.read = { RepositoryResult.Success(ratings.saved.copy(comment = savedComment)) }
    vm.submitRating()
    advanceUntilIdle()
    assertTrue(vm.ratingState.value.submitted)
    assertTrue(!vm.ratingState.value.visible)
    assertEquals(null, vm.ratingState.value.error)
    assertEquals(1, ratings.reads)
    assertEquals(1, ratings.inputs.size)
    vm.viewModelScope.cancel()
  }

  private fun assertMismatchedRatingRejected(change: (Rating) -> Rating) = runTest {
    val ratings = TestRatings()
    val expected = ratings.saved.copy(comment = " exact ")
    val vm = confirmedRatingVm(ratings)
    vm.selectScore(expected.score)
    vm.updateComment(expected.comment!!)
    ratings.save = { RepositoryResult.Error(RatingError.Unknown) }
    vm.submitRating()
    advanceUntilIdle()
    ratings.read = { RepositoryResult.Success(change(expected)) }
    vm.submitRating()
    advanceUntilIdle()
    assertEquals(RatingError.AlreadyRated, vm.ratingState.value.error)
    assertTrue(!vm.ratingState.value.submitted && !vm.ratingState.value.visible)
    assertEquals(1, ratings.reads)
    assertEquals(1, ratings.inputs.size)
    vm.viewModelScope.cancel()
  }

  private fun assertLateRatingResultIgnored(duringRead: Boolean) = runTest {
    val ratings = TestRatings()
    val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(order.requesterId)
    val vm = confirmedRatingVm(ratings, session)
    vm.selectScore(4)
    val late = LateResult<RatingResult<Rating>>()
    ratings.save = { if (duringRead) RepositoryResult.Error(RatingError.Unknown) else late.await() }
    vm.submitRating()
    runCurrent()
    if (duringRead) {
      ratings.read = { late.await() }
      vm.submitRating()
      runCurrent()
    }
    assertEquals(order.requesterId, ratings.identity())
    session.value = null
    runCurrent()
    session.value = order.requesterId
    runCurrent()
    assertEquals(null, ratings.identity())
    late.complete(RepositoryResult.Success(ratings.saved))
    advanceUntilIdle()
    assertEquals(RatingDialogState(), vm.ratingState.value)
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    vm.viewModelScope.cancel()
  }

  private fun ratingVm(
      ratings: TestRatings,
      session: kotlinx.coroutines.flow.MutableStateFlow<String?> =
          kotlinx.coroutines.flow.MutableStateFlow(order.requesterId),
      status: OrderStatus = OrderStatus.READY_FOR_HANDOFF,
      currentUserId: () -> String? = { session.value },
  ): OrderDetailsViewModel {
    orders.lookup = { RepositoryResult.Success(order.copy(status = status)) }
    orders.decision = { RepositoryResult.Success(order.copy(status = OrderStatus.DELIVERED)) }
    return OrderDetailsViewModel(
        order.id,
        orders,
        trips,
        currentUserId,
        session,
        { identity ->
          ratings.also {
            it.identity = identity
            it.initialized = true
          }
        },
    )
  }

  private inner class TestRatings : RatingRepository {
    val saved = Rating(order.id, trip.id, order.requesterId, trip.ownerId, 4, null, now)
    val inputs = mutableListOf<NewRating>()
    var identity: () -> String? = { null }
    var reads = 0
    val readIds = mutableListOf<String>()
    var initialized = false
    var save: suspend () -> RatingResult<Rating> = { RepositoryResult.Success(saved) }
    var read: suspend () -> RatingResult<Rating?> = { RepositoryResult.Success(null) }

    override suspend fun submitRating(input: NewRating): RatingResult<Rating> {
      inputs += input
      return save()
    }

    override suspend fun getRatingForOrder(orderId: String): RatingResult<Rating?> {
      reads++
      readIds += orderId
      return read()
    }

    override suspend fun getRatingSummary(commandoId: String): RatingResult<RatingSummary> =
        error("Unused")

    override suspend fun getReliabilitySummary(
        commandoId: String
    ): RatingResult<ReliabilitySummary> = error("Unused")
  }

  /** suspendCoroutine deliberately delivers a result even after the calling job is cancelled. */
  private class LateResult<T> {
    private val gate = CompletableDeferred<T>()
    var returns = 0
      private set

    suspend fun await(): T {
      val result =
          suspendCoroutine<T> { continuation ->
            gate.invokeOnCompletion { continuation.resume(gate.getCompleted()) }
          }
      returns++
      return result
    }

    fun complete(value: T) {
      gate.complete(value)
    }
  }

  private inner class RecordingOrders : OrderRepository {
    override suspend fun editOrder(
        orderId: String,
        draft: OrderDraft,
        expectedRevision: Int,
    ): OrderResult<Order> = error("Not used")

    var cancellations = 0

    override suspend fun confirmReceipt(orderId: String): OrderResult<Order> {
      receiptIds += orderId
      return decision()
    }

    val ids = mutableListOf<String>()
    val receiptIds = mutableListOf<String>()
    val decisions = mutableListOf<Pair<String, OrderDecision>>()
    val revisions = mutableListOf<Int>()
    val readyIds = mutableListOf<String>()
    var decision: suspend () -> OrderResult<Order> = { error("Not configured") }
    var lookup: suspend () -> OrderResult<Order> = { RepositoryResult.Success(order) }

    override suspend fun getOrderById(orderId: String): OrderResult<Order> {
      ids += orderId
      return lookup()
    }

    override suspend fun createOrder(draft: OrderDraft, intentId: String?): OrderResult<Order> =
        error("Not used")

    override suspend fun markReadyForHandoff(orderId: String): OrderResult<Order> {
      readyIds += orderId
      return decision()
    }

    var acceptedCancellations = 0

    override suspend fun cancelAcceptedOrder(orderId: String): OrderResult<Order> {
      acceptedCancellations++
      return decision()
    }

    override suspend fun expireUnpaidOrder(orderId: String): OrderResult<Order> = decision()

    override suspend fun decideOrder(
        orderId: String,
        decision: OrderDecision,
        expectedRevision: Int,
    ): OrderResult<Order> {
      decisions += orderId to decision
      revisions += expectedRevision
      return this.decision()
    }

    override suspend fun cancelOrder(orderId: String): OrderResult<Order> {
      cancellations++
      return decision()
    }

    override suspend fun getMyOrders(): OrderResult<List<Order>> = error("Not used")

    override suspend fun getOrdersForTrip(tripId: String): OrderResult<List<Order>> =
        error("Not used")
  }

  private inner class RecordingTrips : TripRepository {
    val ids = mutableListOf<String>()
    var lookup: suspend () -> TripResult<Trip> = { RepositoryResult.Success(trip) }

    override suspend fun getTripById(tripId: String): TripResult<Trip> {
      ids += tripId
      return lookup()
    }

    override suspend fun publishTrip(tripId: String, newTrip: NewTrip): TripResult<Trip> =
        error("Not used")

    override suspend fun getUpcomingTrips(): TripResult<List<Trip>> = error("Not used")

    override suspend fun getMyTrips(): TripResult<List<Trip>> = error("Not used")

    override suspend fun transitionTrip(
        tripId: String,
        transition: TripTransition,
    ): TripResult<Trip> = error("Not used")
  }
}
