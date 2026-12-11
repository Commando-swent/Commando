package com.commando.app.data.repository

// AI assistance: Claude Code for trip transition tests (#233, #449) and idempotent publication
// (#394), and session-bound reads (#463).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripError.*
import com.commando.app.data.repository.trips.TripFirestoreDataSource
import com.commando.app.data.repository.trips.TripFirestoreDocument
import com.commando.app.data.repository.trips.TripRepositoryFirestore
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.data.repository.trips.TripTransitionWrite
import com.commando.app.data.repository.trips.toTrip
import com.commando.app.model.Location
import com.commando.app.model.NewTrip
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.model.TripStatus.*
import com.commando.app.model.TripTransition
import com.commando.app.model.TripTransition.*
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import java.io.IOException
import java.time.Instant
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TripRepositoryFirestoreTest {

  private val currentTime = Instant.parse("2026-10-04T12:00:00Z")
  private val store = Location(name = "Migros", latitude = 46.5191, longitude = 6.6332)
  private val handoff = Location(name = "EPFL", latitude = 46.5188, longitude = 6.5665)

  @Test
  fun publishTrip_withValidData_persistsFirestoreSchemaAndReturnsRoundTrip() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    val repository = createRepository(dataSource)
    val newTrip = newTripAt(currentTime.plusSeconds(3_600))

    val trip = repository.publishTrip("firestore-document-id", newTrip).successData()

    assertEquals("firestore-document-id", trip.id)
    assertEquals("authenticated-user", trip.ownerId)
    assertEquals(store, trip.store)
    assertEquals(newTrip.scheduledAt, trip.scheduledAt)
    assertEquals(handoff, trip.handoffLocation)
    assertEquals(TripStatus.PUBLISHED, trip.status)
    assertEquals(currentTime, trip.createdAt)
    assertEquals(trip.createdAt, trip.updatedAt)

    val storedData = checkNotNull(dataSource.documents[trip.id])
    assertEquals("authenticated-user", storedData["ownerId"])
    assertEquals(store.toStoredLocation(), storedData["store"])
    assertEquals(
        Timestamp(newTrip.scheduledAt.epochSecond, newTrip.scheduledAt.nano),
        storedData["scheduledAt"],
    )
    assertEquals(handoff.toStoredLocation(), storedData["handoffLocation"])
    assertEquals("PUBLISHED", storedData["status"])
    assertEquals(Timestamp(currentTime.epochSecond, currentTime.nano), storedData["createdAt"])
    assertEquals(storedData["createdAt"], storedData["updatedAt"])
    assertEquals(0L, storedData["openOrderCount"])
    assertEquals(listOf("migros"), storedData["storeIds"])
    assertEquals(1L, storedData["capacity"])
    assertEquals(0L, storedData["acceptedOrderCount"])
    assertEquals(
        Timestamp(newTrip.returnAt.epochSecond, newTrip.returnAt.nano),
        storedData["returnAt"],
    )
  }

  @Test
  fun publishTrip_withMultipleStoresCapacityAndReturn_persistsAndDecodes() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    val departure = currentTime.plusSeconds(3_600)
    val returnAt = departure.plusSeconds(7_200)
    val intent =
        NewTrip(
            store,
            departure,
            handoff,
            storeIds = listOf("migros", "coop"),
            capacity = 2,
            returnAt = returnAt,
        )

    val trip = createRepository(dataSource).publishTrip("multi", intent).successData()

    assertTrue(trip.isPublicationOf(intent))
    val stored = checkNotNull(dataSource.documents[trip.id])
    assertEquals(listOf("migros", "coop"), stored["storeIds"])
    assertEquals(2L, stored["capacity"])
  }

  @Test
  fun legacySingleStoreTrip_decodesAsUnlimited() {
    val legacy = validStoredTrip() - setOf("storeIds", "capacity", "acceptedOrderCount", "returnAt")
    val trip = storedDocument("legacy", legacy).toTrip()!!

    assertEquals(listOf("migros"), trip.storeIds)
    assertEquals(null, trip.capacity)
    assertEquals(null, trip.returnAt)
  }

  @Test
  fun capacityTrip_decodesFirestoreIntsAndRejectsMalformedContract() {
    val valid = validStoredTrip()
    val scheduledAt = valid["scheduledAt"]
    val decoded =
        storedDocument("ints", valid + mapOf("capacity" to 2, "acceptedOrderCount" to 1)).toTrip()!!
    assertEquals(2, decoded.capacity)
    assertEquals(1, decoded.acceptedOrderCount)

    listOf(
            "non-list storeIds" to (valid + ("storeIds" to "migros")),
            "non-string store id" to (valid + ("storeIds" to listOf(1))),
            "missing storeIds" to (valid - "storeIds"),
            "empty storeIds" to (valid + ("storeIds" to emptyList<String>())),
            "duplicate storeIds" to (valid + ("storeIds" to listOf("migros", "migros"))),
            "unsupported store id" to (valid + ("storeIds" to listOf("migros", "other"))),
            "first store id not the store" to (valid + ("storeIds" to listOf("coop", "migros"))),
            "missing capacity" to (valid - "capacity"),
            "zero capacity" to (valid + ("capacity" to 0L)),
            "negative Int capacity" to (valid + ("capacity" to -1)),
            "capacity above Int range" to (valid + ("capacity" to Int.MAX_VALUE + 1L)),
            "non-integer capacity" to (valid + ("capacity" to 1.5)),
            "missing acceptedOrderCount" to (valid - "acceptedOrderCount"),
            "negative acceptedOrderCount" to (valid + ("acceptedOrderCount" to -1L)),
            "acceptedOrderCount above capacity" to (valid + ("acceptedOrderCount" to 2L)),
            "missing returnAt" to (valid - "returnAt"),
            "returnAt at departure" to (valid + ("returnAt" to scheduledAt)),
        )
        .forEach { (description, data) ->
          assertEquals(description, null, storedDocument("malformed", data).toTrip())
        }
  }

  @Test
  fun publishTrip_rejectsInvalidLocationsAndNonFutureSchedulesWithoutWriting() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    val repository = createRepository(dataSource)
    val validTrip = newTripAt(currentTime.plusSeconds(3_600))
    val invalidTrips =
        listOf(
            "blank store name" to validTrip.copy(store = store.copy(name = "   ")),
            "blank handoff name" to validTrip.copy(handoffLocation = handoff.copy(name = "")),
            "store latitude below minimum" to validTrip.copy(store = store.copy(latitude = -90.1)),
            "store longitude below minimum" to
                validTrip.copy(store = store.copy(longitude = -180.1)),
            "NaN handoff latitude" to
                validTrip.copy(handoffLocation = handoff.copy(latitude = Double.NaN)),
            "empty stores" to validTrip.copy(storeIds = emptyList()),
            "unsupported store" to validTrip.copy(storeIds = listOf("other")),
            "zero capacity" to
                validTrip.copy(capacity = 0, returnAt = validTrip.scheduledAt.plusSeconds(1)),
            "return before departure" to
                validTrip.copy(capacity = 1, returnAt = validTrip.scheduledAt),
            "schedule equal to now" to validTrip.copy(scheduledAt = currentTime),
        )

    invalidTrips.forEach { (description, invalidTrip) ->
      assertTripError(TripError.InvalidData, repository.publishTrip(invalidTrip), description)
    }

    assertEquals(0, dataSource.createCalls)
    assertTrue(dataSource.documents.isEmpty())
  }

  @Test
  fun publishTrip_acceptsCoordinateBoundaries() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    val repository = createRepository(dataSource)
    val minimum = Location("Migros Southwest", latitude = -90.0, longitude = -180.0)
    val maximum = Location("Northeast", latitude = 90.0, longitude = 180.0)

    assertTrue(
        repository.publishTrip(newTripAt(currentTime.plusNanos(1)).copy(store = minimum))
            is RepositoryResult.Success
    )
    assertTrue(
        repository.publishTrip(newTripAt(currentTime.plusNanos(1)).copy(handoffLocation = maximum))
            is RepositoryResult.Success
    )
  }

  @Test
  fun publishTrip_withoutAuthenticatedUser_returnsPermissionDeniedWithoutWriting() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    val repository = createRepository(dataSource, userId = null)

    assertTripError(
        TripError.PermissionDenied,
        repository.publishTrip(newTripAt(currentTime.plusSeconds(1))),
    )
    assertEquals(0, dataSource.createCalls)
    assertTrue(dataSource.documents.isEmpty())
  }

  @Test
  fun publishTrip_readsOwnerFromCurrentAuthRepositorySession() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    val authRepository = FakeAuthRepository(AuthUser(uid = "first-owner"))
    val repository =
        TripRepositoryFirestore(
            dataSource = dataSource,
            authRepository = authRepository,
            now = { currentTime },
        )

    val first = repository.publishTrip(newTripAt(currentTime.plusSeconds(1))).successData()
    authRepository.signInWithEmailResult = Result.success(AuthUser(uid = "second-owner"))
    authRepository.signInWithEmail("ignored@example.com", "ignored")
    val second = repository.publishTrip(newTripAt(currentTime.plusSeconds(2))).successData()

    assertEquals("first-owner", first.ownerId)
    assertEquals("first-owner", dataSource.documents[first.id]?.get("ownerId"))
    assertEquals("second-owner", second.ownerId)
    assertEquals("second-owner", dataSource.documents[second.id]?.get("ownerId"))
  }

  @Test
  fun publishTrip_whenWriteFails_returnsMappedErrorWithoutPersisting() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    dataSource.failure = firebaseException(Code.PERMISSION_DENIED)
    val repository = createRepository(dataSource)

    assertTripError(
        TripError.PermissionDenied,
        repository.publishTrip(newTripAt(currentTime.plusSeconds(1))),
    )
    assertTrue(dataSource.documents.isEmpty())
  }

  @Test
  fun publishTrip_returnsSuccessOnlyAfterFirestoreWriteCompletes() = runTest {
    val writeGate = CompletableDeferred<Unit>()
    val dataSource = InMemoryTripFirestoreDataSource().apply { createGate = writeGate }

    val publication =
        async(start = CoroutineStart.UNDISPATCHED) {
          createRepository(dataSource).publishTrip(newTripAt(currentTime.plusSeconds(1)))
        }

    assertEquals(1, dataSource.createCalls)
    assertFalse(publication.isCompleted)
    assertTrue(dataSource.documents.isEmpty())

    writeGate.complete(Unit)

    assertTrue(publication.await() is RepositoryResult.Success)
    assertEquals(1, dataSource.documents.size)
  }

  @Test
  fun publishTrip_whenFirestoreReportsNotFound_returnsUnknownInsteadOfMissingTrip() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    dataSource.failure = firebaseException(Code.NOT_FOUND)

    assertTripError(
        TripError.Unknown,
        createRepository(dataSource).publishTrip(newTripAt(currentTime.plusSeconds(1))),
    )
    assertTrue(dataSource.documents.isEmpty())
  }

  @Test
  fun publishTrip_repeatedWithSameId_returnsTheFirstTripWithoutSecondTripOrChange() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    val newTrip = newTripAt(currentTime.plusSeconds(3_600))
    val first = createRepository(dataSource).publishTrip(TRIP_ID, newTrip).successData()
    val stored = dataSource.documents.getValue(TRIP_ID)

    val later = createRepository(dataSource, clock = { currentTime.plusSeconds(60) })
    val retry = later.publishTrip(TRIP_ID, newTrip)

    assertEquals(RepositoryResult.Success(first), retry)
    assertEquals(mapOf(TRIP_ID to stored), dataSource.documents)
  }

  @Test
  fun publishTrip_retryAfterUnacknowledgedCommit_returnsStoredTripEvenOnceAdvancedOrDeparted() =
      runTest {
        val dataSource = dataSourceWithTrip(IN_PROGRESS)
        val stored = dataSource.documents.getValue(TRIP_ID)
        val newTrip = newTripAt(currentTime.plusSeconds(3_600))

        val beforeDeparture = createRepository(dataSource).publishTrip(TRIP_ID, newTrip)
        assertEquals(IN_PROGRESS, beforeDeparture.successData().status)
        assertEquals(1, dataSource.createCalls)

        val departed = createRepository(dataSource, clock = { currentTime.plusSeconds(7_200) })
        assertEquals(beforeDeparture, departed.publishTrip(TRIP_ID, newTrip))
        assertEquals("A departed retry only reads", 1, dataSource.createCalls)
        assertEquals(1, dataSource.getTripCalls)
        assertEquals(mapOf(TRIP_ID to stored), dataSource.documents)
      }

  @Test
  fun publishTrip_withConflictingStoredTrip_failsAndLeavesItUnchanged() = runTest {
    val newTrip = newTripAt(currentTime.plusSeconds(3_600))
    val cases =
        listOf(
            validStoredTrip(ownerId = "someone-else") to PermissionDenied,
            validStoredTrip() + ("store" to handoff.toStoredLocation()) to InvalidData,
            validStoredTrip(scheduledAt = currentTime.plusSeconds(3_601)) to InvalidData,
            validStoredTrip() + ("handoffLocation" to store.toStoredLocation()) to InvalidData,
        )
    for (departed in listOf(false, true)) {
      cases.forEach { (stored, error) ->
        val dataSource = InMemoryTripFirestoreDataSource().apply { documents[TRIP_ID] = stored }
        val clock = { if (departed) currentTime.plusSeconds(7_200) else currentTime }

        val result = createRepository(dataSource, clock = clock).publishTrip(TRIP_ID, newTrip)

        assertTripError(error, result, "$stored, departed=$departed")
        assertEquals(mapOf(TRIP_ID to stored), dataSource.documents)
      }
    }
  }

  @Test
  fun publishTrip_rejectsInvalidIdsAndDepartedNewTripsWithoutCreating() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    val repository = createRepository(dataSource)
    val future = newTripAt(currentTime.plusSeconds(3_600))

    listOf("", "  ", "a/b", ".", "..").forEach { id ->
      assertTripError(InvalidData, repository.publishTrip(id, future), "id '$id'")
    }
    assertEquals(0, dataSource.getTripCalls)
    listOf(currentTime, currentTime.minusSeconds(1)).forEach { departure ->
      assertTripError(InvalidData, repository.publishTrip(TRIP_ID, newTripAt(departure)))
    }

    assertEquals(0, dataSource.createCalls)
    assertTrue(dataSource.documents.isEmpty())
  }

  @Test
  fun publishTrip_matchesStoredDepartureAtFirestoreMicrosecondPrecision() = runTest {
    val departure = currentTime.plusSeconds(3_600).plusNanos(123_456_789)
    val truncated = Timestamp(departure.epochSecond, 123_456_000)
    val dataSource =
        InMemoryTripFirestoreDataSource().apply {
          documents[TRIP_ID] =
              validStoredTrip() +
                  mapOf(
                      "scheduledAt" to truncated,
                      "returnAt" to
                          Timestamp(departure.plusSeconds(3_600).epochSecond, 123_456_000),
                  )
        }
    val repository = createRepository(dataSource)

    assertTrue(repository.publishTrip(TRIP_ID, newTripAt(departure)) is RepositoryResult.Success)
    assertTripError(
        InvalidData,
        repository.publishTrip(TRIP_ID, newTripAt(departure.plusNanos(1_000))),
    )
  }

  @Test
  fun getTripById_mapsDocumentIdAndAllRequiredFields() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    dataSource.documents["document-id"] =
        validStoredTrip(ownerId = "someone-else") + ("id" to "ignored")
    val repository = createRepository(dataSource)

    val trip = repository.getTripById("document-id").successData()

    assertEquals("document-id", trip.id)
    assertEquals("someone-else", trip.ownerId)
    assertEquals(store, trip.store)
    assertEquals(currentTime.plusSeconds(3_600), trip.scheduledAt)
    assertEquals(handoff, trip.handoffLocation)
    assertEquals(TripStatus.PUBLISHED, trip.status)
    assertEquals(currentTime.minusSeconds(3_600), trip.createdAt)
    assertEquals(currentTime.minusSeconds(1_800), trip.updatedAt)
  }

  @Test
  fun getTripById_withBlankId_returnsNotFoundWithoutQuerying() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    val repository = createRepository(dataSource)

    assertTripError(TripError.NotFound, repository.getTripById(""))

    assertEquals(0, dataSource.getTripCalls)
  }

  @Test
  fun getTripById_withMissingDocument_returnsNotFoundAfterQuerying() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()

    assertTripError(TripError.NotFound, createRepository(dataSource).getTripById("missing"))
    assertEquals(1, dataSource.getTripCalls)
  }

  @Test
  fun getTripById_withMalformedRequiredData_returnsInvalidData() = runTest {
    val validData = validStoredTrip()
    val malformedDocuments =
        listOf(
            "missing ownerId" to (validData - "ownerId"),
            "blank ownerId" to (validData + ("ownerId" to "   ")),
            "missing store" to (validData - "store"),
            "non-map store" to (validData + ("store" to "not-a-map")),
            "missing store name" to
                (validData + ("store" to store.toStoredLocation().minus("name"))),
            "blank store name" to
                (validData + ("store" to store.copy(name = " ").toStoredLocation())),
            "missing store latitude" to
                (validData + ("store" to store.toStoredLocation().minus("latitude"))),
            "non-number store latitude" to
                (validData + ("store" to (store.toStoredLocation() + ("latitude" to "north")))),
            "out-of-range store latitude" to
                (validData + ("store" to store.copy(latitude = 90.1).toStoredLocation())),
            "missing scheduledAt" to (validData - "scheduledAt"),
            "non-timestamp scheduledAt" to (validData + ("scheduledAt" to "not-a-timestamp")),
            "missing handoffLocation" to (validData - "handoffLocation"),
            "non-number handoff longitude" to
                (validData +
                    ("handoffLocation" to (handoff.toStoredLocation() + ("longitude" to "east")))),
            "non-finite handoff longitude" to
                (validData +
                    ("handoffLocation" to
                        handoff.copy(longitude = Double.POSITIVE_INFINITY).toStoredLocation())),
            "out-of-range handoff longitude" to
                (validData +
                    ("handoffLocation" to handoff.copy(longitude = 180.1).toStoredLocation())),
            "missing status" to (validData - "status"),
            "unknown status" to (validData + ("status" to "NOT_A_STATUS")),
            "missing createdAt" to (validData - "createdAt"),
            "missing updatedAt" to (validData - "updatedAt"),
        )

    malformedDocuments.forEachIndexed { index, (description, malformedData) ->
      val dataSource = InMemoryTripFirestoreDataSource()
      val documentId = "malformed-$index"
      dataSource.documents[documentId] = malformedData

      assertTripError(
          TripError.InvalidData,
          createRepository(dataSource).getTripById(documentId),
          description,
      )
    }
  }

  @Test
  fun getTripById_acceptsFirestoreIntegerCoordinates() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    val integerLocation =
        mapOf("name" to "Migros integer coordinates", "latitude" to 46L, "longitude" to 6L)
    dataSource.documents["integer-coordinates"] =
        validStoredTrip() +
            mapOf(
                "store" to integerLocation,
                "handoffLocation" to integerLocation,
            )

    val trip = createRepository(dataSource).getTripById("integer-coordinates").successData()

    assertEquals(Location("Migros integer coordinates", 46.0, 6.0), trip.store)
    assertEquals(Location("Migros integer coordinates", 46.0, 6.0), trip.handoffLocation)
  }

  @Test
  fun getUpcomingTrips_queriesPublishedFutureTripsAndMapsReturnedOrder() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    dataSource.upcomingDocuments =
        listOf(
            storedDocument(
                "earlier",
                validStoredTrip(scheduledAt = currentTime.plusSeconds(3_600)),
            ),
            storedDocument(
                "later",
                validStoredTrip(scheduledAt = currentTime.plusSeconds(7_200)),
            ),
        )

    val trips = createRepository(dataSource).getUpcomingTrips().successData()

    assertEquals(listOf("earlier", "later"), trips.map(Trip::id))
    assertEquals("PUBLISHED", dataSource.lastUpcomingStatus)
    assertEquals(currentTime, dataSource.lastScheduledAfter)
  }

  @Test
  fun getUpcomingTrips_withNoMatches_returnsEmptySuccess() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()

    assertEquals(
        RepositoryResult.Success(emptyList<Trip>()),
        createRepository(dataSource).getUpcomingTrips(),
    )
  }

  @Test
  fun getUpcomingTrips_withMalformedMatchingDocument_returnsInvalidData() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    dataSource.upcomingDocuments =
        listOf(storedDocument("malformed", validStoredTrip() - "ownerId"))

    assertTripError(TripError.InvalidData, createRepository(dataSource).getUpcomingTrips())
  }

  @Test
  fun getUpcomingTrips_whenFirestoreIsUnavailable_returnsNetworkError() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    dataSource.failure = firebaseException(Code.UNAVAILABLE)

    assertTripError(TripError.NetworkError, createRepository(dataSource).getUpcomingTrips())
  }

  @Test
  fun getMyTrips_queriesCurrentOwnerAndMapsAllDatesAndStatuses() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    val mine =
        listOf(
            "mine-published" to
                validStoredTrip(
                    ownerId = "authenticated-user",
                    scheduledAt = currentTime.minusSeconds(1),
                ),
            "mine-cancelled" to
                validStoredTrip(
                    ownerId = "authenticated-user",
                    scheduledAt = currentTime.plusSeconds(1),
                    status = TripStatus.CANCELLED,
                ),
        )
    dataSource.ownerDocuments = mine.map { (id, data) -> storedDocument(id, data) }

    val trips = createRepository(dataSource).getMyTrips().successData()

    assertEquals(mine.map { it.first }, trips.map(Trip::id))
    assertEquals(listOf(TripStatus.PUBLISHED, TripStatus.CANCELLED), trips.map(Trip::status))
    assertEquals("authenticated-user", dataSource.lastOwnerId)
  }

  @Test
  fun getMyTrips_withoutAuthenticatedUser_returnsPermissionDeniedWithoutQuerying() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    val repository = createRepository(dataSource, userId = null)

    assertTripError(TripError.PermissionDenied, repository.getMyTrips())
    assertEquals(0, dataSource.ownerQueryCalls)
  }

  @Test
  fun getMyTrips_whenPermissionIsDenied_returnsPermissionDenied() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    dataSource.failure = firebaseException(Code.PERMISSION_DENIED)

    assertTripError(TripError.PermissionDenied, createRepository(dataSource).getMyTrips())
  }

  @Test
  fun firestoreAndNetworkFailures_mapToExistingTripErrors() = runTest {
    val cases =
        listOf(
            firebaseException(Code.PERMISSION_DENIED) to TripError.PermissionDenied,
            firebaseException(Code.UNAUTHENTICATED) to TripError.PermissionDenied,
            firebaseException(Code.UNAVAILABLE) to TripError.NetworkError,
            firebaseException(Code.DEADLINE_EXCEEDED) to TripError.NetworkError,
            firebaseException(Code.NOT_FOUND) to TripError.NotFound,
            firebaseException(Code.INVALID_ARGUMENT) to TripError.InvalidData,
            firebaseException(Code.OUT_OF_RANGE) to TripError.InvalidData,
            firebaseException(Code.DATA_LOSS) to TripError.InvalidData,
            IOException("offline") to TripError.NetworkError,
            firebaseException(Code.FAILED_PRECONDITION) to TripError.Unknown,
            IllegalStateException("unexpected") to TripError.Unknown,
        )

    cases.forEach { (exception, expectedError) ->
      val dataSource = InMemoryTripFirestoreDataSource()
      dataSource.failure = exception
      assertTripError(
          expectedError,
          createRepository(dataSource).getTripById("trip"),
          "Unexpected mapping for ${exception.message}",
      )
    }
  }

  @Test
  fun unlistedFirestoreCodesAndWrappedFailures_mapToUnknown() = runTest {
    val mappedCodes =
        setOf(
            Code.OK,
            Code.PERMISSION_DENIED,
            Code.UNAUTHENTICATED,
            Code.UNAVAILABLE,
            Code.DEADLINE_EXCEEDED,
            Code.NOT_FOUND,
            Code.INVALID_ARGUMENT,
            Code.OUT_OF_RANGE,
            Code.DATA_LOSS,
        )
    val failures =
        (Code.entries - mappedCodes).map(::firebaseException) +
            RuntimeException(firebaseException(Code.NOT_FOUND))

    failures.forEach { exception ->
      val dataSource = InMemoryTripFirestoreDataSource()
      dataSource.failure = exception
      assertTripError(
          TripError.Unknown,
          createRepository(dataSource).getTripById("trip"),
          "Unexpected mapping for $exception",
      )
    }
  }

  @Test
  fun getMyTrips_whenFirestoreReportsNotFound_returnsUnknown() = runTest {
    val repository =
        createRepository(
            InMemoryTripFirestoreDataSource().apply { failure = firebaseException(Code.NOT_FOUND) }
        )

    assertTripError(
        TripError.Unknown,
        repository.getMyTrips(),
        "Only getTripById may report a missing trip",
    )
  }

  @Test
  fun getUpcomingTrips_whenFirestoreReportsNotFound_returnsUnknown() = runTest {
    val repository =
        createRepository(
            InMemoryTripFirestoreDataSource().apply { failure = firebaseException(Code.NOT_FOUND) }
        )

    assertTripError(
        TripError.Unknown,
        repository.getUpcomingTrips(),
        "getUpcomingTrips must not report a missing trip",
    )
  }

  @Test
  fun cancellationException_isRethrownInsteadOfMappedToUnknown() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    dataSource.failure = CancellationException("cancelled")

    try {
      createRepository(dataSource).getTripById("trip")
      fail("Expected CancellationException to be rethrown")
    } catch (_: CancellationException) {
      // Expected: cancellation must remain visible to the calling coroutine.
    }
  }

  private class Row(
      val transition: TripTransition,
      val status: TripStatus,
      val orders: List<String?> = emptyList(),
      val error: TripError? = null,
      val id: String = TRIP_ID,
      val user: String? = "authenticated-user",
      /** Runs just before the write to simulate a race or a storage failure. */
      val hook: ((InMemoryTripFirestoreDataSource) -> Unit)? = null,
  )

  @Test
  fun transitionTrip_writesOnlyValidChangesAndChecksOrdersOnlyToCompleteOrCancel() = runTest {
    val open = listOf("PENDING", "ACCEPTED", "READY_FOR_HANDOFF")
    val settled = listOf("DELIVERED", "REJECTED", "CANCELLED")
    val raceTo = { status: TripStatus ->
      { d: InMemoryTripFirestoreDataSource ->
        d.documents[TRIP_ID] = validStoredTrip(status = status)
      }
    }
    val lateOrder = { status: TripStatus ->
      { d: InMemoryTripFirestoreDataSource ->
        d.documents[TRIP_ID] = validStoredTrip(status = status) + ("openOrderCount" to 1L)
      }
    }
    val failWith = { code: Code ->
      { d: InMemoryTripFirestoreDataSource -> d.failure = firebaseException(code) }
    }
    val rows =
        listOf(
            Row(CLOSE, PUBLISHED, open),
            Row(COMPLETE, IN_PROGRESS),
            Row(COMPLETE, IN_PROGRESS, settled),
            Row(CLOSE, IN_PROGRESS, open), // repeat
            Row(COMPLETE, COMPLETED, open), // repeat
            Row(COMPLETE, PUBLISHED, error = InvalidTransition),
            Row(CLOSE, COMPLETED, error = InvalidTransition),
            Row(CLOSE, CANCELLED, error = InvalidTransition),
            Row(COMPLETE, CANCELLED, error = InvalidTransition),
            Row(COMPLETE, IN_PROGRESS, listOf("DELIVERED", null), InvalidData),
            Row(COMPLETE, IN_PROGRESS, listOf("NOT_A_STATUS"), InvalidData),
            Row(CLOSE, PUBLISHED, error = NotFound, id = "missing"),
            Row(CLOSE, PUBLISHED, error = PermissionDenied, user = "requester"),
            Row(CLOSE, PUBLISHED, error = PermissionDenied, user = null),
            Row(CLOSE, PUBLISHED, error = InvalidTransition, hook = raceTo(CANCELLED)),
            Row(CLOSE, PUBLISHED, hook = raceTo(IN_PROGRESS)),
            Row(
                CLOSE,
                PUBLISHED,
                error = PermissionDenied,
                hook = failWith(Code.PERMISSION_DENIED),
            ),
            Row(CLOSE, PUBLISHED, error = NetworkError, hook = failWith(Code.UNAVAILABLE)),
            Row(CANCEL, PUBLISHED, settled),
            Row(CANCEL, CANCELLED, open), // repeat
            Row(CANCEL, IN_PROGRESS, error = InvalidTransition),
            Row(CANCEL, COMPLETED, error = InvalidTransition),
            Row(CANCEL, PUBLISHED, listOf(null), InvalidData),
            Row(CANCEL, PUBLISHED, error = PermissionDenied, user = "requester"),
            // Closed by another device between the order check and the write.
            Row(CANCEL, PUBLISHED, error = InvalidTransition, hook = raceTo(IN_PROGRESS)),
            Row(CANCEL, PUBLISHED, error = OrdersStillOpen, hook = lateOrder(PUBLISHED)),
            Row(COMPLETE, IN_PROGRESS, error = OrdersStillOpen, hook = lateOrder(IN_PROGRESS)),
            Row(CLOSE, PUBLISHED, hook = lateOrder(PUBLISHED)), // closing ignores open orders
            Row(CANCEL, PUBLISHED, error = NotFound, hook = { it.documents.remove(TRIP_ID) }),
        ) +
            listOf(COMPLETE to IN_PROGRESS, CANCEL to PUBLISHED).flatMap { (transition, status) ->
              open.map { Row(transition, status, settled + it, OrdersStillOpen) }
            } +
            listOf("", "a/b", ".", "..").map { Row(CLOSE, PUBLISHED, error = InvalidData, id = it) }
    for (row in rows) {
      val dataSource = dataSourceWithTrip(row.status).apply { orderStatuses = row.orders }
      dataSource.beforeTransition = row.hook?.let { hook -> { hook(dataSource) } }
      val writes = row.hook != null || (row.error == null && row.status != row.transition.target)
      val queriesOrders =
          row.transition.requiresSettledOrders &&
              row.status == row.transition.source &&
              row.user == "authenticated-user" &&
              row.id == TRIP_ID

      val result =
          createRepository(dataSource, userId = row.user).transitionTrip(row.id, row.transition)

      val message = "${row.transition} on ${row.status} with ${row.orders} as ${row.user}/${row.id}"
      if (row.error != null) assertTripError(row.error, result, message)
      else assertEquals(message, row.transition.target, result.successData().status)
      assertEquals(message, if (writes) 1 else 0, dataSource.transitionCalls)
      assertEquals(message, if (queriesOrders) 1 else 0, dataSource.orderStatusCalls)
      if (writes && row.hook == null) assertEquals(SERVER_TIME, result.successData().updatedAt)
      if (row.error == OrdersStillOpen) {
        assertEquals(message, row.status.name, dataSource.documents[TRIP_ID]?.get("status"))
      }
    }
  }

  @Test
  fun transitionTrip_reportsItsOwnWriteAsSuccessWhenTheTripChangesRightAfter() = runTest {
    val dataSource = dataSourceWithTrip(PUBLISHED)
    dataSource.afterTransition = {
      dataSource.documents[TRIP_ID] = validStoredTrip(status = COMPLETED)
    }

    val result = createRepository(dataSource).transitionTrip(TRIP_ID, CLOSE)

    assertEquals(COMPLETED, result.successData().status)
    assertEquals(1, dataSource.transitionCalls)
  }

  private fun dataSourceWithTrip(status: TripStatus) =
      InMemoryTripFirestoreDataSource().apply {
        documents[TRIP_ID] = validStoredTrip(status = status)
      }

  @Test
  fun endedSession_deniesEveryCallWithoutReadingOrWriting() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    dataSource.documents[TRIP_ID] = validStoredTrip()
    // The default identity follows the auth user, who signed out.
    val repository = createRepository(dataSource, userId = null)

    assertTripError(
        PermissionDenied,
        repository.publishTrip(newTripAt(currentTime.plusSeconds(60))),
    )
    assertTripError(PermissionDenied, repository.getTripById(TRIP_ID))
    assertTripError(PermissionDenied, repository.getUpcomingTrips())
    assertTripError(PermissionDenied, repository.getMyTrips())
    assertTripError(PermissionDenied, repository.transitionTrip(TRIP_ID, CLOSE))
    assertEquals(
        RepositoryResult.Error(PermissionDenied),
        repository.observeUpcomingTrips().first(),
    )
    assertEquals(0, dataSource.createCalls + dataSource.getTripCalls + dataSource.ownerQueryCalls)
    assertEquals(0, dataSource.transitionCalls)
  }

  @Test
  fun blankSessionIdentity_isDeniedWithoutReading() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    val repository =
        TripRepositoryFirestore(
            dataSource,
            fakeAuthRepository("authenticated-user"),
            { currentTime },
        ) {
          ""
        }
    assertTripError(PermissionDenied, repository.getMyTrips())
    assertEquals(0, dataSource.ownerQueryCalls)
  }

  @Test
  fun lateResultAfterSessionSwitch_isDropped() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    dataSource.ownerDocuments = listOf(storedDocument(TRIP_ID, validStoredTrip()))
    dataSource.upcomingDocuments = dataSource.ownerDocuments
    var session: String? = "authenticated-user"
    val repository =
        TripRepositoryFirestore(
            dataSource,
            fakeAuthRepository("authenticated-user"),
            { currentTime },
        ) {
          session
        }
    dataSource.beforeRead = { session = "next-account" }
    assertTripError(PermissionDenied, repository.getMyTrips())
    session = "authenticated-user"
    assertTripError(PermissionDenied, repository.getUpcomingTrips())
  }

  @Test
  fun getMyTrips_dropsTripsOfAnotherOwner() = runTest {
    val dataSource = InMemoryTripFirestoreDataSource()
    dataSource.ownerDocuments =
        listOf(
            storedDocument("mine", validStoredTrip()),
            storedDocument("foreign", validStoredTrip(ownerId = "previous-account")),
        )

    val trips = createRepository(dataSource).getMyTrips().successData()

    assertEquals(listOf("mine"), trips.map { it.id })
  }

  @Test
  fun transitionTrip_sessionEndingDuringItsReads_neverWrites() = runTest {
    val dataSource = dataSourceWithTrip(PUBLISHED)
    var session: String? = "authenticated-user"
    val repository =
        TripRepositoryFirestore(
            dataSource,
            fakeAuthRepository("authenticated-user"),
            { currentTime },
        ) {
          session
        }
    dataSource.beforeRead = { session = "next-account" }

    assertTripError(PermissionDenied, repository.transitionTrip(TRIP_ID, CLOSE))
    assertEquals(0, dataSource.transitionCalls)
  }

  private fun createRepository(
      dataSource: InMemoryTripFirestoreDataSource,
      userId: String? = "authenticated-user",
      clock: () -> Instant = { currentTime },
  ) =
      TripRepositoryFirestore(
          dataSource = dataSource,
          authRepository = fakeAuthRepository(userId),
          now = clock,
      )

  private fun fakeAuthRepository(userId: String?): FakeAuthRepository =
      FakeAuthRepository(userId?.let { AuthUser(uid = it) })

  private fun firebaseException(code: Code) = FirebaseFirestoreException(code.name, code)

  private fun assertTripError(
      expected: TripError,
      actual: TripResult<*>,
      message: String = "Unexpected TripResult",
  ) = assertEquals(message, RepositoryResult.Error(expected), actual)

  private fun newTripAt(scheduledAt: Instant) =
      NewTrip(store = store, scheduledAt = scheduledAt, handoffLocation = handoff)

  private fun validStoredTrip(
      ownerId: String = "authenticated-user",
      scheduledAt: Instant = currentTime.plusSeconds(3_600),
      status: TripStatus = TripStatus.PUBLISHED,
  ): Map<String, Any?> =
      mapOf(
          "ownerId" to ownerId,
          "store" to store.toStoredLocation(),
          "storeIds" to listOf("migros"),
          "capacity" to 1L,
          "acceptedOrderCount" to 0L,
          "scheduledAt" to Timestamp(scheduledAt.epochSecond, scheduledAt.nano),
          "returnAt" to Timestamp(scheduledAt.plusSeconds(3_600).epochSecond, scheduledAt.nano),
          "handoffLocation" to handoff.toStoredLocation(),
          "status" to status.name,
          "createdAt" to Timestamp(currentTime.minusSeconds(3_600).epochSecond, currentTime.nano),
          "updatedAt" to Timestamp(currentTime.minusSeconds(1_800).epochSecond, currentTime.nano),
      )

  private fun storedDocument(id: String, data: Map<String, Any?>): TripFirestoreDocument =
      TripFirestoreDocument(id = id, data = data)

  private fun Location.toStoredLocation(): Map<String, Any> =
      mapOf(
          "name" to name,
          "latitude" to latitude,
          "longitude" to longitude,
      )

  private class InMemoryTripFirestoreDataSource : TripFirestoreDataSource {
    val documents = linkedMapOf<String, Map<String, Any?>>()
    var upcomingDocuments = emptyList<TripFirestoreDocument>()
    var ownerDocuments = emptyList<TripFirestoreDocument>()
    var failure: Exception? = null
    var createGate: CompletableDeferred<Unit>? = null
    var createCalls = 0
    var getTripCalls = 0
    var ownerQueryCalls = 0
    var lastUpcomingStatus: String? = null
    var lastScheduledAfter: Instant? = null
    var lastOwnerId: String? = null
    var orderStatuses: List<String?> = emptyList()
    var orderStatusCalls = 0
    var transitionCalls = 0
    var beforeTransition: (() -> Unit)? = null
    /** Runs after the write and before the trip is read back, e.g. another device's change. */
    var afterTransition: (() -> Unit)? = null
    /** Runs while a read is in flight, e.g. a sign-out before the response arrives. */
    var beforeRead: (() -> Unit)? = null

    /** Mirrors the transaction: an existing trip is returned unchanged, never overwritten. */
    override suspend fun createTripIfAbsent(
        tripId: String,
        data: Map<String, Any?>,
    ): TripFirestoreDocument {
      createCalls += 1
      throwFailureIfPresent()
      createGate?.await()
      val stored = documents.getOrPut(tripId) { data }
      return TripFirestoreDocument(tripId, stored)
    }

    override suspend fun getTrip(tripId: String): TripFirestoreDocument? {
      getTripCalls += 1
      throwFailureIfPresent()
      beforeRead?.invoke()
      return documents[tripId]?.let { TripFirestoreDocument(id = tripId, data = it) }
    }

    override suspend fun getUpcomingTrips(
        status: String,
        scheduledAfter: Instant,
    ): List<TripFirestoreDocument> {
      throwFailureIfPresent()
      lastUpcomingStatus = status
      lastScheduledAfter = scheduledAfter
      beforeRead?.invoke()
      return upcomingDocuments
    }

    override suspend fun getTripsByOwner(ownerId: String): List<TripFirestoreDocument> {
      ownerQueryCalls += 1
      throwFailureIfPresent()
      lastOwnerId = ownerId
      beforeRead?.invoke()
      return ownerDocuments
    }

    override suspend fun getOrderStatuses(tripId: String): List<String?> {
      orderStatusCalls += 1
      throwFailureIfPresent()
      return orderStatuses
    }

    override suspend fun transitionTrip(
        tripId: String,
        from: String,
        to: String,
        requireSettledOrders: Boolean,
    ): TripTransitionWrite? {
      transitionCalls += 1
      beforeTransition?.invoke()
      throwFailureIfPresent()
      val stored = documents[tripId] ?: return null
      val openOrders = stored["openOrderCount"] as? Long ?: 0L
      val ordersOpen = stored["status"] == from && requireSettledOrders && openOrders > 0L
      val written = stored["status"] == from && !ordersOpen
      if (written) {
        documents[tripId] = stored + mapOf("status" to to, "updatedAt" to SERVER_TIMESTAMP)
      }
      afterTransition?.invoke()
      val document = TripFirestoreDocument(tripId, documents.getValue(tripId))
      return TripTransitionWrite(document, written, ordersOpen)
    }

    private fun throwFailureIfPresent() {
      failure?.let { throw it }
    }
  }
}

private const val TRIP_ID = "trip-1"
private val SERVER_TIME: Instant = Instant.parse("2026-10-04T12:30:00Z")
private val SERVER_TIMESTAMP = Timestamp(SERVER_TIME.epochSecond, SERVER_TIME.nano)
