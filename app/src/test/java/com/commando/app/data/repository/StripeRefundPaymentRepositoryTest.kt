package com.commando.app.data.repository

// AI assistance: OpenAI Codex. Provider boundary tests reuse the shared refund fixtures.
import com.commando.app.model.*
import com.commando.app.testing.PaymentFixtures
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.*
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class StripeRefundPaymentRepositoryTest {
  private var uid: String? = PaymentFixtures.order.requesterId
  private var saved: Refund? = PaymentFixtures.refund()
  private val stored =
      mockk<PaymentRepository> {
        coEvery { getRefund(any()) } answers { PaymentResult.Success(saved) }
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
      assertEquals(PaymentResult.Success(saved), repository.refundForCancellation("order"))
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
        PaymentResult.Success(saved?.copy(status = RefundStatus.CONFIRMED)),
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
        PaymentResult.Error(PaymentError.UNKNOWN),
        repository.refundForCancellation("order"),
    )
    coVerify(exactly = 0) { stored.getRefund(any()) }
    invoke = { RefundStatus.CONFIRMED }
    assertEquals(PaymentResult.Success(saved), repository.getRefund("order"))
    assertEquals(listOf("startStripeRefund" to "order", "getStripeRefundStatus" to "order"), calls)
  }

  @Test
  fun legacyStatusCanReadExistingRefundsButCannotFabricateATrustedStart() = runTest {
    invoke = { null }
    assertEquals(PaymentResult.Success(saved), repository.getRefund("order"))
    assertEquals(
        PaymentResult.Error(PaymentError.INVALID_DATA),
        repository.refundForCancellation("order"),
    )
  }

  @Test
  fun confirmedCallableCannotReplaceAMissingOrUnconfirmedStoredRefund() = runTest {
    invoke = { RefundStatus.CONFIRMED }
    for (refund in listOf(null, PaymentFixtures.refund(RefundStatus.PENDING))) {
      saved = refund
      assertEquals(PaymentResult.Error(PaymentError.INVALID_DATA), repository.getRefund("order"))
    }
  }

  @Test
  fun authorizedStorageErrorsRemainErrorsAfterASuccessfulCallable() = runTest {
    coEvery { stored.getRefund("order") } returns
        PaymentResult.Error(PaymentError.PERMISSION_DENIED)
    assertEquals(
        PaymentResult.Error(PaymentError.PERMISSION_DENIED),
        repository.refundForCancellation("order"),
    )
  }

  @Test
  fun startCannotReturnSuccessWithoutItsPersistedRefund() = runTest {
    saved = null
    invoke = { RefundStatus.PENDING }
    assertEquals(
        PaymentResult.Error(PaymentError.INVALID_DATA),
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
    assertEquals(PaymentResult.Error(PaymentError.NOT_AUTHENTICATED), repository.getRefund("order"))
    coVerify(exactly = 0) { stored.getRefund(any()) }
  }

  @Test
  fun sessionChangeDuringStorageReadDiscardsThePrivateRecord() = runTest {
    coEvery { stored.getRefund("order") } answers
        {
          uid = null
          PaymentResult.Success(saved)
        }
    assertEquals(PaymentResult.Error(PaymentError.NOT_AUTHENTICATED), repository.getRefund("order"))
  }

  @Test
  fun invalidIdsAndEndedSessionsNeverReachTheCallable() = runTest {
    assertEquals(
        PaymentResult.Error(PaymentError.INVALID_DATA),
        repository.getRefund("orders/order"),
    )
    uid = null
    assertEquals(PaymentResult.Error(PaymentError.NOT_AUTHENTICATED), repository.getRefund("order"))
    assertTrue(calls.isEmpty())
  }

  @Test
  fun repositoryCreatedWithoutAnAccountStaysBoundToThatMissingSession() = runTest {
    for (identity in listOf(null, "")) {
      uid = identity
      val signedOut = StripeRefundPaymentRepository(stored, { uid }) { _, _ -> error("No call") }
      assertEquals(
          PaymentResult.Error(PaymentError.NOT_AUTHENTICATED),
          signedOut.getRefund("order"),
      )
      uid = PaymentFixtures.order.requesterId
      assertEquals(
          PaymentResult.Error(PaymentError.NOT_AUTHENTICATED),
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
            Triple(
                FirebaseFunctionsException.Code.UNAUTHENTICATED,
                null,
                PaymentError.NOT_AUTHENTICATED,
            ),
            Triple(
                FirebaseFunctionsException.Code.PERMISSION_DENIED,
                null,
                PaymentError.PERMISSION_DENIED,
            ),
            Triple(FirebaseFunctionsException.Code.NOT_FOUND, null, PaymentError.NOT_FOUND),
            Triple(
                FirebaseFunctionsException.Code.INVALID_ARGUMENT,
                null,
                PaymentError.INVALID_DATA,
            ),
            Triple(FirebaseFunctionsException.Code.DATA_LOSS, null, PaymentError.INVALID_DATA),
            Triple(FirebaseFunctionsException.Code.UNAVAILABLE, null, PaymentError.UNKNOWN),
            Triple(FirebaseFunctionsException.Code.FAILED_PRECONDITION, null, PaymentError.UNKNOWN),
            Triple(
                FirebaseFunctionsException.Code.FAILED_PRECONDITION,
                "NOT_CAPTURED",
                PaymentError.NOT_CAPTURED,
            ),
            Triple(
                FirebaseFunctionsException.Code.FAILED_PRECONDITION,
                "INELIGIBLE",
                PaymentError.INELIGIBLE,
            ),
            Triple(
                FirebaseFunctionsException.Code.FAILED_PRECONDITION,
                "UNKNOWN",
                PaymentError.UNKNOWN,
            ),
        )
    for ((code, reason, error) in cases) {
      val failure = mockk<FirebaseFunctionsException>()
      every { failure.code } returns code
      every { failure.details } returns reason?.let { mapOf("reason" to it) }
      invoke = { throw failure }
      assertEquals(PaymentResult.Error(error), repository.getRefund("order"))
    }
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
