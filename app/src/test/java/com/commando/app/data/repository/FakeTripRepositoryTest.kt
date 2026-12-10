package com.commando.app.data.repository

// AI assistance: Claude Code for idempotent publication tests (#394).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.Location
import com.commando.app.model.NewTrip
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeTripRepositoryTest {

  private val currentTime = Instant.parse("2026-10-04T12:00:00Z")
  private val store = Location(name = "Migros", latitude = 46.5191, longitude = 6.6332)
  private val handoff = Location(name = "EPFL", latitude = 46.5188, longitude = 6.5665)

  @Test
  fun publishTrip_withValidData_createsAndStoresTrip() = runTest {
    val repository = createRepository()
    val newTrip = newTripAt(currentTime.plusSeconds(3_600))

    val result = repository.publishTrip(newTrip)

    assertTrue(result is RepositoryResult.Success)
    val trip = (result as RepositoryResult.Success).data
    assertTrue(trip.id.isNotBlank())
    assertEquals("current-user", trip.ownerId)
    assertEquals(store, trip.store)
    assertEquals(newTrip.scheduledAt, trip.scheduledAt)
    assertEquals(handoff, trip.handoffLocation)
    assertEquals(TripStatus.PUBLISHED, trip.status)
    assertEquals(currentTime, trip.createdAt)
    assertEquals(currentTime, trip.updatedAt)
    assertEquals(RepositoryResult.Success(trip), repository.getTripById(trip.id))
  }

  @Test
  fun publishTrip_twice_generatesDifferentIds() = runTest {
    val repository = createRepository()

    val first = repository.publishTrip(newTripAt(currentTime.plusSeconds(3_600))).successData()
    val second = repository.publishTrip(newTripAt(currentTime.plusSeconds(7_200))).successData()

    assertNotEquals(first.id, second.id)
  }

  @Test
  fun publishTrip_withBlankNameInEitherLocation_returnsInvalidDataWithoutStoringTrips() = runTest {
    val repository = createRepository()
    val validTrip = newTripAt(currentTime.plusSeconds(3_600))
    val invalidTrips =
        listOf(
            validTrip.copy(store = store.copy(name = "   ")),
            validTrip.copy(handoffLocation = handoff.copy(name = "   ")),
        )

    invalidTrips.forEach { invalidTrip ->
      assertEquals(
          RepositoryResult.Error(TripError.InvalidData),
          repository.publishTrip(invalidTrip),
      )
    }

    assertEquals(RepositoryResult.Success(emptyList<Trip>()), repository.getMyTrips())
  }

  @Test
  fun publishTrip_withInvalidStoresCapacityOrReturn_returnsInvalidData() = runTest {
    val repository = createRepository()
    val validTrip = newTripAt(currentTime.plusSeconds(3_600))
    listOf(
            validTrip.copy(storeIds = emptyList()),
            validTrip.copy(storeIds = listOf("migros", "migros")),
            validTrip.copy(storeIds = listOf("migros", "other")),
            validTrip.copy(storeIds = listOf("coop", "migros")),
            validTrip.copy(capacity = 0),
            validTrip.copy(returnAt = validTrip.scheduledAt),
        )
        .forEach {
          assertEquals(
              it.toString(),
              RepositoryResult.Error(TripError.InvalidData),
              repository.publishTrip(it),
          )
        }

    assertEquals(RepositoryResult.Success(emptyList<Trip>()), repository.getMyTrips())
  }

  @Test
  fun capacityTrip_isThePublicationOnlyOfTheSameStoresCapacityAndReturn() {
    val intent =
        newTripAt(currentTime.plusSeconds(3_600))
            .copy(storeIds = listOf("migros", "coop"), capacity = 2)
    val stored =
        trip("trip-1", scheduledAt = intent.scheduledAt)
            .copy(storeIds = intent.storeIds, capacity = 2, returnAt = intent.returnAt.plusNanos(1))

    assertTrue(stored.isPublicationOf(intent))
    listOf(
            intent.copy(storeIds = listOf("migros")),
            intent.copy(capacity = 3),
            intent.copy(returnAt = intent.returnAt.plusSeconds(1)),
        )
        .forEach { assertFalse(it.toString(), stored.isPublicationOf(it)) }
  }

  @Test
  fun publishTrip_withOutOfRangeCoordinateInEitherLocation_returnsInvalidData() = runTest {
    val repository = createRepository()
    val invalidLocations =
        listOf(
            store.copy(latitude = -90.1),
            store.copy(latitude = 90.1),
            store.copy(longitude = -180.1),
            store.copy(longitude = 180.1),
        )

    invalidLocations.forEach { invalidLocation ->
      val validTrip = newTripAt(currentTime.plusSeconds(3_600))
      val invalidTrips =
          listOf(
              validTrip.copy(store = invalidLocation),
              validTrip.copy(handoffLocation = invalidLocation),
          )

      invalidTrips.forEach { invalidTrip ->
        assertEquals(
            RepositoryResult.Error(TripError.InvalidData),
            repository.publishTrip(invalidTrip),
        )
      }
    }
  }

  @Test
  fun publishTrip_withBoundaryCoordinatesInEitherLocation_succeeds() = runTest {
    val repository = createRepository()
    val boundaryLocations =
        listOf(
            Location(name = "Migros southwest boundary", latitude = -90.0, longitude = -180.0),
            Location(name = "Migros northeast boundary", latitude = 90.0, longitude = 180.0),
        )

    boundaryLocations.forEach { boundaryLocation ->
      val validTrip = newTripAt(currentTime.plusSeconds(3_600))
      assertTrue(
          repository.publishTrip(validTrip.copy(store = boundaryLocation))
              is RepositoryResult.Success
      )
      assertTrue(
          repository.publishTrip(validTrip.copy(handoffLocation = boundaryLocation))
              is RepositoryResult.Success
      )
    }
  }

  @Test
  fun publishTrip_withNonFiniteCoordinateInEitherLocation_returnsInvalidData() = runTest {
    val repository = createRepository()
    val nonFiniteValues = listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY)

    nonFiniteValues.forEach { nonFiniteValue ->
      val validTrip = newTripAt(currentTime.plusSeconds(3_600))
      val invalidTrips =
          listOf(
              validTrip.copy(store = store.copy(latitude = nonFiniteValue)),
              validTrip.copy(store = store.copy(longitude = nonFiniteValue)),
              validTrip.copy(handoffLocation = handoff.copy(latitude = nonFiniteValue)),
              validTrip.copy(handoffLocation = handoff.copy(longitude = nonFiniteValue)),
          )

      invalidTrips.forEach { invalidTrip ->
        assertEquals(
            RepositoryResult.Error(TripError.InvalidData),
            repository.publishTrip(invalidTrip),
        )
      }
    }
  }

  @Test
  fun publishTrip_atScheduleBoundary_acceptsOnlyTimesAfterNow() = runTest {
    val repository = createRepository()

    listOf(currentTime.minusSeconds(1), currentTime).forEach { scheduledAt ->
      assertEquals(
          RepositoryResult.Error(TripError.InvalidData),
          repository.publishTrip(newTripAt(scheduledAt)),
      )
    }

    assertTrue(
        repository.publishTrip(newTripAt(currentTime.plusNanos(1))) is RepositoryResult.Success
    )
  }

  @Test
  fun publishTrip_readsClockOnceAndUsesThatInstantForBothTimestamps() = runTest {
    var clockReads = 0
    val repository =
        FakeTripRepository(
            currentUserId = "current-user",
            now = {
              val instant = currentTime.plusSeconds(clockReads.toLong())
              clockReads += 1
              instant
            },
        )

    val trip = repository.publishTrip(newTripAt(currentTime.plusSeconds(3_600))).successData()

    assertEquals(1, clockReads)
    assertEquals(currentTime, trip.createdAt)
    assertEquals(trip.createdAt, trip.updatedAt)
  }

  @Test
  fun getTripById_withExistingId_returnsTrip() = runTest {
    val existingTrip = trip(id = "existing", scheduledAt = currentTime.plusSeconds(3_600))
    val repository = createRepository(initialTrips = listOf(existingTrip))

    assertEquals(RepositoryResult.Success(existingTrip), repository.getTripById(existingTrip.id))
  }

  @Test
  fun getTripById_withMissingId_returnsNotFound() = runTest {
    val repository = createRepository()

    assertEquals(
        RepositoryResult.Error(TripError.NotFound),
        repository.getTripById("missing"),
    )
  }

  @Test
  fun getUpcomingTrips_returnsAllFuturePublishedTripsSortedByScheduledTime() = runTest {
    val later = trip(id = "later", scheduledAt = currentTime.plusSeconds(7_200))
    val earlier = trip(id = "earlier", scheduledAt = currentTime.plusSeconds(3_600))
    val repository = createRepository(initialTrips = listOf(later, earlier))

    assertEquals(
        RepositoryResult.Success(listOf(earlier, later)),
        repository.getUpcomingTrips(),
    )
  }

  @Test
  fun getUpcomingTrips_excludesPastAndNonPublishedTrips() = runTest {
    val upcoming = trip(id = "upcoming", scheduledAt = currentTime.plusSeconds(3_600))
    val excludedTrips =
        listOf(
            trip(id = "past", scheduledAt = currentTime.minusSeconds(1)),
            trip(id = "now", scheduledAt = currentTime),
            trip(
                id = "in-progress",
                scheduledAt = currentTime.plusSeconds(3_600),
                status = TripStatus.IN_PROGRESS,
            ),
            trip(
                id = "completed",
                scheduledAt = currentTime.plusSeconds(3_600),
                status = TripStatus.COMPLETED,
            ),
            trip(
                id = "cancelled",
                scheduledAt = currentTime.plusSeconds(3_600),
                status = TripStatus.CANCELLED,
            ),
        )
    val repository = createRepository(initialTrips = excludedTrips + upcoming)

    assertEquals(
        RepositoryResult.Success(listOf(upcoming)),
        repository.getUpcomingTrips(),
    )
  }

  @Test
  fun getUpcomingTrips_withNoMatches_returnsEmptyList() = runTest {
    val repository =
        createRepository(
            initialTrips = listOf(trip(id = "past", scheduledAt = currentTime.minusSeconds(1)))
        )

    assertEquals(RepositoryResult.Success(emptyList<Trip>()), repository.getUpcomingTrips())
  }

  @Test
  fun getUpcomingTrips_readsClockOncePerOperation() = runTest {
    var clockReads = 0
    val repository =
        FakeTripRepository(
            currentUserId = "current-user",
            now = {
              clockReads += 1
              currentTime
            },
            initialTrips =
                listOf(
                    trip(id = "first", scheduledAt = currentTime.plusSeconds(1)),
                    trip(id = "second", scheduledAt = currentTime.plusSeconds(2)),
                ),
        )

    repository.getUpcomingTrips()

    assertEquals(1, clockReads)
  }

  @Test
  fun getMyTrips_filtersOnlyByOwnerAndPreservesAllDatesAndStatuses() = runTest {
    val mine =
        TripStatus.entries.mapIndexed { index, status ->
          trip(
              id = "mine-$status",
              ownerId = "current-user",
              scheduledAt = currentTime.minusSeconds((index + 1).toLong()),
              status = status,
          )
        }
    val someoneElses = trip(id = "theirs", ownerId = "another-user")
    val repository = createRepository(initialTrips = listOf(someoneElses) + mine)

    assertEquals(RepositoryResult.Success(mine), repository.getMyTrips())
  }

  @Test
  fun configuredError_isReturnedByEveryOperationWithoutMutationAndCanBeCleared() = runTest {
    val repository = createRepository()
    val errors =
        listOf(
            TripError.NotFound,
            TripError.NetworkError,
            TripError.PermissionDenied,
            TripError.InvalidData,
            TripError.Unknown,
        )

    errors.forEach { error ->
      repository.forcedError = error
      val expected = RepositoryResult.Error(error)
      assertEquals(expected, repository.publishTrip(newTripAt(currentTime.plusSeconds(3_600))))
      assertEquals(expected, repository.getTripById("missing"))
      assertEquals(expected, repository.getUpcomingTrips())
      assertEquals(expected, repository.getMyTrips())
    }

    repository.forcedError = null
    assertEquals(RepositoryResult.Success(emptyList<Trip>()), repository.getUpcomingTrips())
    assertTrue(
        repository.publishTrip(newTripAt(currentTime.plusSeconds(3_600)))
            is RepositoryResult.Success
    )
  }

  @Test
  fun publishTrip_withStoredId_returnsItOrFailsWithoutOverwriting() = runTest {
    val stored = trip("trip-1", status = TripStatus.IN_PROGRESS)
    val foreign = trip("trip-2", ownerId = "someone-else")
    val departed = trip("trip-3", scheduledAt = currentTime.minusSeconds(1))
    val repository = createRepository(listOf(stored, foreign, departed))
    val sameIntent = newTripAt(stored.scheduledAt)

    assertEquals(RepositoryResult.Success(stored), repository.publishTrip("trip-1", sameIntent))
    // Same Trip.isPublicationOf as Firestore: below a microsecond is the same departure.
    val subMicro = sameIntent.copy(scheduledAt = stored.scheduledAt.plusNanos(1))
    assertEquals(RepositoryResult.Success(stored), repository.publishTrip("trip-1", subMicro))
    assertEquals(
        RepositoryResult.Success(departed),
        repository.publishTrip("trip-3", newTripAt(departed.scheduledAt)),
    )
    assertEquals(
        RepositoryResult.Error(TripError.PermissionDenied),
        repository.publishTrip("trip-2", sameIntent),
    )
    listOf(
            sameIntent.copy(store = handoff),
            sameIntent.copy(scheduledAt = stored.scheduledAt.plusSeconds(1)),
            sameIntent.copy(handoffLocation = store),
        )
        .forEach {
          assertEquals(
              RepositoryResult.Error(TripError.InvalidData),
              repository.publishTrip("trip-1", it),
          )
        }
    assertEquals(
        RepositoryResult.Error(TripError.InvalidData),
        repository.publishTrip("  ", sameIntent),
    )

    assertEquals(RepositoryResult.Success(stored), repository.getTripById("trip-1"))
    assertEquals(RepositoryResult.Success(foreign), repository.getTripById("trip-2"))
    assertEquals(listOf(stored, departed), repository.getMyTrips().successData())
  }

  private fun createRepository() =
      FakeTripRepository(
          currentUserId = "current-user",
          now = { currentTime },
      )

  private fun createRepository(initialTrips: List<Trip>) =
      FakeTripRepository(
          currentUserId = "current-user",
          now = { currentTime },
          initialTrips = initialTrips,
      )

  private fun newTripAt(scheduledAt: Instant) =
      NewTrip(store = store, scheduledAt = scheduledAt, handoffLocation = handoff)

  private fun trip(
      id: String,
      ownerId: String = "current-user",
      scheduledAt: Instant = currentTime.plusSeconds(3_600),
      status: TripStatus = TripStatus.PUBLISHED,
  ) =
      Trip(
          id = id,
          ownerId = ownerId,
          store = store,
          scheduledAt = scheduledAt,
          handoffLocation = handoff,
          status = status,
          createdAt = currentTime.minusSeconds(3_600),
          updatedAt = currentTime.minusSeconds(3_600),
      )

  private fun <T> TripResult<T>.successData(): T =
      when (this) {
        is RepositoryResult.Success -> data
        is RepositoryResult.Error -> error("Expected success, got $error")
      }
}
