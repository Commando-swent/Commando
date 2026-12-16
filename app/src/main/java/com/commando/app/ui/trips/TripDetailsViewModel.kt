package com.commando.app.ui.trips

// AI assistance: Claude Code for the close and complete actions (#233).
// AI assistance: OpenAI Codex for public-name lookup and offline transition handling.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.profile.PublicProfileRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.Trip
import com.commando.app.model.TripTransition
import com.commando.app.ui.common.runUiOperation
import com.commando.app.ui.session.SessionGuard
import java.time.Instant
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

sealed class TripDetailsUiState {
  data object Loading : TripDetailsUiState()

  /**
   * Loaded [trip]. [pendingTransition] waits for the owner's confirmation, [transitionInProgress]
   * is true while it is written, and [transitionError] is the last failed change.
   */
  data class Content(
      val trip: Trip,
      val pendingTransition: TripTransition? = null,
      val transitionInProgress: Boolean = false,
      val transitionError: TripError? = null,
      val cachedAt: Instant? = null,
      val canRetry: Boolean = false,
  ) : TripDetailsUiState()

  data class Error(val error: TripError, val offlineUnavailable: Boolean = false) :
      TripDetailsUiState()
}

/**
 * Loads the supplied trip ID and displays repository results unchanged. The owner can also close or
 * complete the trip; the repository and the rules check ownership and the stored status again.
 * Navigation may defer the first load to its resume callback with [loadImmediately].
 */
class TripDetailsViewModel(
    private val repository: TripRepository,
    private val tripId: String,
    private val publicProfiles: Lazy<PublicProfileRepository>? = null,
    currentUserId: (() -> String?)? = null,
    sessionChanges: Flow<String?> = emptyFlow(),
    private val cache: SessionCache? = null,
    private val online: StateFlow<Boolean>? = null,
    loadImmediately: Boolean = true,
) : ViewModel() {
  private val mutableState = MutableStateFlow<TripDetailsUiState>(TripDetailsUiState.Loading)
  val uiState: StateFlow<TripDetailsUiState> = mutableState.asStateFlow()
  private var reloadAfterWrite = false
  private var loadJob: Job? = null
  private val key = tripDetailsKey(tripId)
  private val session = currentUserId?.let(::SessionGuard)
  private val mutablePublicName = MutableStateFlow<Pair<String, String?>?>(null)
  /** Owner UID paired with its public name; null or a missing name uses the screen's fallback. */
  val publicName = mutablePublicName.asStateFlow()
  private var publicNameJob: Job? = null

  init {
    viewModelScope.launch {
      sessionChanges.collect { uid ->
        if (session?.hasEnded(uid) == true) {
          loadJob?.cancel()
          mutableState.value = TripDetailsUiState.Error(TripError.PermissionDenied)
          publicNameJob?.cancel()
          mutablePublicName.value = null
        }
      }
    }
    online?.let {
      viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
        it.drop(1).collect { loadTrip() }
      }
    }
    if (loadImmediately) loadTrip()
  }

  /**
   * Refreshes only the loaded owner's public name on Trip Details resume. Construction performs no
   * profile query, so Review Order can reuse this ViewModel. Overlapping same-owner calls
   * deduplicate; owner changes, cancellation and session changes discard late results independently
   * of ratings. A same-owner refresh keeps the confirmed name on failure; a successful result,
   * including null, replaces it.
   */
  fun refreshPublicName(ownerId: String?) {
    val profiles = publicProfiles ?: return
    if (sessionEnded()) {
      publicNameJob?.cancel()
      mutablePublicName.value = null
      return
    }
    if (
        ownerId == null ||
            (mutableState.value as? TripDetailsUiState.Content)?.trip?.ownerId != ownerId
    ) {
      publicNameJob?.cancel()
      mutablePublicName.value = null
      return
    }
    if (mutablePublicName.value?.first == ownerId && publicNameJob?.isActive == true) return
    publicNameJob?.cancel()
    if (mutablePublicName.value?.first != ownerId) {
      mutablePublicName.value = ownerId to null
    }
    val job =
        viewModelScope.launch(start = CoroutineStart.LAZY) {
          val name =
              runUiOperation(
                  onFailure = { _ ->
                    return@launch
                  }
              ) {
                profiles.value.getDisplayName(ownerId)
              }
          ensureActive()
          if (
              session?.hasEnded() != true &&
                  (mutableState.value as? TripDetailsUiState.Content)?.trip?.ownerId == ownerId
          ) {
            mutablePublicName.value = ownerId to name
          }
        }
    publicNameJob = job
    job.start()
  }

  private fun sessionEnded(): Boolean = session?.hasEnded() == true

  private fun allowsTransition(content: TripDetailsUiState.Content): Boolean =
      !sessionEnded() && online?.value != false && content.cachedAt == null

  /** Reloads the trip, e.g. after an error. */
  fun retry() {
    loadTrip()
  }

  /** Rechecks capacity on resume without replacing visible content during the read. */
  fun refresh() {
    loadTrip(silent = true)
  }

  /** Asks to confirm [transition]; ignored while another change is being written. */
  fun requestTransition(transition: TripTransition) {
    val content = mutableState.value as? TripDetailsUiState.Content ?: return
    if (!allowsTransition(content) || content.transitionInProgress) return
    mutableState.value = content.copy(pendingTransition = transition, transitionError = null)
  }

  /** Closes the confirmation without changing the trip. */
  fun dismissTransition() {
    val content = mutableState.value as? TripDetailsUiState.Content ?: return
    mutableState.value = content.copy(pendingTransition = null)
  }

  /** Writes the confirmed transition; on success the stored trip replaces the displayed one. */
  fun confirmTransition() {
    val content = mutableState.value as? TripDetailsUiState.Content ?: return
    if (!allowsTransition(content)) return
    val transition = content.pendingTransition ?: return
    loadJob?.cancel()
    loadJob = null
    mutableState.value = content.copy(pendingTransition = null, transitionInProgress = true)
    viewModelScope.launch {
      val result =
          runUiOperation(onFailure = { _ -> RepositoryResult.Error(TripError.Unknown) }) {
            repository.transitionTrip(tripId, transition)
          }
      ensureActive()
      if (sessionEnded()) return@launch
      val needsReload = reloadAfterWrite
      reloadAfterWrite = false
      if (result is RepositoryResult.Error && needsReload && online?.value == true) {
        cache?.remove(key)
        mutableState.value = TripDetailsUiState.Loading
        loadTrip()
        return@launch
      }
      mutableState.value =
          when (result) {
            is RepositoryResult.Success -> confirmed(result.data)
            is RepositoryResult.Error -> {
              cache?.remove(key)
              if (online?.value == false) {
                TripDetailsUiState.Error(result.error, offlineUnavailable = true)
              } else content.copy(pendingTransition = null, transitionError = result.error)
            }
          }
    }
  }

  private fun confirmed(trip: Trip): TripDetailsUiState {
    val confirmedAt = Instant.now()
    if (cache?.put(key, trip, confirmedAt) == false) {
      return TripDetailsUiState.Error(TripError.PermissionDenied)
    }
    return TripDetailsUiState.Content(
        trip,
        cachedAt = confirmedAt.takeIf { online?.value == false },
    )
  }

  private fun fallback(error: TripError) =
      cache?.get(key)?.let {
        TripDetailsUiState.Content(
            it.value,
            cachedAt = it.confirmedAt,
            canRetry = online?.value != false,
        )
      } ?: TripDetailsUiState.Error(error, offlineUnavailable = online?.value == false)

  private fun refreshed(trip: Trip): TripDetailsUiState {
    val next = confirmed(trip)
    val current = mutableState.value as? TripDetailsUiState.Content ?: return next
    if (next !is TripDetailsUiState.Content) return next
    return if (current.trip.status == next.trip.status) {
      next.copy(
          pendingTransition = current.pendingTransition,
          transitionError = current.transitionError,
      )
    } else next
  }

  private fun loaded(
      result: TripResult<Trip>,
      silent: Boolean,
      previous: TripDetailsUiState.Content?,
  ): TripDetailsUiState =
      when (result) {
        is RepositoryResult.Success ->
            if (silent) refreshed(result.data) else confirmed(result.data)
        is RepositoryResult.Error ->
            when (result.error) {
              TripError.NetworkError,
              TripError.Unknown ->
                  if (silent && previous != null && previous.cachedAt == null) mutableState.value
                  else fallback(result.error)
              else -> {
                cache?.remove(key)
                TripDetailsUiState.Error(result.error)
              }
            }
      }

  private fun loadTrip(silent: Boolean = false) {
    if (sessionEnded()) return
    val content = mutableState.value as? TripDetailsUiState.Content
    if (silent && content?.pendingTransition != null) return
    // Keep the screen and its action guard until the write's authoritative result arrives.
    if (content?.transitionInProgress == true) {
      reloadAfterWrite = true
      return
    }
    if (online?.value == false) {
      loadJob?.cancel()
      mutableState.value = fallback(TripError.NetworkError)
      return
    }
    if (loadJob?.isActive == true) return
    if (!silent || content == null) mutableState.value = TripDetailsUiState.Loading
    loadJob = viewModelScope.launch {
      val result =
          runUiOperation(onFailure = { _ -> RepositoryResult.Error(TripError.Unknown) }) {
            repository.getTripById(tripId)
          }
      ensureActive()
      if (sessionEnded()) return@launch
      mutableState.value = loaded(result, silent, content)
    }
  }
}

/** The session copy of a confirmed trip, shared with the catalogue (#620). */
internal fun tripDetailsKey(tripId: String) = SessionCache.key<Trip>("trip-details/$tripId")
