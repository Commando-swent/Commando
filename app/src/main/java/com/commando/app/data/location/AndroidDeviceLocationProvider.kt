package com.commando.app.data.location

// AI assistance: OpenAI Codex.
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import androidx.annotation.RequiresPermission
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import com.commando.app.model.DeviceLocation
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine

/** Approximate one-shot and foreground updates through Android location services. */
class AndroidDeviceLocationProvider(context: Context) : DeviceLocationProvider {
  private val application = context.applicationContext

  @SuppressLint("MissingPermission") // The provider checks permission before registration.
  override suspend fun currentLocation(): DeviceLocationResult =
      checkNotNull(withLocationProvider { manager, provider -> read(manager, provider) })

  @SuppressLint("MissingPermission") // The provider checks permission before registration.
  override fun locationUpdates(): Flow<DeviceLocationResult> = callbackFlow {
    val failure = withLocationProvider { manager, provider ->
      val listener =
          object : LocationListenerCompat {
            override fun onLocationChanged(location: Location) {
              val fix = location.toResult()
              if (fix is DeviceLocationResult.Available) trySend(fix)
            }

            override fun onProviderDisabled(provider: String) {
              trySend(DeviceLocationResult.ServicesDisabled)
              close()
            }
          }
      manager.requestLocationUpdates(
          provider,
          MIN_UPDATE_INTERVAL_MILLIS,
          0f,
          listener,
          Looper.getMainLooper(),
      )
      awaitClose { manager.removeUpdates(listener) }
      null
    }
    if (failure != null) {
      trySend(failure)
      close()
    }
  }

  private inline fun withLocationProvider(
      request: (LocationManager, String) -> DeviceLocationResult?
  ): DeviceLocationResult? {
    if (
        ContextCompat.checkSelfPermission(
            application,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) != PackageManager.PERMISSION_GRANTED
    )
        return DeviceLocationResult.PermissionDenied
    val manager =
        application.getSystemService(LocationManager::class.java)
            ?: return DeviceLocationResult.Unavailable
    return try {
      if (!manager.isLocationEnabled) return DeviceLocationResult.ServicesDisabled
      val provider =
          when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                manager.isProviderEnabled(LocationManager.FUSED_PROVIDER) ->
                LocationManager.FUSED_PROVIDER
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ->
                LocationManager.NETWORK_PROVIDER
            else -> return DeviceLocationResult.Unavailable
          }
      request(manager, provider)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: SecurityException) {
      DeviceLocationResult.PermissionDenied
    } catch (_: IllegalArgumentException) {
      DeviceLocationResult.Unavailable
    } catch (_: IllegalStateException) {
      DeviceLocationResult.Failure
    }
  }

  @RequiresPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
  private suspend fun read(manager: LocationManager, provider: String): DeviceLocationResult =
      suspendCancellableCoroutine { continuation ->
        val cancellation = CancellationSignal()
        continuation.invokeOnCancellation { cancellation.cancel() }
        LocationManagerCompat.getCurrentLocation(
            manager,
            provider,
            cancellation,
            ContextCompat.getMainExecutor(application),
        ) { fix ->
          if (continuation.isActive) {
            continuation.resume(fix.toResult())
          }
        }
      }

  private fun Location?.toResult(): DeviceLocationResult =
      if (this == null || !hasAccuracy()) DeviceLocationResult.NoFix
      else
          DeviceLocationResult.Available(
              DeviceLocation(
                  latitude,
                  longitude,
                  accuracy,
                  elapsedRealtimeNanos / NANOS_PER_MILLISECOND,
              )
          )

  private companion object {
    const val MIN_UPDATE_INTERVAL_MILLIS = 1_000L
    const val NANOS_PER_MILLISECOND = 1_000_000L
  }
}
