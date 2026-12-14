package com.commando.app.model

// AI assistance: OpenAI Codex (requester cancellation).
// AI assistance: Claude Code for the shared item count and total, and the CANCELLED KDoc (#401).
// AI assistance: OpenAI Codex for the payment deadline (#603) and package sizes (#676).
import java.time.Instant

/** Maximum distinct products per order; mirrored by the production Firestore rules. */
const val MAX_ORDER_PRODUCTS = 5

/** Maximum length for optional package text; mirrored by the production Firestore rules. */
private const val MAX_ORDER_ITEM_SIZE_TEXT_LENGTH = 100

/** Whether a store package label fits the order snapshot schema. */
internal fun String.isValidOrderItemSizeText(): Boolean =
    isNotBlank() && length <= MAX_ORDER_ITEM_SIZE_TEXT_LENGTH

/** Product snapshot; CHF prices use integer cents, never floating point. */
data class OrderItem(
    val productId: String,
    val name: String,
    val unitPriceCents: Int,
    val quantity: Int,
    /** Store-provided package size at selection time; absent on older or unsized products. */
    val sizeText: String? = null,
)

/** Shared Catalogue/Review payload. The flow must own a single instance of draft state. */
data class OrderDraft(
    val tripId: String,
    val items: List<OrderItem>,
    val commissionCents: Int = 0,
)

enum class OrderStatus {
  PENDING,
  ACCEPTED,
  REJECTED,
  /** The trip owner has marked the order as ready to hand over to its requester. */
  READY_FOR_HANDOFF,
  /**
   * Cancelled by the requester while pending, or by the trip owner while accepted; its history
   * remains readable.
   */
  CANCELLED,
  /** The requester has confirmed receipt of the order. */
  DELIVERED,
}

enum class OrderDecision {
  ACCEPT,
  REJECT,
}

/** Immutable order snapshot; product prices do not track later catalogue changes. */
data class Order(
    val id: String,
    val tripId: String,
    val requesterId: String,
    val items: List<OrderItem>,
    val commissionCents: Int,
    val status: OrderStatus,
    val createdAt: Instant,
    /** Monotonic edit revision; legacy documents without this field start at zero. */
    val revision: Int = 0,
    /** Server-set payment deadline. Historical orders without it never expire for nonpayment. */
    val paymentDueAt: Instant? = null,
    /** True when the backend closed this order for nonpayment. */
    val expiredUnpaid: Boolean = false,
)

/** Total quantity across products, e.g. two apples and one milk count as three items. */
val Order.itemCount: Long
  get() = items.sumOf { it.quantity.toLong() }

/** Snapshot product total before commission, in CHF cents. */
val Order.productsTotalCents: Long
  get() = items.sumOf { it.unitPriceCents.toLong() * it.quantity }

/** Products plus commission, in CHF cents; Long, so the sum cannot overflow. */
val Order.totalCents: Long
  get() = productsTotalCents + commissionCents
