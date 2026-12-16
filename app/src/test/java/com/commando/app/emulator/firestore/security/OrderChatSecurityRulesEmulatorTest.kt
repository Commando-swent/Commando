package com.commando.app.emulator.firestore.security

// AI assistance: OpenAI Codex.
import android.os.Looper
import com.commando.app.data.repository.*
import com.commando.app.data.repository.chat.OrderChatRepository
import com.commando.app.data.repository.chat.OrderChatRepositoryFirestore
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.field
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.*
import com.commando.app.model.CHAT_WINDOW_SIZE
import com.commando.app.model.MAX_CHAT_TEXT_LENGTH
import com.commando.app.model.OrderChat
import com.commando.app.model.OrderStatus
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Two-account SDK journeys and malicious writes against production rules. */
@RunWith(RobolectricTestRunner::class)
class OrderChatSecurityRulesEmulatorTest {
  /** SDK cache markers are never authoritative history or authorization results. */
  private fun OrderChatRepository.confirmedChat(id: String) =
      observeChat(id).filter { it !is RepositoryResult.Success || it.data.serverConfirmed }

  private val sent = RepositoryResult.Success(Unit)

  @Test
  fun delayNoticeUsesPersistedOwnerAndSurvivesTerminalRetry() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val id = seed(owner, requester)
      val ownerRepo = repo(owner)
      val requesterRepo = repo(requester)
      assertFailure(OrderError.PermissionDenied, requesterRepo.sendDelayNotice(id, "forged", 10))
      val data =
          mapOf(
              "senderId" to requester.auth.currentUser!!.uid,
              "text" to CHAT_DELAY_FALLBACK,
              "createdAt" to FieldValue.serverTimestamp(),
              "delayMinutes" to 10,
          )
      val messages = requester.firestore.collection("orders").document(id).collection("messages")
      assertPermissionDenied { messages.document("raw-forged").set(data).await() }
      val ownerMessages = owner.firestore.collection("orders").document(id).collection("messages")
      for (invalid in listOf(0, MAX_CHAT_DELAY_MINUTES + 1, 1.5, "10")) {
        assertPermissionDenied {
          ownerMessages
              .document(UUID.randomUUID().toString())
              .set(
                  data +
                      mapOf("senderId" to owner.auth.currentUser!!.uid, "delayMinutes" to invalid)
              )
              .await()
        }
      }
      listOf(
              async { ownerRepo.sendDelayNotice(id, "delay", 10) },
              async { ownerRepo.sendDelayNotice(id, "delay", 10) },
          )
          .awaitAll()
          .forEach { assertEquals(sent, it) }
      val notice =
          (requesterRepo.observeChat(id).first() as RepositoryResult.Success).data.messages.single()
      assertEquals(10, notice.delayMinutes)
      assertEquals(CHAT_DELAY_FALLBACK, notice.text)
      assertFailure(OrderError.InvalidData, ownerRepo.sendDelayNotice(id, "delay", 11))
      for (invalid in listOf(0, MAX_CHAT_DELAY_MINUTES + 1, "10")) {
        createDocumentAsOwner(
            "orders/$id/messages",
            "corrupt-delay",
            mapOf(
                "senderId" to owner.auth.currentUser!!.uid,
                "text" to CHAT_DELAY_FALLBACK,
                "createdAt" to Timestamp.now(),
                "delayMinutes" to invalid,
            ),
        )
        assertFailure(OrderError.InvalidData, requesterRepo.observeChat(id).first())
        deleteDocumentAsOwner("orders/$id/messages/corrupt-delay")
      }
      assertPermissionDenied {
        ownerMessages
            .document("mixed")
            .set(
                data +
                    mapOf(
                        "senderId" to owner.auth.currentUser!!.uid,
                        "text" to "ambiguous",
                    )
            )
            .await()
      }

      updateDocumentAsOwner("orders/$id", mapOf("status" to OrderStatus.DELIVERED.name))
      assertEquals(sent, ownerRepo.sendDelayNotice(id, "delay", 10))
      assertFailure(OrderError.PermissionDenied, ownerRepo.sendDelayNotice(id, "late", 1))
      assertPermissionDenied { ownerMessages.document("delay").update("delayMinutes", 20).await() }
      assertPermissionDenied { ownerMessages.document("delay").delete().await() }
    }
  }

  @Test
  fun tripClosureAllowsCoordinationButTerminalTripsRejectNewDelays() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val id = seed(owner, requester)
      val repository = repo(owner)
      val messages = owner.firestore.collection("orders").document(id).collection("messages")
      assertEquals(sent, repository.sendDelayNotice(id, "confirmed", 5))
      for (status in TripStatus.entries) {
        updateDocumentAsOwner("trips/$id", mapOf("status" to status.name))
        assertEquals(
            if (status.canReportDelay) sent
            else RepositoryResult.Error(OrderError.PermissionDenied),
            repository.sendDelayNotice(id, status.name, 10),
        )
        if (!status.canReportDelay) {
          assertPermissionDenied {
            messages
                .document("raw-${status.name}")
                .set(
                    mapOf(
                        "senderId" to owner.auth.currentUser!!.uid,
                        "text" to CHAT_DELAY_FALLBACK,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "delayMinutes" to 10,
                    )
                )
                .await()
          }
          assertEquals(sent, repository.sendDelayNotice(id, "confirmed", 5))
        }
      }
    }
  }

  @Test
  fun liveConversationRetriesTerminalHistoryAndEndedSession() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val id = seed(owner, requester)
      val ownerRepo = repo(owner)
      val requesterRepo = repo(requester)
      assertEquals(
          RepositoryResult.Success(OrderChat(OrderStatus.ACCEPTED, emptyList())),
          ownerRepo.confirmedChat(id).first(),
      )
      val received =
          async(Dispatchers.IO) {
            withTimeout(20_000) {
              ownerRepo.confirmedChat(id).first {
                it is RepositoryResult.Success && it.data.messages.size == 2
              }
            }
          }
      val messageId = UUID.randomUUID().toString()
      listOf(
              async { requesterRepo.sendMessage(id, messageId, "Hello") },
              async { requesterRepo.sendMessage(id, messageId, "Hello") },
          )
          .awaitAll()
          .forEach { assertEquals(sent, it) }
      assertEquals(sent, ownerRepo.sendMessage(id, "reply", "Hi"))
      val chat = (received.await() as RepositoryResult.Success).data
      assertEquals(listOf("Hello", "Hi"), chat.messages.map { it.text })
      assertEquals(
          listOf(requester.auth.currentUser!!.uid, owner.auth.currentUser!!.uid),
          chat.messages.map { it.senderId },
      )
      assertFailure(OrderError.InvalidData, requesterRepo.sendMessage(id, messageId, "changed"))
      assertFailure(OrderError.InvalidData, ownerRepo.sendMessage(id, messageId, "Hello"))
      val terminal =
          async(Dispatchers.IO) {
            withTimeout(20_000) {
              requesterRepo.confirmedChat(id).first {
                it is RepositoryResult.Success && it.data.status == OrderStatus.DELIVERED
              }
            }
          }
      updateDocumentAsOwner("orders/$id", mapOf("status" to OrderStatus.DELIVERED.name))
      assertEquals(2, (terminal.await() as RepositoryResult.Success).data.messages.size)
      assertEquals(sent, requesterRepo.sendMessage(id, messageId, "Hello"))
      assertFailure(OrderError.PermissionDenied, ownerRepo.sendMessage(id, "late", "Hi"))
      assertEquals(
          chat.messages,
          (repo(requester).confirmedChat(id).first() as RepositoryResult.Success).data.messages,
      )
      val listening = CompletableDeferred<Unit>()
      val ended =
          async(Dispatchers.IO) {
            withTimeout(20_000) {
              ownerRepo
                  .confirmedChat(id)
                  .onEach { listening.complete(Unit) }
                  .first { it is RepositoryResult.Error }
            }
          }
      listening.await()
      owner.auth.signOut()
      shadowOf(Looper.getMainLooper()).idle()
      assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), ended.await())
      assertFailure(OrderError.NotAuthenticated, ownerRepo.sendMessage(id, "late", "text"))
      for (user in listOf(chat.messages.last().senderId, "")) {
        val expired = OrderChatRepositoryFirestore({ user }, owner.firestore)
        assertFailure(OrderError.NotAuthenticated, expired.sendMessage(id, "late", "text"))
        assertFailure(OrderError.NotAuthenticated, expired.confirmedChat(id).first())
      }
    }
  }

  @Test
  fun bothParticipantsSeeAnExpiryWhileTheChatIsOpen() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val id = seed(owner, requester)
      val chats = listOf(owner, requester).map { repo(it).confirmedChat(id) }
      for (chat in chats) {
        assertFalse((chat.first() as RepositoryResult.Success).data.expiredUnpaid)
      }
      updateDocumentAsOwner(
          "orders/$id",
          mapOf("status" to OrderStatus.CANCELLED.name, "expiredUnpaid" to true),
      )
      for (chat in chats) {
        val expired = chat.first { (it as? RepositoryResult.Success)?.data?.expiredUnpaid == true }
        assertEquals(OrderStatus.CANCELLED, (expired as RepositoryResult.Success).data.status)
      }
    }
  }

  @Test
  fun statusesPermissionsValidationAndImmutableMessages() = runTest {
    withClients("owner" to true, "requester" to true, "outsider" to true, "signedOut" to false) {
        (owner, requester, outsider, signedOut) ->
      val id = seed(owner, requester)
      val ref = requester.firestore.collection("orders").document(id).collection("messages")
      val data =
          mapOf(
              "senderId" to requester.auth.currentUser!!.uid,
              "text" to "text",
              "createdAt" to FieldValue.serverTimestamp(),
          )
      for (status in OrderStatus.entries) {
        updateDocumentAsOwner("orders/$id", mapOf("status" to status.name))
        val expected =
            if (status.canSendChat) sent else RepositoryResult.Error(OrderError.PermissionDenied)
        assertEquals(expected, repo(requester).sendMessage(id, status.name, "text"))
        if (!status.canSendChat)
            assertPermissionDenied { ref.document("direct-${status.name}").set(data).await() }
      }
      updateDocumentAsOwner("orders/$id", mapOf("status" to OrderStatus.ACCEPTED.name))
      for (client in listOf(outsider, signedOut)) {
        val messages = client.firestore.collection("orders").document(id).collection("messages")
        assertPermissionDenied { messages.limit(CHAT_WINDOW_SIZE).get(Source.SERVER).await() }
        assertPermissionDenied { messages.document("forged").set(data).await() }
        val expectedError =
            if (client == outsider) OrderError.PermissionDenied else OrderError.NotAuthenticated
        assertFailure(expectedError, repo(client).confirmedChat(id).first())
      }
      for (invalid in
          listOf(
              data + ("senderId" to owner.auth.currentUser!!.uid),
              data + ("createdAt" to Timestamp(0, 0)),
              data + ("extra" to true),
              data - "text",
              data + ("text" to 1),
          )) assertPermissionDenied {
        ref.document(UUID.randomUUID().toString()).set(invalid).await()
      }
      for (text in
          listOf(
              "",
              " \t\n\u00a0\u001c",
              "x".repeat(MAX_CHAT_TEXT_LENGTH + 1),
              "😀".repeat(MAX_CHAT_TEXT_LENGTH / 2 + 1),
          )) {
        assertFailure(OrderError.InvalidData, repo(requester).sendMessage(id, "invalid", text))
        assertPermissionDenied {
          ref.document(UUID.randomUUID().toString()).set(data + ("text" to text)).await()
        }
      }
      assertEquals(
          sent,
          repo(requester).sendMessage(id, "boundary", "😀".repeat(MAX_CHAT_TEXT_LENGTH / 2)),
      )
      for (client in listOf(owner, requester)) {
        val message =
            client.firestore
                .collection("orders")
                .document(id)
                .collection("messages")
                .document("boundary")
        assertTrue(message.get(Source.SERVER).await().exists())
        assertPermissionDenied { message.update("text", "edited").await() }
        assertPermissionDenied { message.delete().await() }
      }
      updateDocumentAsOwner("orders/$id", mapOf("status" to OrderStatus.READY_FOR_HANDOFF.name))
      assertPermissionDenied {
        requester.firestore
            .batch()
            .apply {
              recordDelivery(requester, id, owner.auth.currentUser!!.uid)
              set(ref.document("terminal-batch"), data)
            }
            .commit()
            .await()
      }
      for (field in listOf("senderId", "text", "createdAt")) {
        createDocumentAsOwner(
            "orders/$id/messages",
            "corrupt",
            data + ("createdAt" to Timestamp.now()) + (field to null),
        )
        assertFailure(OrderError.InvalidData, repo(requester).confirmedChat(id).first())
        deleteDocumentAsOwner("orders/$id/messages/corrupt")
      }
      assertPermissionDenied { ref.get(Source.SERVER).await() }
      assertPermissionDenied { ref.limit(CHAT_WINDOW_SIZE + 1).get(Source.SERVER).await() }
      for (invalidId in listOf("", "path/id")) {
        assertFailure(OrderError.InvalidData, repo(requester).sendMessage(invalidId, "id", "text"))
        assertFailure(OrderError.InvalidData, repo(requester).sendMessage(id, invalidId, "text"))
        assertFailure(OrderError.InvalidData, repo(requester).confirmedChat(invalidId).first())
      }
      assertFailure(
          OrderError.NotFound,
          repo(requester).sendMessage(UUID.randomUUID().toString(), "id", "text"),
      )
    }
  }

  @Test
  fun sdkCachedHistoryIsUnconfirmedAndReconnectRetainsTheMessageIdentity() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val id = seed(owner, requester)
      val chat = repo(requester)
      val messageId = UUID.randomUUID().toString()
      assertEquals(sent, chat.sendMessage(id, messageId, "Meet at EPFL"))
      val confirmed = (chat.confirmedChat(id).first() as RepositoryResult.Success).data
      requester.firestore.disableNetwork().await()
      try {
        val cached =
            withContext(Dispatchers.IO) {
              withTimeout(20_000) {
                chat.observeChat(id).first {
                  it is RepositoryResult.Success && !it.data.serverConfirmed
                }
              }
            }
                as RepositoryResult.Success
        assertTrue(cached.data.messages.isEmpty())
      } finally {
        requester.firestore.enableNetwork().await()
      }
      assertEquals(sent, chat.sendMessage(id, messageId, "Meet at EPFL"))
      val refreshed = (chat.confirmedChat(id).first() as RepositoryResult.Success).data
      assertEquals(confirmed, refreshed)
      assertEquals(messageId, refreshed.messages.single().id)
    }
  }

  private fun repo(client: EmulatorClient) =
      OrderChatRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)

  private fun seed(owner: EmulatorClient, requester: EmulatorClient): String {
    val id = UUID.randomUUID().toString()
    createDocumentAsOwner(
        "trips",
        id,
        mapOf("ownerId" to owner.auth.currentUser!!.uid, "status" to "IN_PROGRESS"),
    )
    createDocumentAsOwner(
        "orders",
        id,
        mapOf(
            "tripId" to id,
            "requesterId" to requester.auth.currentUser!!.uid,
            "status" to OrderStatus.ACCEPTED.name,
        ),
    )
    return id
  }

  private fun assertFailure(error: OrderError, result: OrderResult<*>) =
      assertEquals(RepositoryResult.Error(error), result)
}
