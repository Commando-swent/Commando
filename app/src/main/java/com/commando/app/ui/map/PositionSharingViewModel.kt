package com.commando.app.ui.map

// AI assistance: OpenAI Codex; Claude Code for retrying after network loss (#463, #622).
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.location.*
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.CommandoPositionRepository
import com.commando.app.data.repository.location.PositionUnavailableException
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.*
import com.commando.app.ui.session.SessionGuard
import java.time.Clock
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Foreground sharing is explicit; failures are user-visible and cleanup precedes normal sign-out.
 */
sealed interface PositionSharingState {
  data object Off : PositionSharingState

  data object Starting : PositionSharingState

  data object WaitingForLocation : PositionSharingState

  data object Live : PositionSharingState

  data object Stopping : PositionSharingState

  data class Failed(val reason: SharingFailureReason) : PositionSharingState
}

/** Localized by the UI; never expose platform/backend exception messages to users. */
enum class SharingFailureReason {
  PERMISSION,
  LOCATION,
  PUBLISH,
  STOP,
  NO_TRIP,
}

/** Separate consent is available only while publishing an eligible upcoming trip. */
enum class DiscoverySharingState {
  UNAVAILABLE,
  PRIVATE,
  DISCOVERABLE,
}

/** Discovery can be switched off while its previous publication is still visible. */
internal fun DiscoverySharingState.canToggleWhile(sharing: PositionSharingState): Boolean =
    when (this) {
      DiscoverySharingState.UNAVAILABLE -> false
      DiscoverySharingState.PRIVATE -> sharing == PositionSharingState.Live
      DiscoverySharingState.DISCOVERABLE ->
          sharing == PositionSharingState.Live || sharing == PositionSharingState.WaitingForLocation
    }

/**
 * Publishes only with explicit consent. Eligibility is rechecked each publication cycle; a network
 * failure skips that cycle, and other failures stop sharing until the user retries.
 * [createRepository] is lazy to avoid pre-consent backend work. [trips] supplies owned trips,
 * [provider] supplies fixes and session inputs prevent stale uploads.
 */
class PositionSharingViewModel(
    createRepository: () -> CommandoPositionRepository,
    private val trips: TripRepository,
    private val provider: DeviceLocationProvider,
    currentUserId: () -> String?,
    sessionChanges: Flow<String?>,
    private val clock: Clock = Clock.systemUTC(),
    private val elapsedMillis: () -> Long = SystemClock::elapsedRealtime,
) : ViewModel() {
  private val repository: CommandoPositionRepository by lazy(createRepository)
  private val mutableState = MutableStateFlow<PositionSharingState>(PositionSharingState.Off)
  val uiState = mutableState.asStateFlow()
  private val mutableDiscovery = MutableStateFlow(DiscoverySharingState.UNAVAILABLE)
  val discoveryState = mutableDiscovery.asStateFlow()
  private val session = SessionGuard(currentUserId)
  private val transitions = Mutex()
  private var worker: Job? = null
  private var dirty = false
  private var discoveryConsent = false
  private var sharedTripId: String? = null
  /** The trip last published successfully in this sharing session. */
  private var lastTripId: String? = null
  /**
   * After a connection loss, the trip this sharing session stays on (#622). It survives a restart
   * of the publication loop by [setDiscoveryEnabled]; [start] and a stop clear it.
   */
  private var pinnedTripId: String? = null

  init {
    viewModelScope.launch { sessionChanges.collect { if (session.hasEnded(it)) stop().await() } }
  }

  /** Only the permission host's explicit successful opt-in invokes this method. */
  fun start(permissionGranted: Boolean) {
    viewModelScope.launch {
      transitions.withLock {
        if (session.hasEnded() || session.initialUserId == null) return@withLock
        discoveryConsent = false
        worker?.cancelAndJoin()
        worker = null
        lastTripId = null
        pinnedTripId = null
        if (!permissionGranted) {
          if (dirty && !cleanup()) return@withLock
          mutableState.value = PositionSharingState.Failed(SharingFailureReason.PERMISSION)
          return@withLock
        }
        mutableState.value = PositionSharingState.Starting
        worker = viewModelScope.launch { publishWhileActive() }
      }
    }
  }

  /** Changing audience is explicit and replaces the former publication before restarting. */
  fun setDiscoveryEnabled(enabled: Boolean) {
    viewModelScope.launch {
      transitions.withLock {
        val discovery = mutableDiscovery.value
        if (session.hasEnded() || !discovery.canToggleWhile(mutableState.value)) return@withLock
        if (enabled == (discovery == DiscoverySharingState.DISCOVERABLE)) return@withLock
        if (!enabled) discoveryConsent = false
        worker?.cancelAndJoin()
        worker = null
        if (dirty) return@withLock
        discoveryConsent = enabled
        mutableState.value = PositionSharingState.Starting
        worker = viewModelScope.launch { publishWhileActive() }
      }
    }
  }

  /** Returns a ViewModel-owned stop operation; await confirmation before normal sign-out. */
  fun stop(): Deferred<Boolean> = viewModelScope.async { stopPublishing() }

  /** Requests ViewModel-owned lifecycle cleanup; failures remain visible in [uiState]. */
  fun requestStop() {
    viewModelScope.launch { stopPublishing() }
  }

  private suspend fun stopPublishing(): Boolean = transitions.withLock {
    discoveryConsent = false
    worker?.cancelAndJoin()
    worker = null
    lastTripId = null
    pinnedTripId = null
    if (dirty) cleanup()
    else {
      mutableDiscovery.value = DiscoverySharingState.UNAVAILABLE
      mutableState.value = PositionSharingState.Off
      true
    }
  }

  @OptIn(FlowPreview::class)
  private suspend fun publishWhileActive() {
    var failure: SharingFailureReason? = null
    try {
      coroutineScope {
        val updates = provider.locationUpdates().conflate().produceIn(this)
        var lastCaptureMillis: Long? = null
        var update: DeviceLocationResult? = null
        var nextPublicationAt = elapsedMillis()
        while (true) {
          currentCoroutineContext().ensureActive()
          update = coalesceFix(update, updates, nextPublicationAt)
          try {
            val trip = loadTripToShare()
            val location = update ?: requestLocation(updates)
            publishPosition(trip, location, lastCaptureMillis, update != null)?.let { capture ->
              lastCaptureMillis = capture
              lastTripId = trip.id
              nextPublicationAt = elapsedMillis() + MIN_PUBLICATION_SPACING_MILLIS
            }
          } catch (_: PositionUnavailableException) {
            pinnedTripId = pinnedTripId ?: lastTripId
          }
          // A new fix wakes the publisher. A quiet source still checks eligibility and retries.
          update =
              withTimeoutOrNull(PUBLICATION_INTERVAL_MILLIS) {
                updates.receiveCatching().getOrNull() ?: awaitCancellation()
              }
        }
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: SharingFailure) {
      failure = error.reason
    } catch (_: Exception) {
      failure = SharingFailureReason.PUBLISH
    } finally {
      withContext(NonCancellable) {
        val deleted = cleanup()
        if (deleted) failure?.let { mutableState.value = PositionSharingState.Failed(it) }
      }
    }
  }

  private suspend fun coalesceFix(
      update: DeviceLocationResult?,
      updates: ReceiveChannel<DeviceLocationResult>,
      nextPublicationAt: Long,
  ): DeviceLocationResult? {
    val remaining = nextPublicationAt - elapsedMillis()
    if (update !is DeviceLocationResult.Available || remaining <= 0) return update
    delay(remaining)
    return updates.tryReceive().getOrNull() ?: update
  }

  private suspend fun loadTripToShare(): Trip =
      when (val result = trips.getMyTrips()) {
        is RepositoryResult.Success ->
            tripToShare(result.data, pinnedTripId)
                ?: throw SharingFailure(SharingFailureReason.NO_TRIP)
        is RepositoryResult.Error -> {
          if (result.error == TripError.NetworkError) throw PositionUnavailableException()
          throw SharingFailure(SharingFailureReason.PUBLISH)
        }
      }

  /** A foreground fix can satisfy the request while Android's one-shot read is still pending. */
  private suspend fun requestLocation(
      updates: ReceiveChannel<DeviceLocationResult>
  ): DeviceLocationResult? =
      withTimeoutOrNull(MapLocationViewModel.REQUEST_TIMEOUT_MILLIS) {
        coroutineScope {
          val oneShot = async { provider.currentLocation() }
          try {
            select {
              updates.onReceiveCatching { it.getOrNull() ?: oneShot.await() }
              oneShot.onAwait { it }
            }
          } finally {
            oneShot.cancel()
          }
        }
      }

  /**
   * The owner's trip to share: the in-progress trip, else the next upcoming one. Once
   * [pinnedTripId] is set after a connection loss, only that trip is shared while it stays
   * eligible, whatever the ranking, until the owner starts sharing again; another trip needs a new
   * start (#622).
   */
  private fun tripToShare(owned: List<Trip>, pinnedTripId: String?): Trip? {
    val eligible = owned.filter {
      it.ownerId == session.initialUserId &&
          (it.status == TripStatus.IN_PROGRESS ||
              (it.status == TripStatus.PUBLISHED && it.scheduledAt > clock.instant()))
    }
    if (pinnedTripId != null) return eligible.firstOrNull { it.id == pinnedTripId }
    return eligible.firstOrNull { it.status == TripStatus.IN_PROGRESS }
        ?: eligible.minByOrNull { it.scheduledAt }
  }

  private suspend fun publishPosition(
      trip: Trip,
      result: DeviceLocationResult?,
      lastCaptureMillis: Long?,
      fromUpdate: Boolean,
  ): Long? {
    val now = elapsedMillis()
    val fix = usableFix(result, now) ?: return waitForLocation(trip.id)
    if (isOldOrRepeatedFix(fix.elapsedRealtimeMillis, lastCaptureMillis, fromUpdate, trip.id))
        return null
    currentCoroutineContext().ensureActive()
    if (session.hasEnded()) throw CancellationException("Sharing session ended")
    // A monotonic fix time belongs only to this boot; persist its original UTC capture age.
    val position =
        CommandoPosition(
            fix.latitude,
            fix.longitude,
            fix.accuracyMeters.toDouble(),
            clock.instant().minusMillis(now - fix.elapsedRealtimeMillis),
        )
    dirty = true
    val eligible = trip.status == TripStatus.PUBLISHED && trip.scheduledAt > clock.instant()
    // Consent belongs to the shared trip and must never follow an automatic trip switch.
    if (!eligible || trip.id != sharedTripId) discoveryConsent = false
    val discoverable = eligible && discoveryConsent
    if (discoverable) mutableDiscovery.value = DiscoverySharingState.DISCOVERABLE
    if (discoverable) repository.publishForDiscovery(trip.id, position)
    else repository.publish(trip.id, position)
    sharedTripId = trip.id
    mutableDiscovery.value =
        when {
          !eligible -> DiscoverySharingState.UNAVAILABLE
          discoverable -> DiscoverySharingState.DISCOVERABLE
          else -> DiscoverySharingState.PRIVATE
        }
    currentCoroutineContext().ensureActive()
    mutableState.value = PositionSharingState.Live
    return fix.elapsedRealtimeMillis
  }

  private fun usableFix(result: DeviceLocationResult?, now: Long): DeviceLocation? =
      when (result) {
        DeviceLocationResult.PermissionDenied ->
            throw SharingFailure(SharingFailureReason.PERMISSION)
        DeviceLocationResult.Unavailable,
        DeviceLocationResult.ServicesDisabled,
        DeviceLocationResult.Failure -> throw SharingFailure(SharingFailureReason.LOCATION)
        is DeviceLocationResult.Available ->
            result.location.takeIf {
              it.isUsable(now) && now - it.elapsedRealtimeMillis < DeviceLocation.MAX_AGE_MILLIS
            }
        else -> null
      }

  private fun waitForLocation(tripId: String): Nothing? {
    // A quiet provider can recover on the next fix. A position from a different trip must go.
    val shared = sharedTripId
    if (dirty && shared != null && tripId != shared)
        throw SharingFailure(SharingFailureReason.LOCATION)
    mutableState.value = PositionSharingState.WaitingForLocation
    return null
  }

  private fun isOldOrRepeatedFix(
      captureMillis: Long,
      lastCaptureMillis: Long?,
      fromUpdate: Boolean,
      tripId: String,
  ): Boolean {
    if (lastCaptureMillis == null) return false
    if (captureMillis < lastCaptureMillis) return true
    return fromUpdate && captureMillis == lastCaptureMillis && tripId == sharedTripId
  }

  private suspend fun cleanup(): Boolean {
    if (!dirty) {
      mutableDiscovery.value = DiscoverySharingState.UNAVAILABLE
      mutableState.value = PositionSharingState.Off
      return true
    }
    mutableState.value = PositionSharingState.Stopping
    return try {
      withTimeout(DELETE_TIMEOUT_MILLIS) { repository.stopSharing() }
      dirty = false
      mutableDiscovery.value = DiscoverySharingState.UNAVAILABLE
      mutableState.value = PositionSharingState.Off
      true
    } catch (_: Exception) {
      currentCoroutineContext().ensureActive()
      mutableState.value = PositionSharingState.Failed(SharingFailureReason.STOP)
      false
    }
  }

  private class SharingFailure(val reason: SharingFailureReason) : Exception()

  companion object {
    const val MIN_PUBLICATION_SPACING_MILLIS = 3_000L
    const val PUBLICATION_INTERVAL_MILLIS = 10_000L
    const val DELETE_TIMEOUT_MILLIS = 5_000L
  }
}
