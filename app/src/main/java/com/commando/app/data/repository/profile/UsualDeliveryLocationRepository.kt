package com.commando.app.data.repository.profile

// AI assistance: Claude Code (#546); OpenAI Codex (Sonar review fixes).
import android.annotation.SuppressLint
import android.content.Context
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.ratings.context
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.Location
import com.commando.app.model.TripLocations
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The account's usual EPFL handoff point, kept on this device only (#546). */
interface UsualDeliveryLocationRepository {
  /** The saved point, or null when none is saved or it is no longer a handoff point. */
  suspend fun get(): TripResult<Location?>

  /** Saves [location], one of [TripLocations.handoffPoints], or clears it when null. */
  suspend fun set(location: Location?): TripResult<Unit>
}

/**
 * Stores the point's name in private SharedPreferences, keyed by user ID, so an account never reads
 * another account's value. Bound to the session identity like the saved trip searches.
 */
class UsualDeliveryLocationRepositoryLocal(
    context: Context,
    private val currentUserId: () -> String?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : UsualDeliveryLocationRepository {
  private val preferences =
      context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
  // One operation at a time, in call order (a Mutex is fair): two quick choices reach the disk in
  // the order they were made.
  private val serial = Mutex()

  override suspend fun get(): TripResult<Location?> = inSession { uid ->
    val name = preferences.getString(uid, null)
    RepositoryResult.Success(TripLocations.handoffPoints.firstOrNull { it.name == name })
  }

  @SuppressLint(
      "UseKtx"
  ) // KTX edit(commit = true) discards the Boolean needed to report disk failures.
  override suspend fun set(location: Location?): TripResult<Unit> {
    if (location != null && location !in TripLocations.handoffPoints)
        return RepositoryResult.Error(TripError.InvalidData)
    return inSession { uid ->
      // commit(), not apply(): success is only reported once the value is on disk.
      if (preferences.edit().putString(uid, location?.name).commit()) RepositoryResult.Success(Unit)
      else RepositoryResult.Error(TripError.Unknown)
    }
  }

  /** Runs [operation] for the current account, and only reports it while that account is active. */
  private suspend fun <T> inSession(operation: (String) -> TripResult<T>): TripResult<T> {
    val uid = currentUserId() ?: return RepositoryResult.Error(TripError.PermissionDenied)
    val result = serial.withLock { withContext(ioDispatcher) { operation(uid) } }
    return if (currentUserId() == uid) result
    else RepositoryResult.Error(TripError.PermissionDenied)
  }

  private companion object {
    const val PREFERENCES = "usual_delivery_location"
  }
}
