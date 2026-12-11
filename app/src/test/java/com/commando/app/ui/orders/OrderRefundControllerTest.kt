package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.payments.FakePaymentRepository
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.PaymentRepositoryFirestore
import com.commando.app.data.repository.payments.PaymentResult
import com.commando.app.model.*
import com.commando.app.testing.PaymentFixtures
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OrderRefundControllerTest {
  private val payment = RepositoryResult.Success(PaymentFixtures.captured)

  @Test
  fun unpaidCancellationRequiresNoRefund() = runTest {
    val f = Fixture(this)
    assertTrue(f.controller.beforeCancellation(RepositoryResult.Success(null)))
    assertEquals(0, f.reads + f.requests)
  }

  @Test
  fun failedPaymentRequiresNoRefund() = runTest {
    val failed = PaymentFixtures.captured.copy(status = PaymentStatus.FAILED)
    assertTrue(Fixture(this).controller.beforeCancellation(RepositoryResult.Success(failed)))
  }

  @Test
  fun unconfirmedPaymentNeverAuthorizesCancellation() = runTest {
    for (status in listOf(PaymentStatus.PENDING, PaymentStatus.UNCERTAIN)) {
      val f = Fixture(this)
      f.controller.load(
          RepositoryResult.Success(PaymentFixtures.captured.copy(status = status)),
          true,
      )
      advanceUntilIdle()
      assertEquals(RefundUiState.Hidden, f.state)
      assertEquals(0, f.reads + f.requests)
      assertFalse(
          f.controller.beforeCancellation(
              RepositoryResult.Success(PaymentFixtures.captured.copy(status = status))
          )
      )
      assertEquals(PaymentError.NOT_CAPTURED, (f.state as RefundUiState.Content).error)
      assertEquals(0, f.requests)
    }
  }

  @Test
  fun confirmedRefundDoesNotSubmitAgain() = runTest {
    val f = Fixture(this, PaymentFixtures.refund())
    assertTrue(f.controller.beforeCancellation(payment))
    assertEquals(0, f.requests)
  }

  @Test fun pendingRefundIsOnlyReconciled() = unresolved(RefundStatus.PENDING)

  @Test fun uncertainRefundIsOnlyReconciled() = unresolved(RefundStatus.UNCERTAIN)

  private fun unresolved(status: RefundStatus) = runTest {
    val f = Fixture(this, PaymentFixtures.refund(status))
    assertFalse(f.controller.beforeCancellation(payment))
    f.controller.load(payment, true)
    advanceUntilIdle()
    assertEquals(status, (f.state as RefundUiState.Content).refund?.status)
    assertEquals(0, f.requests)
  }

  @Test
  fun failedRefundRetriesTheSameOperation() = runTest {
    val f = Fixture(this, PaymentFixtures.refund(RefundStatus.FAILED))
    assertTrue(f.controller.beforeCancellation(payment))
    assertEquals(
        PaymentFixtures.refund().operationId,
        (f.state as RefundUiState.Content).refund?.operationId,
    )
    assertEquals(1, f.requests)
  }

  @Test
  fun lostResponseReconcilesACommittedRefundBeforeRetrying() = runTest {
    val f = Fixture(this)
    f.request = {
      f.backend.refundForCancellation("order")
      RepositoryResult.Error(PaymentError.UNKNOWN)
    }
    assertFalse(f.controller.beforeCancellation(payment))
    assertTrue(f.controller.beforeCancellation(payment))
    assertEquals(1, f.requests)
  }

  @Test
  fun unreadableRefundNeverMeansUnpaid() = runTest {
    val f = Fixture(this)
    f.read = { throw IOException("offline") }
    assertFalse(f.controller.beforeCancellation(payment))
    assertEquals(RefundUiState.Unavailable(PaymentError.UNKNOWN), f.state)
    assertEquals(0, f.requests)
  }

  @Test
  fun unavailablePaymentNeverAuthorizesCancellation() = runTest {
    val f = Fixture(this)
    assertFalse(f.controller.beforeCancellation(RepositoryResult.Error(PaymentError.UNKNOWN)))
    assertEquals(0, f.requests)
  }

  @Test
  fun deniedRefundReadCannotAuthorizeCancellation() = runTest {
    val f = Fixture(this)
    f.read = { RepositoryResult.Error(PaymentError.PERMISSION_DENIED) }
    assertFalse(f.controller.beforeCancellation(payment))
    assertEquals(0, f.requests)
  }

  @Test
  fun unconfiguredBackendCannotRequestARefund() = runTest {
    val f = Fixture(this)
    f.enabled = false
    assertFalse(f.controller.beforeCancellation(payment))
    assertEquals(0, f.requests)
  }

  @Test
  fun simultaneousCancellationDoesNotDuplicateTheRequest() = runTest {
    val f = Fixture(this)
    val gate = CompletableDeferred<Unit>()
    f.request = {
      gate.await()
      f.backend.refundForCancellation("order")
    }
    val first = async { f.controller.beforeCancellation(payment) }
    runCurrent()
    assertFalse(f.controller.beforeCancellation(payment))
    gate.complete(Unit)
    assertTrue(first.await())
    assertEquals(1, f.requests)
  }

  @Test
  fun endedSessionCannotPublishALateRefundEvenAfterTheAccountReturns() = runTest {
    val f = Fixture(this)
    val gate = CompletableDeferred<PaymentResult<Refund?>>()
    f.read = { withContext(NonCancellable) { gate.await() } }
    f.controller.load(payment, true)
    runCurrent()
    f.uid = "another-account"
    f.controller.endSession()
    f.uid = PaymentFixtures.order.requesterId
    gate.complete(RepositoryResult.Success(PaymentFixtures.refund()))
    advanceUntilIdle()
    assertEquals(RefundUiState.Loading, f.state)
    assertFalse(f.controller.beforeCancellation(payment))
  }

  @Test
  fun cancellationPropagatesAndReleasesProcessing() = runTest {
    val f = Fixture(this)
    f.request = { throw CancellationException() }
    assertTrue(
        runCatching { f.controller.beforeCancellation(payment) }.exceptionOrNull()
            is CancellationException
    )
    assertFalse((f.state as RefundUiState.Content).processing)
  }

  @Test
  fun refreshDuringSubmissionIsIgnored() = runTest {
    val f = Fixture(this)
    val gate = CompletableDeferred<Unit>()
    f.request = {
      gate.await()
      f.backend.refundForCancellation("order")
    }
    val request = async { f.controller.beforeCancellation(payment) }
    runCurrent()
    f.controller.load(payment, true)
    assertEquals(1, f.reads)
    gate.complete(Unit)
    assertTrue(request.await())
  }

  @Test
  fun endedSessionCannotRefresh() = runTest {
    val f = Fixture(this)
    f.controller.endSession()
    f.controller.load(payment, true)
    assertEquals(0, f.reads)
    assertEquals(RefundUiState.Hidden, f.state)
  }

  @Test
  fun signedOutSessionCannotSubmitOrRead() = runTest {
    val f = Fixture(this, initialUser = null)
    f.controller.load(payment, true)
    assertFalse(f.controller.beforeCancellation(payment))
    assertEquals(0, f.reads + f.requests)
  }

  @Test
  fun blankSessionCannotSubmitOrRead() = runTest {
    val f = Fixture(this, initialUser = " ")
    assertFalse(f.controller.beforeCancellation(payment))
    assertEquals(0, f.reads + f.requests)
  }

  @Test
  fun accountChangeDuringReconciliationNeverSubmits() = runTest {
    val f = Fixture(this)
    f.read = {
      f.uid = "another-account"
      RepositoryResult.Success(null)
    }
    assertFalse(f.controller.beforeCancellation(payment))
    assertEquals(0, f.requests)
    assertEquals(RefundUiState.Hidden, f.state)
  }

  @Test
  fun accountChangeDuringRequestDiscardsConfirmation() = runTest {
    val f = Fixture(this)
    f.request = {
      f.uid = "another-account"
      RepositoryResult.Success(PaymentFixtures.refund())
    }
    assertFalse(f.controller.beforeCancellation(payment))
    assertEquals(RefundUiState.Content(PaymentFixtures.captured, null, processing = true), f.state)
  }

  @Test
  fun pendingCommandResultDoesNotAuthorizeCancellation() = runTest {
    val f = Fixture(this)
    f.request = { RepositoryResult.Success(PaymentFixtures.refund(RefundStatus.PENDING)) }
    assertFalse(f.controller.beforeCancellation(payment))
    assertEquals(RefundStatus.PENDING, (f.state as RefundUiState.Content).refund?.status)
  }

  @Test
  fun productionRepositoryKeepsRefundCommandsDisabled() {
    val repository =
        PaymentRepositoryFirestore({ PaymentFixtures.order.requesterId }, io.mockk.mockk())
    assertFalse(repository.supportsRefundRequests)
  }

  private class Fixture(
      scope: CoroutineScope,
      refund: Refund? = null,
      initialUser: String? = PaymentFixtures.order.requesterId,
  ) {
    var uid: String? = initialUser
    var enabled = true
    var reads = 0
    var requests = 0
    var state: RefundUiState = RefundUiState.Hidden
    val backend =
        FakePaymentRepository(
            { uid },
            listOf(PaymentFixtures.order),
            mapOf("trip" to PaymentFixtures.OWNER),
            listOf(PaymentFixtures.captured),
            listOfNotNull(refund),
        )
    var read: suspend () -> PaymentResult<Refund?> = { backend.getRefund("order") }
    var request: suspend () -> PaymentResult<Refund> = { backend.refundForCancellation("order") }
    private val repository =
        object : PaymentRepository by backend {
          override val supportsRefundRequests
            get() = enabled

          override suspend fun getPayment(orderId: String): PaymentResult<Payment?> =
              error("Reuse the screen's payment read")

          override suspend fun getRefund(orderId: String): PaymentResult<Refund?> {
            reads++
            return read()
          }

          override suspend fun refundForCancellation(orderId: String): PaymentResult<Refund> {
            requests++
            return request()
          }
        }
    val controller = OrderRefundController("order", repository, { uid }, scope) { state = it }
  }
}
