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
  private var result: Any? = emptyMap<String, Any?>()
  private var beforeCall: () -> Unit = {}
  private var failure: Exception? = null
  private var payment: Payment? = null
  private var paymentError: PaymentError? = null
  private val calls = mutableListOf<Pair<String, Any?>>()
  private val firestore = mockk<com.google.firebase.firestore.FirebaseFirestore>()
  private val stored =
      mockk<PaymentRepository> {
        coEvery { getPayment("order") } answers
            {
              paymentError?.let { PaymentResult.Error(it) } ?: PaymentResult.Success(payment)
            }
        coEvery { getRefund("order") } returns PaymentResult.Success(null)
      }
  private val functions =
      mockk<FirebaseFunctions> {
        every { getHttpsCallable(any<String>()) } answers
            {
              val name = firstArg<String>()
              mockk {
                every { call(any()) } answers
                    {
                      beforeCall()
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
    identity = "requester"
    val failed = async { repo.changes("order").toList() }
    runCurrent()
    listener.captured.onEvent(null, mockk())
    assertEquals(emptyList<Unit>(), failed.await())
  }

  @Test
  fun providerErrorsAndCancellationRemainDistinct() = runTest {
    for ((status, error) in
        mapOf(
            Code.NOT_FOUND to PaymentError.NOT_FOUND,
            Code.INVALID_ARGUMENT to PaymentError.INVALID_DATA,
            Code.FAILED_PRECONDITION to PaymentError.INELIGIBLE,
            Code.UNAUTHENTICATED to PaymentError.NOT_AUTHENTICATED,
        )) {
      failure = providerError(status)
      assertEquals(PaymentResult.Error(error), repo.options())
    }
    for ((reason, error) in
        mapOf(
            "CHECKOUT_UNAVAILABLE" to PaymentError.CHECKOUT_UNAVAILABLE,
            "PAYMENT_METHOD_LIMIT" to PaymentError.PAYMENT_METHOD_LIMIT,
            "PAYOUT_SETUP_REQUIRED" to PaymentError.PAYOUT_SETUP_REQUIRED,
        )) {
      failure = providerError(Code.FAILED_PRECONDITION, mapOf("reason" to reason))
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
  fun providerDefaultsDenyHandoffAndCancellation() = runTest {
    val checkout =
        object : ProviderCheckout {
          override suspend fun options() = PaymentResult.Error(PaymentError.INELIGIBLE)

          override suspend fun start(orderId: String, method: PaymentMethod) =
              PaymentResult.Error(PaymentError.INELIGIBLE)
        }
    assertEquals(
        OrderResult.Error(OrderError.PaymentNotConfirmed),
        checkout.prepareHandoff("order"),
    )
    assertEquals(PaymentResult.Error(PaymentError.INELIGIBLE), checkout.cancelAttempt("order"))
    assertEquals(emptyList<Unit>(), checkout.changes("order").toList())
  }

  @Test
  fun malformedCallableRepliesNeverYieldAnActionableSecret() = runTest {
    for (invalid in listOf(null, "unexpected", mapOf("methods" to listOf("CARD")))) {
      result = invalid
      assertEquals(PaymentResult.Error(PaymentError.INVALID_DATA), repo.options())
    }
    for (secret in listOf(42, "wrong_secret_format", "pi_missing_separator")) {
      result = mapOf("status" to "PENDING", "clientSecret" to secret)
      assertEquals(
          PaymentResult.Error(PaymentError.INVALID_DATA),
          repo.start("order", PaymentMethod.CARD),
      )
    }
    result = mapOf("status" to "unknown")
    assertEquals(
        PaymentResult.Error(PaymentError.INVALID_DATA),
        repo.start("order", PaymentMethod.CARD),
    )
  }

  @Test
  fun signedOutOrChangedSessionsCannotUseProviderResponses() = runTest {
    identity = null
    val signedOut = StripeCheckoutPaymentRepository({ identity }, stored, functions, firestore)
    assertEquals(PaymentResult.Error(PaymentError.NOT_AUTHENTICATED), signedOut.options())
    assertEquals(emptyList<Unit>(), signedOut.changes("order").toList())
    identity = "requester"
    beforeCall = { identity = "another-user" }
    result = mapOf("status" to "CONFIRMED")
    assertEquals(OrderResult.Error(OrderError.NotAuthenticated), repo.prepareHandoff("order"))
    identity = "requester"
    result = mapOf("publishableKey" to "pk_test_fixture", "methods" to listOf("CARD"))
    assertEquals(PaymentResult.Error(PaymentError.NOT_AUTHENTICATED), repo.options())
  }

  @Test
  fun paymentReadErrorsPropagateAndRefundReadsKeepTheirRepository() = runTest {
    paymentError = PaymentError.PERMISSION_DENIED
    assertEquals(PaymentResult.Error(PaymentError.PERMISSION_DENIED), repo.getPayment("order"))
    assertEquals(PaymentResult.Success(null), repo.getRefund("order"))
    assertEquals(emptyList<Pair<String, Any?>>(), calls)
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
    payment = payment!!.copy(provider = null)
    assertEquals(PaymentResult.Success(payment), repo.getPayment("order"))
    assertEquals(emptyList<Pair<String, Any?>>(), calls)
    result = mapOf("status" to "CONFIRMED")
    assertNull((repo.start("order", PaymentMethod.CARD) as PaymentResult.Success).data.clientSecret)
    result = mapOf("publishableKey" to "pk_test_fixture")
    assertEquals(PaymentResult.Error(PaymentError.INVALID_DATA), repo.options())
  }
}
