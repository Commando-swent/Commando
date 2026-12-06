package com.commando.app.emulator.firestore.security

// AI assistance: Claude Code (#529).
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepositoryFirestore
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepositoryFirestore
import com.commando.app.model.*
import com.commando.app.model.authentication.AuthRepositoryFirebase
import com.google.firebase.Timestamp
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Writes need a verified exact `@epfl.ch` token (#529); reads keep their existing rules. */
@RunWith(RobolectricTestRunner::class)
class CampusVerificationSecurityRulesEmulatorTest {
  @Test
  fun onlyVerifiedCampusAccountsWriteWhileReadsAreUnchanged() = runTest {
    withClients("campus" to false, "unverified" to false, "outsider" to false, "other" to true) {
        (campus, unverified, outsider, requester) ->
      // The rule ignores case, whatever the provider stores in the token.
      campus.auth.signInNewUser("Upper-${UUID.randomUUID()}@EPFL.CH")
      unverified.auth.signInNewUser(verified = false)
      outsider.auth.signInNewUser("outsider-${UUID.randomUUID()}@gmail.com")
      val trip = (trips(campus).publishTrip(newTrip) as RepositoryResult.Success).data
      // Firestore stores microseconds, so compare with the stored trip, not the local one.
      val stored =
          trips(campus).getTripById(trip.id).also { assertTrue(it is RepositoryResult.Success) }
      val draft = OrderDraft(trip.id, listOf(OrderItem("milk", "Milk", 220, 1)), 100)
      for (client in listOf(unverified, outsider)) {
        assertEquals(
            RepositoryResult.Error(TripError.PermissionDenied),
            trips(client).publishTrip(newTrip),
        )
        assertEquals(
            RepositoryResult.Error(OrderError.PermissionDenied),
            orders(client).createOrder(draft),
        )
        assertEquals(stored, trips(client).getTripById(trip.id))
        val uid = checkNotNull(client.auth.currentUser).uid
        // Owners may always erase their own data, verified or not.
        for (path in
            listOf("profilePhotos/$uid", "users/$uid/favourites/p", "commandoPositions/$uid")) {
          val document = client.firestore.document(path)
          document.get(Source.SERVER).await()
          document.delete().await()
        }
      }
      val placed = orders(requester).createOrder(draft)
      assertTrue("$placed", placed is RepositoryResult.Success)
    }
  }

  /** Covers trips, orders, chat, payments, positions, checklists and profile/preferences writes. */
  @Test
  fun coreWritesNeedAVerifiedExactCampusEmail() = runTest {
    val clients = listOf("campus", "unverified", "gmail", "sub", "suffix", "prefix")
    withClients(*clients.map { it to false }.toTypedArray()) { all ->
      val emails =
          listOf(
              "@epfl.ch",
              "@epfl.ch",
              "@gmail.com",
              "@sub.epfl.ch",
              "@epfl.ch.evil.com",
              "@notepfl.ch",
          )
      all.zip(emails).forEachIndexed { index, (client, domain) ->
        client.auth.signInNewUser("x-${UUID.randomUUID()}$domain", verified = index != 1)
      }
      for ((index, client) in all.withIndex()) {
        val uid = client.auth.currentUser!!.uid
        val (own, other, order) = seed(uid)
        val db = client.firestore
        val now = FieldValue.serverTimestamp()
        val writes: List<Pair<String, suspend () -> Unit>> =
            listOf(
                "trip create" to { db.collection("trips").add(trip(uid, "PUBLISHED")).await() },
                "trip update" to
                    {
                      db.document("trips/$own")
                          .update("status", "IN_PROGRESS", "updatedAt", now)
                          .await()
                    },
                "order create" to
                    {
                      val draft = OrderDraft(other, listOf(OrderItem("milk", "Milk", 220, 1)), 100)
                      val result = orders(client).createOrder(draft)
                      if (index == 0) assertTrue("$result", result is RepositoryResult.Success)
                      else assertEquals(RepositoryResult.Error(OrderError.PermissionDenied), result)
                    },
                "chat message" to
                    {
                      db.collection("orders/$order/messages")
                          .add(mapOf("senderId" to uid, "text" to "Hi", "createdAt" to now))
                          .await()
                    },
                "payment" to
                    {
                      db.document("payments/$order")
                          .set(
                              mapOf(
                                  "orderId" to order,
                                  "requesterId" to uid,
                                  "amountCents" to 320,
                                  "method" to "CARD",
                                  "status" to "CONFIRMED",
                              )
                          )
                          .await()
                    },
                "position viewer" to
                    {
                      db.document("commandoPositions/$OTHER/viewers/$uid")
                          .set(mapOf("orderId" to order))
                          .await()
                    },
                "position and consent" to
                    {
                      val fix =
                          mapOf(
                              "tripId" to own,
                              "latitude" to 46.5,
                              "longitude" to 6.5,
                              "accuracyMeters" to 5,
                              "capturedAt" to Timestamp(Timestamp.now().seconds - 5, 0),
                              "updatedAt" to now,
                          )
                      val consent = mapOf("enabled" to true, "tripId" to own, "updatedAt" to now)
                      db.batch()
                          .set(db.document("commandoPositions/$uid"), fix)
                          .set(db.document("commandoPositions/$uid/discovery/consent"), consent)
                          .commit()
                          .await()
                    },
                "checklist item" to
                    {
                      val key =
                          MessageDigest.getInstance("SHA-256")
                              .digest("milk".toByteArray())
                              .joinToString("") { "%02x".format(it) }
                      db.document("shoppingChecklists/$own/items/$key")
                          .set(mapOf("productId" to "milk", "quantity" to 1, "updatedAt" to now))
                          .await()
                    },
                "notification preferences" to
                    {
                      db.document("users/$uid/notificationPreferences/settings")
                          .set(mapOf("newOrders" to true, "orderDecisions" to false))
                          .await()
                    },
                "favourite" to
                    {
                      db.document("users/$uid/favourites/migros:p1")
                          .set(mapOf("productId" to "migros:p1", "storeId" to "migros"))
                          .await()
                    },
                "public profile" to
                    {
                      db.document("publicProfiles/$uid").set(mapOf("displayName" to "X")).await()
                    },
                "profile photo" to
                    {
                      db.document("profilePhotos/$uid")
                          .set(mapOf("photo" to Blob.fromBytes(byteArrayOf(1)), "updatedAt" to now))
                          .await()
                    },
            )
        for ((description, write) in writes) {
          if (index == 0 || description == "order create") write()
          else assertPermissionDenied("${clients[index]} $description") { write() }
        }
      }
    }
  }

  /**
   * Seeds, as the emulator owner, [uid]'s trip, another owner's trip and [uid]'s accepted order.
   */
  private fun seed(uid: String): Triple<String, String, String> {
    val (own, other, order) = List(3) { "campus-${UUID.randomUUID()}" }
    createDocumentAsOwner("trips", own, trip(uid, "PUBLISHED"))
    createDocumentAsOwner("trips", other, trip(OTHER, "PUBLISHED") + ("openOrderCount" to 1))
    val item =
        mapOf("productId" to "milk", "name" to "Milk", "unitPriceCents" to 220, "quantity" to 1)
    createDocumentAsOwner(
        "orders",
        order,
        mapOf(
            "tripId" to other,
            "requesterId" to uid,
            "items" to listOf(item),
            "commissionCents" to 100,
            "status" to "ACCEPTED",
            "createdAt" to Timestamp.now(),
        ),
    )
    return Triple(own, other, order)
  }

  private fun trip(ownerId: String, status: String): Map<String, Any> {
    val place = mapOf("name" to "EPFL", "latitude" to 46.5, "longitude" to 6.5)
    val now = Timestamp.now()
    return mapOf(
        "ownerId" to ownerId,
        "store" to place,
        "handoffLocation" to place,
        "status" to status,
        "scheduledAt" to Timestamp(now.seconds + 3600, 0),
        "createdAt" to now,
        "updatedAt" to now,
        "openOrderCount" to 0,
    )
  }

  private val location = Location("Migros EPFL", 46.52, 6.57)
  private val newTrip = NewTrip(location, Instant.now().plusSeconds(3600), location)

  private fun trips(client: EmulatorClient) =
      TripRepositoryFirestore(AuthRepositoryFirebase(client.auth), client.firestore)

  private fun orders(client: EmulatorClient) =
      OrderRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)

  private companion object {
    const val OTHER = "campus-trip-owner"
  }
}
