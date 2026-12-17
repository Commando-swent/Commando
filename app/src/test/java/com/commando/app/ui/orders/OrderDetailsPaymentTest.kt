package com.commando.app.ui.orders

// AI assistance: Claude Code (#419).
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.commando.app.R
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.payments.FakePaymentRepository
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.PaymentResult
import com.commando.app.data.repository.payments.ProviderCheckout
import com.commando.app.data.repository.payments.StripeCheckoutAttempt
import com.commando.app.data.repository.payments.StripeCheckoutOptions
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.*
import com.commando.app.ui.orders.OrderPaymentFixture.order
import com.commando.app.ui.orders.OrderPaymentFixture.payment
import com.commando.app.ui.orders.OrderPaymentFixture.trip
import com.commando.app.ui.theme.CommandoTheme
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** One requester's accepted order: 3 × CHF 2.30 + CHF 1.50 commission = CHF 8.40. */
internal object OrderPaymentFixture {
  private val time = Instant.parse("2026-11-20T12:00:00Z")
  val trip =
      Trip(
          "trip",
          "commando",
          Location("Migros EPFL", 46.52, 6.57),
          time,
          Location("Rolex Learning Center", 46.52, 6.57),
          TripStatus.PUBLISHED,
          time,
          time,
      )
  val order =
      Order(
          "order",
          trip.id,
          "requester",
          listOf(OrderItem("milk", "Milk", 230, 3)),
          150,
          OrderStatus.ACCEPTED,
          time,
      )

  fun payment(status: PaymentStatus, method: PaymentMethod = PaymentMethod.TWINT) =
      Payment(order.id, order.id, order.requesterId, order.totalCents, method, status)
}

/** Order Details reads the persisted payment through the shared fake payment repository. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrderDetailsPaymentTest {
  private var user: String? = order.requesterId

  @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

  @After fun tearDown() = Dispatchers.resetMain()

  private fun orders(stored: Order = order) =
      FakeOrderRepository(
          { user },
          listOf(stored),
          tripRepository = FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
      )

  private fun fake(vararg payments: Payment, stored: Order = order) =
      FakePaymentRepository(
          { user },
          listOf(stored),
          mapOf(trip.id to trip.ownerId),
          payments.toList(),
      )

  private fun TestScope.loaded(
      payments: PaymentRepository?,
      orderRepository: OrderRepository = orders(),
  ): OrderDetailsUiState.Content {
    val vm =
        OrderDetailsViewModel(
            order.id,
            orderRepository,
            FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
            { user },
            paymentRepositoryFactory =
                payments?.let { repository ->
                  { identity ->
                    paymentIdentity = identity
                    repository
                  }
                },
        )
    advanceUntilIdle()
    return vm.uiState.value as OrderDetailsUiState.Content
  }

  /** The identity Order Details handed to the payment repository factory. */
  private var paymentIdentity: (() -> String?)? = null
  private var reads = 0

  private fun countingReads() =
      object : PaymentRepository by fake() {
        override suspend fun getPayment(orderId: String): PaymentResult<Payment?> {
          reads++
          return RepositoryResult.Success(null)
        }
      }

  /** Even if an order read leaked to another viewer, Order Details must not query the payment. */
  private fun leakyOrders() =
      object : OrderRepository by orders() {
        override suspend fun getOrderById(orderId: String) = RepositoryResult.Success(order)
      }

  @Test
  fun settlementRefreshReconcilesBeforeReadingItsUpdatedAmount() = runTest {
    var settlement = FinalSettlement(700, 0, RefundStatus.UNCERTAIN)
    var recoveries = 0
    var recoverOnRead = false
    val provider =
        object : PaymentRepository by fake(), ProviderCheckout {
          override suspend fun options(): PaymentResult<StripeCheckoutOptions> = error("Unused")

          override suspend fun start(
              orderId: String,
              method: PaymentMethod,
          ): PaymentResult<StripeCheckoutAttempt> = error("Unused")

          override suspend fun getPayment(orderId: String) =
              RepositoryResult.Success(
                  payment(PaymentStatus.CONFIRMED)
                      .copy(provider = "stripe", settlement = settlement)
              )

          override suspend fun getRefund(orderId: String): PaymentResult<Refund?> {
            recoveries++
            if (recoverOnRead) settlement = FinalSettlement(700, 140, RefundStatus.CONFIRMED)
            return RepositoryResult.Success(null)
          }
        }
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders(),
            FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
            { user },
            paymentRepositoryFactory = { provider },
        )
    advanceUntilIdle()
    val before = recoveries
    recoverOnRead = true
    vm.refreshProviderPayment()
    advanceUntilIdle()
    assertEquals(before + 1, recoveries)
    val paid =
        ((vm.uiState.value as OrderDetailsUiState.Content).payment as RepositoryResult.Success)
            .data!!
    assertEquals(RefundStatus.CONFIRMED, paid.settlement!!.status)
    assertEquals(140L, paid.settlement!!.refundedCents)
    vm.refreshProviderPayment()
    advanceUntilIdle()
    assertEquals(before + 1, recoveries)
  }

  @Test
  fun providerRefreshCannotReadWhileLoadingOfflineOrSignedOut() = runTest {
    val online = MutableStateFlow(true)
    val provider =
        object : PaymentRepository by countingReads(), ProviderCheckout {
          override suspend fun options(): PaymentResult<StripeCheckoutOptions> =
              error("Order Details does not open checkout")

          override suspend fun start(
              orderId: String,
              method: PaymentMethod,
          ): PaymentResult<StripeCheckoutAttempt> = error("Order Details cannot start checkout")
        }
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders(),
            FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
            { user },
            paymentRepositoryFactory = { provider },
            online = online,
        )
    vm.refreshProviderPayment()
    assertEquals(0, reads)
    advanceUntilIdle()
    assertEquals(1, reads)

    online.value = false
    vm.refreshProviderPayment()
    advanceUntilIdle()
    assertEquals(1, reads)

    user = null
    vm.refreshProviderPayment()
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    assertEquals(1, reads)
  }

  @Test
  fun providerUpdatesUnlockHandoffOnlyAfterTrustedPreparation() = runTest {
    user = trip.ownerId
    var payment = payment(PaymentStatus.PENDING, PaymentMethod.CARD).copy(provider = "stripe")
    var preparation: OrderResult<Unit> =
        RepositoryResult.Error(
            com.commando.app.data.repository.orders.OrderError.HandoffRefundPending
        )
    var transitions = 0
    var preparationGate: CompletableDeferred<Unit>? = null
    val updates = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val provider =
        object : PaymentRepository by fake(), ProviderCheckout {
          override fun changes(orderId: String) = updates

          override suspend fun getPayment(orderId: String) = RepositoryResult.Success(payment)

          override suspend fun options(): PaymentResult<StripeCheckoutOptions> =
              error("Owner does not open checkout")

          override suspend fun start(
              orderId: String,
              method: PaymentMethod,
          ): PaymentResult<StripeCheckoutAttempt> = error("Owner cannot start payment")

          override suspend fun prepareHandoff(orderId: String): OrderResult<Unit> {
            preparationGate?.await()
            return preparation
          }
        }
    val repository =
        object : OrderRepository by orders() {
          override suspend fun markReadyForHandoff(orderId: String): OrderResult<Order> {
            transitions++
            return RepositoryResult.Success(order.copy(status = OrderStatus.READY_FOR_HANDOFF))
          }
        }
    val vm =
        OrderDetailsViewModel(
            order.id,
            repository,
            FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
            { user },
            paymentRepositoryFactory = { provider },
        )
    advanceUntilIdle()
    assertTrue((vm.uiState.value as OrderDetailsUiState.Content).paymentUnresolved)
    vm.markReadyForHandoff()
    advanceUntilIdle()
    assertEquals(0, transitions)
    payment = payment.copy(status = PaymentStatus.UNCERTAIN)
    updates.tryEmit(Unit)
    advanceUntilIdle()
    assertTrue((vm.uiState.value as OrderDetailsUiState.Content).paymentUnresolved)

    payment = payment.copy(status = PaymentStatus.CONFIRMED, provider = null)
    updates.tryEmit(Unit)
    advanceUntilIdle()
    assertFalse((vm.uiState.value as OrderDetailsUiState.Content).canMarkReadyForHandoff)

    payment = payment.copy(provider = "stripe")
    updates.tryEmit(Unit)
    advanceUntilIdle()
    vm.markReadyForHandoff()
    advanceUntilIdle()
    assertEquals(0, transitions)
    assertEquals(
        OrderMutationState.Failed(
            com.commando.app.data.repository.orders.OrderError.HandoffRefundPending
        ),
        (vm.uiState.value as OrderDetailsUiState.Content).mutation,
    )
    preparation = RepositoryResult.Success(Unit)
    val gate = CompletableDeferred<Unit>().also { preparationGate = it }
    vm.markReadyForHandoff()
    runCurrent()
    vm.refreshProviderPayment()
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(1, transitions)
    assertEquals(
        OrderStatus.READY_FOR_HANDOFF,
        (vm.uiState.value as OrderDetailsUiState.Content).order.status,
    )
    vm.refreshProviderPayment()
    advanceUntilIdle()
    assertFalse((vm.uiState.value as OrderDetailsUiState.Content).canMarkReadyForHandoff)
  }

  @Test
  fun requesterReadsAnUnpaidAcceptedOrderAsUnpaid() = runTest {
    assertEquals(RepositoryResult.Success(null), loaded(fake()).payment)
  }

  @Test fun requesterCanPayAnUnpaidAcceptedOrder() = runTest { assertTrue(loaded(fake()).canPay) }

  @Test
  fun everyPersistedPaymentStatusIsReloaded() = runTest {
    for (status in PaymentStatus.entries) {
      val stored = payment(status)
      assertEquals(status.name, RepositoryResult.Success(stored), loaded(fake(stored)).payment)
    }
  }

  @Test
  fun onlyAConfirmedPaymentClosesThePayEntry() = runTest {
    for (status in PaymentStatus.entries) {
      val canPay = loaded(fake(payment(status))).canPay
      assertEquals(status.name, status != PaymentStatus.CONFIRMED, canPay)
    }
  }

  @Test
  fun paymentReadFailureIsUnavailableAndCannotBePaid() = runTest {
    val throwing =
        object : PaymentRepository by fake() {
          override suspend fun getPayment(orderId: String) = throw IllegalStateException("offline")
        }
    val content = loaded(throwing)
    assertEquals(RepositoryResult.Error(PaymentError.UNKNOWN), content.payment)
    assertFalse(content.canPay)
  }

  @Test
  fun unconfiguredPaymentsHideTheStatusAndPayEntry() = runTest {
    val content = loaded(null)
    assertNull(content.payment)
    assertFalse(content.canPay)
  }

  @Test
  fun tripOwnerReadsThePaymentStatus() = runTest {
    user = trip.ownerId
    assertEquals(RepositoryResult.Success(null), loaded(fake()).payment)
  }

  @Test
  fun tripOwnerCannotPayTheRequesterOrder() = runTest {
    user = trip.ownerId
    assertFalse(loaded(fake()).canPay)
  }

  @Test
  fun unrelatedViewerNeverReadsThePayment() = runTest {
    user = "stranger"
    val content = loaded(countingReads(), leakyOrders())
    assertNull(content.payment)
    assertFalse(content.canPay)
    assertEquals(0, reads)
  }

  @Test
  fun signedOutViewerNeverReadsThePayment() = runTest {
    user = null
    val content = loaded(countingReads(), leakyOrders())
    assertNull(content.payment)
    assertFalse(content.canPay)
    assertEquals(0, reads)
  }

  @Test
  fun paymentRepositoryIdentityEndsPermanentlyWithTheSession() = runTest {
    loaded(fake())
    assertEquals(order.requesterId, paymentIdentity?.invoke())
    user = "other"
    assertNull(paymentIdentity?.invoke())
    user = order.requesterId
    assertNull(paymentIdentity?.invoke())
  }

  @Test
  fun slowPaymentReadDoesNotBlockExistingOrderActions() = runTest {
    val pending = order.copy(status = OrderStatus.PENDING)
    val gate = CompletableDeferred<PaymentResult<Payment?>>()
    val delayed =
        object : PaymentRepository by fake(stored = pending) {
          override suspend fun getPayment(orderId: String) = gate.await()
        }
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders(pending),
            FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
            { user },
            paymentRepositoryFactory = { delayed },
        )

    runCurrent()

    val content = vm.uiState.value as OrderDetailsUiState.Content
    assertTrue(content.canCancel)
    assertNull(content.payment)

    gate.complete(RepositoryResult.Success(null))
    advanceUntilIdle()
    assertEquals(
        RepositoryResult.Success(null),
        (vm.uiState.value as OrderDetailsUiState.Content).payment,
    )
  }

  @Test
  fun paymentReadCompletingDuringCancellationIsPreserved() = runTest {
    val pending = order.copy(status = OrderStatus.PENDING)
    val paymentGate = CompletableDeferred<PaymentResult<Payment?>>()
    val cancellationGate = CompletableDeferred<OrderResult<Order>>()
    val delayedPayment =
        object : PaymentRepository by fake(stored = pending) {
          override suspend fun getPayment(orderId: String) = paymentGate.await()
        }
    val delayedOrder =
        object : OrderRepository by orders(pending) {
          override suspend fun cancelOrder(orderId: String) = cancellationGate.await()
        }
    val vm =
        OrderDetailsViewModel(
            order.id,
            delayedOrder,
            FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
            { user },
            paymentRepositoryFactory = { delayedPayment },
        )
    runCurrent()

    vm.cancel()
    runCurrent()
    paymentGate.complete(RepositoryResult.Success(null))
    runCurrent()

    cancellationGate.complete(
        RepositoryResult.Success(pending.copy(status = OrderStatus.CANCELLED))
    )
    advanceUntilIdle()

    val content = vm.uiState.value as OrderDetailsUiState.Content
    assertEquals(OrderStatus.CANCELLED, content.order.status)
    assertEquals(RepositoryResult.Success(null), content.payment)
  }

  @Test
  fun latePaymentResultCannotRestoreContentAfterAccountChange() = runTest {
    val session = kotlinx.coroutines.flow.MutableStateFlow<String?>(order.requesterId)
    val gate = CompletableDeferred<PaymentResult<Payment?>>()
    val delayed =
        object : PaymentRepository by fake() {
          override suspend fun getPayment(orderId: String) =
              withContext(NonCancellable) { gate.await() }
        }
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders(),
            FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
            { session.value },
            session,
            paymentRepositoryFactory = { delayed },
        )
    runCurrent()
    assertTrue(vm.uiState.value is OrderDetailsUiState.Content)

    session.value = "other"
    runCurrent()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)

    gate.complete(RepositoryResult.Success(payment(PaymentStatus.CONFIRMED)))
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun accountChangeSeenOnlyWhenThePaymentReadReturnsDiscardsTheResult() = runTest {
    val gate = CompletableDeferred<PaymentResult<Payment?>>()
    val delayed =
        object : PaymentRepository by fake() {
          override suspend fun getPayment(orderId: String) = gate.await()
        }
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders(),
            FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
            { user },
            paymentRepositoryFactory = { delayed },
        )
    runCurrent()
    // No session event yet: only the identity check after the read can notice the change.
    user = "other"
    gate.complete(RepositoryResult.Success(payment(PaymentStatus.CONFIRMED)))
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun pendingOrderCannotBePaid() = runTest {
    val pending = order.copy(status = OrderStatus.PENDING)
    assertFalse(loaded(fake(stored = pending), orders(pending)).canPay)
  }

  @Test
  fun blankViewerCannotPayAnOrderWithABlankRequester() {
    val blank = order.copy(requesterId = "")
    val content =
        OrderDetailsUiState.Content(
            blank,
            trip,
            viewerId = "",
            payment = RepositoryResult.Success(null),
        )
    assertFalse(content.canPay)
  }

  @Test
  fun orderShownWithAnotherTripCannotBePaid() {
    val content =
        OrderDetailsUiState.Content(
            order.copy(tripId = "other-trip"),
            trip,
            order.requesterId,
            payment = RepositoryResult.Success(null),
        )
    assertFalse(content.canPay)
  }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp")
class OrderDetailsPaymentScreenTest {
  @get:Rule val compose = createComposeRule()
  private val events = mutableListOf<String>()
  private val requesterView = OrderDetailsUiState.Content(order, trip, order.requesterId)

  private fun render(
      content: OrderDetailsUiState.Content,
      onPay: (() -> Unit)? = { events += "pay" },
      onPaymentRefresh: (() -> Unit)? = null,
  ) = compose.setContent {
    CommandoTheme {
      OrderDetailsScreen(content, {}, {}, onPay = onPay, onPaymentRefresh = onPaymentRefresh)
    }
  }

  private fun renderPayment(payment: PaymentResult<Payment?>) =
      render(requesterView.copy(payment = payment))

  private fun status() = compose.onNodeWithTag(OrderDetailsTestTags.PAYMENT_STATUS)

  private fun pay() = compose.onNodeWithTag(OrderDetailsTestTags.PAY)

  @Test
  fun partialRefundStatusAndConfirmedAmountsFollowTheAuthoritativeOutcome() {
    val outcome = MutableStateFlow(FinalSettlement(700, 0, RefundStatus.PENDING))
    compose.setContent {
      val settlement = outcome.collectAsState().value
      CommandoTheme {
        OrderDetailsScreen(
            requesterView.copy(
                payment =
                    RepositoryResult.Success(
                        payment(PaymentStatus.CONFIRMED).copy(settlement = settlement)
                    )
            ),
            {},
            {},
            onPaymentRefresh = {},
        )
      }
    }
    val resources = RuntimeEnvironment.getApplication().resources
    for ((status, label) in
        listOf(
            RefundStatus.PENDING to R.string.settlement_pending,
            RefundStatus.FAILED to R.string.settlement_failed,
            RefundStatus.UNCERTAIN to R.string.settlement_uncertain,
        )) {
      compose.runOnIdle { outcome.value = FinalSettlement(700, 0, status) }
      compose.onNodeWithText(resources.getString(label)).performScrollTo().assertExists()
    }
    compose.runOnIdle { outcome.value = FinalSettlement(700, 140, RefundStatus.CONFIRMED) }
    compose
        .onNodeWithText(resources.getString(R.string.payment_partial_refunded, "CHF 1.40"))
        .performScrollTo()
        .assertExists()
    compose.onNodeWithText(resources.getString(R.string.payment_check_status)).assertDoesNotExist()
  }

  @Test
  fun failedSettlementRefreshKeepsTheKnownOutcomeAndOffersRetry() {
    val partial =
        payment(PaymentStatus.CONFIRMED)
            .copy(
                provider = "stripe",
                settlement = FinalSettlement(700, 0, RefundStatus.UNCERTAIN),
            )
    render(
        requesterView.copy(
            payment = RepositoryResult.Success(partial),
            paymentRefreshError = PaymentError.UNKNOWN,
        ),
        onPaymentRefresh = { events += "refresh" },
    )
    val resources = RuntimeEnvironment.getApplication().resources
    compose
        .onNodeWithText(resources.getString(R.string.settlement_refresh_failed))
        .performScrollTo()
        .assertExists()
    compose
        .onNodeWithText(resources.getString(R.string.payment_final_total, "CHF 7.00"))
        .performScrollTo()
        .assertExists()
    compose
        .onNodeWithText(resources.getString(R.string.settlement_uncertain))
        .performScrollTo()
        .assertExists()
    compose
        .onNodeWithText(resources.getString(R.string.payment_check_status))
        .performScrollTo()
        .performClick()
    assertEquals(listOf("refresh"), events)
  }

  @Test
  fun unresolvedPartialRefundNeverUsesCancellationOrConfirmationCopy() {
    val partial =
        payment(PaymentStatus.CONFIRMED)
            .copy(
                provider = "stripe",
                settlement = FinalSettlement(700, 0, RefundStatus.UNCERTAIN),
            )
    render(
        requesterView.copy(payment = RepositoryResult.Success(partial)),
        onPaymentRefresh = { events += "refresh" },
    )
    val resources = RuntimeEnvironment.getApplication().resources
    compose
        .onNodeWithText(resources.getString(R.string.settlement_uncertain))
        .performScrollTo()
        .assertExists()
    compose
        .onNodeWithText(resources.getString(R.string.payment_partial_refunded, "CHF 0.00"))
        .assertDoesNotExist()
    compose
        .onNodeWithText(resources.getString(R.string.payment_check_status))
        .performScrollTo()
        .performClick()
    assertEquals(listOf("refresh"), events)
  }

  @Test
  fun ownerUncertainSettlementExplainsPreparationAndStillAllowsAStatusRead() {
    render(
        requesterView.copy(
            viewerId = trip.ownerId,
            payment =
                RepositoryResult.Success(
                    payment(PaymentStatus.CONFIRMED)
                        .copy(
                            provider = "stripe",
                            settlement = FinalSettlement(700, 0, RefundStatus.UNCERTAIN),
                        )
                ),
        ),
        onPaymentRefresh = { events += "refresh" },
    )
    val resources = RuntimeEnvironment.getApplication().resources
    compose
        .onNodeWithText(resources.getString(R.string.settlement_uncertain_owner))
        .performScrollTo()
        .assertExists()
    compose.onNodeWithText(resources.getString(R.string.settlement_uncertain)).assertDoesNotExist()
    compose
        .onNodeWithText(resources.getString(R.string.payment_check_status))
        .performScrollTo()
        .performClick()
    assertEquals(listOf("refresh"), events)
  }

  @Test
  fun providerSettlementShowsFinalAmountAndPartialRefund() {
    renderPayment(
        RepositoryResult.Success(
            payment(PaymentStatus.CONFIRMED)
                .copy(
                    provider = "stripe",
                    finalAmountCents = 700,
                )
        )
    )
    compose.onNodeWithText("Final total · CHF 7.00").performScrollTo().assertExists()
    compose.onNodeWithText("Partial refund confirmed · CHF 1.40").assertExists()
  }

  @Test
  fun providerPendingStateExplainsCancellationAndRefreshesOnTap() {
    render(
        requesterView.copy(
            viewerId = trip.ownerId,
            providerCheckout = true,
            payment =
                RepositoryResult.Success(payment(PaymentStatus.PENDING).copy(provider = "stripe")),
        ),
        onPaymentRefresh = { events += "refresh" },
    )
    val resources = RuntimeEnvironment.getApplication().resources
    compose
        .onNodeWithText(resources.getString(R.string.payment_cancellation_wait))
        .performScrollTo()
        .assertExists()
    compose
        .onNodeWithText(resources.getString(R.string.order_handoff_payment_refresh))
        .performScrollTo()
        .performClick()
    assertEquals(listOf("refresh"), events)
  }

  @Test
  fun providerStatusRefreshIsDisabledWhileChangingTheOrder() {
    render(
        requesterView.copy(
            viewerId = trip.ownerId,
            providerCheckout = true,
            mutation = OrderMutationState.Saving,
            payment = RepositoryResult.Success(null),
        ),
        onPaymentRefresh = { events += "refresh" },
    )
    val resources = RuntimeEnvironment.getApplication().resources
    compose
        .onNodeWithText(resources.getString(R.string.order_handoff_payment_refresh))
        .performScrollTo()
        .assertIsNotEnabled()
  }

  @Test
  fun deliveredOrderDoesNotOfferPaymentRefresh() {
    render(
        requesterView.copy(
            order = order.copy(status = OrderStatus.DELIVERED),
            providerCheckout = true,
            payment = RepositoryResult.Success(null),
        ),
        onPaymentRefresh = { events += "refresh" },
    )
    val resources = RuntimeEnvironment.getApplication().resources
    compose.onNodeWithText(resources.getString(R.string.payment_check_status)).assertDoesNotExist()
  }

  @Test
  fun refundCardShowsTheAmountAtRiskOrAlreadyRefunded() {
    val paid = payment(PaymentStatus.CONFIRMED, PaymentMethod.CARD).copy(provider = "stripe")
    val refund =
        Refund(
            "refund",
            order.id,
            paid.id,
            order.requesterId,
            trip.ownerId,
            300,
            RefundStatus.CONFIRMED,
        )
    val state = MutableStateFlow<RefundUiState>(RefundUiState.Loading)
    compose.setContent {
      val current = state.collectAsState().value
      CommandoTheme { OrderDetailsScreen(requesterView.copy(refund = current), {}, {}) }
    }
    compose.onNodeWithTag(OrderRefundTestTags.PROGRESS).assertExists()
    listOf(
            RefundUiState.Content(paid, null) to "CHF 8.40",
            RefundUiState.Content(paid.copy(finalAmountCents = 700), null) to "CHF 7.00",
            RefundUiState.Content(paid.copy(finalAmountCents = 700), refund) to "CHF 3.00",
        )
        .forEach { (value, amount) ->
          compose.runOnIdle { state.value = value }
          compose
              .onNode(hasAnyAncestor(hasTestTag(OrderRefundTestTags.STATUS)) and hasText(amount))
              .performScrollTo()
              .assertExists()
        }
  }

  @Test
  fun paymentRefreshStaysHiddenForAnOfflineOrderOrConfirmedCapture() {
    val payment =
        payment(PaymentStatus.CONFIRMED, PaymentMethod.CARD)
            .copy(provider = "stripe", finalAmountCents = 840)
    val current =
        MutableStateFlow(
            requesterView.copy(
                providerCheckout = true,
                live = false,
                payment = RepositoryResult.Success(null),
            )
        )
    compose.setContent {
      val content = current.collectAsState().value
      CommandoTheme { OrderDetailsScreen(content, {}, {}, onPaymentRefresh = {}) }
    }
    val resources = RuntimeEnvironment.getApplication().resources
    val refresh = compose.onNodeWithText(resources.getString(R.string.payment_check_status))
    refresh.assertDoesNotExist()
    compose.runOnIdle {
      current.value = current.value.copy(live = true, payment = RepositoryResult.Success(payment))
    }
    refresh.assertDoesNotExist()
  }

  @Test
  fun handoffPreparationReportsTheReasonItIsBlocked() {
    val mutation =
        MutableStateFlow<OrderMutationState>(
            OrderMutationState.Failed(OrderError.HandoffReplacementPending)
        )
    compose.setContent {
      val state = mutation.collectAsState().value
      CommandoTheme {
        OrderDetailsScreen(requesterView.copy(viewerId = trip.ownerId, mutation = state), {}, {})
      }
    }
    val resources = RuntimeEnvironment.getApplication().resources
    listOf(
            OrderError.HandoffReplacementPending to R.string.handoff_replacement_pending,
            OrderError.HandoffRefundPending to R.string.handoff_refund_pending,
            OrderError.HandoffRefundFailed to R.string.handoff_refund_failed,
            OrderError.TripFull to R.string.order_trip_full,
        )
        .forEach { (error, message) ->
          compose.runOnIdle { mutation.value = OrderMutationState.Failed(error) }
          compose.onNodeWithText(resources.getString(message)).performScrollTo().assertExists()
        }
  }

  @Test
  fun missingPaymentReadHidesThePaymentCard() {
    render(requesterView)
    status().assertDoesNotExist()
  }

  @Test
  fun unpaidOrderIsShownAsNotPaid() {
    renderPayment(RepositoryResult.Success(null))
    status().assertTextEquals("Not paid yet")
  }

  @Test
  fun unpaidOrderPayButtonShowsTheTotalAndOpensCheckout() {
    renderPayment(RepositoryResult.Success(null))
    pay().performScrollTo().assertTextEquals("Pay CHF 8.40").performClick()
    assertEquals(listOf("pay"), events)
  }

  @Test
  fun payEntryIsHiddenWithoutACheckoutDestination() {
    render(requesterView.copy(payment = RepositoryResult.Success(null)), onPay = null)
    status().assertTextEquals("Not paid yet")
    pay().assertDoesNotExist()
  }

  @Test
  fun pendingPaymentIsShownInProgress() {
    renderPayment(RepositoryResult.Success(payment(PaymentStatus.PENDING)))
    status().assertTextEquals("Payment in progress")
  }

  @Test
  fun uncertainPaymentIsShownUnconfirmedWithViewPayment() {
    renderPayment(RepositoryResult.Success(payment(PaymentStatus.UNCERTAIN)))
    status().assertTextEquals("Payment not confirmed yet")
    pay().assertTextEquals("View payment")
  }

  @Test
  fun failedPaymentIsShownUnsuccessfulAndCanBePaidAgain() {
    renderPayment(RepositoryResult.Success(payment(PaymentStatus.FAILED)))
    status().assertTextEquals("Payment unsuccessful")
    pay().assertTextEquals("Pay CHF 8.40")
  }

  @Test
  fun confirmedPaymentNamesItsMethodAndHidesPay() {
    renderPayment(RepositoryResult.Success(payment(PaymentStatus.CONFIRMED)))
    status().assertTextEquals("Paid with TWINT")
    pay().assertDoesNotExist()
  }

  @Test
  fun confirmedCardPaymentNamesTheCard() {
    renderPayment(RepositoryResult.Success(payment(PaymentStatus.CONFIRMED, PaymentMethod.CARD)))
    status().assertTextEquals("Paid with Debit or credit card")
  }

  @Test
  fun payButtonIsDisabledWhileTheOrderIsSaving() {
    render(
        requesterView.copy(
            payment = RepositoryResult.Success(null),
            mutation = OrderMutationState.Saving,
        )
    )
    pay().performScrollTo().assertIsNotEnabled()
  }

  @Test
  fun paymentReadFailureIsShownUnavailableWithoutPay() {
    renderPayment(RepositoryResult.Error(PaymentError.UNKNOWN))
    status().assertTextEquals("Payment status unavailable")
    pay().assertDoesNotExist()
  }

  @Test
  fun tripOwnerSeesThePaymentStatusWithoutPay() {
    render(requesterView.copy(viewerId = trip.ownerId, payment = RepositoryResult.Success(null)))
    status().assertExists()
    pay().assertDoesNotExist()
  }
}
