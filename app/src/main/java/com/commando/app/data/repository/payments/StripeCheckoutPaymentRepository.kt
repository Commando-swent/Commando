package com.commando.app.data.repository.payments

// AI assistance: OpenAI Codex. Trusted Stripe sandbox checkout.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.Payment
import com.commando.app.model.PaymentMethod
import com.commando.app.model.PaymentStatus
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

/** Provider operations used by requester checkout, separate from participant payment reads. */
internal interface ProviderCheckout {
  suspend fun options(): PaymentResult<StripeCheckoutOptions>

  suspend fun start(orderId: String, method: PaymentMethod): PaymentResult<StripeCheckoutAttempt>

  suspend fun prepareHandoff(orderId: String): OrderResult<Unit> =
      RepositoryResult.Error(OrderError.PaymentNotConfirmed)

  fun changes(orderId: String): Flow<Unit> = emptyFlow()

  suspend fun cancelAttempt(orderId: String): PaymentResult<Unit> =
      RepositoryResult.Error(PaymentError.INELIGIBLE)
}

/** The sandbox account's publishable key and methods enabled by its backend. */
internal data class StripeCheckoutOptions(
    val publishableKey: String,
    val methods: Set<PaymentMethod>,
)

/** An actionable existing intent, or a status-only result when it no longer needs input. */
internal class StripeCheckoutAttempt(val clientSecret: String?)

/**
 * Uses the authenticated callable for Stripe operations and Firestore for the shared read model.
 */
internal class StripeCheckoutPaymentRepository(
    private val currentUserId: () -> String?,
    private val stored: PaymentRepository = StripeRefundPaymentRepository(currentUserId),
    private val functions: FirebaseFunctions = FirebaseFunctions.getInstance("europe-west6"),
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
) : PaymentRepository by stored, ProviderCheckout {
  private val initialUser = currentUserId()

  override suspend fun options(): PaymentResult<StripeCheckoutOptions> = guarded {
    val response = call("getStripeCheckoutOptions")
    val key = response["publishableKey"] as? String
    requirePayment(key?.startsWith("pk_test_") == true)
    val methods = response["methods"] as? List<*> ?: throw PaymentFailure(PaymentError.INVALID_DATA)
    StripeCheckoutOptions(
        requireNotNull(key),
        PaymentMethod.entries.filter { it.name in methods }.toSet(),
    )
  }

  override suspend fun start(
      orderId: String,
      method: PaymentMethod,
  ): PaymentResult<StripeCheckoutAttempt> = guarded {
    requirePayment(orderId.isDocumentId())
    val result = call("startStripePayment", mapOf("orderId" to orderId, "method" to method.name))
    requirePayment(PaymentStatus.entries.any { it.name == result["status"] })
    val secret = result["clientSecret"]
    requirePayment(
        secret == null ||
            (secret is String &&
                secret.startsWith("pi_") &&
                "_secret_" in secret &&
                result["status"] == PaymentStatus.PENDING.name)
    )
    StripeCheckoutAttempt(secret as? String)
  }

  override suspend fun cancelAttempt(orderId: String): PaymentResult<Unit> = guarded {
    requirePayment(orderId.isDocumentId())
    call("cancelStripePayment", mapOf("orderId" to orderId))
    Unit
  }

  override fun changes(orderId: String): Flow<Unit> = callbackFlow {
    if (!orderId.isDocumentId() || !sessionValid()) {
      close()
      return@callbackFlow
    }
    val registration =
        firestore.collection("payments").document(orderId).addSnapshotListener(
            com.google.firebase.firestore.MetadataChanges.INCLUDE
        ) { snapshot, failure ->
          if (failure != null || !sessionValid()) close()
          else if (
              snapshot != null &&
                  !snapshot.metadata.isFromCache &&
                  !snapshot.metadata.hasPendingWrites()
          ) {
            trySend(snapshot.getString("status"))
          }
        }
    awaitClose { registration.remove() }
  }
      .distinctUntilChanged()
      .drop(1)
      .map {}

  override suspend fun prepareHandoff(orderId: String): OrderResult<Unit> {
    if (!orderId.isDocumentId()) return RepositoryResult.Error(OrderError.InvalidData)
    if (!sessionValid()) return RepositoryResult.Error(OrderError.NotAuthenticated)
    val result =
        try {
          when (call("prepareStripeHandoff", mapOf("orderId" to orderId))["status"]) {
            "CONFIRMED" -> RepositoryResult.Success(Unit)
            "FAILED" -> RepositoryResult.Error(OrderError.HandoffRefundFailed)
            else -> RepositoryResult.Error(OrderError.HandoffRefundPending)
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (failure: FirebaseFunctionsException) {
          RepositoryResult.Error(
              when ((failure.details as? Map<*, *>)?.get("reason")) {
                "REPLACEMENT_PENDING" -> OrderError.HandoffReplacementPending
                "PAYMENT_UNCONFIRMED" -> OrderError.PaymentNotConfirmed
                else ->
                    when (failure.code) {
                      FirebaseFunctionsException.Code.UNAUTHENTICATED -> OrderError.NotAuthenticated
                      FirebaseFunctionsException.Code.PERMISSION_DENIED ->
                          OrderError.PermissionDenied
                      else -> OrderError.Unknown
                    }
              }
          )
        } catch (_: Exception) {
          RepositoryResult.Error(OrderError.Unknown)
        }
    return if (sessionValid()) result else RepositoryResult.Error(OrderError.NotAuthenticated)
  }

  override suspend fun processPayment(
      orderId: String,
      method: PaymentMethod,
  ): PaymentResult<Payment> = RepositoryResult.Error(PaymentError.INELIGIBLE)

  override suspend fun getPayment(orderId: String): PaymentResult<Payment?> {
    val result = stored.getPayment(orderId)
    val paid = (result as? RepositoryResult.Success)?.data
    if (paid == null) return result
    if (paid.provider != "stripe") {
      return if (paid.status == PaymentStatus.CONFIRMED) result else RepositoryResult.Success(null)
    }
    if (paid.status !in unresolvedStatuses) return result
    return when (
        val reconciled = guarded { call("getStripePaymentStatus", mapOf("orderId" to orderId)) }
    ) {
      is RepositoryResult.Success -> stored.getPayment(orderId)
      is RepositoryResult.Error ->
          if (reconciled.error == PaymentError.UNKNOWN) result else reconciled
    }
  }

  private suspend fun call(name: String, data: Map<String, String> = emptyMap()): Map<*, *> =
      functions.getHttpsCallable(name).call(data).await().getData() as? Map<*, *>
          ?: throw PaymentFailure(PaymentError.INVALID_DATA)

  private fun sessionValid() = initialUser != null && currentUserId() == initialUser

  private suspend fun <T> guarded(action: suspend () -> T): PaymentResult<T> =
      try {
        requirePayment(sessionValid(), PaymentError.NOT_AUTHENTICATED)
        val result = action()
        requirePayment(sessionValid(), PaymentError.NOT_AUTHENTICATED)
        RepositoryResult.Success(result)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failure: Exception) {
        RepositoryResult.Error(
            if (!sessionValid()) PaymentError.NOT_AUTHENTICATED
            else
                when (failure) {
                  is PaymentFailure -> failure.error
                  is FirebaseFunctionsException ->
                      when (failure.code) {
                        FirebaseFunctionsException.Code.UNAUTHENTICATED ->
                            PaymentError.NOT_AUTHENTICATED
                        FirebaseFunctionsException.Code.PERMISSION_DENIED ->
                            PaymentError.PERMISSION_DENIED
                        FirebaseFunctionsException.Code.NOT_FOUND -> PaymentError.NOT_FOUND
                        FirebaseFunctionsException.Code.INVALID_ARGUMENT ->
                            PaymentError.INVALID_DATA
                        FirebaseFunctionsException.Code.FAILED_PRECONDITION ->
                            when ((failure.details as? Map<*, *>)?.get("reason")) {
                              "CHECKOUT_UNAVAILABLE" -> PaymentError.CHECKOUT_UNAVAILABLE
                              "PAYMENT_METHOD_LIMIT" -> PaymentError.PAYMENT_METHOD_LIMIT
                              "PAYOUT_SETUP_REQUIRED" -> PaymentError.PAYOUT_SETUP_REQUIRED
                              "PAYMENT_DEADLINE_PASSED" -> PaymentError.PAYMENT_DEADLINE_PASSED
                              else -> PaymentError.INELIGIBLE
                            }
                        else -> PaymentError.UNKNOWN
                      }
                  else -> PaymentError.UNKNOWN
                },
        )
      }

  private companion object {
    val unresolvedStatuses = setOf(PaymentStatus.PENDING, PaymentStatus.UNCERTAIN)
  }
}
