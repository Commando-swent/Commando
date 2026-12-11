package com.commando.app.data.repository.orders

// AI assistance: Claude Code (#557).

/**
 * Private handoff instructions of one order (#557). Only the order's requester and the owner of its
 * trip may read them, and only the requester write them, while the order is ACCEPTED or
 * READY_FOR_HANDOFF. Results of an ended session are discarded with NotAuthenticated.
 */
interface HandoffDetailsRepository {
  /** The server's instructions for [orderId]; "" when none are saved or they were cleared. */
  suspend fun get(orderId: String): OrderResult<String>

  /**
   * Requester only: replaces the instructions with [instructions], trimmed ("" clears them). Never
   * queued offline, so a failure leaves nothing to send later; a retry writes the same value.
   */
  suspend fun save(orderId: String, instructions: String): OrderResult<Unit>
}
