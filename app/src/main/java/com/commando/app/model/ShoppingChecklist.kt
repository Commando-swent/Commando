package com.commando.app.model

// AI assistance: Claude Code; OpenAI Codex (#593 paid, store-grouped checklist).
import java.time.Instant

/** Order statuses whose products the trip owner still has to buy. */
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

/**
 * One checkable product or accepted replacement inside a store section: the paid lines of the same
 * product, name and unit price, so an accepted replacement gets its own row.
 *
 * @property key stable row identity, also used for pending offline changes.
 * @property storeId the store of [productId], its prefix before `:`.
 * @property requiredQuantity sum of the quantities of its [lines].
 * @property purchasedQuantity sum of the quantities of its purchased [lines].
 * @property lines one per order, each with its own progress and server version.
 */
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
  /**
   * True when every line is purchased. A line paid after the row was ticked unchecks it while the
   * others keep their progress; the row has one checkbox, so ticking it buys all lines and
   * unticking it unbuys all of them.
   */
  val purchased: Boolean
    get() = purchasedQuantity == requiredQuantity
}

/** Store-grouped rows and the authoritative total of their paid orders. */
data class ShoppingChecklist(
    val items: List<ShoppingChecklistItem>,
    val totalAmountCents: Long,
)

/**
 * Builds the checklist of [tripId] from its ACCEPTED, Stripe-confirmed [paidOrders]; simulated
 * payments never contribute. A line with a pending, declined or expired replacement is left out; an
 * accepted one is shown under the replacement's name and price. [progress] maps a product ID to its
 * stored lines by [lineIdentity]. Rows are sorted by store, then name; the total uses each order's
 * final amount once settled.
 */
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
