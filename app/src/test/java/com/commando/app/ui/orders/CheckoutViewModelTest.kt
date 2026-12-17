package com.commando.app.ui.orders

// AI assistance: Claude Code (#419), OpenAI Codex (Stripe checkout regression tests).
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.PaymentResult
import com.commando.app.data.repository.payments.ProviderCheckout
import com.commando.app.data.repository.payments.StripeCheckoutAttempt
import com.commando.app.data.repository.payments.StripeCheckoutOptions
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.*
import com.commando.app.ui.orders.OrderPaymentFixture.order
import com.commando.app.ui.orders.OrderPaymentFixture.payment
import com.commando.app.ui.orders.OrderPaymentFixture.trip
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CheckoutViewModelTest {
  private var user: String? = order.requesterId
  private val sessions = MutableStateFlow<String?>(order.requesterId)
  private var now: () -> Instant = Instant::now

  @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

  @After fun tearDown() = Dispatchers.resetMain()

  private fun payments(initial: Payment? = null, stored: Order = order) =
      FakeCheckoutPayments(stored, trip.ownerId, { user }, initial)

  private fun viewModel(payments: PaymentRepository, stored: Order = order) =
      CheckoutViewModel(
          order.id,
          FakeOrderRepository({ user }, listOf(stored)),
          FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
          { payments },
          { user },
          sessions,
          now,
      )

  private fun CheckoutViewModel.content() = uiState.value as CheckoutUiState.Content

  @Test
  fun loadsPersistedTotalAndDefaultsToTwint() = runTest {
    val vm = viewModel(payments())
    assertEquals(CheckoutUiState.Loading, vm.uiState.value)
    advanceUntilIdle()
    val content = vm.content()
    assertEquals(840L, content.order.totalCents)
    assertEquals(null, content.payment)
    assertEquals(PaymentMethod.TWINT, content.method)
    assertTrue(content.canPay)
  }

  private class SandboxPayments(stored: PaymentRepository) :
      PaymentRepository by stored, ProviderCheckout {
    val attempts = mutableListOf<Pair<String, PaymentMethod>>()
    var storedPayment: Payment? = null
    var nextReadGate: CompletableDeferred<Unit>? = null
    var paymentReads = 0
    /** 1-based payment reads that fail with [readFailure] instead of returning the snapshot. */
    val failingReads = mutableSetOf<Int>()
    var readFailure = PaymentError.UNKNOWN
    val updates = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    var loseResponse = false
    var cancellations = 0
    var available: PaymentResult<StripeCheckoutOptions> =
        RepositoryResult.Success(
            StripeCheckoutOptions("pk_test_fixture", setOf(PaymentMethod.CARD))
        )
    var startError: PaymentError? = null
    var optionsUnavailable = false
    var startThrows = false
    var cancelGate: CompletableDeferred<Unit>? = null
    var startGate: CompletableDeferred<Unit>? = null
    var actionable = true
    var cancelFailure: PaymentError? = null

    override suspend fun options(): PaymentResult<StripeCheckoutOptions> {
      check(!optionsUnavailable)
      return available
    }

    override fun changes(orderId: String) = updates

    override suspend fun getPayment(orderId: String): PaymentResult<Payment?> {
      paymentReads++
      if (paymentReads in failingReads) return RepositoryResult.Error(readFailure)
      val snapshot = storedPayment
      val gate = nextReadGate.also { nextReadGate = null }
      gate?.await()
      return RepositoryResult.Success(snapshot)
    }

    override suspend fun cancelAttempt(orderId: String): PaymentResult<Unit> {
      cancellations++
      cancelGate?.await()
      cancelFailure?.let {
        return RepositoryResult.Error(it)
      }
      storedPayment = payment(PaymentStatus.FAILED, PaymentMethod.CARD).copy(provider = "stripe")
      return RepositoryResult.Success(Unit)
    }

    override suspend fun start(
        orderId: String,
        method: PaymentMethod,
    ): PaymentResult<StripeCheckoutAttempt> {
      attempts += orderId to method
      check(!startThrows)
      startGate?.await()
      startError?.let {
        return RepositoryResult.Error(it)
      }
      storedPayment = payment(PaymentStatus.PENDING, method).copy(provider = "stripe")
      if (loseResponse) return RepositoryResult.Error(PaymentError.UNKNOWN)
      val secret = if (actionable) "pi_demo_secret_fixture" else null
      return RepositoryResult.Success(StripeCheckoutAttempt(secret))
    }
  }

  @Test
  fun expiredOrderCannotStartAnotherProviderAttempt() = runTest {
    now = { Instant.EPOCH }
    val expired =
        order.copy(
            status = OrderStatus.CANCELLED,
            paymentDueAt = Instant.EPOCH,
            expiredUnpaid = true,
        )
    val provider = SandboxPayments(payments(stored = expired))
    val vm = viewModel(provider, expired)
    runCurrent()
    assertTrue(vm.content().order.expiredUnpaid)
    assertFalse(vm.content().canPay)
    vm.pay()
    runCurrent()
    assertTrue(provider.attempts.isEmpty())
  }

  @Test
  fun idleCheckoutPublishesCutoffAndOverdueRefreshDoesNotStartProvider() = runTest {
    now = { Instant.EPOCH.plusMillis(testScheduler.currentTime) }
    val stored = order.copy(paymentDueAt = Instant.EPOCH.plusMillis(100))
    val provider = SandboxPayments(payments(stored = stored))
    val vm = viewModel(provider, stored)
    advanceTimeBy(99)
    assertTrue(vm.content().canPay)
    provider.startError = PaymentError.PAYMENT_DEADLINE_PASSED
    vm.pay()
    runCurrent()
    assertFalse(vm.content().deadlineElapsed)
    assertTrue(vm.content().deadlinePassed)
    assertFalse(vm.content().canPay)
    assertFalse(vm.content().canResumeProvider)
    vm.refresh()
    runCurrent()
    advanceTimeBy(1)
    runCurrent()
    assertTrue(vm.content().deadlinePassed)
    assertFalse(vm.content().canPay)
    vm.pay()
    advanceUntilIdle()
    assertEquals(1, provider.attempts.size)
    vm.refresh()
    advanceUntilIdle()
    assertTrue(vm.content().deadlinePassed)
    assertFalse(vm.content().canPay)
    val closed = stored.copy(status = OrderStatus.CANCELLED, expiredUnpaid = true)
    val reopened = viewModel(provider, closed)
    advanceUntilIdle()
    assertTrue(reopened.content().order.expiredUnpaid)
    assertFalse(reopened.content().canPay)
  }

  @Test
  fun successfulStartAcrossCutoffCannotPresentOrStartAgain() = runTest {
    now = { Instant.EPOCH.plusMillis(testScheduler.currentTime) }
    val stored = order.copy(paymentDueAt = Instant.EPOCH.plusMillis(100))
    val provider = SandboxPayments(payments(stored = stored))
    provider.startGate = CompletableDeferred()
    val vm = viewModel(provider, stored)
    runCurrent()
    vm.pay()
    runCurrent()
    advanceTimeBy(100)
    provider.startGate!!.complete(Unit)
    runCurrent()
    assertFalse(vm.canPresentProvider())
    runCurrent()
    assertTrue(vm.content().deadlinePassed)
    assertEquals(PaymentStatus.PENDING, vm.content().status)
    vm.pay()
    runCurrent()
    assertEquals(1, provider.attempts.size)
  }

  @Test
  fun failedCancellationAcrossCutoffPreservesDeadline() = runTest {
    now = { Instant.EPOCH.plusMillis(testScheduler.currentTime) }
    val stored = order.copy(paymentDueAt = Instant.EPOCH.plusMillis(100))
    val provider = SandboxPayments(payments(stored = stored))
    provider.storedPayment = payment(PaymentStatus.PENDING).copy(provider = "stripe")
    provider.cancelGate = CompletableDeferred()
    provider.cancelFailure = PaymentError.UNKNOWN
    val vm = viewModel(provider, stored)
    runCurrent()
    vm.cancelAttempt()
    runCurrent()
    advanceTimeBy(100)
    runCurrent()
    provider.cancelGate!!.complete(Unit)
    runCurrent()
    assertTrue(vm.content().deadlinePassed)
    assertFalse(vm.content().canResumeProvider)
    assertEquals(PaymentError.UNKNOWN, vm.content().error)
    assertFalse(vm.content().processing)
  }

  @Test
  fun queuedProviderPresentationIsRejectedAtTheDeadline() = runTest {
    val due = Instant.now().plusSeconds(3600)
    val stored = order.copy(paymentDueAt = due)
    val provider = SandboxPayments(payments(stored = stored))
    val vm = viewModel(provider, stored)
    runCurrent()
    vm.pay()
    runCurrent()
    assertTrue(vm.canPresentProvider(due.minusNanos(1)))
    assertFalse(vm.canPresentProvider(due))
    advanceUntilIdle()
    assertEquals(PaymentStatus.PENDING, vm.content().status)
    assertEquals(1, provider.attempts.size)
  }

  @Test
  fun sandboxResumesTheSameMethodAfterLostReplyAndRestart() = runTest {
    val payments = SandboxPayments(payments())
    payments.loseResponse = true
    val first = viewModel(payments)
    advanceUntilIdle()
    assertEquals(setOf(PaymentMethod.CARD), first.content().providerMethods)
    first.selectMethod(PaymentMethod.TWINT)
    first.pay()
    first.pay()
    advanceUntilIdle()
    assertEquals(PaymentError.UNKNOWN, first.content().error)
    assertEquals(listOf(order.id to PaymentMethod.CARD), payments.attempts)

    payments.loseResponse = false
    val restored = viewModel(payments)
    advanceUntilIdle()
    assertTrue(restored.content().methodLocked)
    restored.pay()
    advanceUntilIdle()
    assertEquals(List(2) { order.id to PaymentMethod.CARD }, payments.attempts)
  }

  @Test
  fun dismissingTheSheetKeepsTheIntentResumableUntilTheRequesterCancelsIt() = runTest {
    val payments = SandboxPayments(payments())
    val vm = viewModel(payments)
    advanceUntilIdle()
    vm.pay()
    advanceUntilIdle()
    vm.providerReturned(failed = true)
    advanceUntilIdle()
    assertTrue(vm.content().canResumeProvider)
    assertTrue(vm.content().providerFailed)
    assertEquals(PaymentStatus.PENDING, vm.content().status)
    assertEquals(0, payments.cancellations)

    vm.cancelAttempt()
    vm.cancelAttempt()
    advanceUntilIdle()
    assertEquals(PaymentStatus.FAILED, vm.content().status)
    assertEquals(1, payments.cancellations)
    assertEquals(1, payments.attempts.size)
  }

  @Test
  fun sheetCompletionKeepsPendingUntilServerConfirms() = runTest {
    val payments = SandboxPayments(payments())
    val vm = viewModel(payments)
    advanceUntilIdle()
    vm.pay()
    advanceUntilIdle()
    vm.providerReturned(failed = false, completed = true)
    advanceUntilIdle()
    assertEquals(PaymentStatus.PENDING, vm.content().status)
    assertTrue(vm.content().providerNeedsRefresh)

    payments.storedPayment =
        payment(PaymentStatus.CONFIRMED, PaymentMethod.CARD).copy(provider = "stripe")
    vm.refresh()
    advanceUntilIdle()
    assertEquals(PaymentStatus.CONFIRMED, vm.content().status)
  }

  @Test
  fun serverConfirmationDuringAReadIsCoalescedIntoOneFreshRead() = runTest {
    val provider = SandboxPayments(payments())
    provider.storedPayment =
        payment(PaymentStatus.PENDING, PaymentMethod.CARD).copy(provider = "stripe")
    val gate = CompletableDeferred<Unit>().also { provider.nextReadGate = it }
    val vm = viewModel(provider)
    runCurrent()
    provider.storedPayment =
        payment(PaymentStatus.CONFIRMED, PaymentMethod.CARD).copy(provider = "stripe")
    repeat(4) {
      provider.updates.emit(Unit)
      runCurrent()
    }
    gate.complete(Unit)
    runCurrent()
    assertEquals(PaymentStatus.CONFIRMED, vm.content().status)
    assertEquals(2, provider.paymentReads)
    assertTrue(provider.attempts.isEmpty())
  }

  @Test
  fun sheetCompletionDuringAReadRetainsItsReconciliationNotice() = runTest {
    val provider = SandboxPayments(payments())
    provider.storedPayment =
        payment(PaymentStatus.PENDING, PaymentMethod.CARD).copy(provider = "stripe")
    val vm = viewModel(provider)
    runCurrent()
    val gate = CompletableDeferred<Unit>().also { provider.nextReadGate = it }
    vm.refresh()
    runCurrent()
    vm.providerReturned(failed = false, completed = true)
    vm.refresh()
    gate.complete(Unit)
    runCurrent()
    assertEquals(PaymentStatus.PENDING, vm.content().status)
    assertTrue(vm.content().providerNeedsRefresh)
    assertFalse(vm.content().canResumeProvider)
    assertEquals(3, provider.paymentReads)
    assertTrue(provider.attempts.isEmpty())
  }

  @Test
  fun queuedConfirmationCannotRestoreCheckoutAfterAccountChange() = runTest {
    val provider = SandboxPayments(payments())
    provider.storedPayment =
        payment(PaymentStatus.PENDING, PaymentMethod.CARD).copy(provider = "stripe")
    val gate = CompletableDeferred<Unit>().also { provider.nextReadGate = it }
    val vm = viewModel(provider)
    runCurrent()
    provider.updates.emit(Unit)
    user = "another-account"
    sessions.value = user
    runCurrent()
    gate.complete(Unit)
    runCurrent()
    vm.refresh()
    assertEquals(CheckoutUiState.SessionEnded, vm.uiState.value)
    assertEquals(1, provider.paymentReads)
    assertTrue(provider.attempts.isEmpty())
  }

  @Test
  fun queuedRefreshRecoversWhenThePreviousReadFails() = runTest {
    val provider = SandboxPayments(payments())
    val gate = CompletableDeferred<Unit>().also { provider.nextReadGate = it }
    val vm = viewModel(provider)
    runCurrent()
    provider.storedPayment =
        payment(PaymentStatus.CONFIRMED, PaymentMethod.CARD).copy(provider = "stripe")
    provider.updates.emit(Unit)
    runCurrent()
    gate.completeExceptionally(IllegalStateException("Transient read failure"))
    runCurrent()
    assertEquals(PaymentStatus.CONFIRMED, vm.content().status)
    assertEquals(2, provider.paymentReads)
    assertTrue(provider.attempts.isEmpty())
  }

  @Test
  fun queuedTransientFailureKeepsTheConfirmedReceipt() = runTest {
    val vm = confirmedReadFollowedByFailingRead(PaymentError.UNKNOWN)
    assertEquals(PaymentStatus.CONFIRMED, vm.first.content().status)
    assertFalse(vm.first.content().canPay)
    assertEquals(2, vm.second.paymentReads)
    assertTrue(vm.second.attempts.isEmpty())
  }

  @Test
  fun queuedSignOutStillEndsTheSessionAfterAConfirmedRead() = runTest {
    val vm = confirmedReadFollowedByFailingRead(PaymentError.NOT_AUTHENTICATED)
    assertEquals(CheckoutUiState.SessionEnded, vm.first.uiState.value)
    assertTrue(vm.second.attempts.isEmpty())
  }

  @Test
  fun queuedAccessDenialHidesTheConfirmedReceiptEvenAfterALaterTransientFailure() = runTest {
    val (vm, provider) = confirmedReadFollowedByFailingRead(PaymentError.PERMISSION_DENIED)
    assertEquals(CheckoutUiState.LoadFailed, vm.uiState.value)
    provider.readFailure = PaymentError.UNKNOWN
    provider.failingReads += 3
    vm.refresh()
    runCurrent()
    assertEquals(CheckoutUiState.LoadFailed, vm.uiState.value)
    assertEquals(3, provider.paymentReads)
    assertTrue(provider.attempts.isEmpty())
  }

  /** The first read returns CONFIRMED while a server update queues a second read that fails. */
  private suspend fun kotlinx.coroutines.test.TestScope.confirmedReadFollowedByFailingRead(
      failure: PaymentError
  ): Pair<CheckoutViewModel, SandboxPayments> {
    val provider = SandboxPayments(payments())
    provider.storedPayment =
        payment(PaymentStatus.CONFIRMED, PaymentMethod.CARD).copy(provider = "stripe")
    provider.readFailure = failure
    provider.failingReads += 2
    val gate = CompletableDeferred<Unit>().also { provider.nextReadGate = it }
    val vm = viewModel(provider)
    runCurrent()
    provider.updates.emit(Unit)
    runCurrent()
    gate.complete(Unit)
    runCurrent()
    return vm to provider
  }

  /** Order and trip reads succeed until a test swaps in a failure for later refreshes. */
  private class SwitchableReads {
    var orderRead: () -> OrderResult<Order> = { RepositoryResult.Success(order) }
    var tripRead: () -> TripResult<Trip> = { RepositoryResult.Success(trip) }
  }

  /** Loads a stored CONFIRMED receipt, then makes the next order or trip read fail. */
  private fun kotlinx.coroutines.test.TestScope.confirmedReceiptThenFailingRead(
      fail: SwitchableReads.() -> Unit
  ): CheckoutViewModel {
    val reads = SwitchableReads()
    val provider = payments(payment(PaymentStatus.CONFIRMED, PaymentMethod.CARD))
    val vm =
        CheckoutViewModel(
            order.id,
            object : OrderRepository by FakeOrderRepository({ user }, listOf(order)) {
              override suspend fun getOrderById(orderId: String) = reads.orderRead()
            },
            object :
                TripRepository by FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)) {
              override suspend fun getTripById(tripId: String) = reads.tripRead()
            },
            { provider },
            { user },
        )
    advanceUntilIdle()
    assertEquals(PaymentStatus.CONFIRMED, vm.content().payment?.status)
    reads.fail()
    vm.refresh()
    advanceUntilIdle()
    return vm
  }

  @Test
  fun orderAccessDenialHidesTheConfirmedReceipt() = runTest {
    val vm = confirmedReceiptThenFailingRead {
      orderRead = { RepositoryResult.Error(OrderError.PermissionDenied) }
    }
    assertEquals(CheckoutUiState.LoadFailed, vm.uiState.value)
  }

  @Test
  fun tripAccessDenialHidesTheConfirmedReceipt() = runTest {
    val vm = confirmedReceiptThenFailingRead {
      tripRead = { RepositoryResult.Error(TripError.PermissionDenied) }
    }
    assertEquals(CheckoutUiState.LoadFailed, vm.uiState.value)
  }

  @Test
  fun transientTripErrorKeepsTheConfirmedReceipt() = runTest {
    val vm = confirmedReceiptThenFailingRead {
      tripRead = { RepositoryResult.Error(TripError.NetworkError) }
    }
    assertEquals(PaymentStatus.CONFIRMED, vm.content().payment?.status)
  }

  @Test
  fun crashedTripReadKeepsTheConfirmedReceipt() = runTest {
    val vm = confirmedReceiptThenFailingRead { tripRead = { error("connection reset") } }
    assertEquals(PaymentStatus.CONFIRMED, vm.content().payment?.status)
  }

  @Test
  fun optionsFailuresAndTwintAvailabilityControlCheckout() = runTest {
    val provider = SandboxPayments(payments())
    provider.available = RepositoryResult.Error(PaymentError.NOT_AUTHENTICATED)
    val ended = viewModel(provider)
    advanceUntilIdle()
    assertEquals(CheckoutUiState.SessionEnded, ended.uiState.value)
    provider.available = RepositoryResult.Error(PaymentError.UNKNOWN)
    val failed = viewModel(provider)
    advanceUntilIdle()
    assertEquals(CheckoutUiState.LoadFailed, failed.uiState.value)
    provider.available =
        RepositoryResult.Success(
            StripeCheckoutOptions("pk_test_fixture", setOf(PaymentMethod.TWINT))
        )
    val available = viewModel(provider)
    advanceUntilIdle()
    assertEquals(PaymentMethod.TWINT, available.content().method)
  }

  @Test
  fun providerStartAndCancellationRecoverByRereadingInsteadOfConfirmingTheOrder() = runTest {
    val provider = SandboxPayments(payments())
    val vm = viewModel(provider)
    advanceUntilIdle()
    provider.startError = PaymentError.INELIGIBLE
    vm.pay()
    advanceUntilIdle()
    assertEquals(null, vm.content().payment)
    provider.startError = null
    provider.actionable = false
    vm.pay()
    advanceUntilIdle()
    assertTrue(vm.content().providerNeedsRefresh)
    assertFalse(vm.canPresentProvider())
    val attempts = provider.attempts.size
    vm.pay()
    advanceUntilIdle()
    assertEquals(attempts, provider.attempts.size)
    provider.cancelFailure = PaymentError.UNKNOWN
    vm.cancelAttempt()
    advanceUntilIdle()
    assertEquals(PaymentError.UNKNOWN, vm.content().error)
    assertEquals(PaymentStatus.PENDING, vm.content().status)
    provider.startError = PaymentError.NOT_AUTHENTICATED
    vm.refresh()
    advanceUntilIdle()
    vm.pay()
    advanceUntilIdle()
    assertEquals(CheckoutUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun unavailableProviderCannotStartAnAttempt() = runTest {
    val provider = SandboxPayments(payments())
    provider.available =
        RepositoryResult.Success(StripeCheckoutOptions("pk_test_fixture", emptySet()))
    val vm = viewModel(provider)
    vm.cancelAttempt()
    advanceUntilIdle()
    assertEquals(emptySet<PaymentMethod>(), vm.content().providerMethods)
    vm.cancelAttempt()
    vm.pay()
    advanceUntilIdle()
    assertTrue(provider.attempts.isEmpty())
    assertEquals(0, provider.cancellations)
  }

  @Test
  fun unexpectedProviderErrorsLeaveCheckoutRecoverable() = runTest {
    val provider = SandboxPayments(payments())
    provider.optionsUnavailable = true
    val vm = viewModel(provider)
    advanceUntilIdle()
    assertEquals(CheckoutUiState.LoadFailed, vm.uiState.value)
    provider.optionsUnavailable = false
    vm.refresh()
    advanceUntilIdle()

    provider.startThrows = true
    vm.pay()
    advanceUntilIdle()
    assertEquals(PaymentError.UNKNOWN, vm.content().error)
    assertFalse(vm.content().processing)
  }

  @Test
  fun signingOutDuringProviderCancellationDiscardsItsResult() = runTest {
    val provider = SandboxPayments(payments())
    provider.storedPayment =
        payment(PaymentStatus.PENDING, PaymentMethod.CARD).copy(provider = "stripe")
    val cancelGate = CompletableDeferred<Unit>().also { provider.cancelGate = it }
    val vm = viewModel(provider)
    advanceUntilIdle()

    vm.cancelAttempt()
    runCurrent()
    user = null
    cancelGate.complete(Unit)
    advanceUntilIdle()

    assertEquals(CheckoutUiState.SessionEnded, vm.uiState.value)
    assertEquals(1, provider.cancellations)
  }

  @Test
  fun pendingStartCannotPresentAfterTheRequesterSignsOut() = runTest {
    val provider = SandboxPayments(payments())
    val gate = CompletableDeferred<Unit>().also { provider.startGate = it }
    val vm = viewModel(provider)
    assertFalse(vm.canPresentProvider())
    advanceUntilIdle()
    vm.pay()
    runCurrent()
    assertTrue(vm.canPresentProvider())

    user = null
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(CheckoutUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun lateSheetResultAfterSignOutCannotReloadCheckout() = runTest {
    val provider = SandboxPayments(payments())
    val vm = viewModel(provider)
    advanceUntilIdle()
    user = null

    assertFalse(vm.canPresentProvider())
    vm.providerReturned(failed = false, completed = true)
    advanceUntilIdle()
    assertEquals(CheckoutUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun duplicateSubmissionWhileProcessingIsIgnored() = runTest {
    val payments = payments()
    val gate = CompletableDeferred<Unit>()
    payments.gate = gate
    val vm = viewModel(payments)
    advanceUntilIdle()
    vm.selectMethod(PaymentMethod.CARD)
    vm.pay()
    runCurrent()
    assertTrue(vm.content().processing)
    vm.pay()
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(listOf(PaymentMethod.CARD), payments.calls)
  }

  @Test
  fun selectedMethodCannotChangeWhileProcessing() = runTest {
    val payments = payments()
    val gate = CompletableDeferred<Unit>()
    payments.gate = gate
    val vm = viewModel(payments)
    advanceUntilIdle()
    vm.selectMethod(PaymentMethod.CARD)
    vm.pay()
    runCurrent()
    vm.selectMethod(PaymentMethod.TWINT)
    assertEquals(PaymentMethod.CARD, vm.content().method)
    gate.complete(Unit)
    advanceUntilIdle()
  }

  @Test
  fun refreshWhileProcessingIsIgnored() = runTest {
    val payments = payments()
    val gate = CompletableDeferred<Unit>()
    payments.gate = gate
    val vm = viewModel(payments)
    advanceUntilIdle()
    vm.pay()
    runCurrent()
    vm.refresh()
    assertTrue(vm.content().processing)
    gate.complete(Unit)
    advanceUntilIdle()
  }

  @Test
  fun confirmedPaymentCannotBeSubmittedAgain() = runTest {
    val payments = payments(payment(PaymentStatus.CONFIRMED, PaymentMethod.CARD))
    val vm = viewModel(payments)
    advanceUntilIdle()
    assertFalse(vm.content().canPay)
    vm.pay()
    advanceUntilIdle()
    assertTrue(payments.calls.isEmpty())
  }

  @Test
  fun failedPaymentCanBeRetriedWithAnotherMethod() = runTest {
    val payments = payments()
    payments.outcome = { payments.stored(it, PaymentStatus.FAILED) }
    val vm = viewModel(payments)
    advanceUntilIdle()
    vm.pay()
    advanceUntilIdle()
    assertEquals(PaymentStatus.FAILED, vm.content().status)
    assertTrue(vm.content().canPay)
    payments.outcome = { payments.stored(it, PaymentStatus.CONFIRMED) }
    vm.selectMethod(PaymentMethod.CARD)
    vm.pay()
    advanceUntilIdle()
    assertEquals(PaymentStatus.CONFIRMED, vm.content().status)
    assertEquals(listOf(PaymentMethod.TWINT, PaymentMethod.CARD), payments.calls)
  }

  @Test
  fun pendingAndUncertainPaymentsAreOnlyReconciled() = runTest {
    for (status in listOf(PaymentStatus.PENDING, PaymentStatus.UNCERTAIN)) {
      val payments = payments(payment(status, PaymentMethod.CARD))
      val vm = viewModel(payments)
      advanceUntilIdle()
      assertTrue(vm.content().methodLocked)
      vm.selectMethod(PaymentMethod.TWINT)
      assertEquals(PaymentMethod.CARD, vm.content().method)
      vm.pay()
      advanceUntilIdle()
      assertTrue(payments.calls.isEmpty())
      assertEquals(status, vm.content().status)
    }
  }

  @Test
  fun uncertainResultIsNeverShownAsConfirmed() = runTest {
    val payments = payments()
    payments.outcome = { payments.stored(it, PaymentStatus.UNCERTAIN) }
    val vm = viewModel(payments)
    advanceUntilIdle()
    vm.pay()
    advanceUntilIdle()
    assertEquals(PaymentStatus.UNCERTAIN, vm.content().status)
    assertTrue(vm.content().canPay)
  }

  @Test
  fun savedPaymentWithLostReplyIsRecoveredWithoutAnotherAttempt() = runTest {
    val payments = payments()
    payments.loseReply = true
    val vm = viewModel(payments)
    advanceUntilIdle()
    vm.pay()
    advanceUntilIdle()
    assertEquals(PaymentError.UNKNOWN, vm.content().error)
    assertTrue(vm.content().needsReconciliation)
    assertFalse(vm.content().canPay)
    vm.pay()
    advanceUntilIdle()
    assertEquals(1, payments.calls.size)
    vm.refresh()
    advanceUntilIdle()
    assertEquals(PaymentStatus.CONFIRMED, vm.content().status)
    assertFalse(vm.content().canPay)
    vm.pay()
    advanceUntilIdle()
    assertEquals(1, payments.calls.size)
  }

  @Test
  fun invalidDataRejectionKeepsContentWithTheError() = runTest {
    val payments = payments()
    payments.outcome = { RepositoryResult.Error(PaymentError.INVALID_DATA) }
    val vm = viewModel(payments)
    advanceUntilIdle()
    vm.pay()
    advanceUntilIdle()
    assertEquals(PaymentError.INVALID_DATA, vm.content().error)
    assertEquals(null, vm.content().payment)
  }

  @Test
  fun ineligibleRejectionReloadsTheStoredOrderInsteadOfOfferingRetry() = runTest {
    var stored = order
    val orders =
        object : OrderRepository by FakeOrderRepository({ user }, listOf(order)) {
          override suspend fun getOrderById(orderId: String) = RepositoryResult.Success(stored)
        }
    val payments = payments()
    payments.outcome = {
      stored = order.copy(status = OrderStatus.CANCELLED)
      RepositoryResult.Error(PaymentError.INELIGIBLE)
    }
    val vm =
        CheckoutViewModel(
            order.id,
            orders,
            FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
            { payments },
            { user },
        )
    advanceUntilIdle()
    vm.pay()
    advanceUntilIdle()
    assertEquals(CheckoutUiState.Ineligible, vm.uiState.value)
  }

  @Test
  fun accountChangeDuringProcessingDiscardsTheLateResult() = runTest {
    val payments = payments()
    val gate = CompletableDeferred<Unit>()
    payments.gate = gate
    val vm = viewModel(payments)
    advanceUntilIdle()
    vm.pay()
    runCurrent()
    user = "someone-else"
    sessions.value = user
    runCurrent()
    assertEquals(CheckoutUiState.SessionEnded, vm.uiState.value)
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(CheckoutUiState.SessionEnded, vm.uiState.value)
    user = order.requesterId
    vm.refresh()
    vm.pay()
    advanceUntilIdle()
    assertEquals(CheckoutUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun notAuthenticatedPaymentEndsTheSession() = runTest {
    val payments = payments()
    payments.outcome = { RepositoryResult.Error(PaymentError.NOT_AUTHENTICATED) }
    val vm = viewModel(payments)
    advanceUntilIdle()
    vm.pay()
    advanceUntilIdle()
    assertEquals(CheckoutUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun onlyTheRequesterOfAnAcceptedOrderCanPay() = runTest {
    for (status in listOf(OrderStatus.PENDING, OrderStatus.CANCELLED, OrderStatus.DELIVERED)) {
      val stored = order.copy(status = status)
      val vm = viewModel(payments(stored = stored), stored)
      advanceUntilIdle()
      assertEquals(status.name, CheckoutUiState.Ineligible, vm.uiState.value)
    }
    user = trip.ownerId
    sessions.value = user
    val owner = viewModel(payments())
    advanceUntilIdle()
    assertTrue(owner.uiState.value !is CheckoutUiState.Content)
  }

  @Test
  fun tripThatDoesNotMatchTheOrderIsIneligible() = runTest {
    val trips =
        object : TripRepository by FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)) {
          override suspend fun getTripById(tripId: String) =
              RepositoryResult.Success(trip.copy(id = "other-trip"))
        }
    val payments = payments()
    val vm =
        CheckoutViewModel(
            order.id,
            FakeOrderRepository({ user }, listOf(order)),
            trips,
            { payments },
            { user },
        )
    advanceUntilIdle()
    assertEquals(CheckoutUiState.Ineligible, vm.uiState.value)
    vm.pay()
    advanceUntilIdle()
    assertTrue(payments.calls.isEmpty())
  }

  @Test
  fun leavingDuringProcessingCancelsAndReopeningOnlyReadsTheStoredPayment() = runTest {
    val payments = payments()
    payments.gate = CompletableDeferred()
    val store = ViewModelStore()
    val first =
        ViewModelProvider.create(store, viewModelFactory { initializer { viewModel(payments) } })[
                CheckoutViewModel::class]
    advanceUntilIdle()
    first.pay()
    runCurrent()
    assertTrue(first.content().processing)
    store.clear()
    advanceUntilIdle()
    assertEquals(1, payments.calls.size)
    // The server committed the first attempt before the cancelled caller received its reply.
    val reopened = viewModel(payments)
    advanceUntilIdle()
    assertEquals(PaymentStatus.CONFIRMED, reopened.content().status)
    assertFalse(reopened.content().processing)
    assertEquals(1, payments.calls.size)
  }

  @Test
  fun paymentAndTripReadFailuresNeverShowPayableContent() = runTest {
    fun failingRead(error: PaymentError) =
        object : PaymentRepository by payments() {
          override suspend fun getPayment(orderId: String) = RepositoryResult.Error(error)
        }
    val signedOut = viewModel(failingRead(PaymentError.NOT_AUTHENTICATED))
    val denied = viewModel(failingRead(PaymentError.PERMISSION_DENIED))
    val noTrip =
        CheckoutViewModel(
            order.id,
            FakeOrderRepository({ user }, listOf(order)),
            FakeTripRepository(trip.ownerId),
            { payments() },
            { user },
        )
    advanceUntilIdle()
    assertEquals(CheckoutUiState.SessionEnded, signedOut.uiState.value)
    assertEquals(CheckoutUiState.LoadFailed, denied.uiState.value)
    assertEquals(CheckoutUiState.LoadFailed, noTrip.uiState.value)
  }

  @Test
  fun paymentIdentityIsWithdrawnForGoodOnceTheSessionEnds() = runTest {
    var identity: () -> String? = { "unset" }
    val payments = payments()
    val vm =
        CheckoutViewModel(
            order.id,
            FakeOrderRepository({ user }, listOf(order)),
            FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
            {
              identity = it
              payments
            },
            { user },
            sessions,
        )
    advanceUntilIdle()
    assertEquals(order.requesterId, identity())
    user = "someone-else"
    assertEquals(null, identity())
    user = order.requesterId
    assertEquals(null, identity())
    vm.selectMethod(PaymentMethod.CARD)
    assertEquals(CheckoutUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun orderReadFailuresAndSelectionsWithoutContent() = runTest {
    fun orders(read: suspend () -> OrderResult<Order>) =
        object : OrderRepository by FakeOrderRepository({ user }, listOf(order)) {
          override suspend fun getOrderById(orderId: String) = read()
        }
    fun viewModel(orders: OrderRepository) =
        CheckoutViewModel(
            order.id,
            orders,
            FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
            { payments() },
            { user },
        )
    val thrown = viewModel(orders { throw IllegalStateException("offline") })
    val signedOut = viewModel(orders { RepositoryResult.Error(OrderError.NotAuthenticated) })
    thrown.selectMethod(PaymentMethod.CARD)
    assertEquals(CheckoutUiState.Loading, thrown.uiState.value)
    advanceUntilIdle()
    assertEquals(CheckoutUiState.LoadFailed, thrown.uiState.value)
    assertEquals(CheckoutUiState.SessionEnded, signedOut.uiState.value)
  }

  @Test
  fun confirmedPaymentStaysViewableAfterTheOrderMovesOn() = runTest {
    val ready = order.copy(status = OrderStatus.READY_FOR_HANDOFF)
    val vm = viewModel(payments(payment(PaymentStatus.CONFIRMED), ready), ready)
    advanceUntilIdle()
    assertEquals(PaymentStatus.CONFIRMED, vm.content().status)
    assertFalse(vm.content().canPay)
  }

  @Test
  fun readFailuresOfferRetryAndMissingOrdersAreNotFound() = runTest {
    val payments = payments()
    payments.readFailure = IllegalStateException("offline")
    val vm = viewModel(payments)
    advanceUntilIdle()
    assertEquals(CheckoutUiState.LoadFailed, vm.uiState.value)
    payments.readFailure = null
    vm.refresh()
    advanceUntilIdle()
    assertTrue(vm.uiState.value is CheckoutUiState.Content)

    val missing =
        CheckoutViewModel(
            "missing",
            FakeOrderRepository({ user }),
            FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
            { payments },
            { user },
        )
    advanceUntilIdle()
    assertEquals(CheckoutUiState.NotFound, missing.uiState.value)
  }
}
