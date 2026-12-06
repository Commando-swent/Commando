package com.commando.app.data.repository.payments

import com.commando.app.model.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Mutex-serialized fixture backend; simulations are pure. No Firebase security guarantees. */
class FakePaymentRepository(
    currentUserId: () -> String?,
    initialOrders: List<Order>,
    tripOwners: Map<String, String>,
    initialPayments: List<Payment> = emptyList(),
    initialRefunds: List<Refund> = emptyList(),
    simulatePayment: (Payment) -> PaymentStatus = { PaymentStatus.CONFIRMED },
    simulateRefund: (Refund) -> RefundStatus = { RefundStatus.CONFIRMED },
) :
    PaymentRepository by TransactionalPaymentRepository(
        FakePaymentDataSource(initialOrders, tripOwners, initialPayments, initialRefunds),
        currentUserId,
        simulatePayment,
        simulateRefund,
    ) {
  // AI assistance: OpenAI Codex. Deterministic fixtures may exercise refund commands.
  override val supportsRefundRequests: Boolean = true
}

/** Commits only after the complete callback, so exceptions and ended sessions roll back writes. */
internal class FakePaymentDataSource(
    orders: List<Order>,
    owners: Map<String, String>,
    payments: List<Payment>,
    refunds: List<Refund> = emptyList(),
) : PaymentDataSource {
  private val orders = orders.map { it.copy(items = it.items.toList()) }.associateBy(Order::id)
  private val owners = owners.toMap()
  private val payments = payments.associateBy(Payment::orderId).toMutableMap()
  private val refunds = refunds.associateBy(Refund::orderId).toMutableMap()
  private val mutex = Mutex()

  override suspend fun <T> transaction(action: (PaymentTransaction) -> T): T = mutex.withLock {
    val pendingPayments = mutableMapOf<String, Payment>()
    val pendingRefunds = mutableMapOf<String, Refund>()
    val result =
        action(
            object : PaymentTransaction {
              override fun read(orderId: String): PaymentContext {
                val order = orders[orderId]
                return PaymentContext(
                    order,
                    owners[order?.tripId],
                    payments[orderId],
                    refunds[orderId],
                )
              }

              override fun save(payment: Payment) {
                pendingPayments[payment.orderId] = payment
              }

              override fun save(refund: Refund) {
                pendingRefunds[refund.orderId] = refund
              }
            }
        )
    payments.putAll(pendingPayments)
    refunds.putAll(pendingRefunds)
    result
  }
}
