package com.commando.app.emulator.firestore.security

import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.ReceiptRepositoryFirestore
import com.commando.app.data.repository.parseEmulatorHostAndPort
import com.commando.app.emulator.auth.FirebaseAuthEmulator
import com.commando.app.model.MAX_PRODUCT_PHOTO_BYTES
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Real client writes and participant reads against the production receipt rules. */
@RunWith(RobolectricTestRunner::class)
class ReceiptSecurityRulesEmulatorTest {
  private val photo = byteArrayOf(1, 2, 3)
  private val ok = RepositoryResult.Success(Unit)
  private val denied = RepositoryResult.Error(OrderError.PermissionDenied)
  private val seededTrips = mutableSetOf<String>()

  private fun repo(client: EmulatorClient) =
      ReceiptRepositoryFirestore({ client.auth.currentUser?.uid }, { client.firestore })

  private fun ref(client: EmulatorClient, id: String) =
      client.firestore.collection("orders/$id/receipts").document("current")

  private fun fields(trip: String, bytes: Any = Blob.fromBytes(photo)) =
      mapOf("tripId" to trip, "photo" to bytes, "updatedAt" to FieldValue.serverTimestamp())

  private fun seed(
      owner: EmulatorClient,
      requester: EmulatorClient,
      id: String,
      trip: String,
      status: String = "ACCEPTED",
  ) {
    if (seededTrips.add(trip))
        createDocumentAsOwner("trips", trip, mapOf("ownerId" to owner.auth.currentUser!!.uid))
    createDocumentAsOwner(
        "orders",
        id,
        mapOf(
            "tripId" to trip,
            "requesterId" to requester.auth.currentUser!!.uid,
            "status" to status,
        ),
    )
  }

  @Test
  fun cancelledOfflineReplacementNeverReplaysOverConfirmedReceipts() =
      FirebaseAuthEmulator.runTest {
        withClients("requester" to true) { (requester) ->
          val endpoint =
              checkNotNull(System.getenv("FIRESTORE_EMULATOR_HOST")).parseEmulatorHostAndPort()
          ReceiptConnectionProxy(endpoint).use { connection ->
            withClients("owner" to true, firestoreEndpointOverride = connection.address) { (owner)
              ->
              val trip = owner.app.name
              val ids = listOf("$trip-first", "$trip-second")
              ids.forEach { seed(owner, requester, it, trip) }
              assertEquals(ok, repo(owner).save(trip, ids, photo))
              ids.forEach {
                assertArrayEquals(
                    photo,
                    (repo(requester).load(it) as RepositoryResult.Success).data,
                )
              }
              owner.firestore.disableNetwork().await()
              connection.disconnect()
              val replacement = byteArrayOf(9, 8, 7)
              val upload =
                  async(start = CoroutineStart.UNDISPATCHED) {
                    repo(owner).save(trip, ids, replacement)
                  }
              try {
                withTimeoutOrNull(1500) { upload.join() }
                upload.cancelAndJoin()
              } finally {
                connection.reconnect()
                owner.firestore.enableNetwork().await()
              }
              withTimeout(10000) { owner.firestore.waitForPendingWrites().await() }
              ids.forEach {
                assertArrayEquals(
                    photo,
                    (repo(requester).load(it) as RepositoryResult.Success).data,
                )
              }
              assertEquals(ok, repo(owner).save(trip, ids, replacement))
              ids.forEach {
                assertArrayEquals(
                    replacement,
                    (repo(requester).load(it) as RepositoryResult.Success).data,
                )
              }
            }
          }
        }
      }

  @Test
  fun maximumSizeTransactionFitsTheProductionRulesAccessBudget() = FirebaseAuthEmulator.runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val trip = owner.app.name
      val ids = List(com.commando.app.data.repository.orders.MAX_RECEIPT_ORDERS) { "$trip-$it" }
      ids.forEach { seed(owner, requester, it, trip) }
      assertEquals(ok, repo(owner).save(trip, ids, photo))
      ids.forEach {
        assertArrayEquals(photo, (repo(requester).load(it) as RepositoryResult.Success).data)
      }
    }
  }

  @Test
  fun onePhotoCanBeAttachedAtomicallyToOrdersWithSeparateParticipants() =
      FirebaseAuthEmulator.runTest {
        withClients(
            "owner" to true,
            "alice" to true,
            "bob" to true,
            "outsider" to true,
            "signedOut" to false,
        ) { (owner, alice, bob, outsider, signedOut) ->
          val trip = owner.app.name
          val first = "$trip-first"
          val second = "$trip-second"
          seed(owner, alice, first, trip)
          seed(owner, bob, second, trip)
          assertEquals(ok, repo(owner).save(trip, listOf(first, second), photo))
          for ((client, id) in
              listOf(owner to first, owner to second, alice to first, bob to second)) {
            assertArrayEquals(photo, (repo(client).load(id) as RepositoryResult.Success).data)
          }
          assertEquals(denied, repo(alice).load(second))
          assertEquals(denied, repo(bob).load(first))
          assertEquals(denied, repo(outsider).load(first))
          assertEquals(
              RepositoryResult.Error(OrderError.NotAuthenticated),
              repo(signedOut).load(first),
          )
          assertEquals(ok, repo(owner).save(trip, listOf(first, second), photo))
          assertPermissionDenied("receipt enumeration") {
            owner.firestore.collection("orders/$first/receipts").get(Source.SERVER).await()
          }
        }
      }

  @Test
  fun mixedTripTransactionDoesNotLeaveAPartiallyAttachedReceipt() = FirebaseAuthEmulator.runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val trip = owner.app.name
      val first = "$trip-first"
      val second = "$trip-second"
      seed(owner, requester, first, trip)
      seed(owner, requester, second, "$trip-other")
      assertEquals(denied, repo(owner).save(trip, listOf(first, second), photo))
      assertEquals(RepositoryResult.Success<ByteArray?>(null), repo(owner).load(first))
    }
  }

  @Test
  fun participantsOtherThanTheCommandoCannotAttachOrDeleteReceipts() =
      FirebaseAuthEmulator.runTest {
        withClients("owner" to true, "requester" to true, "outsider" to true) {
            (owner, requester, outsider) ->
          val id = owner.app.name
          seed(owner, requester, id, id)
          for (client in listOf(requester, outsider)) {
            assertEquals(denied, repo(client).save(id, listOf(id), photo))
            assertPermissionDenied { ref(client, id).set(fields(id)).await() }
          }
          assertEquals(ok, repo(owner).save(id, listOf(id), photo))
          assertPermissionDenied { ref(owner, id).delete().await() }
        }
      }

  @Test
  fun rulesAndRepositoryEnforcePhotoSizeAndExactReceiptFields() = FirebaseAuthEmulator.runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val id = owner.app.name
      seed(owner, requester, id, id)
      for (size in listOf(0, MAX_PRODUCT_PHOTO_BYTES + 1)) {
        assertEquals(
            RepositoryResult.Error(OrderError.InvalidData),
            repo(owner).save(id, listOf(id), ByteArray(size)),
        )
        assertPermissionDenied {
          ref(owner, id).set(fields(id, Blob.fromBytes(ByteArray(size)))).await()
        }
      }
      for (invalid in
          listOf(
              fields(id, "not bytes"),
              fields("another-trip"),
              fields(id) + ("amountCents" to 1),
              fields(id) - "updatedAt",
          )) {
        assertPermissionDenied { ref(owner, id).set(invalid).await() }
      }
      assertEquals(ok, repo(owner).save(id, listOf(id), ByteArray(MAX_PRODUCT_PHOTO_BYTES)))
      assertEquals(
          MAX_PRODUCT_PHOTO_BYTES,
          (repo(requester).load(id) as RepositoryResult.Success).data!!.size,
      )
    }
  }

  @Test
  fun deliveryPreservesReceiptReadsButLocksFurtherWrites() = FirebaseAuthEmulator.runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val id = owner.app.name
      seed(owner, requester, id, id)
      assertEquals(ok, repo(owner).save(id, listOf(id), photo))
      updateDocumentAsOwner("orders/$id", mapOf("status" to "READY_FOR_HANDOFF"))
      assertEquals(ok, repo(owner).save(id, listOf(id), photo))
      for (status in listOf("PENDING", "DELIVERED", "CANCELLED")) {
        updateDocumentAsOwner("orders/$id", mapOf("status" to status))
        assertEquals(denied, repo(owner).save(id, listOf(id), photo))
      }
      assertArrayEquals(photo, (repo(requester).load(id) as RepositoryResult.Success).data)
    }
  }
}
