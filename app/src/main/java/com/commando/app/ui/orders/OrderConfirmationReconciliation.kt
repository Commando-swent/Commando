package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Reconcile delayed confirmations without relying on arrival order.
import com.commando.app.model.Order
import com.commando.app.model.OrderStatus

// Transitive predecessors in the existing persisted lifecycle; terminal decisions are incomparable.
private val confirmationPredecessors =
    mapOf(
        OrderStatus.PENDING to emptySet(),
        OrderStatus.ACCEPTED to setOf(OrderStatus.PENDING),
        OrderStatus.REJECTED to setOf(OrderStatus.PENDING),
        OrderStatus.READY_FOR_HANDOFF to setOf(OrderStatus.PENDING, OrderStatus.ACCEPTED),
        OrderStatus.CANCELLED to setOf(OrderStatus.PENDING, OrderStatus.ACCEPTED),
        OrderStatus.DELIVERED to
            setOf(OrderStatus.PENDING, OrderStatus.ACCEPTED, OrderStatus.READY_FOR_HANDOFF),
    )

/** Read-only display reconciliation. Ambiguous evidence never enables a mutation. */
internal fun reconcileOrderConfirmations(
    current: OrderDetailsUiState.Content,
    observed: OrderDetailsUiState.Content,
): OrderDetailsUiState.Content {
  if (current.order.confirmationIdentity() != observed.order.confirmationIdentity())
      return current.copy(live = false)
  return when {
    !current.live -> observed
    current.order == observed.order -> observed
    current.order.precedesConfirmation(observed.order) -> observed
    observed.order.precedesConfirmation(current.order) -> current
    else -> current.copy(live = false)
  }
}

private fun Order.confirmationIdentity() = listOf(id, tripId, requesterId, createdAt)

private fun Order.precedesConfirmation(other: Order): Boolean {
  if (revision > other.revision) return false
  if (status == other.status) return status == OrderStatus.PENDING && revision < other.revision
  return status in confirmationPredecessors.getValue(other.status)
}
