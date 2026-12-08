package com.commando.app.data.repository

// AI assistance: Claude Code for trip transitions (#233, #449) and idempotent publication
// (#394); OpenAI Codex for live feeds.
import com.commando.app.model.Location
import com.commando.app.model.NewTrip
import com.commando.app.model.OrderStatus
import com.commando.app.model.SUPPORTED_STORE_IDS
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.model.TripTransition
import com.commando.app.model.blocksTripCompletion
import com.commando.app.model.storeIdFor
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map

/** In-memory [TripRepository] for tests and previews. */
class FakeTripRepository(
    private val currentUserId: String,
    private val now: () -> Instant = Instant::now,
    initialTrips: List<Trip> = emptyList(),
    /** Statuses of the orders of a trip, consulted only to complete it; none by default. */
    private val tripOrderStatuses: suspend (tripId: String) -> List<OrderStatus> = { emptyList() },
) : TripRepository {

  private val changes = MutableStateFlow(0L)

  override fun observeUpcomingTrips() =
      changes.map { getUpcomingTrips() }.expireUpcomingTrips(now).filterNotNull()

  private val trips = initialTrips.associateByTo(linkedMapOf(), Trip::id)

  var forcedError: TripError? = null
    set(value) {
      field = value
      changes.value += 1
    }

  override suspend fun publishTrip(tripId: String, newTrip: NewTrip): TripResult<Trip> {
    forcedError?.let {
      return TripResult.Error(it)
    }
    // Same at-most-once contract as Firestore: a stored trip is never overwritten.
    trips[tripId]?.let { stored ->
      return when {
        stored.ownerId != currentUserId -> TripResult.Error(TripError.PermissionDenied)
        !stored.isPublicationOf(newTrip) -> TripResult.Error(TripError.InvalidData)
        else -> TripResult.Success(stored)
      }
    }

    val createdAt = now()
    if (!tripId.isDocumentId() || !newTrip.isValid(createdAt)) {
      return TripResult.Error(TripError.InvalidData)
    }

    val trip =
        Trip(
            id = tripId,
            ownerId = currentUserId,
            store = newTrip.store,
            scheduledAt = newTrip.scheduledAt,
            handoffLocation = newTrip.handoffLocation,
            status = TripStatus.PUBLISHED,
            createdAt = createdAt,
            updatedAt = createdAt,
            storeIds = newTrip.storeIds,
            capacity = newTrip.capacity,
            returnAt = newTrip.returnAt,
        )
    trips[trip.id] = trip
    changes.value += 1
    return TripResult.Success(trip)
  }

  override suspend fun getTripById(tripId: String): TripResult<Trip> {
    forcedError?.let {
      return TripResult.Error(it)
    }
    return trips[tripId]?.let { TripResult.Success(it) } ?: TripResult.Error(TripError.NotFound)
  }

  override suspend fun getUpcomingTrips(): TripResult<List<Trip>> {
    forcedError?.let {
      return TripResult.Error(it)
    }
    val currentTime = now()
    return TripResult.Success(
        trips.values
            .filter { it.status == TripStatus.PUBLISHED && it.scheduledAt > currentTime }
            .sortedBy(Trip::scheduledAt)
    )
  }

  override suspend fun getMyTrips(): TripResult<List<Trip>> {
    forcedError?.let {
      return TripResult.Error(it)
    }
    return TripResult.Success(trips.values.filter { it.ownerId == currentUserId })
  }

  override suspend fun transitionTrip(
      tripId: String,
      transition: TripTransition,
  ): TripResult<Trip> {
    forcedError?.let {
      return TripResult.Error(it)
    }
    if (!tripId.isDocumentId()) return TripResult.Error(TripError.InvalidData)
    val trip = trips[tripId] ?: return TripResult.Error(TripError.NotFound)
    trip.transitionPrecheck(currentUserId, transition)?.let {
      return it
    }
    if (
        transition.requiresSettledOrders &&
            tripOrderStatuses(tripId).any(OrderStatus::blocksTripCompletion)
    ) {
      return TripResult.Error(TripError.OrdersStillOpen)
    }
    val updated = trip.copy(status = transition.target, updatedAt = now())
    trips[tripId] = updated
    changes.value += 1
    return TripResult.Success(updated)
  }

  private fun NewTrip.isValid(currentTime: Instant): Boolean =
      store.isValid() &&
          handoffLocation.isValid() &&
          scheduledAt > currentTime &&
          storeIds.isNotEmpty() &&
          storeIds.distinct().size == storeIds.size &&
          storeIds.all { it in SUPPORTED_STORE_IDS } &&
          storeIds.first() == storeIdFor(store.name) &&
          capacity > 0 &&
          returnAt > scheduledAt

  private fun Location.isValid(): Boolean =
      name.isNotBlank() &&
          latitude.isFinite() &&
          latitude in -90.0..90.0 &&
          longitude.isFinite() &&
          longitude in -180.0..180.0
}
