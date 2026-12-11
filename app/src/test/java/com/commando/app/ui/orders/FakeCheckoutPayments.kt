package com.commando.app.ui.orders

// AI assistance: Claude Code (#419).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.payments.FakePaymentRepository
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.PaymentResult
import com.commando.app.model.*
import kotlinx.coroutines.CompletableDeferred

/**
 * Checkout test double: reads, refunds and validation come from the shared [FakePaymentRepository].
 * Like `TransactionalPaymentRepository`, `processPayment` returns any stored payment that is not
 * FAILED unchanged; otherwise it stores the [outcome] before waiting on [gate], so an attempt can
 * be persisted while its caller is still waiting. [loseReply] then throws after storing, as a lost
 * acknowledgement would.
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
  var loseReply = false
  val calls = mutableListOf<PaymentMethod>()
  var payment = initial
    private set

  private var shared = rebuild()

  private fun rebuild(): PaymentRepository =
      FakePaymentRepository(
          currentUserId,
          listOf(order),
          mapOf(order.tripId to tripOwner),
          listOfNotNull(payment),
      )

  fun stored(method: PaymentMethod, status: PaymentStatus): PaymentResult<Payment> =
      RepositoryResult.Success(
          Payment(order.id, order.id, order.requesterId, order.totalCents, method, status)
      )

  override suspend fun processPayment(
      orderId: String,
      method: PaymentMethod,
  ): PaymentResult<Payment> {
    calls += method
    payment
        ?.takeIf { it.status != PaymentStatus.FAILED }
        ?.let {
          return RepositoryResult.Success(it)
        }
    val result = outcome(method)
    if (result is RepositoryResult.Success) {
      payment = result.data
      shared = rebuild()
      check(!loseReply) { "reply lost after the payment was stored" }
    }
    gate?.await()
    return result
  }

  override suspend fun getPayment(orderId: String): PaymentResult<Payment?> {
    readFailure?.let { throw it }
    return shared.getPayment(orderId)
  }

  override suspend fun getRefund(orderId: String) = shared.getRefund(orderId)

  override suspend fun refundForCancellation(orderId: String) =
      shared.refundForCancellation(orderId)
}
