package com.commando.app.emulator.firestore.security

// AI assistance: OpenAI Codex; open-order counter fixture (#449) and offline publish (#463):
// Claude Code.
import com.commando.app.data.repository.location.CommandoPositionRepositoryFirestore
import com.commando.app.model.CommandoPosition
import com.commando.app.model.NotificationEventType
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Direct SDK attacks and real repository listeners against the production rules. */
@RunWith(RobolectricTestRunner::class)
class CommandoPositionSecurityRulesEmulatorTest {
  @Test
  fun ownerPublishesReplacesAndDeletesOnePositionWhileOutsidersCannotWrite() = runTest {
    withClients("owner" to true, "other" to true, "out" to false) { (owner, other, out) ->
      val trip = trip(owner)
      val uid = owner.auth.currentUser!!.uid
      val repo = repo(owner)
      val first = fix()
      repo.publish(trip, first)
      val ref = owner.firestore.collection("commandoPositions").document(uid)
      assertEquals(first.latitude, ref.get(Source.SERVER).await().getDouble("latitude"))
      val replacement = first.copy(latitude = 46.53, capturedAt = fix().capturedAt)
      repo.publish(trip, replacement)
      assertEquals(replacement.latitude, ref.get(Source.SERVER).await().getDouble("latitude"))
      for (client in listOf(other, out)) {
        val foreign = client.firestore.collection("commandoPositions").document(uid)
        assertPermissionDenied { foreign.delete().await() }
        assertPermissionDenied { foreign.set(data(trip)).await() }
      }
      assertPermissionDenied {
        out.firestore.collection("commandoPositions").document(uid).get(Source.SERVER).await()
      }
      assertPermissionDenied {
        owner.firestore.collection("commandoPositions").get(Source.SERVER).await()
      }
      repo.stopSharing()
      assertFalse(ref.get(Source.SERVER).await().exists())
    }
  }

  @Test
  fun offlinePublishIsNeverSentLaterWithAStalePosition() = runTest {
    withClients("owner" to true) { (owner) ->
      val trip = trip(owner)
      val repo = repo(owner)
      val first = fix()
      repo.publish(trip, first)
      owner.firestore.disableNetwork().await()
      val started = System.nanoTime()
      val published =
          withContext(Dispatchers.Default) {
            runCatching { withTimeout(20_000) { repo.publish(trip, first.copy(latitude = 46.53)) } }
          }
      println(
          "Offline publish ${published.isSuccess} after ${(System.nanoTime() - started) / 1_000_000} ms"
      )
      // disableNetwork does not gate transaction RPCs, so the write may land at once or fail, but
      // nothing may stay queued: a queued batch would keep this pending until the network returns.
      withContext(Dispatchers.Default) {
        withTimeout(5_000) { owner.firestore.waitForPendingWrites().await() }
      }
      owner.firestore.enableNetwork().await()
      val ref =
          owner.firestore.collection("commandoPositions").document(owner.auth.currentUser!!.uid)
      val expected = if (published.isSuccess) 46.53 else first.latitude
      assertEquals(expected, ref.get(Source.SERVER).await().getDouble("latitude"))
    }
  }

  @Test
  fun onlyFreshValidOwnerTripWritesWithServerTimestampAreAccepted() = runTest {
    withClients("owner" to true, "other" to true) { (owner, other) ->
      val own = trip(owner)
      val foreign = trip(other)
      val ref =
          owner.firestore.collection("commandoPositions").document(owner.auth.currentUser!!.uid)
      for (change in
          listOf(
              mapOf("latitude" to 91.0),
              mapOf("longitude" to Double.NaN),
              mapOf("accuracyMeters" to -1.0),
              mapOf("accuracyMeters" to Double.POSITIVE_INFINITY),
              mapOf("capturedAt" to Timestamp(Instant.now().minusSeconds(121))),
              mapOf("capturedAt" to Timestamp(Instant.now().plusSeconds(60))),
              mapOf("updatedAt" to Timestamp(0, 0)),
              mapOf("tripId" to foreign),
              mapOf("tripId" to "missing"),
              mapOf("extra" to true),
          )) {
        assertPermissionDenied {
          owner.firestore
              .batch()
              .set(ref, data(own) + change)
              .set(
                  ref.collection("discovery").document("consent"),
                  mapOf(
                      "enabled" to false,
                      "tripId" to own,
                      "updatedAt" to FieldValue.serverTimestamp(),
                  ),
              )
              .commit()
              .await()
        }
      }
      repo(owner).publish(own, fix())
      assertTrue(ref.get(Source.SERVER).await().exists())
      updateDocumentAsOwner("trips/$own", mapOf("status" to "COMPLETED"))
      assertPermissionDenied { ref.set(data(own)).await() }
    }
  }

  @Test
  fun onlyAnActiveOrderWitnessAllowsTrackingIncludingAfterTripClosure() = runTest {
    withClients("owner" to true, "requester" to true, "outsider" to true) {
        (owner, requester, outsider) ->
      val trip = trip(owner)
      val uid = owner.auth.currentUser!!.uid
      repo(owner).publish(trip, fix())
      val position = requester.firestore.collection("commandoPositions").document(uid)
      assertPermissionDenied { position.get(Source.SERVER).await() }
      assertPermissionDenied { repo(outsider).observe(uid).first() }
      val orderId = order(requester, trip)
      owner.firestore
          .collection("trips")
          .document(trip)
          .update(mapOf("status" to "IN_PROGRESS", "updatedAt" to FieldValue.serverTimestamp()))
          .await()
      assertPermissionDenied { position.get(Source.SERVER).await() }
      assertPermissionDenied { repo(outsider).observe(uid, orderId).first() }
      val received = repo(requester).observe(uid, orderId).filterNotNull().first()
      assertEquals(46.52, received.latitude, 0.0)
      for (status in listOf("PENDING", "ACCEPTED", "READY_FOR_HANDOFF")) {
        replaceOrder(orderId, requester, trip, status)
        assertTrue(position.get(Source.SERVER).await().exists())
      }
      for (status in listOf("REJECTED", "CANCELLED", "DELIVERED")) {
        replaceOrder(orderId, requester, trip, status)
        assertPermissionDenied { position.get(Source.SERVER).await() }
      }
      val pointer = position.collection("viewers").document(requester.auth.currentUser!!.uid)
      assertPermissionDenied { pointer.set(mapOf("orderId" to orderId)).await() }
      assertPermissionDenied {
        outsider.firestore
            .collection("commandoPositions")
            .document(uid)
            .collection("viewers")
            .document(requester.auth.currentUser!!.uid)
            .get(Source.SERVER)
            .await()
      }
    }
  }

  @Test
  fun anActiveOrderOnAnotherTripCannotReadTheSharedTripPosition() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val orderedTrip = trip(owner)
      val sharedTrip = trip(owner)
      val orderOnOtherTrip = order(requester, orderedTrip)
      val uid = owner.auth.currentUser!!.uid
      repo(owner).publish(sharedTrip, fix())
      val position = requester.firestore.collection("commandoPositions").document(uid)
      val witness = position.collection("viewers").document(requester.auth.currentUser!!.uid)
      witness.set(mapOf("orderId" to orderOnOtherTrip)).await()
      assertPermissionDenied { position.get(Source.SERVER).await() }
      witness.set(mapOf("orderId" to order(requester, sharedTrip))).await()
      assertTrue(position.get(Source.SERVER).await().exists())
    }
  }

  @Test
  fun missingPositionsAreReadableOnlyByTheOwnerOrAnActiveOrderRequester() = runTest {
    withClients("owner" to true, "requester" to true, "stranger" to true, "out" to false) {
        (owner, requester, stranger, out) ->
      val trip = trip(owner)
      val uid = owner.auth.currentUser!!.uid
      val requesterPosition = requester.firestore.collection("commandoPositions").document(uid)
      requesterPosition
          .collection("viewers")
          .document(requester.auth.currentUser!!.uid)
          .set(mapOf("orderId" to order(requester, trip)))
          .await()
      assertFalse(
          owner.firestore
              .collection("commandoPositions")
              .document(uid)
              .get(Source.SERVER)
              .await()
              .exists()
      )
      assertFalse(requesterPosition.get(Source.SERVER).await().exists())
      for (client in listOf(stranger, out)) {
        val position = client.firestore.collection("commandoPositions").document(uid)
        assertPermissionDenied { position.get(Source.SERVER).await() }
      }
      repo(owner).publish(trip, fix())
      assertPermissionDenied {
        stranger.firestore.collection("commandoPositions").document(uid).get(Source.SERVER).await()
      }
      repo(owner).stopSharing()
      assertFalse(requesterPosition.get(Source.SERVER).await().exists())
      assertPermissionDenied {
        stranger.firestore.collection("commandoPositions").document(uid).get(Source.SERVER).await()
      }
    }
  }

  @Test
  fun liveObservationReceivesServerFix() = runTest {
    withClients("owner" to true) { (owner) ->
      val trip = trip(owner)
      val uid = owner.auth.currentUser!!.uid
      val next = async { repo(owner).observe(uid).filterNotNull().first() }
      val position = fix()
      repo(owner).publish(trip, position)
      assertEquals(position, next.await())
    }
  }

  @Test
  fun terminalOrderRevokesAnAlreadyOpenObservationWithoutAnotherPositionWrite() = runTest {
    withContext(Dispatchers.Default) {
      withClients("owner" to true, "requester" to true) { (owner, requester) ->
        val trip = trip(owner)
        val uid = owner.auth.currentUser!!.uid
        repo(owner).publish(trip, fix())
        val orderId = order(requester, trip)
        updateDocumentAsOwner("trips/$trip", mapOf("openOrderCount" to 1L)) // the seeded order
        owner.firestore
            .collection("trips")
            .document(trip)
            .update(mapOf("status" to "IN_PROGRESS", "updatedAt" to FieldValue.serverTimestamp()))
            .await()
        val ready = CompletableDeferred<Unit>()
        val revoked = CompletableDeferred<FirebaseFirestoreException>()
        val observation = launch {
          try {
            repo(requester).observe(uid, orderId).collect { if (it != null) ready.complete(Unit) }
          } catch (error: FirebaseFirestoreException) {
            revoked.complete(error)
          }
        }
        try {
          withTimeout(10_000) { ready.await() }
          assertTrue(observation.isActive)
          requester.firestore
              .runBatch {
                it.update(
                    requester.firestore.collection("orders").document(orderId),
                    "status",
                    "CANCELLED",
                )
                it.moveOpenOrderCount(requester, trip, orderId, -1)
                val type = NotificationEventType.ORDER_CANCELLED
                for ((recipient, additional) in
                    listOf(requester.auth.currentUser!!.uid to false, uid to true)) {
                  it.set(
                      requester.firestore
                          .collection("orderEvents")
                          .document(type.eventId(orderId, recipient.takeIf { additional })),
                      mapOf(
                          "orderId" to orderId,
                          "recipientId" to recipient,
                          "type" to type.name,
                          "occurredAt" to FieldValue.serverTimestamp(),
                      ),
                  )
                }
              }
              .await()
          val error = withTimeout(10_000) { revoked.await() }
          observation.join()
          assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, error.code)
          assertTrue(observation.isCompleted)
        } finally {
          observation.cancelAndJoin()
        }
      }
    }
  }

  @Test
  fun discoveryRequiresSeparateOptInAndRejectsGuestsUnscopedQueriesAndForgedConsent() = runTest {
    withClients("owner" to true, "viewer" to true, "guest" to false) { (owner, viewer, guest) ->
      val trip = trip(owner)
      val uid = owner.auth.currentUser!!.uid
      val publisher = repo(owner)
      fun position(client: EmulatorClient) =
          client.firestore.collection("commandoPositions").document(uid)
      publisher.publish(trip, fix())
      assertPermissionDenied { position(viewer).get(Source.SERVER).await() }
      assertPermissionDenied { position(guest).get(Source.SERVER).await() }
      val consent = position(viewer).collection("discovery").document("consent")
      assertPermissionDenied {
        consent
            .set(
                mapOf(
                    "enabled" to true,
                    "tripId" to trip,
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            )
            .await()
      }
      assertPermissionDenied {
        position(guest).collection("discovery").document("consent").get(Source.SERVER).await()
      }
      publisher.publishForDiscovery(trip, fix())
      assertTrue(position(viewer).get(Source.SERVER).await().exists())
      assertNotNull(repo(viewer).observeDiscovery(uid, trip).filterNotNull().first())
      assertPermissionDenied {
        viewer.firestore
            .collection("commandoPositions")
            .document(uid)
            .update("discoverable", true)
            .await()
      }
      assertPermissionDenied {
        owner.firestore
            .collection("commandoPositions")
            .document(uid)
            .update("discoverable", "yes")
            .await()
      }
      assertPermissionDenied {
        viewer.firestore.collection("commandoPositions").get(Source.SERVER).await()
      }
      publisher.publish(trip, fix())
      assertPermissionDenied { position(viewer).get(Source.SERVER).await() }
      assertPermissionDenied {
        viewer.firestore.collection("commandoPositions").document(uid).get(Source.SERVER).await()
      }
      publisher.publishForDiscovery(trip, fix())
      updateDocumentAsOwner("trips/$trip", mapOf("status" to "IN_PROGRESS"))
      assertPermissionDenied { position(viewer).get(Source.SERVER).await() }
    }
  }

  @Test
  fun discoveryPublicationRequiresBothPositionAndConsentInTheSameBatch() = runTest {
    withClients("owner" to true, "other" to true, "viewer" to true) { (owner, other, viewer) ->
      val ownTrip = trip(owner)
      val foreignTrip = trip(other)
      val uid = owner.auth.currentUser!!.uid
      val position = owner.firestore.collection("commandoPositions").document(uid)
      val consent = position.collection("discovery").document("consent")
      fun consentData(tripId: String) =
          mapOf(
              "enabled" to true,
              "tripId" to tripId,
              "updatedAt" to FieldValue.serverTimestamp(),
          )
      // Neither initial document can be created on its own.
      assertPermissionDenied { consent.set(consentData(ownTrip)).await() }
      assertPermissionDenied { position.set(data(ownTrip)).await() }
      repo(owner).publishForDiscovery(ownTrip, fix())
      assertTrue(
          viewer.firestore
              .collection("commandoPositions")
              .document(uid)
              .get(Source.SERVER)
              .await()
              .exists()
      )
      // Nor can an existing consent or position be independently refreshed.
      assertPermissionDenied { consent.set(consentData(ownTrip)).await() }
      assertPermissionDenied { position.set(data(ownTrip)).await() }
      for (invalidTrip in listOf(foreignTrip, "missing", "invalid/trip", "")) {
        assertPermissionDenied {
          owner.firestore
              .batch()
              .set(position, data(ownTrip))
              .set(consent, consentData(invalidTrip))
              .commit()
              .await()
        }
      }
      // Denied writes leave the previous valid pair intact; ordinary publication revokes discovery.
      assertEquals(ownTrip, consent.get(Source.SERVER).await().getString("tripId"))
      repo(owner).publish(ownTrip, fix())
      assertFalse(consent.get(Source.SERVER).await().getBoolean("enabled")!!)
      assertPermissionDenied {
        viewer.firestore.collection("commandoPositions").document(uid).get(Source.SERVER).await()
      }
    }
  }

  @Test
  fun discoveryDeniesConsentForADifferentTripEvenWhenTheOwnerMatches() = runTest {
    withClients("owner" to true, "viewer" to true) { (owner, viewer) ->
      val consentTrip = trip(owner)
      val positionTrip = trip(owner)
      val uid = owner.auth.currentUser!!.uid
      repo(owner).publishForDiscovery(positionTrip, fix())
      // Seed legacy/corrupt server state directly: current client rules reject this write.
      updateDocumentAsOwner(
          "commandoPositions/$uid/discovery/consent",
          mapOf("tripId" to consentTrip),
      )
      assertPermissionDenied {
        viewer.firestore.collection("commandoPositions").document(uid).get(Source.SERVER).await()
      }
    }
  }

  @Test
  fun discoveryDeniesAPublishedTripWhoseDepartureHasPassed() = runTest {
    withClients("owner" to true, "viewer" to true) { (owner, viewer) ->
      val tripId = trip(owner)
      val uid = owner.auth.currentUser!!.uid
      repo(owner).publishForDiscovery(tripId, fix())
      val position = viewer.firestore.collection("commandoPositions").document(uid)
      assertTrue(position.get(Source.SERVER).await().exists())
      // Keep PUBLISHED, changing only departure time to isolate the authorization condition.
      updateDocumentAsOwner(
          "trips/$tripId",
          mapOf("scheduledAt" to Timestamp(Instant.now().minusSeconds(1))),
      )
      assertPermissionDenied { position.get(Source.SERVER).await() }
    }
  }

  private fun repo(client: EmulatorClient) =
      CommandoPositionRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)

  private fun fix() =
      CommandoPosition(
          46.52,
          6.56,
          30.0,
          // A received fix predates publication; do not assume identical clocks across JVMs.
          Instant.now().minusSeconds(1).let { it.minusNanos((it.nano % 1000).toLong()) },
      )

  private fun data(tripId: String) =
      mapOf(
          "tripId" to tripId,
          "latitude" to 46.52,
          "longitude" to 6.56,
          "accuracyMeters" to 30.0,
          "capturedAt" to Timestamp(Instant.now()),
          "updatedAt" to FieldValue.serverTimestamp(),
      )

  private fun order(requester: EmulatorClient, trip: String): String =
      UUID.randomUUID().toString().also { id ->
        createDocumentAsOwner(
            "orders",
            id,
            mapOf(
                "requesterId" to requester.auth.currentUser!!.uid,
                "tripId" to trip,
                "status" to "PENDING",
            ),
        )
      }

  private fun replaceOrder(id: String, requester: EmulatorClient, trip: String, status: String) {
    updateDocumentAsOwner(
        "orders/$id",
        mapOf(
            "requesterId" to requester.auth.currentUser!!.uid,
            "tripId" to trip,
            "status" to status,
        ),
    )
  }

  private suspend fun trip(owner: EmulatorClient): String {
    val now = Instant.now()
    val location = mapOf("name" to "Migros EPFL", "latitude" to 46.52, "longitude" to 6.56)
    return owner.firestore
        .collection("trips")
        .add(
            mapOf(
                "ownerId" to owner.auth.currentUser!!.uid,
                "store" to location,
                "storeIds" to listOf("migros"),
                "capacity" to 10,
                "acceptedOrderCount" to 0,
                "handoffLocation" to location,
                "status" to "PUBLISHED",
                "scheduledAt" to Timestamp(now.plusSeconds(3600)),
                "returnAt" to Timestamp(now.plusSeconds(7200)),
                "createdAt" to Timestamp(now),
                "updatedAt" to Timestamp(now),
                "openOrderCount" to 0,
            )
        )
        .await()
        .id
  }
}
