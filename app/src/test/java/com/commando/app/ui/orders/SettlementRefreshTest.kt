package com.commando.app.ui.orders

import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.PaymentResult
import com.commando.app.data.repository.payments.ProviderCheckout
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.FinalSettlement
import com.commando.app.model.PaymentStatus
import com.commando.app.model.Refund
import com.commando.app.model.RefundStatus
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SettlementRefreshTest {
  @get:Rule val main = MainDispatcherRule()
  private val order = OrderPaymentFixture.order
  private val trip = OrderPaymentFixture.trip
  private var user: String? = order.requesterId
  private var reads = 0
  private var recovery: suspend () -> PaymentResult<Refund?> = { RepositoryResult.Success(null) }
  private var paid =
      OrderPaymentFixture.payment(PaymentStatus.CONFIRMED)
          .copy(provider = "stripe", settlement = FinalSettlement(700, 0, RefundStatus.UNCERTAIN))
  private val trips = FakeTripRepository(trip.ownerId, initialTrips = listOf(trip))
  private val orders = FakeOrderRepository({ user }, listOf(order), tripRepository = trips)
  private val repo =
      mockk<PaymentRepository>(relaxed = true, moreInterfaces = arrayOf(ProviderCheckout::class))

  init {
    every { (repo as ProviderCheckout).changes(any()) } returns emptyFlow()
    coEvery { repo.getPayment(any()) } answers { RepositoryResult.Success(paid).also { reads++ } }
    coEvery { repo.getRefund(any()) } coAnswers { recovery() }
  }

  private val vm by lazy {
    OrderDetailsViewModel(
        order.id,
        orders,
        trips,
        { user },
        paymentRepositoryFactory = { repo },
    )
  }

  private fun paymentState(model: OrderDetailsViewModel) =
      (model.uiState.value as OrderDetailsUiState.Content).payment

  private fun TestScope.loaded() = vm.also { advanceUntilIdle() }

  private fun TestScope.refresh(
      action: suspend () -> PaymentResult<Refund?>
  ): OrderDetailsViewModel {
    val vm = loaded()
    val before = reads
    recovery = action
    vm.refreshProviderPayment()
    advanceUntilIdle()
    assertEquals(before, reads)
    return vm
  }

  @Test
  fun datedOrderRefreshRecoversSettlementBeforePaymentAndRetainsRetryFeedback() = runTest {
    user = trip.ownerId
    val cancelled = kotlinx.coroutines.CompletableDeferred<Unit>()
    recovery = {
      try {
        kotlinx.coroutines.awaitCancellation()
      } finally {
        cancelled.complete(Unit)
      }
    }
    val dated = order.copy(paymentDueAt = java.time.Instant.EPOCH)
    val model =
        OrderDetailsViewModel(
            order.id,
            FakeOrderRepository({ user }, listOf(dated), tripRepository = trips),
            trips,
            { user },
            paymentRepositoryFactory = { repo },
        )
    advanceUntilIdle()
    assertEquals(RefundUiState.Loading, (model.uiState.value as OrderDetailsUiState.Content).refund)
    val before = reads
    recovery = { RepositoryResult.Error(PaymentError.UNKNOWN) }
    model.refreshOrderAndPayment()
    advanceUntilIdle()
    assertEquals(before, reads)
    assertTrue(cancelled.isCompleted)
    assertEquals(RefundUiState.Hidden, (model.uiState.value as OrderDetailsUiState.Content).refund)
    assertEquals(RepositoryResult.Success(paid), paymentState(model))
    assertEquals(
        PaymentError.UNKNOWN,
        (model.uiState.value as OrderDetailsUiState.Content).paymentRefreshError,
    )
    assertFalse((model.uiState.value as OrderDetailsUiState.Content).canMarkReadyForHandoff)
    recovery = {
      paid = paid.copy(settlement = FinalSettlement(700, 140, RefundStatus.CONFIRMED))
      RepositoryResult.Success(null)
    }
    model.refreshOrderAndPayment()
    advanceUntilIdle()
    assertEquals(before + 1, reads)
    assertEquals(RepositoryResult.Success(paid), paymentState(model))
    assertNull((model.uiState.value as OrderDetailsUiState.Content).paymentRefreshError)
    assertTrue((model.uiState.value as OrderDetailsUiState.Content).deadlinePassed)
    assertTrue((model.uiState.value as OrderDetailsUiState.Content).canMarkReadyForHandoff)
    assertTrue((model.uiState.value as OrderDetailsUiState.Content).canCancelAccepted)
  }

  @Test
  fun confirmedSettlementRefreshDoesNotRepeatRecovery() = runTest {
    val vm = loaded()
    var recoveries = 0
    recovery = {
      recoveries++
      RepositoryResult.Success(null)
    }
    paid = paid.copy(settlement = FinalSettlement(700, 140, RefundStatus.CONFIRMED))
    repeat(2) {
      vm.refreshProviderPayment()
      advanceUntilIdle()
    }
    assertEquals(1, recoveries)
    assertEquals(RepositoryResult.Success(paid), paymentState(vm))
  }

  @Test
  fun definitiveRecoveryFailureDoesNotReadOrConfirmThePayment() = runTest {
    val vm = refresh { RepositoryResult.Error(PaymentError.PERMISSION_DENIED) }
    assertEquals(RepositoryResult.Success(paid), paymentState(vm))
    assertEquals(
        PaymentError.PERMISSION_DENIED,
        (vm.uiState.value as OrderDetailsUiState.Content).paymentRefreshError,
    )
  }

  @Test
  fun transportFailureIsUnavailableInsteadOfAConfirmedRefund() = runTest {
    val vm = refresh { throw IOException("Disconnected") }
    assertEquals(RepositoryResult.Success(paid), paymentState(vm))
    assertEquals(
        PaymentError.UNKNOWN,
        (vm.uiState.value as OrderDetailsUiState.Content).paymentRefreshError,
    )
  }

  @Test
  fun retryAfterTransportFailureReconcilesAndClearsTheRefreshError() = runTest {
    val vm = refresh { throw IOException("Disconnected") }
    var recoveries = 0
    recovery = {
      recoveries++
      paid = paid.copy(settlement = FinalSettlement(700, 140, RefundStatus.CONFIRMED))
      RepositoryResult.Success(null)
    }
    vm.refreshProviderPayment()
    advanceUntilIdle()
    assertEquals(1, recoveries)
    assertEquals(2, reads)
    assertEquals(RepositoryResult.Success(paid), paymentState(vm))
    assertNull((vm.uiState.value as OrderDetailsUiState.Content).paymentRefreshError)
  }

  @Test
  fun failedPaymentReadAfterRecoveryRetainsTheSettlementForTheNextRetry() = runTest {
    val vm = loaded()
    clearMocks(repo, answers = false)
    coEvery { repo.getPayment(any()) } returns RepositoryResult.Error(PaymentError.UNKNOWN)
    vm.refreshProviderPayment()
    advanceUntilIdle()
    assertEquals(RepositoryResult.Success(paid), paymentState(vm))
    assertEquals(
        PaymentError.UNKNOWN,
        (vm.uiState.value as OrderDetailsUiState.Content).paymentRefreshError,
    )
    coEvery { repo.getPayment(any()) } answers { RepositoryResult.Success(paid) }
    coVerify(exactly = 1) { repo.getRefund(order.id) }
    vm.refreshProviderPayment()
    advanceUntilIdle()
    coVerify(exactly = 2) { repo.getRefund(order.id) }
    assertNull((vm.uiState.value as OrderDetailsUiState.Content).paymentRefreshError)
  }

  private fun TestScope.assertOwnerActionsBlocked(model: OrderDetailsViewModel) {
    val retained = model.uiState.value as OrderDetailsUiState.Content
    assertEquals(RepositoryResult.Success(paid), retained.payment)
    assertFalse(retained.canMarkReadyForHandoff)
    assertFalse(retained.canCancelAccepted)
    val before = reads
    model.markReadyForHandoff()
    model.cancel()
    advanceUntilIdle()
    assertEquals(before, reads)
    coVerify(exactly = 0) { (repo as ProviderCheckout).prepareHandoff(any()) }
    coVerify(exactly = 0) { repo.refundForCancellation(any()) }
  }

  @Test
  fun ownerRecoveryFailureRetainsDisplayButBlocksSensitiveActionsUntilVerified() = runTest {
    user = trip.ownerId
    val vm = loaded()
    assertTrue((vm.uiState.value as OrderDetailsUiState.Content).canMarkReadyForHandoff)
    assertTrue((vm.uiState.value as OrderDetailsUiState.Content).canCancelAccepted)
    for (error in listOf(PaymentError.PERMISSION_DENIED, PaymentError.INVALID_DATA)) {
      recovery = { RepositoryResult.Error(error) }
      vm.refreshProviderPayment()
      advanceUntilIdle()
      assertOwnerActionsBlocked(vm)
    }
    recovery = { RepositoryResult.Success(null) }
    vm.refreshProviderPayment()
    advanceUntilIdle()
    val verified = vm.uiState.value as OrderDetailsUiState.Content
    assertNull(verified.paymentRefreshError)
    assertTrue(verified.canMarkReadyForHandoff)
    assertTrue(verified.canCancelAccepted)
  }

  @Test
  fun ownerPaymentReadFailureRetainsDisplayButBlocksSensitiveActions() = runTest {
    user = trip.ownerId
    val vm = loaded()
    for (error in listOf(PaymentError.PERMISSION_DENIED, PaymentError.INVALID_DATA)) {
      coEvery { repo.getPayment(any()) } returns RepositoryResult.Error(error)
      vm.refreshProviderPayment()
      advanceUntilIdle()
      assertOwnerActionsBlocked(vm)
    }
  }

  @Test
  fun accountChangeDuringRecoveryCannotReadTheOldPayment() = runTest {
    val vm = refresh {
      user = "other"
      RepositoryResult.Success(null)
    }
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun cancelledRecoveryDoesNotPublishAnErrorOrReadAgain() = runTest {
    val vm = refresh { throw CancellationException() }
    assertEquals(RepositoryResult.Success(paid), paymentState(vm))
  }
}
