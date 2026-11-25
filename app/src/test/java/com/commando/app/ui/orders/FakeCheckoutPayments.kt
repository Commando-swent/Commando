package com.commando.app.ui.orders

// AI assistance: Claude Code (#419).
import com.commando.app.data.repository.FakePaymentRepository
import com.commando.app.data.repository.PaymentRepository
import com.commando.app.data.repository.PaymentResult
import com.commando.app.model.*
import kotlinx.coroutines.CompletableDeferred

/**
 * Checkout test double: reads, refunds and validation come from the shared [FakePaymentRepository];
 * `processPayment` records calls, may be [gate]d, and stores the [outcome] so later reads observe
 * it, letting tests force pending, failed and uncertain results. Like #418, a stored CONFIRMED
 * payment is never reprocessed.
 */
internal class FakeCheckoutPayments(
    private val order: Order,
    private val tripOwner: String,
    private val currentUserId: () -> String?,
    initial: Payment? = null,
) : PaymentRepository {
  var outcome: (PaymentMethod) -> PaymentResult<Payment> = { stored(it, PaymentStatus.CONFIRMED) }
  var gate: CompletableDeferred<Unit>? = null
  var readFailure: Exception? = null
  val calls = mutableListOf<PaymentMethod>()
  private var payment = initial
  private var shared = rebuild()

  private fun rebuild(): PaymentRepository =
      FakePaymentRepository(
          currentUserId,
          listOf(order),
          mapOf(order.tripId to tripOwner),
          listOfNotNull(payment),
      )

  fun stored(method: PaymentMethod, status: PaymentStatus): PaymentResult<Payment> =
      PaymentResult.Success(
          Payment(order.id, order.id, order.requesterId, order.totalCents, method, status)
      )

  override suspend fun processPayment(
      orderId: String,
      method: PaymentMethod,
  ): PaymentResult<Payment> {
    calls += method
    gate?.await()
    payment
        ?.takeIf { it.status == PaymentStatus.CONFIRMED }
        ?.let {
          return PaymentResult.Success(it)
        }
    return outcome(method).also {
      if (it is PaymentResult.Success) {
        payment = it.data
        shared = rebuild()
      }
    }
  }

  override suspend fun getPayment(orderId: String): PaymentResult<Payment?> {
    readFailure?.let { throw it }
    return shared.getPayment(orderId)
  }

  override suspend fun getRefund(orderId: String) = shared.getRefund(orderId)

  override suspend fun refundForCancellation(orderId: String) =
      shared.refundForCancellation(orderId)
}
