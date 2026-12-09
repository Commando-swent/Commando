package com.commando.app.model

/** Checkout methods; payment credentials are handled by the provider. */
enum class PaymentMethod {
  TWINT,
  CARD,
}

/** Confirmation is distinct from an unresolved payment response. */
enum class PaymentStatus {
  PENDING,
  CONFIRMED,
  FAILED,
  UNCERTAIN,
}

/** Payment id/orderId equal order.id; captured CHF total includes commission and is immutable. */
data class Payment(
    val id: String,
    val orderId: String,
    val requesterId: String,
    val amountCents: Long,
    val method: PaymentMethod,
    val status: PaymentStatus,
    val provider: String? = null,
    val finalAmountCents: Long? = null,
    val settlement: FinalSettlement? = null,
)

/** Authoritative final amount and confirmed refunded cents; an unresolved status is not success. */
data class FinalSettlement(
    val finalAmountCents: Long,
    val refundedCents: Long,
    val status: RefundStatus,
)

/** Same order, requester and stored total, including commission; status is checked separately. */
internal fun Payment.matchesOrder(order: Order): Boolean =
    id == order.id &&
        orderId == order.id &&
        requesterId == order.requesterId &&
        amountCents > 0 &&
        amountCents == order.totalCents

/**
 * Payment policy for ACCEPTED → READY_FOR_HANDOFF (#420), mirrored by `handoffPaymentConfirmed` in
 * firestore.rules. Any provider counts; #486 may restrict it to provider-confirmed payments.
 */
internal fun Payment?.authorizesHandoff(order: Order): Boolean =
    this != null && status == PaymentStatus.CONFIRMED && matchesOrder(order)

/** Only CONFIRMED authorizes final cancellation of a paid order. */
enum class RefundStatus {
  PENDING,
  CONFIRMED,
  FAILED,
  UNCERTAIN,
}

/** Immutable refund identity and amount; retries change the outcome of the same operation. */
data class Refund(
    val operationId: String,
    val orderId: String,
    val paymentId: String,
    val requesterId: String,
    val requestedBy: String,
    val amountCents: Long,
    val status: RefundStatus,
)
