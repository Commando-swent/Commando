package com.commando.app.emulator.firestore.security

// AI assistance: Claude Code (#557).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.HandoffDetailsRepositoryFirestore
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.model.MAX_HANDOFF_INSTRUCTIONS_LENGTH
import com.commando.app.model.OrderStatus
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Private handoff instructions (`orders/{orderId}/handoff/details`) against the production rules,
 * through [HandoffDetailsRepositoryFirestore] and direct SDK access (#557).
 */
@RunWith(RobolectricTestRunner::class)
class HandoffDetailsSecurityRulesEmulatorTest {
  private val note = "Room CE 1 515, call when downstairs"
  private val ok = RepositoryResult.Success(Unit)
  private val denied = RepositoryResult.Error(OrderError.PermissionDenied)

  private class Setup(
      val owner: EmulatorClient,
      val requester: EmulatorClient,
      val otherRequester: EmulatorClient,
      val outsider: EmulatorClient,
      val signedOut: EmulatorClient,
      val orderId: String,
  ) {
    fun details(client: EmulatorClient, documentId: String = "details") =
        client.firestore
            .collection("orders")
            .document(orderId)
            .collection("handoff")
            .document(documentId)
  }

  private fun repo(client: EmulatorClient) =
      HandoffDetailsRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)

  private fun fields(vararg changes: Pair<String, Any?>) =
      mapOf("instructions" to note, "updatedAt" to FieldValue.serverTimestamp()) + changes

  /** An order in [status] on the owner's trip, plus another requester's order on the same trip. */
  private suspend fun withOrder(status: OrderStatus, test: suspend (Setup) -> Unit) {
    withClients(
        "owner" to true,
        "requester" to true,
        "other" to true,
        "outsider" to true,
        "signedOut" to false,
    ) { (owner, requester, other, outsider, signedOut) ->
      val id = owner.app.name
      createDocumentAsOwner("trips", id, mapOf("ownerId" to owner.auth.currentUser!!.uid))
      for ((orderId, client) in listOf(id to requester, "$id-other" to other)) {
        createDocumentAsOwner(
            "orders",
            orderId,
            mapOf(
                "tripId" to id,
                "requesterId" to client.auth.currentUser!!.uid,
                "status" to status.name,
            ),
        )
      }
      test(Setup(owner, requester, other, outsider, signedOut, id))
    }
  }

  private fun Setup.setStatus(status: OrderStatus) =
      updateDocumentAsOwner("orders/$orderId", mapOf("status" to status.name))

  @Test
  fun activeOrderInstructionsAreWrittenByTheRequesterAndReadByBothParticipants() = runTest {
    for (status in listOf(OrderStatus.ACCEPTED, OrderStatus.READY_FOR_HANDOFF)) {
      withOrder(status) { s ->
        assertEquals(RepositoryResult.Success(""), repo(s.requester).get(s.orderId))
        assertEquals(ok, repo(s.requester).save(s.orderId, "  $note "))
        for (reader in listOf(s.requester, s.owner)) {
          assertEquals(RepositoryResult.Success(note), repo(reader).get(s.orderId))
        }
        val longest = "x".repeat(MAX_HANDOFF_INSTRUCTIONS_LENGTH)
        assertEquals(ok, repo(s.requester).save(s.orderId, longest))
        assertEquals(RepositoryResult.Success(longest), repo(s.owner).get(s.orderId))
        assertEquals(ok, repo(s.requester).save(s.orderId, ""))
        assertEquals(RepositoryResult.Success(""), repo(s.owner).get(s.orderId))
      }
    }
  }

  @Test
  fun pendingOrderKeepsInstructionsClosedToBothParticipants() = runTest {
    withOrder(OrderStatus.PENDING) { s ->
      for (client in listOf(s.requester, s.owner)) {
        assertEquals(denied, repo(client).get(s.orderId))
      }
      assertEquals(denied, repo(s.requester).save(s.orderId, note))
      assertPermissionDenied("pending direct write") {
        s.details(s.requester).set(fields()).await()
      }
    }
  }

  @Test
  fun endedOrderClosesInstructionsToBothParticipants() = runTest {
    for (ended in listOf(OrderStatus.DELIVERED, OrderStatus.CANCELLED, OrderStatus.REJECTED)) {
      withOrder(OrderStatus.ACCEPTED) { s ->
        assertEquals(ok, repo(s.requester).save(s.orderId, note))
        s.setStatus(ended)
        for (client in listOf(s.requester, s.owner)) {
          assertEquals("$ended read", denied, repo(client).get(s.orderId))
        }
        assertEquals("$ended write", denied, repo(s.requester).save(s.orderId, "changed"))
      }
    }
  }

  @Test
  fun nonParticipantsCannotReadOrWrite() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      assertEquals(ok, repo(s.requester).save(s.orderId, note))
      for (client in listOf(s.otherRequester, s.outsider)) {
        assertEquals(denied, repo(client).get(s.orderId))
        assertEquals(denied, repo(client).save(s.orderId, "mine"))
      }
      assertEquals(
          RepositoryResult.Error(OrderError.NotAuthenticated),
          repo(s.signedOut).get(s.orderId),
      )
      assertPermissionDenied("signed-out read") {
        s.details(s.signedOut).get(Source.SERVER).await()
      }
      assertPermissionDenied("signed-out write") { s.details(s.signedOut).set(fields()).await() }
      assertEquals(RepositoryResult.Success(note), repo(s.owner).get(s.orderId))
    }
  }

  @Test
  fun tripOwnerReadsButCannotWrite() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      assertEquals(denied, repo(s.owner).save(s.orderId, note))
      assertPermissionDenied("owner direct write") { s.details(s.owner).set(fields()).await() }
      assertEquals(RepositoryResult.Success(""), repo(s.owner).get(s.orderId))
    }
  }

  @Test
  fun directRequesterWritesOutsideTheContractAreDenied() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      val invalid =
          mapOf(
              "other document" to { s.details(s.requester, "notes").set(fields()) },
              "extra field" to { s.details(s.requester).set(fields("address" to "home")) },
              "too long" to
                  {
                    s.details(s.requester)
                        .set(
                            fields(
                                "instructions" to "x".repeat(MAX_HANDOFF_INSTRUCTIONS_LENGTH + 1)
                            )
                        )
                  },
              "not a string" to { s.details(s.requester).set(fields("instructions" to 42)) },
              "list" to { s.details(s.requester).set(fields("instructions" to listOf(note))) },
              "client time" to
                  {
                    s.details(s.requester).set(fields("updatedAt" to Timestamp(1, 0)))
                  },
              "missing time" to { s.details(s.requester).set(mapOf("instructions" to note)) },
          )
      for ((case, write) in invalid) assertPermissionDenied(case) { write().await() }
      s.details(s.requester).set(fields()).await()
      assertPermissionDenied("delete") { s.details(s.requester).delete().await() }
      assertPermissionDenied("list") {
        s.requester.firestore.collection("orders/${s.orderId}/handoff").get(Source.SERVER).await()
      }
    }
  }

  @Test
  fun unverifiedRequesterReadsButCannotWrite() = runTest {
    withClients("owner" to true, "unverified" to false) { (owner, unverified) ->
      val uid = unverified.auth.signInNewUser(verified = false)
      val id = owner.app.name
      createDocumentAsOwner("trips", id, mapOf("ownerId" to owner.auth.currentUser!!.uid))
      createDocumentAsOwner(
          "orders",
          id,
          mapOf("tripId" to id, "requesterId" to uid, "status" to "ACCEPTED"),
      )
      assertEquals(RepositoryResult.Success(""), repo(unverified).get(id))
      assertEquals(denied, repo(unverified).save(id, note))
    }
  }

  @Test
  fun tooLongInstructionsAreRefusedBeforeAnyWrite() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      val tooLong = "x".repeat(MAX_HANDOFF_INSTRUCTIONS_LENGTH + 1)
      assertEquals(
          RepositoryResult.Error(OrderError.InvalidData),
          repo(s.requester).save(s.orderId, tooLong),
      )
      assertEquals(RepositoryResult.Success(""), repo(s.owner).get(s.orderId))
    }
  }

  @Test
  fun otherHandoffDocumentsAreNotReadable() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      createDocumentAsOwner("orders/${s.orderId}/handoff", "notes", mapOf("instructions" to note))
      for (client in listOf(s.requester, s.owner)) {
        assertPermissionDenied("other document read") {
          s.details(client, "notes").get(Source.SERVER).await()
        }
      }
    }
  }

  @Test
  fun malformedServerValuesReadAsNone() = runTest {
    for (value in listOf<Any>("x".repeat(MAX_HANDOFF_INSTRUCTIONS_LENGTH + 1), 42)) {
      withOrder(OrderStatus.ACCEPTED) { s ->
        createDocumentAsOwner(
            "orders/${s.orderId}/handoff",
            "details",
            mapOf("instructions" to value),
        )
        assertEquals(RepositoryResult.Success(""), repo(s.owner).get(s.orderId))
      }
    }
  }

  @Test
  fun resultOfAnEndedSessionIsDiscarded() = runTest {
    withOrder(OrderStatus.ACCEPTED) { s ->
      val uid = s.requester.auth.currentUser!!.uid
      var calls = 0
      val switching =
          HandoffDetailsRepositoryFirestore(
              { if (calls++ == 0) uid else "next" },
              s.requester.firestore,
          )
      assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), switching.get(s.orderId))
    }
  }
}
