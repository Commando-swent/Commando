package com.commando.app.ui.orders

import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.*
import com.commando.app.model.*
import io.mockk.*
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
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
  private var recovery: suspend () -> PaymentResult<Refund?> = { PaymentResult.Success(null) }
  private var paid =
      OrderPaymentFixture.payment(PaymentStatus.CONFIRMED)
          .copy(provider = "stripe", settlement = FinalSettlement(700, 0, RefundStatus.UNCERTAIN))
  private val trips = FakeTripRepository(trip.ownerId, initialTrips = listOf(trip))
  private val orders = FakeOrderRepository({ user }, listOf(order), tripRepository = trips)
  private val repo =
      mockk<PaymentRepository>(relaxed = true, moreInterfaces = arrayOf(ProviderCheckout::class))

  init {
    every { (repo as ProviderCheckout).changes(any()) } returns emptyFlow()
    coEvery { repo.getPayment(any()) } answers { PaymentResult.Success(paid).also { reads++ } }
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
  fun confirmedSettlementRefreshDoesNotRepeatRecovery() = runTest {
    val vm = loaded()
    var recoveries = 0
    recovery = {
      recoveries++
      PaymentResult.Success(null)
    }
    paid = paid.copy(settlement = FinalSettlement(700, 140, RefundStatus.CONFIRMED))
    repeat(2) {
      vm.refreshProviderPayment()
      advanceUntilIdle()
    }
    assertEquals(1, recoveries)
    assertEquals(PaymentResult.Success(paid), paymentState(vm))
  }

  @Test
  fun definitiveRecoveryFailureDoesNotReadOrConfirmThePayment() = runTest {
    val vm = refresh { PaymentResult.Error(PaymentError.PERMISSION_DENIED) }
    assertEquals(PaymentResult.Success(paid), paymentState(vm))
    assertEquals(
        PaymentError.PERMISSION_DENIED,
        (vm.uiState.value as OrderDetailsUiState.Content).paymentRefreshError,
    )
  }

  @Test
  fun transportFailureIsUnavailableInsteadOfAConfirmedRefund() = runTest {
    val vm = refresh { throw IOException("Disconnected") }
    assertEquals(PaymentResult.Success(paid), paymentState(vm))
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
      PaymentResult.Success(null)
    }
    vm.refreshProviderPayment()
    advanceUntilIdle()
    assertEquals(1, recoveries)
    assertEquals(2, reads)
    assertEquals(PaymentResult.Success(paid), paymentState(vm))
    assertNull((vm.uiState.value as OrderDetailsUiState.Content).paymentRefreshError)
  }

  @Test
  fun failedPaymentReadAfterRecoveryRetainsTheSettlementForTheNextRetry() = runTest {
    val vm = loaded()
    clearMocks(repo, answers = false)
    coEvery { repo.getPayment(any()) } returns PaymentResult.Error(PaymentError.UNKNOWN)
    vm.refreshProviderPayment()
    advanceUntilIdle()
    assertEquals(PaymentResult.Success(paid), paymentState(vm))
    assertEquals(
        PaymentError.UNKNOWN,
        (vm.uiState.value as OrderDetailsUiState.Content).paymentRefreshError,
    )
    coEvery { repo.getPayment(any()) } answers { PaymentResult.Success(paid) }
    coVerify(exactly = 1) { repo.getRefund(order.id) }
    vm.refreshProviderPayment()
    advanceUntilIdle()
    coVerify(exactly = 2) { repo.getRefund(order.id) }
    assertNull((vm.uiState.value as OrderDetailsUiState.Content).paymentRefreshError)
  }

  @Test
  fun accountChangeDuringRecoveryCannotReadTheOldPayment() = runTest {
    val vm = refresh {
      user = "other"
      PaymentResult.Success(null)
    }
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun cancelledRecoveryDoesNotPublishAnErrorOrReadAgain() = runTest {
    val vm = refresh { throw CancellationException() }
    assertEquals(PaymentResult.Success(paid), paymentState(vm))
  }
}
