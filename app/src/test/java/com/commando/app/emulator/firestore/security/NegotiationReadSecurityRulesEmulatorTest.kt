package com.commando.app.emulator.firestore.security

// AI assistance: OpenAI Codex. Real SDK transaction against production read rules.
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FirebaseNegotiationSource
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderNegotiationRepositoryFirestore
import com.commando.app.data.repository.orders.firestoreItems
import com.commando.app.model.OfferStatus
import com.commando.app.ui.orders.NegotiationFixture
import com.google.firebase.Timestamp
import com.google.firebase.functions.FirebaseFunctions
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NegotiationReadSecurityRulesEmulatorTest {
  @Test
  fun coherentReadSurvivesRepositoryRecreationAndDeniesOutsiders() = runTest {
    withClients("negotiation-owner" to true, "negotiation-requester" to true, "outsider" to true) {
        clients ->
      val owner = clients[0]
      val requester = clients[1]
      val id = UUID.randomUUID().toString()
      val tripId = UUID.randomUUID().toString()
      val location = mapOf("name" to "EPFL", "latitude" to 46.52, "longitude" to 6.56)
      val time = Timestamp.now()
      createDocumentAsOwner(
          "trips",
          tripId,
          mapOf(
              "ownerId" to owner.auth.currentUser!!.uid,
              "store" to location,
              "handoffLocation" to location,
              "scheduledAt" to time,
              "createdAt" to time,
              "updatedAt" to time,
              "status" to "PUBLISHED",
          ),
      )
      val base = NegotiationFixture.order
      createDocumentAsOwner(
          "orders",
          id,
          mapOf(
              "tripId" to tripId,
              "requesterId" to requester.auth.currentUser!!.uid,
              "items" to base.items.firestoreItems(),
              "commissionCents" to 300L,
              "status" to "PENDING",
              "createdAt" to time,
          ),
      )
      fun repository(client: EmulatorClient) =
          OrderNegotiationRepositoryFirestore(
              { client.auth.currentUser?.uid },
              FirebaseNegotiationSource(
                  client.firestore,
                  FirebaseFunctions.getInstance(client.app, "europe-west6"),
              ),
          )
      for (actor in listOf(owner, requester)) {
        val first = repository(actor).get(id) as RepositoryResult.Success
        assertEquals(OfferStatus.OPEN, first.data.status)
        assertEquals(first, repository(actor).get(id))
      }
      updateDocumentAsOwner(
          "orders/$id",
          mapOf(
              "status" to "ACCEPTED",
              "agreedTerms" to
                  mapOf(
                      "revision" to 0L,
                      "feeCents" to 300L,
                      "proposerId" to requester.auth.currentUser!!.uid,
                      "acceptedBy" to owner.auth.currentUser!!.uid,
                      "location" to "EPFL",
                      "at" to time,
                      "totalCents" to
                          base.items.sumOf { it.quantity.toLong() * it.unitPriceCents } + 300L,
                  ),
          ),
      )
      val accepted = repository(requester).get(id) as RepositoryResult.Success
      assertEquals(OfferStatus.AGREED, accepted.data.status)
      assertEquals(300, accepted.data.checkoutOrder?.commissionCents)
      assertEquals(accepted, repository(owner).get(id))
      assertEquals(
          RepositoryResult.Error(OrderError.PermissionDenied),
          repository(clients[2]).get(id),
      )
    }
  }
}
