package com.commando.app.data.repository.orders

// AI assistance: Claude Code.
import com.commando.app.model.Order
import com.commando.app.model.ShoppingChecklist
import com.commando.app.model.ShoppingChecklistItem

/**
 * Loads the paid shopping checklist and persists its per-order-line purchase progress. Only the
 * authenticated trip owner may read or change progress; ended-session results are discarded.
 */
interface ShoppingChecklistRepository {
  /** Enriches [orders] with provider payment, replacement, settlement and progress records. */
  suspend fun getChecklist(tripId: String, orders: List<Order>): OrderResult<ShoppingChecklist>

  /**
   * Atomically changes every line represented by [item]. [operationId] is stable across retries;
   * returned versions are authoritative for the next compare-and-set.
   */
  suspend fun setPurchased(
      tripId: String,
      item: ShoppingChecklistItem,
      purchased: Boolean,
      operationId: String,
  ): OrderResult<Map<String, Long>>
}
