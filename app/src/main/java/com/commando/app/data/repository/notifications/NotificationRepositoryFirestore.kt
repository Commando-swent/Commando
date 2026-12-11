package com.commando.app.data.repository.notifications

// AI assistance: OpenAI Codex. Contract choices remain documented for teammate review.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.data.repository.common.requireServerConfirmation
import com.commando.app.data.repository.notifications.NotificationFirestoreData as Schema
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.orders.toOrderError
import com.commando.app.data.repository.ratings.context
import com.commando.app.model.*
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.*
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await

/** Transactional recipient inbox; invisible records permanently deduplicate muted events. */
class NotificationRepositoryFirestore(
    private val currentUserId: () -> String?,
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
) : NotificationRepository {
  override suspend fun getNotifications(): OrderResult<List<OrderNotification>> =
      session { uid, guard ->
        val events = firestore.collection(Schema.EVENTS).whereEqualTo(Schema.RECIPIENT_ID, uid)
        val eventSnapshot = events.get(Source.SERVER).await()
        guard()
        eventSnapshot.metadata.requireServerConfirmation()
        val documents = eventSnapshot.documents
        val inbox = firestore.notificationUser(uid).collection(Schema.INBOX)
        val inboxSnapshot = inbox.get(Source.SERVER).await()
        guard()
        inboxSnapshot.metadata.requireServerConfirmation()
        val stored = inboxSnapshot.documents.associateBy { it.id }
        val notifications = documents.mapNotNull { document ->
          val data = document.data.orEmpty()
          val event = Schema.decodeEvent(document.id, data)
          if (data[Schema.RECIPIENT_ID] != uid) throw error(Code.PERMISSION_DENIED)
          if (event == null) return@mapNotNull null
          val existing = stored[event.id]
          if (existing == null) process(event, uid, guard)
          else {
            val entry = decodeInbox(existing, uid)
            if (entry.notification.event != event) throw error(Code.DATA_LOSS)
            entry.notification.takeIf { entry.visible }
          }
        }
        notifications.sortedWith(
            compareByDescending<OrderNotification> { it.event.occurredAt }.thenBy { it.event.id }
        )
      }

  override suspend fun markAsRead(notificationId: String): OrderResult<Unit> =
      session { uid, guard ->
        if (!notificationId.isDocumentId()) throw error(Code.INVALID_ARGUMENT)
        val ref = firestore.notificationUser(uid).collection(Schema.INBOX).document(notificationId)
        firestore
            .runTransaction { transaction ->
              guard()
              val snapshot = transaction.get(ref)
              guard()
              if (!snapshot.exists()) throw error(Code.NOT_FOUND)
              val entry = decodeInbox(snapshot, uid)
              if (!entry.visible) throw error(Code.NOT_FOUND)
              if (!entry.notification.isRead) transaction.update(ref, Schema.IS_READ, true)
              Unit
            }
            .await()
      }

  override suspend fun getPreferences(): OrderResult<NotificationPreferences> =
      session { uid, guard ->
        val data = preferenceRef(uid).get(Source.SERVER).await().data
        guard()
        Schema.decodePreferences(data) ?: throw error(Code.DATA_LOSS)
      }

  override suspend fun updatePreferences(
      newOrders: Boolean?,
      orderDecisions: Boolean?,
  ): OrderResult<Unit> = session { uid, guard ->
    val changes =
        mapOf(Schema.NEW_ORDERS to newOrders, Schema.ORDER_DECISIONS to orderDecisions)
            .filterValues { it != null }
    if (changes.isNotEmpty()) {
      val ref = preferenceRef(uid)
      firestore
          .runTransaction { transaction ->
            guard()
            val stored = transaction.get(ref)
            val current = Schema.decodePreferences(stored.data) ?: throw error(Code.DATA_LOSS)
            guard()
            if (stored.exists()) transaction.update(ref, changes)
            else transaction.set(ref, Schema.preferenceData(current) + changes)
            Unit
          }
          .await()
    }
  }

  private suspend fun process(
      event: OrderNotificationEvent,
      uid: String,
      guard: () -> Unit,
  ): OrderNotification? {
    val ref = firestore.notificationUser(uid).collection(Schema.INBOX).document(event.id)
    return firestore
        .runTransaction { transaction ->
          guard()
          val existing = transaction.get(ref)
          val result =
              if (existing.exists()) {
                decodeInbox(existing, uid).also {
                  if (it.notification.event != event) throw error(Code.DATA_LOSS)
                }
              } else {
                val preferences =
                    Schema.decodePreferences(transaction.get(preferenceRef(uid)).data)
                        ?: throw error(Code.DATA_LOSS)
                guard()
                val visible = preferences.allows(event.type)
                transaction.set(
                    ref,
                    Schema.eventData(event) +
                        mapOf(Schema.VISIBLE to visible, Schema.IS_READ to false),
                )
                InboxEntry(OrderNotification(event), visible)
              }
          guard()
          result.notification.takeIf { result.visible }
        }
        .await()
  }

  private fun decodeInbox(snapshot: DocumentSnapshot, uid: String): InboxEntry {
    val data = snapshot.data.orEmpty()
    if (!data.keys.containsAll(Schema.INBOX_FIELDS)) throw error(Code.DATA_LOSS)
    val event = Schema.decodeEvent(snapshot.id, data) ?: throw error(Code.NOT_FOUND)
    val read = data[Schema.IS_READ] as? Boolean ?: throw error(Code.DATA_LOSS)
    val visible = data[Schema.VISIBLE] as? Boolean ?: throw error(Code.DATA_LOSS)
    if (event.recipientId != uid) throw error(Code.PERMISSION_DENIED)
    return InboxEntry(OrderNotification(event, read), visible)
  }

  /** Stored visibility is independent of the notification's persistent read state. */
  private data class InboxEntry(val notification: OrderNotification, val visible: Boolean)

  private fun preferenceRef(uid: String) =
      firestore.notificationUser(uid).collection(Schema.PREFERENCES).document(Schema.SETTINGS)

  private suspend fun <T> session(action: suspend (String, () -> Unit) -> T): OrderResult<T> {
    val context = currentCoroutineContext()
    context.ensureActive()
    val uid =
        currentUserId()?.takeIf { it.isDocumentId() }
            ?: return RepositoryResult.Error(OrderError.NotAuthenticated)
    val guard = {
      context.ensureActive()
      if (!sameSession(uid)) throw error(Code.UNAUTHENTICATED)
    }
    return try {
      guard()
      val value = action(uid, guard)
      guard()
      RepositoryResult.Success(value)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (exception: Exception) {
      context.ensureActive()
      if (!sameSession(uid)) RepositoryResult.Error(OrderError.NotAuthenticated)
      else RepositoryResult.Error(exception.toOrderError())
    }
  }

  private fun sameSession(uid: String) =
      currentUserId() == uid && FirebaseAuth.getInstance(firestore.app).currentUser?.uid == uid

  private fun error(code: Code) = FirebaseFirestoreException("Notification operation failed", code)
}
