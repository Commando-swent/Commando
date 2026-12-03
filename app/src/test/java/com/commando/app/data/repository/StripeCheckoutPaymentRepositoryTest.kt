package com.commando.app.data.repository

// AI assistance: OpenAI Codex. Exercises the Firebase callable contract without Stripe credentials.
import com.commando.app.model.Payment
import com.commando.app.model.PaymentMethod
import com.commando.app.model.PaymentStatus
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.EventListener
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.google.firebase.functions.FirebaseFunctionsException.Code
import com.google.firebase.functions.HttpsCallableResult
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StripeCheckoutPaymentRepositoryTest {
  private var identity: String? = "requester"
  private var result: Map<String, Any?> = emptyMap()
  private var failure: Exception? = null
  private var payment: Payment? = null
  private val calls = mutableListOf<Pair<String, Any?>>()
  private val firestore = mockk<com.google.firebase.firestore.FirebaseFirestore>()
  private val stored =
      mockk<PaymentRepository> {
        coEvery { getPayment("order") } answers { PaymentResult.Success(payment) }
      }
  private val functions =
      mockk<FirebaseFunctions> {
        every { getHttpsCallable(any<String>()) } answers
            {
              val name = firstArg<String>()
              mockk {
                every { call(any()) } answers
                    {
                      calls += name to firstArg()
                      val reply = mockk<HttpsCallableResult> { every { getData() } returns result }
                      failure?.let { Tasks.forException(it) } ?: Tasks.forResult(reply)
                    }
              }
            }
      }
  private val repo = StripeCheckoutPaymentRepository({ identity }, stored, functions, firestore)

  private fun providerError(errorCode: Code, detail: Any? = null) =
      mockk<FirebaseFunctionsException> {
        every { code } returns errorCode
        every { details } returns detail
      }

  @Test
  fun sandboxOptionsAndCheckoutValidatePayloads() = runTest {
    result = mapOf("publishableKey" to "pk_test_fixture", "methods" to listOf("CARD"))
    assertEquals(
        PaymentResult.Success(StripeCheckoutOptions("pk_test_fixture", setOf(PaymentMethod.CARD))),
        repo.options(),
    )
    result = mapOf("publishableKey" to "pk_live_fixture", "methods" to listOf("CARD"))
    assertEquals(PaymentResult.Error(PaymentError.INVALID_DATA), repo.options())
    result = mapOf("status" to "PENDING", "clientSecret" to "pi_fixture_secret_value")
    assertEquals(
        "pi_fixture_secret_value",
        (repo.start("order", PaymentMethod.CARD) as PaymentResult.Success).data.clientSecret,
    )
    assertEquals(
        "startStripePayment" to mapOf("orderId" to "order", "method" to "CARD"),
        calls.last(),
    )
    result = mapOf("status" to "CONFIRMED", "clientSecret" to "pi_fixture_secret_value")
    assertEquals(
        PaymentResult.Error(PaymentError.INVALID_DATA),
        repo.start("order", PaymentMethod.CARD),
    )
    assertEquals(PaymentResult.Success(Unit), repo.cancelAttempt("order"))
  }

  @Test
  fun handoffMapsProviderOutcomesAndWaitReasons() = runTest {
    for ((status, expected) in
        mapOf(
            "CONFIRMED" to OrderResult.Success(Unit),
            "FAILED" to OrderResult.Error(OrderError.HandoffRefundFailed),
            "PENDING" to OrderResult.Error(OrderError.HandoffRefundPending),
        )) {
      result = mapOf("status" to status)
      assertEquals(expected, repo.prepareHandoff("order"))
    }
    for ((reason, error) in
        mapOf(
            "REPLACEMENT_PENDING" to OrderError.HandoffReplacementPending,
            "PAYMENT_UNCONFIRMED" to OrderError.PaymentNotConfirmed,
        )) {
      failure = providerError(Code.FAILED_PRECONDITION, mapOf("reason" to reason))
      assertEquals(OrderResult.Error(error), repo.prepareHandoff("order"))
    }
  }

  @Test
  fun participantReadsReconcileOnlyTrustedPendingPayments() = runTest {
    payment =
        Payment("order", "order", "requester", 1250, PaymentMethod.CARD, PaymentStatus.PENDING)
    assertEquals(PaymentResult.Success(null), repo.getPayment("order"))
    payment = payment!!.copy(provider = "stripe")
    assertEquals(PaymentResult.Success(payment), repo.getPayment("order"))
    assertEquals("getStripePaymentStatus" to mapOf("orderId" to "order"), calls.single())
    failure = providerError(Code.UNAVAILABLE)
    assertEquals(PaymentResult.Success(payment), repo.getPayment("order"))
    failure = providerError(Code.PERMISSION_DENIED)
    assertEquals(PaymentResult.Error(PaymentError.PERMISSION_DENIED), repo.getPayment("order"))
    identity = "different"
    assertEquals(PaymentResult.Error(PaymentError.NOT_AUTHENTICATED), repo.options())
    assertEquals(OrderResult.Error(OrderError.NotAuthenticated), repo.prepareHandoff("order"))
  }

  @Test
  fun watcherIgnoresCacheAndPendingWritesThenEmitsChangesAndUnregisters() = runTest {
    val listener = slot<EventListener<DocumentSnapshot>>()
    val registration = mockk<ListenerRegistration>(relaxed = true)
    every {
      firestore
          .collection("payments")
          .document("order")
          .addSnapshotListener(MetadataChanges.INCLUDE, capture(listener))
    } returns registration
    fun snapshot(status: String?, cached: Boolean = false, pending: Boolean = false) =
        mockk<DocumentSnapshot> {
          every { metadata.isFromCache } returns cached
          every { metadata.hasPendingWrites() } returns pending
          every { getString("status") } returns status
        }
    val change = async { repo.changes("order").first() }
    runCurrent()
    listener.captured.onEvent(null, null)
    listener.captured.onEvent(snapshot(null), null)
    listener.captured.onEvent(snapshot("CONFIRMED", cached = true), null)
    listener.captured.onEvent(snapshot("CONFIRMED", pending = true), null)
    listener.captured.onEvent(snapshot("PENDING"), null)
    assertEquals(Unit, change.await())
    verify(exactly = 1) { registration.remove() }
    val ended = async { repo.changes("order").toList() }
    runCurrent()
    identity = null
    listener.captured.onEvent(snapshot("CONFIRMED"), null)
    assertEquals(emptyList<Unit>(), ended.await())
    assertEquals(emptyList<Unit>(), repo.changes("invalid/path").toList())
  }

  @Test
  fun providerErrorsAndCancellationRemainDistinct() = runTest {
    for ((status, error) in
        mapOf(
            Code.NOT_FOUND to PaymentError.NOT_FOUND,
            Code.INVALID_ARGUMENT to PaymentError.INVALID_DATA,
            Code.FAILED_PRECONDITION to PaymentError.NOT_CAPTURED,
            Code.UNAUTHENTICATED to PaymentError.NOT_AUTHENTICATED,
        )) {
      failure = providerError(status)
      assertEquals(PaymentResult.Error(error), repo.options())
    }
    for ((status, error) in
        mapOf(
            Code.UNAUTHENTICATED to OrderError.NotAuthenticated,
            Code.PERMISSION_DENIED to OrderError.PermissionDenied,
            Code.UNAVAILABLE to OrderError.Unknown,
        )) {
      failure = providerError(status)
      assertEquals(OrderResult.Error(error), repo.prepareHandoff("order"))
    }
    assertEquals(OrderResult.Error(OrderError.InvalidData), repo.prepareHandoff("invalid/path"))
    assertEquals(
        PaymentResult.Error(PaymentError.INELIGIBLE),
        repo.processPayment("order", PaymentMethod.CARD),
    )
    failure = IllegalStateException("offline")
    assertEquals(OrderResult.Error(OrderError.Unknown), repo.prepareHandoff("order"))
    assertEquals(PaymentResult.Error(PaymentError.UNKNOWN), repo.options())
    failure = CancellationException("caller left")
    for (call in listOf<suspend () -> Any>({ repo.options() }, { repo.prepareHandoff("order") })) {
      try {
        call()
        fail("Cancellation must propagate")
      } catch (_: CancellationException) {
        assertEquals(true, failure is CancellationException)
      }
    }
  }

  @Test
  fun confirmedAndMissingRecordsReturnWithoutAnExtraCallable() = runTest {
    assertEquals(PaymentResult.Success(null), repo.getPayment("order"))
    payment =
        Payment(
            "order",
            "order",
            "requester",
            1250,
            PaymentMethod.CARD,
            PaymentStatus.CONFIRMED,
            "stripe",
        )
    assertEquals(PaymentResult.Success(payment), repo.getPayment("order"))
    assertEquals(emptyList<Pair<String, Any?>>(), calls)
    result = mapOf("status" to "CONFIRMED")
    assertNull((repo.start("order", PaymentMethod.CARD) as PaymentResult.Success).data.clientSecret)
    result = mapOf("publishableKey" to "pk_test_fixture")
    assertEquals(PaymentResult.Error(PaymentError.INVALID_DATA), repo.options())
  }
}
