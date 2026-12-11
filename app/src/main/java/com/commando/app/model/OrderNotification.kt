package com.commando.app.model

// AI assistance: OpenAI Codex; Commando cancellation event (#401) and replacement proposal event
// (#656): Claude Code.

import java.time.Instant

/** Immutable in-app events published with their authoritative order transitions. */
enum class NotificationEventType {
  ORDER_PLACED,
  ORDER_ACCEPTED,
  ORDER_REJECTED,
  ORDER_READY_FOR_HANDOFF,
  /** A committed cancellation; owner cancellations also provide the trusted cancellation time. */
  ORDER_CANCELLED,
  ORDER_EXPIRED,
  COMMANDO_ARRIVED,
  ORDER_PROBLEM,
  ORDER_FINAL_AMOUNT,
  ORDER_PARTIAL_REFUND,
  PAYOUT_SENT,
  /** The Commando proposed a replacement for one item; one event per item, see [itemEventId]. */
  REPLACEMENT_PROPOSED;

  /** Legacy ID, or the additional cancellation recipient's ID; acceptance IDs never change. */
  fun eventId(orderId: String, additionalRecipientId: String? = null): String {
    require(this != REPLACEMENT_PROPOSED)
    require(
        additionalRecipientId == null ||
            (this == ORDER_CANCELLED && additionalRecipientId.isNotBlank())
    )
    return "${orderId}_${name}" + (additionalRecipientId?.let { "_$it" } ?: "")
  }

  /**
   * ID of the [REPLACEMENT_PROPOSED] event of one item, where [itemKey] is the item's document key
   * (the SHA-256 of its product ID, as for its proposal), so that the ID holds no `/`.
   */
  fun itemEventId(orderId: String, itemKey: String): String {
    require(this == REPLACEMENT_PROPOSED && itemKey.isNotBlank())
    return "${orderId}_${name}_$itemKey"
  }
}

/** A persisted order event, independent of presentation language and read state. */
data class OrderNotificationEvent(
    val orderId: String,
    val recipientId: String,
    val type: NotificationEventType,
    val occurredAt: Instant,
    /** True only for the additional cancellation recipient; legacy events keep the default. */
    val isAdditionalRecipient: Boolean = false,
    /** Document key of the proposed item; set only, and always, for REPLACEMENT_PROPOSED. */
    val itemKey: String? = null,
) {
  init {
    require(orderId.isNotBlank() && recipientId.isNotBlank())
    require(!isAdditionalRecipient || type == NotificationEventType.ORDER_CANCELLED)
    require((itemKey != null) == (type == NotificationEventType.REPLACEMENT_PROPOSED))
  }

  /** Stable canonical identity, also used for the recipient's persisted inbox entry. */
  val id: String =
      itemKey?.let { type.itemEventId(orderId, it) }
          ?: type.eventId(orderId, recipientId.takeIf { isAdditionalRecipient })
}

/** The recipient's read state for an immutable event. */
data class OrderNotification(val event: OrderNotificationEvent, val isRead: Boolean = false)

/** Both categories default to enabled; changes affect subsequently processed events only. */
data class NotificationPreferences(
    val newOrders: Boolean = true,
    val orderDecisions: Boolean = true,
) {
  /** Whether this category is enabled for a new event. */
  fun allows(type: NotificationEventType): Boolean =
      when (type) {
        NotificationEventType.ORDER_PLACED -> newOrders
        NotificationEventType.ORDER_ACCEPTED,
        NotificationEventType.ORDER_REJECTED,
        NotificationEventType.ORDER_READY_FOR_HANDOFF,
        NotificationEventType.ORDER_PROBLEM,
        NotificationEventType.ORDER_EXPIRED,
        NotificationEventType.ORDER_FINAL_AMOUNT,
        NotificationEventType.ORDER_PARTIAL_REFUND,
        NotificationEventType.PAYOUT_SENT,
        NotificationEventType.COMMANDO_ARRIVED,
        NotificationEventType.REPLACEMENT_PROPOSED,
        NotificationEventType.ORDER_CANCELLED -> orderDecisions
      }
}
