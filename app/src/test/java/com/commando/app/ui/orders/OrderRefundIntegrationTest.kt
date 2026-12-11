package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.commando.app.MainDispatcherRule
import com.commando.app.R
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.payments.FakePaymentRepository
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.PaymentResult
import com.commando.app.data.repository.payments.StripeRefundPaymentRepository
import com.commando.app.data.repository.ratings.context
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.model.*
import com.commando.app.testing.PaymentFixtures
import com.commando.app.ui.orders.OrderPaymentFixture.order
import com.commando.app.ui.orders.OrderPaymentFixture.trip
import com.commando.app.ui.theme.CommandoTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrderRefundIntegrationTest {
  @get:Rule val dispatcher = MainDispatcherRule()
  private val trips = FakeTripRepository(trip.ownerId, initialTrips = listOf(trip))
  private val orders = FakeOrderRepository({ trip.ownerId }, listOf(order), tripRepository = trips)
  private val payment = OrderPaymentFixture.payment(PaymentStatus.CONFIRMED)
  private val refund =
      PaymentFixtures.refund().copy(amountCents = payment.amountCents, requestedBy = trip.ownerId)
  private var saved: Refund? = null
  private var enabled = true
  private val user = MutableStateFlow<String?>(trip.ownerId)
  private val online = MutableStateFlow(true)
  private val cache by lazy { SessionCache { user.value } }
  private var paymentRead: suspend () -> PaymentResult<Payment?> = {
    RepositoryResult.Success(payment)
  }
  private var refundRead: suspend () -> PaymentResult<Refund?> = { RepositoryResult.Success(saved) }
  private var reads = 0
  private var paymentReads = 0
  private val providerCalls = mutableListOf<String>()
  private var providerCall: suspend (String) -> RefundStatus? = { saved?.status }
  private val payments =
      object :
          PaymentRepository by FakePaymentRepository(
              { trip.ownerId },
              listOf(order),
              mapOf(trip.id to trip.ownerId),
              listOf(payment),
          ) {
        override val supportsRefundRequests
          get() = enabled

        override suspend fun getPayment(orderId: String): PaymentResult<Payment?> {
          paymentReads++
          return paymentRead()
        }

        override suspend fun getRefund(orderId: String): PaymentResult<Refund?> {
          reads++
          return refundRead()
        }

        override suspend fun refundForCancellation(orderId: String): PaymentResult<Refund> {
          saved = refund
          return RepositoryResult.Success(refund)
        }
      }

  private val trustedPayments by lazy {
    StripeRefundPaymentRepository(payments, { user.value }) { name, _ ->
      providerCalls += name
      providerCall(name)
    }
  }

  private fun model(
      configured: Boolean = true,
      stored: Order = order,
      useCache: Boolean = true,
      trusted: Boolean = false,
  ) =
      OrderDetailsViewModel(
          order.id,
          if (stored == order) orders
          else FakeOrderRepository({ user.value }, listOf(stored), tripRepository = trips),
          trips,
          { user.value },
          sessionChanges = user,
          paymentRepositoryFactory =
              if (configured) ({ if (trusted) trustedPayments else payments }) else null,
          online = online,
          cache = if (useCache) cache else null,
      )

  @Test
  fun trustedPendingRefundIsReconciledBeforeTheExistingCancellationCanCommit() = runTest {
    providerCall = { name ->
      if (name == "startStripeRefund") saved = refund.copy(status = RefundStatus.PENDING)
      saved?.status
    }
    val vm = model(trusted = true)
    advanceUntilIdle()
    vm.cancel()
    advanceUntilIdle()
    val pending = vm.uiState.value as OrderDetailsUiState.Content
    assertEquals(OrderStatus.ACCEPTED, pending.order.status)
    assertEquals(RefundStatus.PENDING, (pending.refund as RefundUiState.Content).refund?.status)
    saved = refund
    vm.refreshRefund()
    advanceUntilIdle()
    vm.cancel()
    advanceUntilIdle()
    assertEquals(
        OrderStatus.CANCELLED,
        (vm.uiState.value as OrderDetailsUiState.Content).order.status,
    )
    assertEquals(1, providerCalls.count { it == "startStripeRefund" })
  }

  @Test
  fun trustedLostReplyRecoversOnReconnectWithoutSubmittingAnotherRefund() = runTest {
    providerCall = { name ->
      if (name == "startStripeRefund") {
        saved = refund
        throw IllegalStateException("Response lost after provider commit")
      }
      saved?.status
    }
    val vm = model(trusted = true)
    advanceUntilIdle()
    vm.cancel()
    advanceUntilIdle()
    assertEquals(
        OrderStatus.ACCEPTED,
        (vm.uiState.value as OrderDetailsUiState.Content).order.status,
    )
    online.value = false
    advanceUntilIdle()
    online.value = true
    advanceUntilIdle()
    vm.cancel()
    advanceUntilIdle()
    assertEquals(
        OrderStatus.CANCELLED,
        (vm.uiState.value as OrderDetailsUiState.Content).order.status,
    )
    assertEquals(1, providerCalls.count { it == "startStripeRefund" })
  }

  @Test
  fun tripCancellationRecoversPartialRefundProgressPerOrderBeforeClosingTheTrip() = runTest {
    val affected = listOf(order, order.copy(id = "second", requesterId = "second-requester"))
    val captured = affected.map {
      payment.copy(id = it.id, orderId = it.id, requesterId = it.requesterId)
    }
    val persisted = mutableMapOf<String, Refund>()
    val starts = mutableListOf<String>()
    var secondPending = true
    val storage =
        object :
            PaymentRepository by FakePaymentRepository(
                { trip.ownerId },
                affected,
                mapOf(trip.id to trip.ownerId),
                captured,
            ) {
          override suspend fun getRefund(orderId: String) =
              RepositoryResult.Success(persisted[orderId])
        }
    val provider =
        StripeRefundPaymentRepository(storage, { trip.ownerId }) { name, id ->
          if (name == "startStripeRefund") {
            starts += id
            val paid = captured.single { it.orderId == id }
            persisted[id] =
                refund.copy(
                    operationId = "refund-$id",
                    orderId = id,
                    paymentId = id,
                    requesterId = paid.requesterId,
                    amountCents = paid.amountCents,
                    status = if (id == "second") RefundStatus.PENDING else RefundStatus.CONFIRMED,
                )
          }
          if (id == "second" && !secondPending && persisted[id] != null) {
            persisted[id] = persisted.getValue(id).copy(status = RefundStatus.CONFIRMED)
          }
          persisted[id]?.status
        }
    lateinit var lifecycleOrders: FakeOrderRepository
    val lifecycleTrips =
        FakeTripRepository(
            trip.ownerId,
            initialTrips = listOf(trip),
            tripOrderStatuses = { id ->
              (lifecycleOrders.getOrdersForTrip(id) as RepositoryResult.Success).data.map {
                it.status
              }
            },
        )
    lifecycleOrders =
        FakeOrderRepository({ trip.ownerId }, affected, tripRepository = lifecycleTrips)
    fun details(id: String) =
        OrderDetailsViewModel(
            id,
            lifecycleOrders,
            lifecycleTrips,
            { trip.ownerId },
            paymentRepositoryFactory = { provider },
        )
    val first = details(order.id)
    val second = details("second")
    advanceUntilIdle()
    first.cancel()
    second.cancel()
    advanceUntilIdle()
    assertEquals(
        OrderStatus.CANCELLED,
        (first.uiState.value as OrderDetailsUiState.Content).order.status,
    )
    assertEquals(
        OrderStatus.ACCEPTED,
        (second.uiState.value as OrderDetailsUiState.Content).order.status,
    )
    assertEquals(
        RepositoryResult.Error(TripError.OrdersStillOpen),
        lifecycleTrips.transitionTrip(trip.id, TripTransition.CANCEL),
    )
    secondPending = false
    val recovered = details("second")
    advanceUntilIdle()
    recovered.cancel()
    advanceUntilIdle()
    assertEquals(
        OrderStatus.CANCELLED,
        (recovered.uiState.value as OrderDetailsUiState.Content).order.status,
    )
    assertEquals(
        TripStatus.CANCELLED,
        (lifecycleTrips.transitionTrip(trip.id, TripTransition.CANCEL) as RepositoryResult.Success)
            .data
            .status,
    )
    assertEquals(listOf(order.id, "second"), starts)
    assertEquals(setOf(order.id, "second"), persisted.keys)
    assertTrue(persisted.values.all { it.status == RefundStatus.CONFIRMED })
  }

  @Test
  fun refreshRecoversAnUnreadableUnpaidOrderBeforeCancellation() = runTest {
    user.value = order.requesterId
    paymentRead = { RepositoryResult.Error(PaymentError.UNKNOWN) }
    val vm = model(stored = order.copy(status = OrderStatus.PENDING))
    advanceUntilIdle()
    assertTrue(
        (vm.uiState.value as OrderDetailsUiState.Content).refund is RefundUiState.Unavailable
    )
    paymentRead = { RepositoryResult.Success(null) }
    vm.refreshRefund()
    advanceUntilIdle()
    assertEquals(
        RepositoryResult.Success(null),
        (vm.uiState.value as OrderDetailsUiState.Content).payment,
    )
    vm.cancel()
    advanceUntilIdle()
    assertEquals(
        OrderStatus.CANCELLED,
        (vm.uiState.value as OrderDetailsUiState.Content).order.status,
    )
    assertNull(saved)
  }

  @Test
  fun cancellationRecoversAFailedPaymentReadWithoutReopening() = runTest {
    user.value = order.requesterId
    paymentRead = { RepositoryResult.Error(PaymentError.UNKNOWN) }
    val vm = model(stored = order.copy(status = OrderStatus.PENDING))
    advanceUntilIdle()
    paymentRead = { RepositoryResult.Success(null) }
    vm.cancel()
    advanceUntilIdle()
    assertEquals(
        OrderStatus.CANCELLED,
        (vm.uiState.value as OrderDetailsUiState.Content).order.status,
    )
    assertEquals(2, paymentReads)
  }

  @Test
  fun paymentCapturedAfterOpeningMustBeRefundedBeforeCancellation() = runTest {
    paymentRead = { RepositoryResult.Success(null) }
    val vm = model()
    advanceUntilIdle()
    paymentRead = { RepositoryResult.Success(payment) }
    saved = refund.copy(status = RefundStatus.PENDING)
    vm.cancel()
    advanceUntilIdle()
    val content = vm.uiState.value as OrderDetailsUiState.Content
    assertEquals(OrderStatus.ACCEPTED, content.order.status)
    assertEquals(saved, (content.refund as RefundUiState.Content).refund)
    assertFalse(content.isSaving)
    assertEquals(2, paymentReads)
  }

  @Test
  fun failedCancellationPaymentRecheckCannotMeanUnpaid() = runTest {
    paymentRead = { RepositoryResult.Success(null) }
    val vm = model()
    advanceUntilIdle()
    paymentRead = { RepositoryResult.Error(PaymentError.PERMISSION_DENIED) }
    vm.cancel()
    advanceUntilIdle()
    val content = vm.uiState.value as OrderDetailsUiState.Content
    assertEquals(OrderStatus.ACCEPTED, content.order.status)
    assertEquals(RefundUiState.Unavailable(PaymentError.PERMISSION_DENIED), content.refund)
    assertFalse(content.isSaving)
    assertNull(saved)
  }

  @Test
  fun refreshWhilePaymentReadIsPendingReusesTheActiveRead() = runTest {
    val gate = CompletableDeferred<PaymentResult<Payment?>>()
    paymentRead = { gate.await() }
    val vm = model()
    runCurrent()
    vm.refreshRefund()
    runCurrent()
    assertEquals(1, paymentReads)
    gate.complete(RepositoryResult.Success(payment))
    advanceUntilIdle()
    assertEquals(
        RepositoryResult.Success(payment),
        (vm.uiState.value as OrderDetailsUiState.Content).payment,
    )
  }

  @Test
  fun accountChangeDuringFreshPaymentPreflightCannotCancel() = runTest {
    val vm = model()
    advanceUntilIdle()
    val gate = CompletableDeferred<PaymentResult<Payment?>>()
    paymentRead = { gate.await() }
    vm.cancel()
    runCurrent()
    user.value = "another-account"
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    assertNull(saved)
  }

  @Test
  fun repeatedTapsDoNotDuplicatePaymentPreflight() = runTest {
    val vm = model()
    advanceUntilIdle()
    val gate = CompletableDeferred<PaymentResult<Payment?>>()
    paymentRead = { gate.await() }
    vm.cancel()
    runCurrent()
    vm.cancel()
    vm.refreshRefund()
    assertEquals(2, paymentReads)
    gate.complete(RepositoryResult.Success(payment))
    advanceUntilIdle()
    assertEquals(
        OrderStatus.CANCELLED,
        (vm.uiState.value as OrderDetailsUiState.Content).order.status,
    )
  }

  @Test
  fun disconnectDuringFreshPaymentPreflightReleasesCancellation() = runTest {
    val vm = model()
    advanceUntilIdle()
    val gate = CompletableDeferred<PaymentResult<Payment?>>()
    paymentRead = { gate.await() }
    vm.cancel()
    runCurrent()
    online.value = false
    advanceUntilIdle()
    val content = vm.uiState.value as OrderDetailsUiState.Content
    assertFalse(content.live)
    assertFalse(content.isSaving)
    assertEquals(OrderStatus.ACCEPTED, content.order.status)
    assertNull(saved)
  }

  @Test
  fun anExistingRefundBlocksHandoffInEveryRefundState() = runTest {
    for (status in RefundStatus.entries) {
      saved = refund.copy(status = status)
      val vm = model()
      advanceUntilIdle()
      assertFalse((vm.uiState.value as OrderDetailsUiState.Content).canMarkReadyForHandoff)
      vm.markReadyForHandoff()
      advanceUntilIdle()
      assertEquals(
          OrderStatus.ACCEPTED,
          (vm.uiState.value as OrderDetailsUiState.Content).order.status,
      )
    }
  }

  @Test
  fun confirmedRefundAllowsTheExistingOwnerCancellation() = runTest {
    val vm = model()
    advanceUntilIdle()
    vm.cancel()
    advanceUntilIdle()
    assertEquals(
        OrderStatus.CANCELLED,
        (vm.uiState.value as OrderDetailsUiState.Content).order.status,
    )
    assertEquals(refund, saved)
  }

  @Test
  fun pendingRefundKeepsTheOrderAcceptedUntilConfirmation() = runTest {
    saved = refund.copy(status = RefundStatus.PENDING)
    val vm = model()
    advanceUntilIdle()
    vm.cancel()
    advanceUntilIdle()
    assertEquals(
        OrderStatus.ACCEPTED,
        (vm.uiState.value as OrderDetailsUiState.Content).order.status,
    )
    saved = refund
    vm.refreshRefund()
    advanceUntilIdle()
    vm.cancel()
    advanceUntilIdle()
    assertEquals(
        OrderStatus.CANCELLED,
        (vm.uiState.value as OrderDetailsUiState.Content).order.status,
    )
  }

  @Test
  fun disabledBackendLeavesPaidCancellationUnfinished() = runTest {
    enabled = false
    val vm = model()
    advanceUntilIdle()
    vm.cancel()
    advanceUntilIdle()
    val content = vm.uiState.value as OrderDetailsUiState.Content
    assertEquals(OrderStatus.ACCEPTED, content.order.status)
    assertTrue(content.refund is RefundUiState.Unavailable)
    assertNull(saved)
  }

  @Test
  fun refreshWhileLoadingDoesNotStartARefundRead() = runTest {
    val vm = model()
    vm.refreshRefund()
    assertEquals(0, reads)
    advanceUntilIdle()
  }

  @Test
  fun refreshWithoutPaymentIntegrationDoesNothing() = runTest {
    val vm = model(configured = false)
    advanceUntilIdle()
    vm.refreshRefund()
    assertEquals(RefundUiState.Hidden, (vm.uiState.value as OrderDetailsUiState.Content).refund)
  }

  @Test
  fun refreshAfterAccountChangeEndsTheSession() = runTest {
    val vm = model()
    advanceUntilIdle()
    user.value = "another-account"
    vm.refreshRefund()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun offlineRefreshCannotReadRefunds() = runTest {
    val vm = model()
    advanceUntilIdle()
    online.value = false
    runCurrent()
    val previous = reads
    vm.refreshRefund()
    advanceUntilIdle()
    assertEquals(previous, reads)
    assertEquals(RefundUiState.Hidden, (vm.uiState.value as OrderDetailsUiState.Content).refund)
  }

  @Test
  fun refreshDuringCancellationDoesNotDuplicateRefundReads() = runTest {
    val gate = CompletableDeferred<PaymentResult<Refund?>>()
    val vm = model()
    advanceUntilIdle()
    refundRead = { gate.await() }
    vm.cancel()
    runCurrent()
    val previous = reads
    vm.refreshRefund()
    assertEquals(previous, reads)
    gate.complete(RepositoryResult.Success(refund))
    advanceUntilIdle()
    assertEquals(
        OrderStatus.CANCELLED,
        (vm.uiState.value as OrderDetailsUiState.Content).order.status,
    )
  }

  @Test
  fun requesterCanCancelAnUnpaidPendingOrder() = runTest {
    user.value = order.requesterId
    paymentRead = { RepositoryResult.Success(null) }
    val vm = model(stored = order.copy(status = OrderStatus.PENDING))
    advanceUntilIdle()
    vm.refreshRefund()
    advanceUntilIdle()
    vm.cancel()
    advanceUntilIdle()
    assertEquals(
        OrderStatus.CANCELLED,
        (vm.uiState.value as OrderDetailsUiState.Content).order.status,
    )
    assertEquals(0, reads)
  }

  @Test
  fun requesterRefreshOfAcceptedOrderHidesMissingRefund() = runTest {
    user.value = order.requesterId
    val vm = model()
    advanceUntilIdle()
    vm.refreshRefund()
    advanceUntilIdle()
    assertEquals(RefundUiState.Hidden, (vm.uiState.value as OrderDetailsUiState.Content).refund)
  }

  @Test
  fun lateRefundCannotRestoreAnotherAccountsContent() = runTest {
    val gate = CompletableDeferred<PaymentResult<Refund?>>()
    refundRead = { withContext(NonCancellable) { gate.await() } }
    val vm = model()
    runCurrent()
    user.value = "another-account"
    runCurrent()
    gate.complete(RepositoryResult.Success(refund))
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun reconnectDoesNotRefreshRefundsFromCachedContent() = runTest {
    val vm = model()
    advanceUntilIdle()
    online.value = false
    runCurrent()
    val previous = reads
    online.value = true
    vm.refreshRefund()
    assertEquals(previous, reads)
    assertFalse((vm.uiState.value as OrderDetailsUiState.Content).live)
    advanceUntilIdle()
  }

  @Test
  fun disconnectWithoutACachedOrderReleasesCancellation() = runTest {
    val gate = CompletableDeferred<PaymentResult<Payment?>>()
    paymentRead = { gate.await() }
    val vm = model(useCache = false)
    runCurrent()
    vm.cancel()
    runCurrent()
    online.value = false
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.OfflineUnavailable, vm.uiState.value)
    assertNull(saved)
  }

  @Test
  fun accountChangeWhileAwaitingPaymentPreventsCancellation() = runTest {
    val gate = CompletableDeferred<PaymentResult<Payment?>>()
    paymentRead = { gate.await() }
    val vm = model()
    runCurrent()
    vm.cancel()
    runCurrent()
    user.value = "another-account"
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    assertNull(saved)
  }

  @Test
  fun disconnectWhileWaitingForPaymentDoesNotCancelTheOrder() = runTest {
    val gate = CompletableDeferred<PaymentResult<Payment?>>()
    paymentRead = { gate.await() }
    val vm = model()
    runCurrent()
    vm.cancel()
    runCurrent()
    online.value = false
    advanceUntilIdle()
    val content = vm.uiState.value as OrderDetailsUiState.Content
    assertFalse(content.live)
    assertFalse(content.isSaving)
    assertEquals(OrderStatus.ACCEPTED, content.order.status)
    assertNull(saved)
  }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class OrderRefundScreenTest {
  @get:Rule val compose = createComposeRule()
  private var refreshes = 0

  private fun show(state: RefundUiState) = compose.setContent {
    CommandoTheme {
      OrderDetailsScreen(
          OrderDetailsUiState.Content(order, trip, trip.ownerId, refund = state),
          {},
          {},
          onRefundRefresh = { refreshes++ },
      )
    }
  }

  private fun status(status: RefundStatus, message: Int) {
    val refund = PaymentFixtures.refund(status)
    show(RefundUiState.Content(PaymentFixtures.captured, refund))
    compose.onNodeWithTag(OrderRefundTestTags.STATUS).performScrollTo()
    val context =
        androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
    compose.onNodeWithText(context.getString(message)).assertIsDisplayed()
  }

  @Test
  fun confirmedRefundIsClearlyIdentified() =
      status(RefundStatus.CONFIRMED, R.string.refund_confirmed)

  @Test
  fun pendingRefundDoesNotImplyCancellation() =
      status(RefundStatus.PENDING, R.string.refund_pending)

  @Test
  fun failedRefundOffersRecoveryFeedback() = status(RefundStatus.FAILED, R.string.refund_failed)

  @Test
  fun uncertainRefundRequestsReconciliation() =
      status(RefundStatus.UNCERTAIN, R.string.refund_uncertain)

  @Test
  fun refreshRequestsARead() {
    show(RefundUiState.Unavailable(PaymentError.UNKNOWN))
    compose.onNodeWithTag(OrderRefundTestTags.REFRESH).performScrollTo().performClick()
    assertEquals(1, refreshes)
  }

  @Test
  fun loadingDisablesRepeatedRefresh() {
    show(RefundUiState.Loading)
    compose.onNodeWithTag(OrderRefundTestTags.REFRESH).performScrollTo().assertIsNotEnabled()
  }

  @Test
  fun refundRecordHidesTheHandoffAction() {
    show(RefundUiState.Content(PaymentFixtures.captured, PaymentFixtures.refund()))
    compose.onNodeWithTag(OrderDetailsTestTags.MARK_READY_FOR_HANDOFF).assertDoesNotExist()
  }

  @Test
  fun unpaidOrdersHaveNoRefundCard() {
    show(RefundUiState.Hidden)
    compose.onNodeWithTag(OrderRefundTestTags.STATUS).assertDoesNotExist()
  }

  @Test
  fun processingShowsProgressAndDisablesRefresh() {
    show(RefundUiState.Content(PaymentFixtures.captured, null, processing = true))
    compose.onNodeWithTag(OrderRefundTestTags.PROGRESS).assertExists()
    compose.onNodeWithTag(OrderRefundTestTags.REFRESH).performScrollTo().assertIsNotEnabled()
  }

  private fun feedback(state: RefundUiState, message: Int) {
    show(state)
    val context =
        androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
    compose.onNodeWithText(context.getString(message)).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun pendingPaymentRequiresConfirmation() =
      feedback(
          RefundUiState.Content(
              PaymentFixtures.captured.copy(status = PaymentStatus.PENDING),
              null,
          ),
          R.string.refund_payment_unconfirmed,
      )

  @Test
  fun missingRefundRequiresARefundBeforeCancellation() =
      feedback(
          RefundUiState.Content(PaymentFixtures.captured, null),
          R.string.refund_required,
      )

  @Test
  fun failedRefundCommandShowsUnavailableFeedback() =
      feedback(
          RefundUiState.Content(PaymentFixtures.captured, null, error = PaymentError.UNKNOWN),
          R.string.refund_unavailable,
      )
}
