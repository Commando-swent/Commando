package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.commando.app.MainDispatcherRule
import com.commando.app.R
import com.commando.app.data.repository.*
import com.commando.app.model.*
import com.commando.app.testing.PaymentFixtures
import com.commando.app.ui.orders.OrderPaymentFixture.order
import com.commando.app.ui.orders.OrderPaymentFixture.trip
import com.commando.app.ui.theme.SampleAppTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

        override suspend fun getRefund(orderId: String) = PaymentResult.Success(saved)

        override suspend fun refundForCancellation(orderId: String): PaymentResult<Refund> {
          saved = refund
          return PaymentResult.Success(refund)
        }
      }

  private fun model() =
      OrderDetailsViewModel(
          order.id,
          orders,
          trips,
          { trip.ownerId },
          paymentRepositoryFactory = { payments },
      )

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
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class OrderRefundScreenTest {
  @get:Rule val compose = createComposeRule()
  private var refreshes = 0

  private fun show(state: RefundUiState) = compose.setContent {
    SampleAppTheme {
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
  fun unpaidOrdersHaveNoRefundCard() {
    show(RefundUiState.Hidden)
    compose.onNodeWithTag(OrderRefundTestTags.STATUS).assertDoesNotExist()
  }
}
