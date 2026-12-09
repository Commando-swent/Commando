package com.commando.app.model

// AI assistance: Claude Code (#429).
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

data class Trip(
    val id: String,
    val ownerId: String,
    val store: Location,
    val scheduledAt: Instant,
    val handoffLocation: Location,
    val status: TripStatus,
    val createdAt: Instant,
    val updatedAt: Instant,
    val storeIds: List<String> = listOfNotNull(storeIdFor(store.name)),
    val capacity: Int? = null,
    val acceptedOrderCount: Int = 0,
    val returnAt: Instant? = null,
) {
  init {
    // copy(store = …) does not recompute storeIds, so a trip whose chains drift fails here.
    require(storeIds.firstOrNull() == storeIdFor(store.name)) {
      "storeIds must start with the named store's chain"
    }
  }

  /** Places left for new orders; null for a legacy trip, which has no limit. */
  val remainingCapacity: Int?
    get() = capacity?.let { (it - acceptedOrderCount).coerceAtLeast(0) }

  /** Informational only: accepting an order re-checks capacity in its transaction. */
  val isFull: Boolean
    get() = remainingCapacity == 0

  /**
   * True when this stored trip is the publication of [intent]. Firestore keeps microseconds, so the
   * departure is compared at that precision by every repository.
   */
  fun isPublicationOf(intent: NewTrip): Boolean =
      store == intent.store &&
          handoffLocation == intent.handoffLocation &&
          scheduledAt.truncatedTo(ChronoUnit.MICROS) ==
              intent.scheduledAt.truncatedTo(ChronoUnit.MICROS) &&
          (capacity == null ||
              (storeIds == intent.storeIds &&
                  capacity == intent.capacity &&
                  returnAt?.truncatedTo(ChronoUnit.MICROS) ==
                      intent.returnAt.truncatedTo(ChronoUnit.MICROS)))
}

/** Assumed trip length when no return time is set, for new and legacy trips alike. */
val DEFAULT_TRIP_DURATION: Duration = Duration.ofHours(1)

data class NewTrip(
    val store: Location,
    val scheduledAt: Instant,
    val handoffLocation: Location,
    val storeIds: List<String> = listOfNotNull(storeIdFor(store.name)),
    val capacity: Int = 1,
    val returnAt: Instant = scheduledAt.plus(DEFAULT_TRIP_DURATION),
)

data class Location(val name: String, val latitude: Double, val longitude: Double)

enum class TripStatus {
  PUBLISHED,
  IN_PROGRESS,
  COMPLETED,
  CANCELLED,
}
