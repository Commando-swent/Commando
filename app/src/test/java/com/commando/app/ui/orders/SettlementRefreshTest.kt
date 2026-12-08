package com.commando.app.ui.orders

import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.*
import com.commando.app.model.*
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
  private val paid =
      OrderPaymentFixture.payment(PaymentStatus.CONFIRMED)
          .copy(provider = "stripe", settlement = FinalSettlement(700, 0, RefundStatus.UNCERTAIN))
  private val trips = FakeTripRepository(trip.ownerId, initialTrips = listOf(trip))
  private val orders = FakeOrderRepository({ user }, listOf(order), tripRepository = trips)
  private val provider =
      object :
          PaymentRepository by FakePaymentRepository(
              { user },
              listOf(order),
              mapOf(trip.id to trip.ownerId),
          ),
          ProviderCheckout {
        override suspend fun options(): PaymentResult<StripeCheckoutOptions> = error("Unused")

        override suspend fun start(
            orderId: String,
            method: PaymentMethod,
        ): PaymentResult<StripeCheckoutAttempt> = error("Unused")

        override suspend fun getPayment(orderId: String): PaymentResult<Payment?> {
          reads++
          return PaymentResult.Success(paid)
        }

        override suspend fun getRefund(orderId: String) = recovery()
      }

  private fun TestScope.loaded() =
      OrderDetailsViewModel(
              order.id,
              orders,
              trips,
              { user },
              paymentRepositoryFactory = { provider },
          )
          .also { advanceUntilIdle() }

  private fun TestScope.failedRefresh(
      error: PaymentError,
      action: suspend () -> PaymentResult<Refund?>,
  ) {
    val vm = loaded()
    val before = reads
    recovery = action
    vm.refreshProviderPayment()
    advanceUntilIdle()
    assertEquals(
        PaymentResult.Error(error),
        (vm.uiState.value as OrderDetailsUiState.Content).payment,
    )
    assertEquals(before, reads)
  }

  @Test
  fun definitiveRecoveryFailureDoesNotReadOrConfirmThePayment() = runTest {
    failedRefresh(PaymentError.PERMISSION_DENIED) {
      PaymentResult.Error(PaymentError.PERMISSION_DENIED)
    }
  }

  @Test
  fun transportFailureIsUnavailableInsteadOfAConfirmedRefund() = runTest {
    failedRefresh(PaymentError.UNKNOWN) { throw IOException("Disconnected") }
  }

  @Test
  fun accountChangeDuringRecoveryCannotReadTheOldPayment() = runTest {
    val vm = loaded()
    val before = reads
    recovery = {
      user = "other"
      PaymentResult.Success(null)
    }
    vm.refreshProviderPayment()
    advanceUntilIdle()
    assertEquals(OrderDetailsUiState.SessionEnded, vm.uiState.value)
    assertEquals(before, reads)
  }

  @Test
  fun cancelledRecoveryDoesNotPublishAnErrorOrReadAgain() = runTest {
    val vm = loaded()
    val before = reads
    recovery = { throw CancellationException() }
    vm.refreshProviderPayment()
    advanceUntilIdle()
    assertEquals(
        PaymentResult.Success(paid),
        (vm.uiState.value as OrderDetailsUiState.Content).payment,
    )
    assertEquals(before, reads)
  }
}
