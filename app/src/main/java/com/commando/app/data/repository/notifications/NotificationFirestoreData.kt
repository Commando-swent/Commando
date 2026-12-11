package com.commando.app.data.repository.notifications

// AI assistance: OpenAI Codex; replacement proposal event (#656): Claude Code.
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.model.*
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException

/** Publication and recipient storage schema, mirrored in firestore.rules. */
internal object NotificationFirestoreData {
  const val EVENTS = "orderEvents"
  const val INBOX = "notifications"
  const val PREFERENCES = "notificationPreferences"
  const val SETTINGS = "settings"
  const val ORDER_ID = "orderId"
  const val RECIPIENT_ID = "recipientId"
  const val TYPE = "type"
  const val OCCURRED_AT = "occurredAt"
  const val VISIBLE = "visible"
  const val IS_READ = "isRead"
  const val NEW_ORDERS = "newOrders"
  const val ORDER_DECISIONS = "orderDecisions"
  val EVENT_FIELDS = setOf(ORDER_ID, RECIPIENT_ID, TYPE, OCCURRED_AT)
  val INBOX_FIELDS = EVENT_FIELDS + setOf(VISIBLE, IS_READ)

  /** Encodes only a typed event; timestamp conversion stays in this persistence layer. */
  fun eventData(event: OrderNotificationEvent) =
      mapOf(
          ORDER_ID to event.orderId,
          RECIPIENT_ID to event.recipientId,
          TYPE to event.type.name,
          OCCURRED_AT to Timestamp(event.occurredAt.epochSecond, event.occurredAt.nano),
      )

  /**
   * Fields of a new event of [type] for [recipientId], stamped with the server time that the rules
   * compare with the write's own time.
   */
  fun publishedEventData(orderId: String, recipientId: String, type: NotificationEventType) =
      mapOf(
          ORDER_ID to orderId,
          RECIPIENT_ID to recipientId,
          TYPE to type.name,
          OCCURRED_AT to FieldValue.serverTimestamp(),
      )

  /** Extra fields are ignored; null means a valid but unsupported type, malformed fields throw. */
  fun decodeEvent(id: String, data: Map<String, Any?>): OrderNotificationEvent? {
    val order = (data[ORDER_ID] as? String)?.takeIf { it.isDocumentId() } ?: malformed()
    val recipient = (data[RECIPIENT_ID] as? String)?.takeIf { it.isDocumentId() } ?: malformed()
    val name = (data[TYPE] as? String)?.takeIf { it.isDocumentId() } ?: malformed()
    val time = data[OCCURRED_AT] as? Timestamp ?: malformed()
    val type = NotificationEventType.entries.find { it.name == name }
    if (type == null) {
      if (id != "${order}_$name") malformed()
      return null
    }
    if (type == NotificationEventType.REPLACEMENT_PROPOSED) {
      val prefix = "${order}_${name}_"
      val itemKey =
          id.takeIf { it.startsWith(prefix) }
              ?.substring(prefix.length)
              ?.takeIf { it.matches(ITEM_KEY) } ?: malformed()
      return OrderNotificationEvent(order, recipient, type, time.toInstant(), itemKey = itemKey)
    }
    val additionalRecipient =
        type == NotificationEventType.ORDER_CANCELLED && id == type.eventId(order, recipient)
    if (id != type.eventId(order) && !additionalRecipient) malformed()
    return OrderNotificationEvent(order, recipient, type, time.toInstant(), additionalRecipient)
  }

  /** An item's document key: the lowercase hex SHA-256 of its product ID, as in the rules. */
  private val ITEM_KEY = Regex("[0-9a-f]{64}")

  private fun malformed(): Nothing =
      throw FirebaseFirestoreException(
          "Malformed notification event",
          FirebaseFirestoreException.Code.DATA_LOSS,
      )

  /** Shared preference encoding for the adapter and its authenticated test clients. */
  fun preferenceData(preferences: NotificationPreferences) =
      mapOf(NEW_ORDERS to preferences.newOrders, ORDER_DECISIONS to preferences.orderDecisions)

  /** Missing settings use defaults; malformed stored settings fail closed. */
  fun decodePreferences(data: Map<String, Any?>?): NotificationPreferences? {
    if (data == null) return NotificationPreferences()
    if (data.keys != setOf(NEW_ORDERS, ORDER_DECISIONS)) return null
    return NotificationPreferences(
        data[NEW_ORDERS] as? Boolean ?: return null,
        data[ORDER_DECISIONS] as? Boolean ?: return null,
    )
  }
}

internal fun FirebaseFirestore.notificationUser(uid: String) = collection("users").document(uid)
