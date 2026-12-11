package com.commando.app.data.repository

// AI assistance: OpenAI Codex. Provider boundary tests reuse the shared refund fixtures.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.payments.FirebaseStripeRefundCall
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.data.repository.payments.PaymentFailure
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.StripeRefundPaymentRepository
import com.commando.app.model.Refund
import com.commando.app.model.RefundStatus
import com.commando.app.testing.PaymentFixtures
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.google.firebase.functions.FirebaseFunctionsException.Code
import com.google.firebase.functions.HttpsCallableReference
import com.google.firebase.functions.HttpsCallableResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class StripeRefundPaymentRepositoryTest {
  private var uid: String? = PaymentFixtures.order.requesterId
  private var saved: Refund? = PaymentFixtures.refund()
  private val stored =
      mockk<PaymentRepository> {
        coEvery { getRefund(any()) } answers { RepositoryResult.Success(saved) }
      }
  private val calls = mutableListOf<Pair<String, String>>()
  private var invoke: suspend () -> RefundStatus? = { saved?.status }
  private val repository =
      StripeRefundPaymentRepository(stored, { uid }) { name, id ->
        calls += name to id
        invoke()
      }

  @Test
  fun eachOutcomeComesFromTheSameServerRecordWithoutSimulatingOrReadingPaymentAgain() = runTest {
    assertTrue(repository.supportsRefundRequests)
    for (status in RefundStatus.entries) {
      saved = PaymentFixtures.refund(status)
      assertEquals(RepositoryResult.Success(saved), repository.refundForCancellation("order"))
    }
    assertEquals(List(4) { "startStripeRefund" to "order" }, calls)
    coVerify(exactly = 4) { stored.getRefund("order") }
    coVerify(exactly = 0) { stored.refundForCancellation(any()) }
    coVerify(exactly = 0) { stored.getPayment(any()) }
  }

  @Test
  fun statusReadReconcilesBeforeReturningTheStoredRefund() = runTest {
    saved = PaymentFixtures.refund(RefundStatus.UNCERTAIN)
    invoke = {
      saved = PaymentFixtures.refund()
      RefundStatus.CONFIRMED
    }
    assertEquals(
        RepositoryResult.Success(saved?.copy(status = RefundStatus.CONFIRMED)),
        repository.getRefund("order"),
    )
    assertEquals(listOf("getStripeRefundStatus" to "order"), calls)
  }

  @Test
  fun lostReplyStaysAnErrorUntilReconciliationAndNeverTriggersAnotherStart() = runTest {
    invoke = {
      saved = PaymentFixtures.refund()
      throw IllegalStateException("Lost reply")
    }
    assertEquals(
        RepositoryResult.Error(PaymentError.UNKNOWN),
        repository.refundForCancellation("order"),
    )
    coVerify(exactly = 0) { stored.getRefund(any()) }
    invoke = { RefundStatus.CONFIRMED }
    assertEquals(RepositoryResult.Success(saved), repository.getRefund("order"))
    assertEquals(listOf("startStripeRefund" to "order", "getStripeRefundStatus" to "order"), calls)
  }

  @Test
  fun legacyStatusCanReadExistingRefundsButCannotFabricateATrustedStart() = runTest {
    invoke = { null }
    assertEquals(RepositoryResult.Success(saved), repository.getRefund("order"))
    assertEquals(
        RepositoryResult.Error(PaymentError.INVALID_DATA),
        repository.refundForCancellation("order"),
    )
  }

  @Test
  fun confirmedCallableCannotReplaceAMissingOrUnconfirmedStoredRefund() = runTest {
    invoke = { RefundStatus.CONFIRMED }
    for (refund in listOf(null, PaymentFixtures.refund(RefundStatus.PENDING))) {
      saved = refund
      assertEquals(RepositoryResult.Error(PaymentError.INVALID_DATA), repository.getRefund("order"))
    }
  }

  @Test
  fun authorizedStorageErrorsRemainErrorsAfterASuccessfulCallable() = runTest {
    coEvery { stored.getRefund("order") } returns
        RepositoryResult.Error(PaymentError.PERMISSION_DENIED)
    assertEquals(
        RepositoryResult.Error(PaymentError.PERMISSION_DENIED),
        repository.refundForCancellation("order"),
    )
  }

  @Test
  fun startCannotReturnSuccessWithoutItsPersistedRefund() = runTest {
    saved = null
    invoke = { RefundStatus.PENDING }
    assertEquals(
        RepositoryResult.Error(PaymentError.INVALID_DATA),
        repository.refundForCancellation("order"),
    )
  }

  @Test
  fun productionConstructorUsesTheSharedFirestoreAndSwissFunctionsRegion() {
    mockkStatic(FirebaseFirestore::class)
    mockkObject(FirebaseFunctions.Companion)
    try {
      every { FirebaseFirestore.getInstance() } returns mockk()
      every { FirebaseFunctions.getInstance("europe-west6") } returns mockk()
      assertTrue(StripeRefundPaymentRepository { uid }.supportsRefundRequests)
      verify(exactly = 1) { FirebaseFirestore.getInstance() }
      verify(exactly = 1) { FirebaseFunctions.getInstance("europe-west6") }
    } finally {
      unmockkStatic(FirebaseFirestore::class)
      unmockkObject(FirebaseFunctions.Companion)
    }
  }

  @Test
  fun sessionChangeDuringCallableDiscardsTheReplyBeforeAnyPrivateRead() = runTest {
    invoke = {
      uid = "other"
      RefundStatus.CONFIRMED
    }
    assertEquals(
        RepositoryResult.Error(PaymentError.NOT_AUTHENTICATED),
        repository.getRefund("order"),
    )
    coVerify(exactly = 0) { stored.getRefund(any()) }
  }

  @Test
  fun sessionChangeDuringStorageReadDiscardsThePrivateRecord() = runTest {
    coEvery { stored.getRefund("order") } answers
        {
          uid = null
          RepositoryResult.Success(saved)
        }
    assertEquals(
        RepositoryResult.Error(PaymentError.NOT_AUTHENTICATED),
        repository.getRefund("order"),
    )
  }

  @Test
  fun invalidIdsAndEndedSessionsNeverReachTheCallable() = runTest {
    assertEquals(
        RepositoryResult.Error(PaymentError.INVALID_DATA),
        repository.getRefund("orders/order"),
    )
    uid = null
    assertEquals(
        RepositoryResult.Error(PaymentError.NOT_AUTHENTICATED),
        repository.getRefund("order"),
    )
    assertTrue(calls.isEmpty())
  }

  @Test
  fun repositoryCreatedWithoutAnAccountStaysBoundToThatMissingSession() = runTest {
    for (identity in listOf(null, "")) {
      uid = identity
      val signedOut = StripeRefundPaymentRepository(stored, { uid }) { _, _ -> error("No call") }
      assertEquals(
          RepositoryResult.Error(PaymentError.NOT_AUTHENTICATED),
          signedOut.getRefund("order"),
      )
      uid = PaymentFixtures.order.requesterId
      assertEquals(
          RepositoryResult.Error(PaymentError.NOT_AUTHENTICATED),
          signedOut.getRefund("order"),
      )
    }
  }

  @Test
  fun coroutineCancellationPropagatesWithoutReadingStoredRefunds() = runTest {
    invoke = { throw CancellationException() }
    try {
      repository.refundForCancellation("order")
      fail("Cancellation must propagate")
    } catch (_: CancellationException) {
      /* Expected. */
    }
    coVerify(exactly = 0) { stored.getRefund(any()) }
  }

  @Test
  fun callableFailuresPreserveTypedErrors() = runTest {
    val cases =
        listOf(
            Triple(Code.UNAUTHENTICATED, null, PaymentError.NOT_AUTHENTICATED),
            Triple(Code.PERMISSION_DENIED, null, PaymentError.PERMISSION_DENIED),
            Triple(Code.NOT_FOUND, null, PaymentError.NOT_FOUND),
            Triple(Code.INVALID_ARGUMENT, null, PaymentError.INVALID_DATA),
            Triple(Code.DATA_LOSS, null, PaymentError.INVALID_DATA),
            Triple(Code.UNAVAILABLE, null, PaymentError.UNKNOWN),
            Triple(Code.FAILED_PRECONDITION, null, PaymentError.UNKNOWN),
            Triple(Code.FAILED_PRECONDITION, "NOT_CAPTURED", PaymentError.NOT_CAPTURED),
            Triple(Code.FAILED_PRECONDITION, "INELIGIBLE", PaymentError.INELIGIBLE),
            Triple(Code.FAILED_PRECONDITION, "UNKNOWN", PaymentError.UNKNOWN),
        )
    for ((code, reason, error) in cases) {
      invoke = { throw callableFailure(code, reason) }
      assertEquals(RepositoryResult.Error(error), repository.refundForCancellation("order"))
    }
    coVerify(exactly = 0) { stored.getRefund(any()) }
  }

  private fun callableFailure(code: Code, reason: String? = null) =
      mockk<FirebaseFunctionsException> {
        every { this@mockk.code } returns code
        every { details } returns reason?.let { mapOf("reason" to it) }
      }

  @Test
  fun unavailableStatusKeepsStoredReadsButDisablesNewRefundCommands() = runTest {
    for (code in listOf(Code.NOT_FOUND, Code.UNAVAILABLE)) {
      invoke = { throw callableFailure(code) }
      assertEquals(RepositoryResult.Success(saved), repository.getRefund("order"))
      assertFalse(repository.supportsRefundRequests)
      assertEquals(
          RepositoryResult.Error(PaymentError.INELIGIBLE),
          repository.refundForCancellation("order"),
      )
    }
    assertEquals(List(2) { "getStripeRefundStatus" to "order" }, calls)
    coVerify(exactly = 2) { stored.getRefund("order") }
    coVerify(exactly = 0) { stored.refundForCancellation(any()) }
  }

  @Test
  fun unavailableServiceCannotTurnAFailedStoredReadIntoAConfirmedRefund() = runTest {
    invoke = { throw callableFailure(Code.UNAVAILABLE) }
    coEvery { stored.getRefund("order") } returns RepositoryResult.Error(PaymentError.UNKNOWN)
    assertEquals(RepositoryResult.Error(PaymentError.UNKNOWN), repository.getRefund("order"))
  }

  @Test
  fun successfulRefreshRestoresCommandsAfterTheServiceReturns() = runTest {
    invoke = { throw callableFailure(Code.UNAVAILABLE) }
    repository.getRefund("order")
    invoke = { saved?.status }
    assertEquals(RepositoryResult.Success(saved), repository.getRefund("order"))
    assertTrue(repository.supportsRefundRequests)
  }

  @Test
  fun deniedStatusNeverFallsBackToStoredData() = runTest {
    invoke = { throw callableFailure(Code.PERMISSION_DENIED) }
    assertEquals(
        RepositoryResult.Error(PaymentError.PERMISSION_DENIED),
        repository.getRefund("order"),
    )
    coVerify(exactly = 0) { stored.getRefund(any()) }
  }

  @Test
  fun sdkCallSendsOnlyOrderIdAndStrictlyDecodesTheExistingOutcomes() = runTest {
    val functions = mockk<FirebaseFunctions>()
    val callable = mockk<HttpsCallableReference>()
    val result = mockk<HttpsCallableResult>()
    every { functions.getHttpsCallable("getStripeRefundStatus") } returns callable
    every { callable.call(mapOf("orderId" to "order")) } returns Tasks.forResult(result)
    val client = FirebaseStripeRefundCall(functions)
    for (status in RefundStatus.entries) {
      every { result.getData() } returns mapOf("status" to status.name)
      assertEquals(status, client("getStripeRefundStatus", "order"))
    }
    every { result.getData() } returns mapOf("status" to null)
    assertNull(client("getStripeRefundStatus", "order"))
    for (invalid in listOf("CONFIRMED", emptyMap<String, String>(), mapOf("status" to "NEW"))) {
      every { result.getData() } returns invalid
      try {
        client("getStripeRefundStatus", "order")
        fail("Malformed provider response must be rejected")
      } catch (failure: PaymentFailure) {
        assertEquals(PaymentError.INVALID_DATA, failure.error)
      }
    }
    verify(exactly = 8) { callable.call(mapOf("orderId" to "order")) }
  }
}
