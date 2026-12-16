package com.commando.app.data.location

// AI assistance: OpenAI Codex.

import com.commando.app.model.DeviceLocation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** Injectable foreground, single-fix source. Cancellation must release any platform request. */
fun interface DeviceLocationProvider {
  /** Reads only after user consent; never opens a permission dialog or uploads coordinates. */
  suspend fun currentLocation(): DeviceLocationResult

  /** New foreground fixes when the source supports continuous updates. */
  fun locationUpdates(): Flow<DeviceLocationResult> = emptyFlow()
}

/** Expected outcomes shared by the Android provider and map location state. */
sealed interface DeviceLocationResult {
  data class Available(val location: DeviceLocation) : DeviceLocationResult

  data object PermissionDenied : DeviceLocationResult

  data object ServicesDisabled : DeviceLocationResult

  /** The provider is available but has no fix yet. */
  data object NoFix : DeviceLocationResult

  data object Unavailable : DeviceLocationResult

  data object Failure : DeviceLocationResult
}
