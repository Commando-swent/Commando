package com.commando.app.data.repository

// AI assistance: OpenAI Codex (review regression tests); unknown-type fixture (#401) and
// replacement proposal event (#656): Claude Code.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.field
import com.commando.app.data.repository.notifications.NotificationFirestoreData as Schema
import com.commando.app.data.repository.notifications.NotificationRepositoryFirestore
import com.commando.app.data.repository.notifications.notificationUser
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.documentKey
import com.commando.app.model.*
import com.commando.app.model.NotificationEventType.ORDER_PLACED
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.*
import io.mockk.*
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Rejects malformed notification data and stale reads after an account change. */
@RunWith(RobolectricTestRunner::class)
class NotificationRepositoryFirestoreTest {
  private val firestore = mockk<FirebaseFirestore>(relaxed = true)
  private val settings = mockk<DocumentReference>()
  private val events = mockk<QuerySnapshot>()
  private val inbox = mockk<QuerySnapshot>()
  private var uid: String? = "recipient"
  private val repository = NotificationRepositoryFirestore({ uid }, firestore)
  private val event = OrderNotificationEvent("order", "recipient", ORDER_PLACED, Instant.EPOCH)
  private val defaultPreferences = Schema.preferenceData(NotificationPreferences())

  @Before
  fun setUp() {
    mockkStatic(FirebaseAuth::class)
    every { FirebaseAuth.getInstance(firestore.app) } returns
        mockk { every { currentUser } returns mockk { every { uid } returns "recipient" } }
    val account = firestore.notificationUser("recipient")
    every { account.collection(Schema.PREFERENCES).document(Schema.SETTINGS) } returns settings
    every { settings.get(Source.SERVER) } returns Tasks.forResult(snapshot(defaultPreferences))
    every {
      firestore
          .collection(Schema.EVENTS)
          .whereEqualTo(Schema.RECIPIENT_ID, "recipient")
          .get(Source.SERVER)
    } returns Tasks.forResult(events)
    every { account.collection(Schema.INBOX).get(Source.SERVER) } returns Tasks.forResult(inbox)
    every { events.documents } returns listOf(snapshot(Schema.eventData(event)))
    every { inbox.documents } returns emptyList()
    every { events.metadata } returns metadata()
    every { inbox.metadata } returns metadata()
  }

  private fun metadata(cached: Boolean = false, pending: Boolean = false) =
      mockk<SnapshotMetadata> {
        every { isFromCache } returns cached
        every { hasPendingWrites() } returns pending
      }

  @Test fun cachedEventsFailBeforeMaterialization() = rejectQuery(events, cached = true)

  @Test fun pendingEventsFailBeforeMaterialization() = rejectQuery(events, pending = true)

  @Test fun cachedInboxFailsBeforeMaterialization() = rejectQuery(inbox, cached = true)

  @Test fun pendingInboxFailsBeforeMaterialization() = rejectQuery(inbox, pending = true)

  private fun rejectQuery(query: QuerySnapshot, cached: Boolean = false, pending: Boolean = false) =
      runTest {
        every { query.metadata } returns metadata(cached, pending)
        assertEquals(RepositoryResult.Error(OrderError.Unknown), repository.getNotifications())
        verify(exactly = 0) { query.documents }
        verify(exactly = 0) { firestore.runTransaction(any<Transaction.Function<Any?>>()) }
      }

  @Test
  fun confirmedEmptyQueriesSucceed() = runTest {
    every { events.documents } returns emptyList()
    assertEquals(
        RepositoryResult.Success(emptyList<OrderNotification>()),
        repository.getNotifications(),
    )
    verify(exactly = 0) { firestore.runTransaction(any<Transaction.Function<Any?>>()) }
  }

  @Test
  fun confirmedQueryRecoversAfterPendingOverlayRejection() = runTest {
    every { inbox.metadata } returns metadata(pending = true)
    assertEquals(RepositoryResult.Error(OrderError.Unknown), repository.getNotifications())
    every { inbox.metadata } returns metadata()
    every { inbox.documents } returns
        listOf(
            snapshot(
                Schema.eventData(event) + mapOf(Schema.IS_READ to true, Schema.VISIBLE to true)
            )
        )
    assertEquals(
        RepositoryResult.Success(listOf(OrderNotification(event, true))),
        repository.getNotifications(),
    )
    verify(exactly = 0) { firestore.runTransaction(any<Transaction.Function<Any?>>()) }
  }

  @Test
  fun accountChangeRejectsPendingInboxQueryBeforeReadingDocuments() = runTest {
    val response = TaskCompletionSource<QuerySnapshot>()
    every {
      firestore.notificationUser("recipient").collection(Schema.INBOX).get(Source.SERVER)
    } returns response.task
    val pending = async(start = CoroutineStart.UNDISPATCHED) { repository.getNotifications() }
    uid = "next-account"
    response.setResult(inbox)
    assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), pending.await())
    verify(exactly = 0) { inbox.documents }
    verify(exactly = 0) { firestore.runTransaction(any<Transaction.Function<Any?>>()) }
  }

  @Test
  fun cancellationOfPendingEventQueryDoesNotBecomeAnErrorOrMaterialize() = runTest {
    val response = TaskCompletionSource<QuerySnapshot>()
    every {
      firestore
          .collection(Schema.EVENTS)
          .whereEqualTo(Schema.RECIPIENT_ID, "recipient")
          .get(Source.SERVER)
    } returns response.task
    val pending = async(start = CoroutineStart.UNDISPATCHED) { repository.getNotifications() }
    pending.cancelAndJoin()
    response.setResult(events)
    assertTrue(pending.isCancelled)
    verify(exactly = 0) { events.documents }
    verify(exactly = 0) { firestore.runTransaction(any<Transaction.Function<Any?>>()) }
  }

  @After fun tearDown() = unmockkStatic(FirebaseAuth::class)

  @Test
  fun nonCancellationEventCannotHaveARecipientSuffix() {
    assertThrows(IllegalArgumentException::class.java) {
      event.type.eventId(event.orderId, event.recipientId)
    }
  }

  @Test
  fun cancellationEventCannotHaveABlankRecipientSuffix() {
    assertThrows(IllegalArgumentException::class.java) {
      NotificationEventType.ORDER_CANCELLED.eventId(event.orderId, " ")
    }
  }

  @Test
  fun nonCancellationEventCannotBeMarkedAsAnAdditionalRecipient() {
    assertThrows(IllegalArgumentException::class.java) { event.copy(isAdditionalRecipient = true) }
  }

  @Test
  fun unknownEventTypeWithNoncanonicalIdIsMalformed() {
    val data = Schema.eventData(event) + (Schema.TYPE to "ORDER_FUTURE_TYPE")
    val error =
        assertThrows(FirebaseFirestoreException::class.java) {
          Schema.decodeEvent("noncanonical", data)
        }
    assertEquals(FirebaseFirestoreException.Code.DATA_LOSS, error.code)
  }

  @Test
  fun knownEventTypeWithNoncanonicalIdIsMalformed() {
    val error =
        assertThrows(FirebaseFirestoreException::class.java) {
          Schema.decodeEvent("noncanonical", Schema.eventData(event))
        }
    assertEquals(FirebaseFirestoreException.Code.DATA_LOSS, error.code)
  }

  @Test
  fun replacementEventKeepsItsItemKeyIdAndReadState() = runTest {
    val key = documentKey("bread/rye")
    val expected = event.copy(type = NotificationEventType.REPLACEMENT_PROPOSED, itemKey = key)
    val id = "order_REPLACEMENT_PROPOSED_$key"
    assertEquals(id, expected.id)
    val data = Schema.eventData(expected)
    every { events.documents } returns listOf(snapshot(data, id))
    every { inbox.documents } returns
        listOf(snapshot(data + mapOf(Schema.IS_READ to true, Schema.VISIBLE to true), id))
    assertEquals(
        RepositoryResult.Success(listOf(OrderNotification(expected, true))),
        repository.getNotifications(),
    )
  }

  @Test
  fun replacementEventWithoutAValidItemKeyIsMalformed() {
    val data = Schema.eventData(event) + (Schema.TYPE to "REPLACEMENT_PROPOSED")
    val key = documentKey("milk")
    for (id in
        listOf(
            "order_REPLACEMENT_PROPOSED",
            "order_REPLACEMENT_PROPOSED_milk",
            "order_REPLACEMENT_PROPOSED_${key.uppercase()}",
            "other_REPLACEMENT_PROPOSED_$key",
            key,
        )) {
      val error =
          assertThrows(FirebaseFirestoreException::class.java) { Schema.decodeEvent(id, data) }
      assertEquals(id, FirebaseFirestoreException.Code.DATA_LOSS, error.code)
    }
  }

  @Test
  fun onlyReplacementEventsCarryAnItemKey() {
    val replacement = NotificationEventType.REPLACEMENT_PROPOSED
    assertThrows(IllegalArgumentException::class.java) { event.copy(itemKey = "key") }
    assertThrows(IllegalArgumentException::class.java) { event.copy(type = replacement) }
    assertThrows(IllegalArgumentException::class.java) { replacement.eventId("order") }
    assertThrows(IllegalArgumentException::class.java) { replacement.itemEventId("order", " ") }
    assertThrows(IllegalArgumentException::class.java) { ORDER_PLACED.itemEventId("order", "key") }
    assertTrue(NotificationPreferences(orderDecisions = true).allows(replacement))
    assertFalse(
        NotificationPreferences(newOrders = true, orderDecisions = false).allows(replacement)
    )
  }

  @Test
  fun legacyCancellationKeepsItsIdAndReadState() =
      persistedEvent(NotificationEventType.ORDER_CANCELLED)

  @Test
  fun additionalCancellationKeepsItsIdAndReadState() =
      persistedEvent(NotificationEventType.ORDER_CANCELLED, true)

  @Test
  fun handoffKeepsItsIdAndReadState() =
      persistedEvent(NotificationEventType.ORDER_READY_FOR_HANDOFF)

  private fun persistedEvent(type: NotificationEventType, additional: Boolean = false) = runTest {
    val expected = event.copy(type = type, isAdditionalRecipient = additional)
    val id = "order_${type.name}" + if (additional) "_recipient" else ""
    assertEquals(id, expected.id)
    val data = Schema.eventData(expected)
    every { events.documents } returns listOf(snapshot(data, id))
    every { inbox.documents } returns
        listOf(snapshot(data + mapOf(Schema.IS_READ to true, Schema.VISIBLE to true), id))
    repeat(2) {
      assertEquals(
          RepositoryResult.Success(listOf(OrderNotification(expected, true))),
          repository.getNotifications(),
      )
    }
    verify(exactly = 0) { firestore.runTransaction(any<Transaction.Function<Any?>>()) }
  }

  @Test
  fun recipientSuffixCannotBeUsedForAnotherRecipientOrEventType() = runTest {
    for ((type, id) in
        listOf(
            NotificationEventType.ORDER_CANCELLED to "order_ORDER_CANCELLED_other",
            NotificationEventType.ORDER_CANCELLED to "order_ORDER_CANCELLED_recipient_extra",
            NotificationEventType.ORDER_READY_FOR_HANDOFF to
                "order_ORDER_READY_FOR_HANDOFF_recipient",
            ORDER_PLACED to "order_ORDER_PLACED_recipient",
        )) {
      every { events.documents } returns
          listOf(snapshot(Schema.eventData(event.copy(type = type)), id))
      assertEquals(RepositoryResult.Error(OrderError.InvalidData), repository.getNotifications())
    }
    verify(exactly = 0) { firestore.runTransaction(any<Transaction.Function<Any?>>()) }
  }

  @Test
  fun unavailableProviderReturnsAnError() = runTest {
    every { settings.get(Source.SERVER) } returns
        Tasks.forException(
            FirebaseFirestoreException("offline", FirebaseFirestoreException.Code.UNAVAILABLE)
        )
    assertEquals(RepositoryResult.Error(OrderError.Unknown), repository.getPreferences())
  }

  @Test
  fun accountChangeDiscardsAPendingSuccessfulRead() = runTest {
    val response = TaskCompletionSource<DocumentSnapshot>()
    every { settings.get(Source.SERVER) } returns response.task
    val pending = async(start = CoroutineStart.UNDISPATCHED) { repository.getPreferences() }
    uid = "next-account"
    response.setResult(snapshot(defaultPreferences))
    assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), pending.await())
  }

  @Test
  fun malformedSettingsReturnInvalidData() = runTest {
    every { settings.get(Source.SERVER) } returns Tasks.forResult(snapshot(emptyMap()))
    assertEquals(RepositoryResult.Error(OrderError.InvalidData), repository.getPreferences())
    for (field in listOf(Schema.NEW_ORDERS, Schema.ORDER_DECISIONS)) {
      every { settings.get(Source.SERVER) } returns
          Tasks.forResult(snapshot(defaultPreferences + (field to "true")))
      assertEquals(RepositoryResult.Error(OrderError.InvalidData), repository.getPreferences())
    }
  }

  @Test
  fun malformedEventsFailBeforeInboxMaterialization() = runTest {
    val data = Schema.eventData(event)
    for (document in
        listOf(
            snapshot(null),
            snapshot(data + (Schema.ORDER_ID to 1)),
            snapshot(data + (Schema.ORDER_ID to "a/b")),
            snapshot(data + (Schema.RECIPIENT_ID to 1)),
            snapshot(data + (Schema.RECIPIENT_ID to "a/b")),
            snapshot(data + (Schema.TYPE to null)),
            snapshot(data + (Schema.TYPE to "")),
            snapshot(
                data + (Schema.TYPE to "ORDER_FUTURE_TYPE") - Schema.OCCURRED_AT,
                "order_ORDER_FUTURE_TYPE",
            ),
        )) {
      every { events.documents } returns listOf(document)
      assertEquals(RepositoryResult.Error(OrderError.InvalidData), repository.getNotifications())
    }
    verify(exactly = 0) { firestore.runTransaction(any<Transaction.Function<Any?>>()) }
  }

  @Test
  fun inconsistentOrMalformedInboxEntriesAreRejected() = runTest {
    val data = Schema.eventData(event) + mapOf(Schema.IS_READ to false, Schema.VISIBLE to true)
    for (invalid in
        listOf(
            data - Schema.IS_READ,
            data + (Schema.IS_READ to "false"),
            data + (Schema.VISIBLE to "true"),
            data + (Schema.TYPE to "unknown"),
            data + (Schema.OCCURRED_AT to com.google.firebase.Timestamp(1, 0)),
        )) {
      every { inbox.documents } returns listOf(snapshot(invalid))
      assertEquals(RepositoryResult.Error(OrderError.InvalidData), repository.getNotifications())
    }
    every { inbox.documents } returns listOf(snapshot(data + (Schema.RECIPIENT_ID to "another")))
    assertEquals(RepositoryResult.Error(OrderError.PermissionDenied), repository.getNotifications())
  }

  @Test
  fun futureTypesAndExtraFieldsKeepSupportedNotificationsVisible() = runTest {
    val data = Schema.eventData(event) + ("futureField" to true)
    val future = data + (Schema.TYPE to "ORDER_FUTURE_TYPE")
    every { events.documents } returns
        listOf(snapshot(future, "order_ORDER_FUTURE_TYPE"), snapshot(data))
    every { inbox.documents } returns
        listOf(snapshot(data + mapOf(Schema.IS_READ to false, Schema.VISIBLE to true)))
    assertEquals(
        RepositoryResult.Success(listOf(OrderNotification(event))),
        repository.getNotifications(),
    )
    verify(exactly = 0) { firestore.runTransaction(any<Transaction.Function<Any?>>()) }
    every { events.documents } returns
        listOf(snapshot(future + (Schema.RECIPIENT_ID to "another"), "order_ORDER_FUTURE_TYPE"))
    assertEquals(RepositoryResult.Error(OrderError.PermissionDenied), repository.getNotifications())
  }

  private fun snapshot(data: Map<String, Any?>?, id: String = event.id): DocumentSnapshot =
      mockk<DocumentSnapshot> {
        every { this@mockk.id } returns id
        every { this@mockk.data } returns data
      }
}
