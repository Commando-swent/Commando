package com.commando.app.ui.trips

// AI assistance: Claude Code, including the publication intent ID (#394) and its bounded,
// offline-aware and saved retry (#429).
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.DEFAULT_TRIP_DURATION
import com.commando.app.model.Location
import com.commando.app.model.NewTrip
import com.commando.app.model.Trip
import com.commando.app.model.TripLocations
import com.commando.app.model.TripStatus
import com.commando.app.model.storeIdFor
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Trip creation form. Fields are validated on every edit and again when publishing, since the
 * chosen time may have passed in between. An attempt whose outcome is unknown is kept in
 * [savedStateHandle] for [userId], so it survives process death for that account only. Publishing
 * is refused while [isOnline] is false, and a wait longer than [publishTimeout] is uncertain.
 */
class CreateTripViewModel(
    private val repository: TripRepository,
    private val savedStateHandle: SavedStateHandle,
    private val userId: String,
    private val isOnline: StateFlow<Boolean>,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val publishTimeout: Duration = 15.seconds,
) : ViewModel() {
  private enum class Field {
    STORE,
    DATE,
    TIME,
    RETURN_TIME,
    CAPACITY,
    HANDOFF_LOCATION,
  }

  private val touchedFields = mutableSetOf<Field>()
  /** Set by [publishAnyway] for the current inputs; any edit asks again. */
  private var overlapAccepted = false
  // Kept apart from touchedFields: a Publish tap shows every error but must not freeze the default.
  private var returnTimePicked = false
  /**
   * The trip ID and trip of an attempt whose outcome is unknown. Retries resend exactly this
   * intent, never a new ID per tap, and edits wait until the server settles it.
   */
  private var pending: Pair<String, NewTrip>? = null
    set(value) {
      field = value
      savedStateHandle[PENDING_KEY] = value?.let { (id, trip) -> trip.toSaved(id) }
    }

  private val mutableState = MutableStateFlow(CreateTripUiState())
  val uiState: StateFlow<CreateTripUiState> = mutableState.asStateFlow()

  init {
    // Another account's attempt, or an unreadable one, is dropped: it is not this user's to check.
    pending =
        runCatching {
          savedStateHandle
              .get<ArrayList<String>>(PENDING_KEY)
              ?.takeIf { it.firstOrNull() == userId }
              ?.let { it[1] to it.toNewTrip() }
        }
            .getOrNull()
    pending?.let { (_, trip) ->
      // Errors are shown if a retry fails definitively and unlocks the form.
      touchedFields += Field.entries
      returnTimePicked = true
      val local = trip.scheduledAt.atZone(clock.zone)
      mutableState.value =
          validate(
              CreateTripUiState(
                  store = trip.store,
                  stores =
                      trip.storeIds.mapNotNull { id ->
                        TripLocations.stores.find { storeIdFor(it.name) == id }
                      },
                  date = local.toLocalDate(),
                  time = local.toLocalTime(),
                  returnTime = trip.returnAt.atZone(clock.zone).toLocalTime(),
                  capacity = trip.capacity.toString(),
                  handoffLocation = trip.handoffLocation,
                  hasUncertainPublication = true,
              ),
              clock.instant(),
          )
    }
  }

  fun setStore(store: Location) = edit(Field.STORE) { copy(store = store, stores = listOf(store)) }

  fun toggleStore(store: Location) =
      edit(Field.STORE) {
        val selected = if (store in stores) stores - store else stores + store
        copy(store = selected.firstOrNull(), stores = selected)
      }

  fun setDate(date: LocalDate) = edit(Field.DATE) { copy(date = date) }

  fun setTime(time: LocalTime) =
      edit(Field.TIME) {
        // The default follows the departure until the user picks a return time.
        copy(
            time = time,
            returnTime = if (returnTimePicked) returnTime else time.plusHours(1),
        )
      }

  fun setReturnTime(time: LocalTime) =
      edit(Field.RETURN_TIME) {
        returnTimePicked = true
        copy(returnTime = time)
      }

  fun setCapacity(capacity: String) = edit(Field.CAPACITY) { copy(capacity = capacity) }

  fun setHandoffLocation(location: Location) =
      edit(Field.HANDOFF_LOCATION) { copy(handoffLocation = location) }

  fun publish() {
    val state = uiState.value
    if (state.isPublishing || state.publishedTrip != null) return
    // An uncertain attempt is resent as it was, even once its departure has passed.
    if (pending == null) touchedFields += Field.entries
    val checked =
        if (pending != null) state else validate(state.copy(publishError = null), clock.instant())
    val newTrip =
        pending?.second
            ?: checked.toNewTrip()
            ?: run {
              mutableState.value = checked
              return
            }
    // Refused before any write, and before a new intent ID exists; a pending one stays pending.
    if (!isOnline.value) {
      mutableState.value = checked.copy(isOffline = true)
      return
    }
    // A retried intent was already checked when it was first sent.
    val checkOverlap = pending == null && !overlapAccepted
    val tripId = pending?.first ?: UUID.randomUUID().toString()
    // Set before launching so two taps in the same frame cannot publish twice.
    mutableState.value =
        state.copy(isPublishing = true, canPublish = false, publishError = null, isOffline = false)
    viewModelScope.launch {
      if (checkOverlap && warnedAboutOverlap(newTrip)) return@launch
      pending = tripId to newTrip
      val result =
          try {
            // A timeout may hide a server commit, so it is uncertain like an unknown failure.
            withTimeoutOrNull(publishTimeout) { repository.publishTrip(tripId, newTrip) }
                ?: RepositoryResult.Error(TripError.Unknown)
          } catch (cancelled: CancellationException) {
            // Rethrow only if this coroutine was cancelled; a repository timeout is a failure.
            currentCoroutineContext().ensureActive()
            RepositoryResult.Error(TripError.Unknown)
          } catch (_: Exception) {
            RepositoryResult.Error(TripError.Unknown)
          }
      onPublishResult(result)
    }
  }

  /** Publishes despite the overlap warning, which stays accepted until the next edit. */
  fun publishAnyway() {
    overlapAccepted = true
    mutableState.value = uiState.value.copy(showOverlapWarning = false)
    publish()
  }

  /** Closes the overlap warning without publishing, so the user can change the trip. */
  fun dismissOverlapWarning() {
    mutableState.value = uiState.value.copy(showOverlapWarning = false)
  }

  /** Shows the overlap warning and unlocks the form when [trip] overlaps; true if it did. */
  private suspend fun warnedAboutOverlap(trip: NewTrip): Boolean {
    if (!overlapsPublishedTrip(trip)) return false
    mutableState.value =
        validate(
            uiState.value.copy(isPublishing = false, showOverlapWarning = true),
            clock.instant(),
        )
    return true
  }

  /**
   * True when [trip] overlaps another PUBLISHED trip of this user; closed, completed and cancelled
   * trips are ignored. The warning is advisory, so a failed or slow read never blocks publishing.
   */
  private suspend fun overlapsPublishedTrip(trip: NewTrip): Boolean {
    val result =
        try {
          withTimeoutOrNull(publishTimeout) { repository.getMyTrips() }
        } catch (cancelled: CancellationException) {
          currentCoroutineContext().ensureActive()
          null
        } catch (_: Exception) {
          null
        }
    val mine = (result as? RepositoryResult.Success)?.data.orEmpty()
    return mine.any {
      // shortcut: a legacy trip without a return time is assumed to last the default duration.
      val end = it.returnAt ?: it.scheduledAt.plus(DEFAULT_TRIP_DURATION)
      it.ownerId == userId &&
          it.status == TripStatus.PUBLISHED &&
          it.scheduledAt < trip.returnAt &&
          trip.scheduledAt < end
    }
  }

  private fun onPublishResult(result: TripResult<Trip>) {
    // Only a network or unknown failure may hide a server commit, so only those keep the ID.
    val uncertain =
        result is RepositoryResult.Error &&
            (result.error == TripError.NetworkError || result.error == TripError.Unknown)
    if (!uncertain) pending = null
    val state = uiState.value.copy(isPublishing = false, hasUncertainPublication = pending != null)
    mutableState.value =
        when (result) {
          is RepositoryResult.Success -> state.copy(publishedTrip = result.data, canPublish = false)
          is RepositoryResult.Error ->
              validate(state.copy(publishError = result.error), clock.instant())
        }
  }

  private fun edit(field: Field, change: CreateTripUiState.() -> CreateTripUiState) {
    val state = uiState.value
    if (state.isPublishing || state.publishedTrip != null || pending != null) return
    touchedFields += field
    overlapAccepted = false
    mutableState.value =
        validate(state.change().copy(publishError = null, isOffline = false), clock.instant())
  }

  private fun validate(state: CreateTripUiState, now: Instant): CreateTripUiState {
    val errors =
        mapOf(
            Field.STORE to storeError(state),
            Field.DATE to dateError(state, now),
            Field.TIME to timeError(state, now),
            Field.RETURN_TIME to returnTimeError(state),
            Field.CAPACITY to capacityError(state),
            Field.HANDOFF_LOCATION to handoffLocationError(state),
        )
    // A locked form shows no field error, since only the retry is possible.
    // A filled return time was chosen by the user or defaulted from a touched departure.
    fun shown(field: Field) =
        errors[field]?.takeIf {
          (field in touchedFields || (field == Field.RETURN_TIME && state.returnTime != null)) &&
              pending == null
        }
    return state.copy(
        storeError = shown(Field.STORE),
        dateError = shown(Field.DATE),
        timeError = shown(Field.TIME),
        returnTimeError = shown(Field.RETURN_TIME),
        capacityError = shown(Field.CAPACITY),
        handoffLocationError = shown(Field.HANDOFF_LOCATION),
        canPublish =
            (pending != null || errors.values.all { it == null }) &&
                !state.isPublishing &&
                state.publishedTrip == null,
    )
  }

  private fun storeError(state: CreateTripUiState) =
      if (state.stores.isEmpty() || state.stores.any { storeIdFor(it.name) == null })
          CreateTripError.STORE_REQUIRED
      else null

  private fun dateError(state: CreateTripUiState, now: Instant) =
      when {
        state.date == null -> CreateTripError.DATE_REQUIRED
        state.date < now.atZone(clock.zone).toLocalDate() -> CreateTripError.DATE_IN_PAST
        else -> null
      }

  private fun timeError(state: CreateTripUiState, now: Instant): CreateTripError? {
    val date = state.date
    return when {
      state.time == null -> CreateTripError.TIME_REQUIRED
      date == null || dateError(state, now) != null -> null
      scheduledAt(date, state.time) <= now -> CreateTripError.TIME_IN_PAST
      else -> null
    }
  }

  private fun handoffLocationError(state: CreateTripUiState) =
      if (state.handoffLocation == null) CreateTripError.HANDOFF_LOCATION_REQUIRED else null

  private fun returnTimeError(state: CreateTripUiState): CreateTripError? =
      when {
        state.returnTime == null -> CreateTripError.RETURN_TIME_REQUIRED
        state.date == null || state.time == null -> null
        scheduledAt(state.date, state.returnTime) <= scheduledAt(state.date, state.time) ->
            CreateTripError.RETURN_NOT_AFTER_DEPARTURE
        else -> null
      }

  private fun capacityError(state: CreateTripUiState) =
      if (state.capacity.toIntOrNull()?.let { it > 0 } == true) null
      else CreateTripError.CAPACITY_INVALID

  private fun scheduledAt(date: LocalDate, time: LocalTime): Instant =
      LocalDateTime.of(date, time).atZone(clock.zone).toInstant()

  /** [canPublish] already checked every field, including that the time is in the future. */
  private fun CreateTripUiState.toNewTrip(): NewTrip? {
    if (!canPublish || stores.isEmpty() || date == null || time == null) return null
    if (handoffLocation == null || returnTime == null) return null
    return NewTrip(
        stores.first(),
        scheduledAt(date, time),
        handoffLocation,
        stores.mapNotNull { storeIdFor(it.name) },
        capacity.toInt(),
        // shortcut: publication supports same-day returns; add a return date for overnight trips.
        scheduledAt(date, returnTime),
    )
  }

  /** Strings only, so it stays bundleable: uid, trip ID, then the trip's fields in order. */
  private fun NewTrip.toSaved(tripId: String): ArrayList<String> =
      ArrayList(
          listOf(
              userId,
              tripId,
              scheduledAt.toString(),
              returnAt.toString(),
              capacity.toString(),
              handoffLocation.name,
          ) + storeIds
      )

  private companion object {
    const val PENDING_KEY = "createTripPendingIntent"

    fun List<String>.toNewTrip(): NewTrip {
      require(size > 6)
      val stores =
          drop(6).map { id ->
            requireNotNull(TripLocations.stores.find { storeIdFor(it.name) == id })
          }
      return NewTrip(
          stores.first(),
          Instant.parse(this[2]),
          requireNotNull(TripLocations.handoffPoints.find { it.name == this[5] }),
          drop(6),
          this[4].toInt(),
          Instant.parse(this[3]),
      )
    }
  }
}
