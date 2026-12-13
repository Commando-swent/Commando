package com.commando.app.model

// AI assistance: Claude Code; OpenAI Codex (#593 paid, store-grouped checklist);
// Claude Code (proposed replacements kept on their row and confirmed skips, #655).
// AI assistance: OpenAI Codex (package-size grouping, #677).
import java.time.Instant

/** Order statuses whose products the trip owner still has to buy. */
val SHOPPING_ELIGIBLE_STATUSES: Set<OrderStatus> = setOf(OrderStatus.ACCEPTED)

/**
 * Purchase progress for one immutable `(orderId, productId)` line; [updatedAt] is the server time
 * of its last save, null when it was never saved.
 */
data class ShoppingChecklistLine(
    val orderId: String,
    val quantity: Int,
    val purchased: Boolean = false,
    val version: Long = 0,
    val updatedAt: Instant? = null,
)

/**
 * Provider-confirmed order plus its authoritative replacement outcomes, and the product IDs of its
 * "Skip it" items the Commando confirmed not buying ([skipped]).
 */
data class PaidShoppingOrder(
    val order: Order,
    val payment: Payment,
    val replacements: Map<String, ReplacementProposal> = emptyMap(),
    val skipped: Set<String> = emptySet(),
)

/** A paid "Skip it" line the Commando confirmed not buying: [quantity] units in order [orderId]. */
data class ShoppingChecklistSkip(val orderId: String, val quantity: Int)

/**
 * A paid line the Commando proposed to replace and must not buy as ordered: [proposal] is pending,
 * declined or expired ([status], at the time the checklist was built) for [quantity] units of the
 * row's product in order [orderId].
 */
data class ShoppingChecklistProposal(
    val orderId: String,
    val quantity: Int,
    val proposal: ReplacementProposal,
    val status: ReplacementStatus,
)

/**
 * One checkable product or accepted replacement inside a store section: the paid lines of the same
 * product, name, unit price and package size. An accepted replacement has its own product label.
 *
 * @property key stable row identity, also used for pending offline changes.
 * @property storeId the store of [productId], its prefix before `:`.
 * @property requiredQuantity sum of the quantities of its [lines].
 * @property purchasedQuantity sum of the quantities of its purchased [lines].
 * @property lines one per order, each with its own progress and server version.
 * @property proposals lines of the same product with a pending, declined or expired replacement;
 *   they are not bought, so they count in neither quantity, and a row can have only these.
 * @property skipped lines of the same product confirmed as skipped; like [proposals], not bought.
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
    val proposals: List<ShoppingChecklistProposal> = emptyList(),
    val skipped: List<ShoppingChecklistSkip> = emptyList(),
    val sizeText: String? = null,
) {
  /**
   * True when every line is purchased. A line paid after the row was ticked unchecks it while the
   * others keep their progress; the row has one checkbox, so ticking it buys all lines and
   * unticking it unbuys all of them.
   */
  val purchased: Boolean
    get() = lines.isNotEmpty() && purchasedQuantity == requiredQuantity
}

/** Store-grouped rows and the authoritative total of their paid orders. */
data class ShoppingChecklist(
    val items: List<ShoppingChecklistItem>,
    val totalAmountCents: Long,
)

/**
 * Builds the checklist of [tripId] from its ACCEPTED, Stripe-confirmed [paidOrders]; simulated
 * payments never contribute. A line with a pending, declined or expired replacement stays on its
 * product's row as a proposal, which is not bought; an accepted one is shown under the
 * replacement's name and price, unbought until ticked after the proposal. A confirmed skip also
 * stays on its row, as not bought. [progress] maps a product ID to its stored lines by
 * [lineIdentity]. Rows are sorted by store, then name; the total uses each order's final amount
 * once settled.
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
            paid.order.items.map { item ->
              val skip =
                  ShoppingChecklistSkip(paid.order.id, item.quantity).takeIf {
                    item.productId in paid.skipped
                  }
              val replacement = paid.replacements[item.productId].takeIf { skip == null }
              // A replacement not accepted keeps the line on its product's row, as not bought.
              val proposal = replacement?.let { proposed ->
                proposed
                    .statusAt(now)
                    .takeIf { it != ReplacementStatus.ACCEPTED }
                    ?.let { ShoppingChecklistProposal(paid.order.id, item.quantity, proposed, it) }
              }
              val accepted = replacement?.takeIf { proposal == null }
              val stored =
                  progress[item.productId]
                      .orEmpty()[lineIdentity(paid.order.id, item.productId)]
                      ?.let { line ->
                        // A tick saved before the proposal was for the original product: the
                        // replacement starts unbought, with the version its next tick must name.
                        if (
                            accepted == null || line.updatedAt?.isAfter(accepted.proposedAt) == true
                        )
                            line
                        else line.copy(purchased = false)
                      }
              EffectiveLine(
                  paid.order.id,
                  item,
                  ChecklistProduct(
                      item.productId,
                      accepted?.name ?: item.name,
                      accepted?.unitPriceCents ?: item.unitPriceCents,
                      item.sizeText.takeIf { accepted == null },
                  ),
                  stored?.copy(quantity = item.quantity)
                      ?: ShoppingChecklistLine(paid.order.id, item.quantity),
                  proposal,
                  skip,
              )
            }
          }
          .groupBy { it.product }
          .map { (identity, all) ->
            val (notBought, lines) = all.partition { it.proposal != null || it.skip != null }
            val orderedLines = lines.sortedBy { it.orderId }
            ShoppingChecklistItem(
                key = identity.key,
                storeId = identity.productId.substringBefore(':'),
                productId = identity.productId,
                name = identity.name,
                unitPriceCents = identity.unitPriceCents,
                sizeText = identity.sizeText,
                requiredQuantity = orderedLines.sumOf { it.item.quantity.toLong() },
                purchasedQuantity =
                    orderedLines
                        .filter { it.progress.purchased }
                        .sumOf { it.item.quantity.toLong() },
                lines = orderedLines.map { it.progress },
                proposals = notBought.mapNotNull { it.proposal }.sortedBy { it.orderId },
                skipped = notBought.mapNotNull { it.skip }.sortedBy { it.orderId },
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

/** Display identity only; persisted progress remains keyed by order and product ID. */
private data class ChecklistProduct(
    val productId: String,
    val name: String,
    val unitPriceCents: Int,
    val sizeText: String?,
) {
  val key: String
    get() =
        listOfNotNull(productId, name, unitPriceCents.toString(), sizeText).joinToString("|") {
          it.replace("%", "%25").replace("|", "%7C")
        }
}

private data class EffectiveLine(
    val orderId: String,
    val item: OrderItem,
    val product: ChecklistProduct,
    val progress: ShoppingChecklistLine,
    val proposal: ShoppingChecklistProposal?,
    val skip: ShoppingChecklistSkip?,
)

/**
 * Hash input shared with the trusted callable; the digest is used only at persistence boundaries.
 */
fun lineIdentity(orderId: String, productId: String): String = "$orderId/$productId"
