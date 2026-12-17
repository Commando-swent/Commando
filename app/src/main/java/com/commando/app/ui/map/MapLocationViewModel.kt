package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.location.DeviceLocationProvider
import com.commando.app.data.location.DeviceLocationResult
import com.commando.app.model.DeviceLocation
import com.commando.app.ui.common.runUiOperation
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Optional location state, independent of trip loading, marker selection and delivery filtering.
 */
sealed interface MapLocationUiState {
  data object Idle : MapLocationUiState

  data object Loading : MapLocationUiState

  data class Resolved(val result: DeviceLocationResult, val recenter: Boolean = true) :
      MapLocationUiState
}

/**
 * Owns a user-triggered request and expires its fix. The host calls [stop] when really leaving the
 * foreground or ending the session, but not during a configuration change: this ViewModel survives
 * rotation and keeps its state. The host can load a fix on entry if permission is already granted.
 */
class MapLocationViewModel(
    private val provider: DeviceLocationProvider,
    private val nowElapsedMillis: () -> Long = SystemClock::elapsedRealtime,
) : ViewModel() {
  private val mutableState = MutableStateFlow<MapLocationUiState>(MapLocationUiState.Idle)
  val uiState: StateFlow<MapLocationUiState> = mutableState.asStateFlow()
  private var requestJob: Job? = null

  /** Replaces any previous request; a denied permission never touches the location provider. */
  fun request(permissionGranted: Boolean, recenter: Boolean = true) {
    stop()
    if (!permissionGranted) {
      mutableState.value = MapLocationUiState.Resolved(DeviceLocationResult.PermissionDenied)
      return
    }
    mutableState.value = MapLocationUiState.Loading
    requestJob = viewModelScope.launch {
      val result =
          runUiOperation(onFailure = { _ -> DeviceLocationResult.Failure }) {
            withTimeoutOrNull(REQUEST_TIMEOUT_MILLIS) { provider.currentLocation() }
                ?: DeviceLocationResult.Unavailable
          }
      currentCoroutineContext().ensureActive()
      if (result is DeviceLocationResult.Available) showUntilExpired(result, recenter)
      else mutableState.value = MapLocationUiState.Resolved(result, recenter)
    }
  }

  /** Publishes a fresh fix, then hides it when it reaches [DeviceLocation.MAX_AGE_MILLIS]. */
  private suspend fun showUntilExpired(fix: DeviceLocationResult.Available, recenter: Boolean) {
    val now = nowElapsedMillis()
    if (!fix.location.isUsable(now)) {
      mutableState.value = MapLocationUiState.Resolved(DeviceLocationResult.Unavailable)
      return
    }
    mutableState.value = MapLocationUiState.Resolved(fix, recenter)
    delay(fix.location.elapsedRealtimeMillis + DeviceLocation.MAX_AGE_MILLIS - now)
    mutableState.value = MapLocationUiState.Idle
  }

  /** Rechecks the monotonic age after resume without requesting a new position. */
  fun refreshLocationValidity() {
    val fix =
        ((mutableState.value as? MapLocationUiState.Resolved)?.result
                as? DeviceLocationResult.Available)
            ?.location ?: return
    val now = nowElapsedMillis()
    if (!fix.isUsable(now) || now - fix.elapsedRealtimeMillis >= DeviceLocation.MAX_AGE_MILLIS)
        stop()
  }

  /** Foreground-only map updates leave explicit recentering to the Locate button. */
  fun acceptForegroundFix(fix: DeviceLocationResult.Available) {
    if (
        mutableState.value == MapLocationUiState.Loading ||
            !fix.location.isUsable(nowElapsedMillis())
    )
        return
    val current =
        (mutableState.value as? MapLocationUiState.Resolved)?.result
            as? DeviceLocationResult.Available
    if (
        current != null &&
            current.location.elapsedRealtimeMillis >= fix.location.elapsedRealtimeMillis
    )
        return
    requestJob?.cancel()
    requestJob = viewModelScope.launch { showUntilExpired(fix, recenter = false) }
  }

  /** Cancels acquisition and forgets coordinates so an old session cannot restore a position. */
  fun stop() {
    requestJob?.cancel()
    requestJob = null
    mutableState.value = MapLocationUiState.Idle
  }

  companion object {
    const val REQUEST_TIMEOUT_MILLIS = 15_000L
  }
}
