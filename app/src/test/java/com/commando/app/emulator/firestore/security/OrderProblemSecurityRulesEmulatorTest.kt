package com.commando.app.emulator.firestore.security

// AI assistance: Claude Code. Rules for orderProblems/{orderId}, written by the trusted callable.
import com.google.firebase.Timestamp
import com.google.firebase.firestore.Source
import java.util.UUID
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OrderProblemSecurityRulesEmulatorTest {
  @Test
  fun participantsReadReportsButOnlyTheServerWritesThem() = runTest {
    withClients(
        "problem-owner" to true,
        "problem-requester" to true,
        "problem-outsider" to true,
        "problem-signed-out" to false,
    ) { clients ->
      val (owner, requester, outsider, signedOut) = clients
      val orderId = UUID.randomUUID().toString()
      val tripId = UUID.randomUUID().toString()
      createDocumentAsOwner("trips", tripId, mapOf("ownerId" to owner.auth.currentUser!!.uid))
      createDocumentAsOwner(
          "orders",
          orderId,
          mapOf(
              "tripId" to tripId,
              "requesterId" to requester.auth.currentUser!!.uid,
              "status" to "READY_FOR_HANDOFF",
          ),
      )
      val report =
          mapOf(
              "type" to "NO_SHOW",
              "description" to "Nobody here",
              "reporterId" to requester.auth.currentUser!!.uid,
              "status" to "OPEN",
              "createdAt" to Timestamp.now(),
          )
      createDocumentAsOwner("orderProblems", orderId, report)

      for (participant in listOf(owner, requester)) {
        val read =
            participant.firestore
                .collection("orderProblems")
                .document(orderId)
                .get(Source.SERVER)
                .await()
        assertEquals("NO_SHOW", read.getString("type"))
      }
      for ((name, denied) in listOf("outsider" to outsider, "signed-out" to signedOut)) {
        assertPermissionDenied("$name get") {
          denied.firestore.collection("orderProblems").document(orderId).get(Source.SERVER).await()
        }
      }
      for ((name, client) in
          listOf("owner" to owner, "requester" to requester, "outsider" to outsider)) {
        val problems = client.firestore.collection("orderProblems")
        assertPermissionDenied("$name list") { problems.get(Source.SERVER).await() }
        assertPermissionDenied("$name create") {
          problems.document(UUID.randomUUID().toString()).set(report).await()
        }
        assertPermissionDenied("$name update") {
          problems.document(orderId).update("status", "RESOLVED").await()
        }
        assertPermissionDenied("$name delete") { problems.document(orderId).delete().await() }
      }
    }
  }
}
