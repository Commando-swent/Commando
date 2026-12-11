package com.commando.app.emulator.firestore.security

// AI assistance: Claude Code for trip status seeding (#233), trip ID reuse (#394) and cancelled
// trip reads and the open-order counter at publication (#449), and account isolation (#463).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.publishTrip
import com.commando.app.data.repository.successData
import com.commando.app.data.repository.trips.TRIPS_COLLECTION
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepositoryFirestore
import com.commando.app.model.Location
import com.commando.app.model.NewTrip
import com.commando.app.model.TripStatus
import com.commando.app.model.authentication.AuthRepositoryFirebase
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TripFirestoreSecurityRulesEmulatorTest {

  @Test
  fun create_requiresAuthenticationAndMatchingOwner() = runTest {
    withClients(
        "unauthenticated" to false,
        "owner" to true,
        "other" to true,
    ) { (unauthenticated, owner, other) ->
      val ownerId = checkNotNull(owner.auth.currentUser).uid
      val otherId = checkNotNull(other.auth.currentUser).uid
      val trips = owner.firestore.collection(TRIPS_COLLECTION)

      assertPermissionDenied {
        unauthenticated.firestore
            .collection(TRIPS_COLLECTION)
            .document("unauthenticated-${UUID.randomUUID()}")
            .set(storedTrip(ownerId))
            .await()
      }
      // Publication must start the open-order counter at an integer 0 (#449), so an older client
      // cannot publish a trip that no order could ever be placed on. A 0.0 would stay a double
      // after the first increment, which the order rules refuse.
      for (counter in listOf(null, 1, "0", 0.0)) assertPermissionDenied("openOrderCount $counter") {
        val trip = storedTrip(ownerId) - "openOrderCount"
        trips
            .document()
            .set(if (counter == null) trip else trip + ("openOrderCount" to counter))
            .await()
      }
      val publishedTrip =
          TripRepositoryFirestore(
                  authRepository = FakeAuthRepository(AuthUser(uid = ownerId)),
                  firestore = owner.firestore,
                  now = { NOW },
              )
              .publishTrip(
                  NewTrip(
                      store = Location("Migros", latitude = 46.5191, longitude = 6.6332),
                      scheduledAt = NOW.plusSeconds(3_600),
                      handoffLocation = Location("EPFL", latitude = 46.5188, longitude = 6.5665),
                  )
              )
              .successData()
      assertTrue(trips.document(publishedTrip.id).get().await().exists())
      assertPermissionDenied {
        owner.firestore
            .collection(TRIPS_COLLECTION)
            .document("spoofed-${UUID.randomUUID()}")
            .set(storedTrip(otherId))
            .await()
      }
    }
  }

  @Test
  fun create_rejectsOtherwiseValidNonPublishedTrip() = runTest {
    withClients("owner" to true) { (owner) ->
      val ownerId = checkNotNull(owner.auth.currentUser).uid

      assertPermissionDenied {
        owner.firestore
            .collection(TRIPS_COLLECTION)
            .document("non-published-${UUID.randomUUID()}")
            .set(storedTrip(ownerId, status = TripStatus.IN_PROGRESS.name))
            .await()
      }
    }
  }

  @Test
  fun create_rejectsDifferentCreationAndUpdateTimestamps() = runTest {
    withClients("owner" to true) { (owner) ->
      val ownerId = checkNotNull(owner.auth.currentUser).uid

      assertPermissionDenied {
        owner.firestore
            .collection(TRIPS_COLLECTION)
            .document("different-timestamps-${UUID.randomUUID()}")
            .set(storedTrip(ownerId, updatedAt = NOW.plusSeconds(1)))
            .await()
      }
    }
  }

  @Test
  fun read_requiresAuthenticationAndRespectsVisibility() = runTest {
    withClients(
        "unauthenticated" to false,
        "owner" to true,
        "other" to true,
    ) { (unauthenticated, owner, other) ->
      val ownerId = checkNotNull(owner.auth.currentUser).uid
      val trips = owner.firestore.collection(TRIPS_COLLECTION)
      val published = trips.document("published-${UUID.randomUUID()}")
      val nonPublished = trips.document("non-published-${UUID.randomUUID()}")

      published.set(storedTrip(ownerId)).await()
      val otherPublished = other.firestore.collection(TRIPS_COLLECTION).document(published.id)
      assertTrue(otherPublished.get().await().exists())
      assertPermissionDenied {
        unauthenticated.firestore.collection(TRIPS_COLLECTION).document(published.id).get().await()
      }

      nonPublished.set(storedTrip(ownerId)).await()
      setStatusAsAdmin(nonPublished.id, TripStatus.IN_PROGRESS)
      assertTrue(nonPublished.get().await().exists())
      // A closed (#233) or cancelled (#449) trip stays readable by id so requesters keep the trip
      // of their order.
      val otherNonPublished = other.firestore.collection(TRIPS_COLLECTION).document(nonPublished.id)
      assertTrue(otherNonPublished.get().await().exists())
      setStatusAsAdmin(nonPublished.id, TripStatus.CANCELLED)
      assertTrue(nonPublished.get().await().exists())
      assertTrue(otherNonPublished.get().await().exists())
    }
  }

  @Test
  fun getUpcomingTrips_queryIsAuthorizedForAuthenticatedReaders() = runTest {
    withClients("owner" to true, "reader" to true) { (owner, reader) ->
      val ownerId = checkNotNull(owner.auth.currentUser).uid
      val readerId = checkNotNull(reader.auth.currentUser).uid
      val tripId = "upcoming-${UUID.randomUUID()}"
      owner.firestore
          .collection(TRIPS_COLLECTION)
          .document(tripId)
          .set(storedTrip(ownerId, scheduledAt = NOW.plusSeconds(3_600)))
          .await()
      val repository =
          TripRepositoryFirestore(
              authRepository = FakeAuthRepository(AuthUser(uid = readerId)),
              firestore = reader.firestore,
              now = { NOW },
          )

      val trips = repository.getUpcomingTrips().successData()

      assertTrue(trips.any { it.id == tripId })
    }
  }

  @Test
  fun getMyTrips_queryIsAuthorizedAndScopedToAuthenticatedOwner() = runTest {
    withClients("owner" to true, "other" to true) { (owner, other) ->
      val ownerId = checkNotNull(owner.auth.currentUser).uid
      val otherId = checkNotNull(other.auth.currentUser).uid
      val ownedTripId = "owned-${UUID.randomUUID()}"
      val otherTripId = "other-${UUID.randomUUID()}"
      val ownedTrip = owner.firestore.collection(TRIPS_COLLECTION).document(ownedTripId)
      ownedTrip.set(storedTrip(ownerId)).await()
      setStatusAsAdmin(ownedTripId, TripStatus.IN_PROGRESS)
      val otherTrip = other.firestore.collection(TRIPS_COLLECTION).document(otherTripId)
      otherTrip.set(storedTrip(otherId)).await()
      setStatusAsAdmin(otherTripId, TripStatus.CANCELLED)
      val repository =
          TripRepositoryFirestore(
              authRepository = FakeAuthRepository(AuthUser(uid = ownerId)),
              firestore = owner.firestore,
              now = { NOW },
          )

      val trips = repository.getMyTrips().successData()

      assertEquals(listOf(ownedTripId), trips.map { it.id })
    }
  }

  @Test
  fun update_requiresOwnerAndPreservesImmutableFields() = runTest {
    withClients("owner" to true, "other" to true) { (owner, other) ->
      val ownerId = checkNotNull(owner.auth.currentUser).uid
      val otherId = checkNotNull(other.auth.currentUser).uid
      val published =
          owner.firestore.collection(TRIPS_COLLECTION).document("update-${UUID.randomUUID()}")
      published.set(storedTrip(ownerId)).await()
      val otherPublished = other.firestore.collection(TRIPS_COLLECTION).document(published.id)

      val close = mapOf("status" to "IN_PROGRESS", "updatedAt" to FieldValue.serverTimestamp())
      assertPermissionDenied { otherPublished.update(close).await() }
      published.update(close).await()
      assertEquals("IN_PROGRESS", published.get().await().getString("status"))
      assertPermissionDenied { published.update("ownerId", otherId).await() }
      assertPermissionDenied {
        published.update("createdAt", Timestamp(NOW.epochSecond + 1, NOW.nano)).await()
      }
    }
  }

  @Test
  fun delete_isDeniedEvenToTheOwner() = runTest {
    withClients("owner" to true, "other" to true) { (owner, other) ->
      val ownerId = checkNotNull(owner.auth.currentUser).uid
      val published =
          owner.firestore.collection(TRIPS_COLLECTION).document("delete-${UUID.randomUUID()}")
      published.set(storedTrip(ownerId)).await()
      setStatusAsAdmin(published.id, TripStatus.CANCELLED)
      val otherPublished = other.firestore.collection(TRIPS_COLLECTION).document(published.id)

      assertPermissionDenied { otherPublished.delete().await() }
      assertPermissionDenied { published.delete().await() }
    }
  }

  @Test
  fun productionRules_rejectMalformedTripDocuments() = runTest {
    withClients("malformed-owner" to true) { (owner) ->
      val ownerId = checkNotNull(owner.auth.currentUser).uid
      val validTrip = storedTrip(ownerId)
      val malformedTrips =
          listOf(
              "unexpected top-level field" to (validTrip + ("unexpected" to true)),
              "missing required top-level field" to (validTrip - "updatedAt"),
              "unexpected nested location field" to
                  storedTrip(ownerId, store = storeLocation() + ("unexpected" to true)),
              "missing required nested location field" to
                  storedTrip(ownerId, handoffLocation = handoffLocation() - "longitude"),
              "blank location name" to storedTrip(ownerId, store = storeLocation(name = "   ")),
              "latitude outside range" to
                  storedTrip(ownerId, store = storeLocation(latitude = 90.1)),
              "wrong coordinate type" to
                  storedTrip(ownerId, store = storeLocation() + ("latitude" to "north")),
              "longitude outside range" to
                  storedTrip(ownerId, handoffLocation = handoffLocation(longitude = -180.1)),
              "wrong timestamp type" to (validTrip + ("scheduledAt" to "not-a-timestamp")),
              "empty stores" to (validTrip + ("storeIds" to emptyList<String>())),
              "invalid capacity" to (validTrip + ("capacity" to 0)),
              "occupied on publish" to (validTrip + ("acceptedOrderCount" to 1)),
              "return before departure" to
                  (validTrip + ("returnAt" to validTrip.getValue("scheduledAt"))),
              "unknown status" to storedTrip(ownerId, status = "NOT_A_STATUS"),
          )

      malformedTrips.forEachIndexed { index, (description, data) ->
        assertPermissionDenied(description) {
          owner.firestore
              .collection(TRIPS_COLLECTION)
              .document("malformed-$index-${UUID.randomUUID()}")
              .set(data)
              .await()
        }
      }
    }
  }

  @Test
  fun publish_reusingAnotherUsersTripId_cannotClaimOrOverwriteIt() = runTest {
    withClients("owner" to true, "other" to true) { (owner, other) ->
      val ownerId = checkNotNull(owner.auth.currentUser).uid
      val otherId = checkNotNull(other.auth.currentUser).uid
      val newTrip =
          NewTrip(
              store = Location("Migros", latitude = 46.5191, longitude = 6.6332),
              scheduledAt = NOW.plusSeconds(3_600),
              handoffLocation = Location("EPFL", latitude = 46.5188, longitude = 6.5665),
          )
      fun repository(uid: String, client: EmulatorClient) =
          TripRepositoryFirestore(FakeAuthRepository(AuthUser(uid = uid)), client.firestore) { NOW }
      val tripId = "reused-${UUID.randomUUID()}"
      repository(ownerId, owner).publishTrip(tripId, newTrip).successData()
      val reference = owner.firestore.collection(TRIPS_COLLECTION).document(tripId)
      val stored = checkNotNull(reference.get().await().data)

      val denied = RepositoryResult.Error(TripError.PermissionDenied)
      assertEquals(denied, repository(otherId, other).publishTrip(tripId, newTrip))
      assertPermissionDenied {
        other.firestore
            .collection(TRIPS_COLLECTION)
            .document(tripId)
            .set(storedTrip(otherId))
            .await()
      }
      // A cancelled trip of another owner is refused too, never claimed.
      setStatusAsAdmin(tripId, TripStatus.CANCELLED)
      assertEquals(denied, repository(otherId, other).publishTrip(tripId, newTrip))

      assertEquals(stored + ("status" to "CANCELLED"), reference.get().await().data)
    }
  }

  // AI assistance: OpenAI Codex for the deleted trip read regression (#453).
  @Test
  fun byIdRead_afterDeletionDoesNotReturnPreviouslyCachedTrip() = runTest {
    withClients("owner" to true, "reader" to true) { (owner, reader) ->
      val ownerId = checkNotNull(owner.auth.currentUser).uid
      val readerId = checkNotNull(reader.auth.currentUser).uid
      val id = "deleted-${UUID.randomUUID()}"
      owner.firestore.collection(TRIPS_COLLECTION).document(id).set(storedTrip(ownerId)).await()
      val repository =
          TripRepositoryFirestore(
              FakeAuthRepository(AuthUser(uid = readerId)),
              reader.firestore,
              now = { NOW },
          )
      val reference = reader.firestore.collection(TRIPS_COLLECTION).document(id)
      // Keep the document in the reader's memory cache after the initial server read.
      val retained = reference.addSnapshotListener({ it.run() }) { _, _ -> }
      try {
        assertEquals(id, repository.getTripById(id).successData().id)
        reader.firestore.disableNetwork().await()
        try {
          deleteDocumentAsOwner("$TRIPS_COLLECTION/$id")
          val cached = reference.get().await()
          assertTrue(cached.exists())
          assertTrue(cached.metadata.isFromCache)
        } finally {
          reader.firestore.enableNetwork().await()
        }
        assertEquals(RepositoryResult.Error(TripError.NotFound), repository.getTripById(id))
      } finally {
        retained.remove()
      }
    }
  }

  @Test
  fun nextAccountOffline_cannotReadPreviousAccountsTripsFromCache() = runTest {
    withClients("device" to true) { (device) ->
      val first = checkNotNull(device.auth.currentUser).uid
      val auth = AuthRepositoryFirebase(device.auth)
      // Like SessionOrderViewModel.currentUserId: null once auth no longer reports the account.
      fun session(uid: String) = { device.auth.currentUser?.uid?.takeIf { it == uid } }
      val firstTrips = TripRepositoryFirestore(auth, device.firestore, session(first)) { NOW }
      val id = "private-${UUID.randomUUID()}"
      device.firestore.collection(TRIPS_COLLECTION).document(id).set(storedTrip(first)).await()
      setStatusAsAdmin(id, TripStatus.IN_PROGRESS)
      // Keep the first account's trip in the shared local cache.
      val retained =
          device.firestore
              .collection(TRIPS_COLLECTION)
              .whereEqualTo("ownerId", first)
              .addSnapshotListener({ it.run() }) { _, _ -> }
      try {
        assertEquals(listOf(id), firstTrips.getMyTrips().successData().map { it.id })
        device.auth.signOut()
        device.auth.signInAnonymously().await()
        val second = checkNotNull(device.auth.currentUser).uid
        val secondTrips = TripRepositoryFirestore(auth, device.firestore, session(second)) { NOW }
        device.firestore.disableNetwork().await()
        try {
          val denied = RepositoryResult.Error(TripError.PermissionDenied)
          assertEquals(denied, firstTrips.getMyTrips())
          assertEquals(denied, firstTrips.getTripById(id))
          for (result in
              listOf(
                  secondTrips.getMyTrips(),
                  secondTrips.getUpcomingTrips(),
                  secondTrips.getTripById(id),
              )) {
            assertEquals(RepositoryResult.Error(TripError.NetworkError), result)
          }
        } finally {
          device.firestore.enableNetwork().await()
        }
      } finally {
        retained.remove()
      }
    }
  }

  /** Owners can no longer set arbitrary statuses (#233), so seed them as the emulator admin. */
  private fun setStatusAsAdmin(tripId: String, status: TripStatus) =
      updateDocumentAsOwner("$TRIPS_COLLECTION/$tripId", mapOf("status" to status.name))

  private fun storedTrip(
      ownerId: String,
      status: String = "PUBLISHED",
      scheduledAt: Instant = NOW.plusSeconds(3_600),
      store: Map<String, Any> = storeLocation(),
      handoffLocation: Map<String, Any> = handoffLocation(),
      updatedAt: Instant = NOW,
  ): Map<String, Any> =
      mapOf(
          "ownerId" to ownerId,
          "store" to store,
          "storeIds" to listOf("migros"),
          "capacity" to 2,
          "acceptedOrderCount" to 0,
          "scheduledAt" to Timestamp(scheduledAt.epochSecond, scheduledAt.nano),
          "returnAt" to Timestamp(scheduledAt.plusSeconds(3_600).epochSecond, scheduledAt.nano),
          "handoffLocation" to handoffLocation,
          "status" to status,
          "createdAt" to Timestamp(NOW.epochSecond, NOW.nano),
          "updatedAt" to Timestamp(updatedAt.epochSecond, updatedAt.nano),
          "openOrderCount" to 0,
      )

  private fun storeLocation(
      name: String = "Migros",
      latitude: Double = 46.5191,
      longitude: Double = 6.6332,
  ): Map<String, Any> = mapOf("name" to name, "latitude" to latitude, "longitude" to longitude)

  private fun handoffLocation(
      name: String = "EPFL",
      latitude: Double = 46.5188,
      longitude: Double = 6.5665,
  ): Map<String, Any> = mapOf("name" to name, "latitude" to latitude, "longitude" to longitude)

  private companion object {
    val NOW: Instant = Instant.parse("2026-10-04T12:00:00Z")
    const val TRIPS_COLLECTION = "trips"
  }
}
