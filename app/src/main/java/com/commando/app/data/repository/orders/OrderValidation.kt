package com.commando.app.data.repository.orders

// AI assistance: Claude Code (resolved order intent, #620).

import com.commando.app.model.MAX_ORDER_ITEM_SIZE_TEXT_LENGTH
import com.commando.app.model.MAX_ORDER_PRODUCTS
import com.commando.app.model.Order
import com.commando.app.model.OrderDraft
import com.commando.app.model.OrderStatus

/** Shared input and decoded-snapshot validation; CHF arithmetic must fit in Int cents. */
internal fun OrderDraft.isValid(): Boolean {
  if (tripId.isBlank() || commissionCents < 0) return false
  if (
      items.size !in 1..MAX_ORDER_PRODUCTS ||
          items.map { it.productId }.distinct().size != items.size
  )
      return false
  if (
      items.any {
        it.productId.isBlank() ||
            it.name.isBlank() ||
            it.quantity <= 0 ||
            it.unitPriceCents < 0 ||
            it.sizeText?.let { size ->
              size.isBlank() || size.length > MAX_ORDER_ITEM_SIZE_TEXT_LENGTH
            } == true
      }
  )
      return false
  return try {
    val productTotal =
        items.fold(0) { total, item ->
          Math.addExact(
              total,
              Math.multiplyExact(item.unitPriceCents, item.quantity),
          )
        }
    Math.addExact(productTotal, commissionCents)
    true
  } catch (_: ArithmeticException) {
    false
  }
}

/**
 * Whether this order, found under an intent's ID, is that intent's result (docs/offline-writes.md,
 * rule 3; #620). The ID is generated on the device, so the same requester and trip mean it came
 * from this intent; once edited or no longer pending, its data may differ and it is still resolved.
 */
internal fun Order.resolvesIntent(uid: String, draft: OrderDraft): Boolean =
    when {
      requesterId != uid || tripId != draft.tripId -> false
      revision > 0 || status != OrderStatus.PENDING -> true
      else -> items == draft.items && commissionCents == draft.commissionCents
    }
