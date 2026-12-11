package com.commando.app.emulator.firestore.security

// AI assistance: OpenAI Codex; cancellation preference case (#401) and replacement proposal
// case (#656): Claude Code.
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.notifications.NotificationFirestoreData as Schema
import com.commando.app.data.repository.notifications.NotificationRepositoryFirestore
import com.commando.app.data.repository.notifications.notificationUser
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.orders.documentKey
import com.commando.app.emulator.auth.FirebaseAuthEmulator.runTest
import com.commando.app.model.*
import com.commando.app.model.NotificationEventType.*
import com.google.firebase.Timestamp
import com.google.firebase.firestore.*
import io.mockk.*
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.tasks.await
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Recipient storage/rules using admin-seeded events; publication is a separate increment. */
@RunWith(RobolectricTestRunner::class)
class NotificationFirestoreSecurityRulesEmulatorTest {
  @Test
  fun inboxCreationAndReadUpdatesRequireCampusEligibility() = runTest {
    withClients("recipient" to true) { (client) ->
      val event = seed(client)
      val data = Schema.eventData(event) + mapOf(Schema.VISIBLE to true, Schema.IS_READ to false)
      assertCampusWriteRequiresEligibility(client) { actor ->
        // Confirm the seeded event through this actor's server stream before materializing it.
        val confirmed =
            try {
              actor.firestore
                  .collection("orderEvents")
                  .document(event.id)
                  .get(com.google.firebase.firestore.Source.SERVER)
                  .await()
            } catch (failure: com.google.firebase.firestore.FirebaseFirestoreException) {
              // A denied preparation read must not satisfy the write-denial assertion below.
              throw AssertionError(
                  "Seeded notification event must be readable before testing writes",
                  failure,
              )
            }
        assertEquals(event.recipientId, confirmed.getString("recipientId"))
        entries(actor).document(event.id).set(data).await()
      }
      assertCampusWriteRequiresEligibility(client) { actor ->
        entries(actor).document(event.id).update(Schema.IS_READ, true).await()
      }
    }
  }

  @Test
  fun readStateAndPreferencesSurviveAFreshAuthenticatedClient() = runTest {
    withClients("first" to false, "fresh" to false) { (first, fresh) ->
      val email = "notifications-${UUID.randomUUID()}@epfl.ch"
      val password = "emulator-password"
      first.auth.signInNewUser(email)
      fresh.auth.signInWithEmailAndPassword(email, password).await()
      assertEquals(NotificationPreferences(), successful(repo(fresh).getPreferences()))
      val event = seed(first)
      assertEquals(listOf(OrderNotification(event)), inbox(first))
      successful(repo(first).markAsRead(event.id))
      successful(repo(first).markAsRead(event.id))
      val settings = NotificationPreferences(false, false)
      successful(repo(first).updatePreferences(newOrders = false))
      successful(repo(fresh).updatePreferences(orderDecisions = false))
      assertEquals(settings, successful(repo(first).getPreferences()))
      assertEquals(listOf(OrderNotification(event, true)), inbox(fresh))
      assertEquals(settings, successful(repo(fresh).getPreferences()))
    }
  }

  @Test
  fun preferenceChangesDoNotReplayMutedEventsOrHideExistingEntries() = runTest {
    withClients("recipient" to true) { (client) ->
      val existing = seed(client)
      inbox(client)
      successful(repo(client).updatePreferences(false, false))
      val muted =
          NotificationEventType.entries.map { seed(client, it, additional = it == ORDER_CANCELLED) }
      assertEquals(listOf(OrderNotification(existing)), inbox(client))
      successful(repo(client).updatePreferences(true, true))
      assertEquals(listOf(OrderNotification(existing)), inbox(client))
      assertEquals(
          RepositoryResult.Error(OrderError.NotFound),
          repo(client).markAsRead(muted.first().id),
      )
      val next = seed(client)
      assertEquals(setOf(existing, next), inbox(client).map { it.event }.toSet())
    }
  }

  @Test
  fun foreignAndSignedOutClientsCannotAccessRecipientData() = runTest {
    withClients("recipient" to true, "other" to true, "signedOut" to false) {
        (client, other, signedOut) ->
      val event = seed(client, ORDER_CANCELLED, additional = true)
      inbox(client)
      val user = client.auth.currentUser!!.uid
      for (attacker in listOf(other, signedOut)) {
        val root = attacker.firestore.notificationUser(user)
        assertPermissionDenied { root.collection(Schema.INBOX).get(Source.SERVER).await() }
        assertPermissionDenied {
          root.collection(Schema.INBOX).document(event.id).update(Schema.IS_READ, true).await()
        }
        val preferences = root.collection(Schema.PREFERENCES).document(Schema.SETTINGS)
        assertPermissionDenied { preferences.get(Source.SERVER).await() }
        assertPermissionDenied {
          preferences.set(Schema.preferenceData(NotificationPreferences(false, false))).await()
        }
        assertPermissionDenied {
          attacker.firestore.collection(Schema.EVENTS).document(event.id).get(Source.SERVER).await()
        }
      }
      assertTrue(inbox(other).isEmpty())
    }
  }

  @Test
  fun recipientCannotMaterializeAnotherAccountsCancellation() = runTest {
    withClients("recipient" to true, "other" to true) { (client, other) ->
      val event = seed(client, ORDER_CANCELLED, additional = true)
      val data = Schema.eventData(event) + mapOf(Schema.VISIBLE to true, Schema.IS_READ to false)
      assertPermissionDenied { entries(other).document(event.id).set(data).await() }
      assertPermissionDenied {
        entries(other)
            .document(event.id)
            .set(data + (Schema.RECIPIENT_ID to other.auth.currentUser!!.uid))
            .await()
      }
      assertTrue(inbox(other).isEmpty())
      assertEquals(listOf(OrderNotification(event)), inbox(client))
    }
  }

  @Test
  fun notificationContentIsImmutableAndReadStateCannotBeReversed() = runTest {
    withClients("recipient" to true) { (client) ->
      val event = seed(client)
      inbox(client)
      val ref = entries(client).document(event.id)
      for (mutation in
          listOf(
              mapOf(Schema.VISIBLE to false),
              mapOf(Schema.ORDER_ID to "other"),
              mapOf(Schema.IS_READ to "true"),
          )) {
        assertPermissionDenied { ref.update(mutation).await() }
      }
      successful(repo(client).markAsRead(event.id))
      assertTrue(inbox(client).single().isRead)
      assertPermissionDenied { ref.update(Schema.IS_READ, false).await() }
      assertPermissionDenied { ref.delete().await() }
    }
  }

  @Test
  fun clientCannotForgeCanonicalEventsOrInboxEntries() = runTest {
    withClients("recipient" to true) { (client) ->
      val event = seed(client)
      val data = Schema.eventData(event)
      val contents = data + mapOf(Schema.VISIBLE to true, Schema.IS_READ to false)
      val entries = entries(client)
      assertPermissionDenied {
        client.firestore.collection(Schema.EVENTS).document("forged").set(data).await()
      }
      assertPermissionDenied { entries.document("missing").set(contents).await() }
      for (invalid in
          listOf(
              mapOf(Schema.IS_READ to true),
              mapOf(Schema.ORDER_ID to "other"),
              mapOf(Schema.VISIBLE to false),
          )) {
        assertPermissionDenied { entries.document(event.id).set(contents + invalid).await() }
      }
      assertEquals(listOf(OrderNotification(event)), inbox(client))
    }
  }

  @Test
  fun malformedPreferencesAreDeniedAndMissingPreferencesUseDefaults() = runTest {
    withClients("recipient" to true) { (client) ->
      val root = client.firestore.notificationUser(client.auth.currentUser!!.uid)
      val settings = root.collection(Schema.PREFERENCES).document(Schema.SETTINGS)
      for (invalid in
          listOf(
              mapOf(Schema.NEW_ORDERS to true),
              mapOf(Schema.NEW_ORDERS to "true", Schema.ORDER_DECISIONS to false),
              mapOf(Schema.NEW_ORDERS to true, Schema.ORDER_DECISIONS to true, "extra" to true),
          )) {
        assertPermissionDenied { settings.set(invalid).await() }
      }
      assertEquals(NotificationPreferences(), successful(repo(client).getPreferences()))
      assertEquals(RepositoryResult.Error(OrderError.InvalidData), repo(client).markAsRead("a/b"))
      assertEquals(RepositoryResult.Error(OrderError.NotFound), repo(client).markAsRead("missing"))
    }
  }

  @Test
  fun repositoryBoundToAnEndedSessionRejectsEveryOperation() = runTest {
    withClients("recipient" to true) { (client) ->
      val uid = client.auth.currentUser!!.uid
      val stale = NotificationRepositoryFirestore({ uid }, client.firestore)
      client.auth.signOut()
      client.auth.signInAnonymously().await()
      val denied = RepositoryResult.Error(OrderError.NotAuthenticated)
      assertEquals(denied, stale.getNotifications())
      assertEquals(denied, stale.getPreferences())
      assertEquals(denied, stale.markAsRead("missing"))
      assertEquals(denied, stale.updatePreferences(false, false))
    }
  }

  @Test
  fun newestFirstOrderingUsesStableIdsForEqualTimestamps() = runTest {
    withClients("recipient" to true) { (client) ->
      val older = seed(client)
      val latest =
          List(2) { seed(client, time = Timestamp(EVENT_TIME.seconds + 1, EVENT_TIME.nanoseconds)) }
      val expected = (latest.sortedBy { it.id } + older).map { OrderNotification(it) }
      assertEquals(expected, inbox(client))
    }
  }

  @Test
  fun eachPreferenceFiltersOnlyItsOwnCategory() = runTest {
    for ((preferences, visible) in
        listOf(
            NotificationPreferences(false, true) to
                setOf(ORDER_ACCEPTED, ORDER_REJECTED, ORDER_READY_FOR_HANDOFF, ORDER_CANCELLED) +
                    COMMANDO_ARRIVED +
                    ORDER_PROBLEM +
                    ORDER_EXPIRED +
                    ORDER_FINAL_AMOUNT +
                    ORDER_PARTIAL_REFUND +
                    PAYOUT_SENT +
                    REPLACEMENT_PROPOSED,
            NotificationPreferences(true, false) to setOf(ORDER_PLACED),
        )) {
      withClients("recipient" to true) { (client) ->
        successful(
            repo(client).updatePreferences(preferences.newOrders, preferences.orderDecisions)
        )
        NotificationEventType.entries.forEach { seed(client, it) }
        assertEquals(visible, inbox(client).map { it.event.type }.toSet())
      }
    }
  }

  @Test
  fun transactionRetryPreservesAnEntryMarkedReadByAnotherClient() =
      materializationRetry(ORDER_PLACED)

  @Test
  fun concurrentCancellationMaterializationPreservesReadState() =
      materializationRetry(ORDER_CANCELLED)

  @Test
  fun concurrentHandoffMaterializationPreservesReadState() =
      materializationRetry(ORDER_READY_FOR_HANDOFF)

  private fun materializationRetry(type: NotificationEventType) = runTest {
    withClients("first" to false, "second" to false) { (first, second) ->
      val email = "retry-${UUID.randomUUID()}@epfl.ch"
      first.auth.signInNewUser(email)
      second.auth.signInWithEmailAndPassword(email, "emulator-password").await()
      val event = seed(first, type, additional = type == ORDER_CANCELLED)
      val staged = CompletableDeferred<Unit>()
      val resume = CountDownLatch(1)
      val attempts = AtomicInteger()
      val firestore = spyk(first.firestore)
      // Transaction references must remain bound to the original Firebase client.
      every { firestore.collection(any()) } answers { first.firestore.collection(firstArg()) }
      every { firestore.runTransaction(any<Transaction.Function<OrderNotification?>>()) } answers
          {
            val operation = firstArg<Transaction.Function<OrderNotification?>>()
            first.firestore.runTransaction { transaction ->
              val result = operation.apply(transaction)
              if (attempts.incrementAndGet() == 1) {
                assertEquals(OrderNotification(event), result)
                staged.complete(Unit)
                check(resume.await(TRANSACTION_GATE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
              }
              result
            }
          }
      val pending =
          async(Dispatchers.Default) {
            NotificationRepositoryFirestore({ first.auth.currentUser?.uid }, firestore)
                .getNotifications()
          }
      try {
        select<Unit> {
          staged.onAwait {}
          pending.onAwait { fail("Processing completed before the conflict: $it") }
        }
        assertEquals(listOf(OrderNotification(event)), inbox(second))
        successful(repo(second).markAsRead(event.id))
      } finally {
        resume.countDown()
      }
      val expected = listOf(OrderNotification(event, true))
      assertEquals(RepositoryResult.Success(expected), pending.await())
      assertTrue("Firestore must retry the conflicted transaction", attempts.get() >= 2)
      assertEquals(expected, inbox(first))
      assertEquals(1, entries(second).get(Source.SERVER).await().size())
    }
  }

  private fun seed(
      client: EmulatorClient,
      type: NotificationEventType = ORDER_PLACED,
      time: Timestamp = EVENT_TIME,
      additional: Boolean = false,
  ): OrderNotificationEvent {
    val uid = client.auth.currentUser!!.uid
    val event =
        OrderNotificationEvent(
            UUID.randomUUID().toString(),
            uid,
            type,
            time.toInstant(),
            additional,
            documentKey(UUID.randomUUID().toString()).takeIf { type == REPLACEMENT_PROPOSED },
        )
    createDocumentAsOwner(Schema.EVENTS, event.id, Schema.eventData(event))
    return event
  }

  private fun entries(client: EmulatorClient) =
      client.firestore.notificationUser(client.auth.currentUser!!.uid).collection(Schema.INBOX)

  private fun repo(client: EmulatorClient) =
      NotificationRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)

  private suspend fun inbox(client: EmulatorClient) = successful(repo(client).getNotifications())

  private fun <T> successful(result: OrderResult<T>): T {
    assertTrue("Unexpected result: $result", result is RepositoryResult.Success)
    return (result as RepositoryResult.Success).data
  }
}

// A shared sub-second fixture catches timestamp precision loss during persistence.
private val EVENT_TIME = Timestamp(100, 123_000)
private const val TRANSACTION_GATE_TIMEOUT_SECONDS = 10L
