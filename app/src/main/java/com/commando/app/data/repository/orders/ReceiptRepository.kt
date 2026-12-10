package com.commando.app.data.repository.orders

/** Ten orders keep each atomic receipt attachment below the rules' document-access budget. */
const val MAX_RECEIPT_ORDERS = 10

/** Private receipt photos; implementations enforce the persisted order participants and session. */
interface ReceiptRepository {
  /** Loads the server-confirmed receipt for [orderId], or null when none has been attached. */
  suspend fun load(orderId: String): OrderResult<ByteArray?>

  /**
   * Attaches the same encoded [photo] to distinct [orderIds] belonging to [tripId], atomically.
   * Only the trip owner may write, while each order is ACCEPTED or READY_FOR_HANDOFF. Repeating
   * this operation replaces the same receipt documents rather than creating duplicates.
   */
  suspend fun save(tripId: String, orderIds: List<String>, photo: ByteArray): OrderResult<Unit>
}
