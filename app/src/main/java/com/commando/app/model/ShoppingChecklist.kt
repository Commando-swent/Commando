package com.commando.app.model

// AI assistance: Claude Code; OpenAI Codex (#593 paid, store-grouped checklist).
import java.time.Instant

val SHOPPING_ELIGIBLE_STATUSES: Set<OrderStatus> = setOf(OrderStatus.ACCEPTED)

/** Purchase progress for one immutable `(orderId, productId)` line. */
data class ShoppingChecklistLine(
    val orderId: String,
    val quantity: Int,
    val purchased: Boolean = false,
    val version: Long = 0,
)

/** Provider-confirmed order plus its authoritative replacement outcomes. */
data class PaidShoppingOrder(
    val order: Order,
    val payment: Payment,
    val replacements: Map<String, ReplacementProposal> = emptyMap(),
)

/** One checkable product or accepted replacement inside a store section. */
data class ShoppingChecklistItem(
    val key: String,
    val storeId: String,
    val productId: String,
    val name: String,
    val unitPriceCents: Int,
    val requiredQuantity: Long,
    val purchasedQuantity: Long,
    val lines: List<ShoppingChecklistLine>,
) {
  val purchased: Boolean
    get() = purchasedQuantity == requiredQuantity
}

/** Store-grouped rows and the authoritative total of their paid orders. */
data class ShoppingChecklist(
    val items: List<ShoppingChecklistItem>,
    val totalAmountCents: Long,
)

/** Builds rows only from provider-confirmed Stripe orders; simulated payments never contribute. */
fun buildShoppingChecklist(
    tripId: String,
    paidOrders: List<PaidShoppingOrder>,
    progress: Map<String, Map<String, ShoppingChecklistLine>>,
    now: Instant,
): ShoppingChecklist {
  val eligible = paidOrders.filter {
    it.order.tripId == tripId &&
        it.order.status in SHOPPING_ELIGIBLE_STATUSES &&
        it.payment.orderId == it.order.id &&
        it.payment.requesterId == it.order.requesterId &&
        it.payment.provider == "stripe" &&
        it.payment.status == PaymentStatus.CONFIRMED
  }
  val rows =
      eligible
          .sortedWith(compareBy<PaidShoppingOrder> { it.order.createdAt }.thenBy { it.order.id })
          .flatMap { paid ->
            paid.order.items.mapNotNull { item ->
              val replacement = paid.replacements[item.productId]
              val effective =
                  when (replacement?.statusAt(now)) {
                    null -> item.name to item.unitPriceCents
                    ReplacementStatus.ACCEPTED -> replacement.name to replacement.unitPriceCents
                    ReplacementStatus.PENDING,
                    ReplacementStatus.DECLINED,
                    ReplacementStatus.EXPIRED -> null
                  } ?: return@mapNotNull null
              val stored =
                  progress[item.productId].orEmpty()[lineIdentity(paid.order.id, item.productId)]
              EffectiveLine(
                  paid.order.id,
                  item,
                  effective.first,
                  effective.second,
                  stored?.copy(quantity = item.quantity)
                      ?: ShoppingChecklistLine(paid.order.id, item.quantity),
              )
            }
          }
          .groupBy { Triple(it.item.productId, it.name, it.unitPriceCents) }
          .map { (identity, lines) ->
            val orderedLines = lines.sortedBy { it.orderId }
            ShoppingChecklistItem(
                key = listOf(identity.first, identity.second, identity.third).joinToString("|"),
                storeId = identity.first.substringBefore(':'),
                productId = identity.first,
                name = identity.second,
                unitPriceCents = identity.third,
                requiredQuantity = orderedLines.sumOf { it.item.quantity.toLong() },
                purchasedQuantity =
                    orderedLines
                        .filter { it.progress.purchased }
                        .sumOf { it.item.quantity.toLong() },
                lines = orderedLines.map { it.progress },
            )
          }
          .sortedWith(
              compareBy<ShoppingChecklistItem> { it.storeId }
                  .thenBy { it.name.lowercase() }
                  .thenBy { it.key }
          )
  return ShoppingChecklist(
      rows,
      eligible
          .distinctBy { it.order.id }
          .sumOf { it.payment.finalAmountCents ?: it.payment.amountCents },
  )
}

private data class EffectiveLine(
    val orderId: String,
    val item: OrderItem,
    val name: String,
    val unitPriceCents: Int,
    val progress: ShoppingChecklistLine,
)

/**
 * Hash input shared with the trusted callable; the digest is used only at persistence boundaries.
 */
fun lineIdentity(orderId: String, productId: String): String = "$orderId/$productId"
