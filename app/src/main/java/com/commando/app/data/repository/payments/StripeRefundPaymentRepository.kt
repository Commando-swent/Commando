package com.commando.app.data.repository.payments

// AI assistance: OpenAI Codex. Trusted refunds reuse the existing payment repository and models.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.model.Refund
import com.commando.app.model.RefundStatus
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await

/** Reconciles Stripe first, then reads authorized server records; never simulates a refund. */
class StripeRefundPaymentRepository
internal constructor(
    private val stored: PaymentRepository,
    private val currentUserId: () -> String?,
    private val call: StripeRefundCall,
) : PaymentRepository by stored {
  constructor(
      currentUserId: () -> String?
  ) : this(PaymentRepositoryFirestore(currentUserId), currentUserId, FirebaseStripeRefundCall())

  private val initialUserId = currentUserId()
  private var refundServiceAvailable = true
  override val supportsRefundRequests: Boolean
    get() = refundServiceAvailable

  override suspend fun getRefund(orderId: String): PaymentResult<Refund?> =
      guarded(orderId) {
        val status =
            try {
              call("getStripeRefundStatus", orderId).also { refundServiceAvailable = true }
            } catch (failure: FirebaseFunctionsException) {
              if (
                  failure.code != FirebaseFunctionsException.Code.NOT_FOUND &&
                      failure.code != FirebaseFunctionsException.Code.UNAVAILABLE
              )
                  throw failure
              // Keep authorized server reads available during rollout; never synthesize
              // confirmation.
              refundServiceAvailable = false
              null
            }
        readRefund(orderId, status)
      }

  override suspend fun refundForCancellation(orderId: String): PaymentResult<Refund> =
      guarded(orderId) {
        requirePayment(refundServiceAvailable, PaymentError.INELIGIBLE)
        val status = call("startStripeRefund", orderId)
        requirePayment(status != null)
        when (val result = readRefund(orderId, status)) {
          is RepositoryResult.Error -> result
          is RepositoryResult.Success -> {
            val refund = result.data ?: throw PaymentFailure(PaymentError.INVALID_DATA)
            RepositoryResult.Success(refund)
          }
        }
      }

  private suspend fun readRefund(orderId: String, status: RefundStatus?): PaymentResult<Refund?> {
    currentCoroutineContext().ensureActive()
    requireSession()
    return stored.getRefund(orderId).also { result ->
      if (result is RepositoryResult.Success) {
        requirePayment(status == null || result.data != null)
        requirePayment(status != RefundStatus.CONFIRMED || result.data?.status == status)
      }
    }
  }

  private fun requireSession() {
    requirePayment(
        !initialUserId.isNullOrBlank() && currentUserId() == initialUserId,
        PaymentError.NOT_AUTHENTICATED,
    )
  }

  private suspend fun <T> guarded(
      orderId: String,
      action: suspend () -> PaymentResult<T>,
  ): PaymentResult<T> =
      try {
        currentCoroutineContext().ensureActive()
        requireSession()
        requirePayment(orderId.isDocumentId())
        action().also {
          currentCoroutineContext().ensureActive()
          requireSession()
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        val error =
            if (initialUserId.isNullOrBlank() || currentUserId() != initialUserId)
                PaymentError.NOT_AUTHENTICATED
            else failure.refundError()
        RepositoryResult.Error(error)
      }
}

/** Small callable seam; only the stored order ID crosses the provider boundary. */
internal fun interface StripeRefundCall {
  suspend operator fun invoke(name: String, orderId: String): RefundStatus?
}

/** Uses Firebase's authenticated callable protocol; provider credentials stay on the server. */
internal class FirebaseStripeRefundCall(
    private val functions: FirebaseFunctions = FirebaseFunctions.getInstance("europe-west6"),
) : StripeRefundCall {
  override suspend fun invoke(name: String, orderId: String): RefundStatus? {
    val data = functions.getHttpsCallable(name).call(mapOf("orderId" to orderId)).await().getData()
    val fields = data as? Map<*, *> ?: throw PaymentFailure(PaymentError.INVALID_DATA)
    requirePayment(fields.containsKey("status"))
    val status = fields["status"] ?: return null
    return RefundStatus.entries.firstOrNull { it.name == status }
        ?: throw PaymentFailure(PaymentError.INVALID_DATA)
  }
}

private fun Exception.refundError(): PaymentError =
    when (this) {
      is PaymentFailure -> error
      is FirebaseFunctionsException ->
          when (code) {
            FirebaseFunctionsException.Code.UNAUTHENTICATED -> PaymentError.NOT_AUTHENTICATED
            FirebaseFunctionsException.Code.PERMISSION_DENIED -> PaymentError.PERMISSION_DENIED
            FirebaseFunctionsException.Code.NOT_FOUND -> PaymentError.NOT_FOUND
            FirebaseFunctionsException.Code.INVALID_ARGUMENT,
            FirebaseFunctionsException.Code.DATA_LOSS -> PaymentError.INVALID_DATA
            FirebaseFunctionsException.Code.FAILED_PRECONDITION ->
                when ((details as? Map<*, *>)?.get("reason")) {
                  "NOT_CAPTURED" -> PaymentError.NOT_CAPTURED
                  "INELIGIBLE" -> PaymentError.INELIGIBLE
                  else -> PaymentError.UNKNOWN
                }
            else -> PaymentError.UNKNOWN
          }
      else -> PaymentError.UNKNOWN
    }
