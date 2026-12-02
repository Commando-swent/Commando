package com.commando.app.data.cache

// AI assistance: Claude Code (#464).
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Coordinates sign-out and the optional destructive Firestore cache purge (#464).
 *
 * Destructive purging is DISABLED in production until durable write admission and the in-flight
 * write gate (#542) are implemented. This default survives process death and does not depend on
 * account-marker persistence succeeding. Existing cache and pending writes remain on disk.
 *
 * [destructivePurgeEnabled] is an internal test seam for exercising the dormant purge machinery,
 * not a runtime setting. Do not enable it in production before both safety prerequisites land. When
 * enabled, [track] records account history and sign-out checks the current account's pending writes
 * before terminating the shared instance. See docs/session-cache.md for the limitations.
 */
class FirestoreCachePurger
internal constructor(
    private val firestore: () -> FirebaseFirestore,
    private val preferences: SharedPreferences,
    private val destructivePurgeEnabled: Boolean = false,
) {
  private val running = MutableStateFlow(false)
  @Volatile private var frozen = false
  @Volatile private var trackingLost = false

  /** True while the cache is purged: the next session must not obtain a Firestore instance yet. */
  val purging: StateFlow<Boolean> = running.asStateFlow()

  /** True during a sign-out: repositories kept across accounts must not enqueue writes. */
  val writesFrozen: Boolean
    get() = frozen

  /**
   * Records [uid] synchronously; false if the history is unknown or persistence fails. A failure
   * only stops the opt-in purge in this process: this is not a durable write-admission guarantee.
   */
  fun track(uid: String): Boolean {
    val stored =
        preferences.getStringSet(UNCONFIRMED_KEY, null)?.toSet() ?: return false // Unknown history.
    return preferences.saveSet(UNCONFIRMED_KEY, stored + uid).also { if (!it) trackingLost = true }
  }

  /**
   * Signs [uid] out and returns [signOut]'s result; purging is disabled by default. When enabled,
   * purge failures never fail the sign-out. A requested sign-out always runs: cancelled during the
   * check, it signs out without purging.
   */
  suspend fun signOut(uid: String, signOut: () -> Boolean): Boolean {
    frozen = true
    try {
      if (!destructivePurgeEnabled) {
        Log.i(TAG, "Cache purge disabled: durable write admission and in-flight gate are required")
        return signOut()
      }
      val confirmed =
          try {
            noPendingWrites()
          } catch (cancelled: CancellationException) {
            signOut()
            throw cancelled
          }
      if (!signOut()) return false
      val instance = confirmed?.takeIf { confirm(uid) }
      if (instance == null) {
        Log.i(TAG, "Cache purge skipped: an account may have pending writes")
        return true
      }
      // Set before anything suspends, so the next session cannot start in between.
      running.value = true
      withContext(NonCancellable) {
        try {
          instance.terminate().await()
          instance.clearPersistence().await()
        } catch (failure: Exception) {
          Log.w(TAG, "Firestore cache purge failed", failure)
        } finally {
          running.value = false
        }
      }
      return true
    } finally {
      frozen = false
    }
  }

  /** Removes [uid], whose writes were confirmed; true when the record is known and now empty. */
  private fun confirm(uid: String): Boolean {
    val stored = preferences.getStringSet(UNCONFIRMED_KEY, null)?.toSet() ?: return false
    val remaining = stored - uid
    val saved = preferences.saveSet(UNCONFIRMED_KEY, remaining)
    return saved && remaining.isEmpty() && !trackingLost
  }

  /** The instance to purge, or null when its pending writes could not be confirmed in time. */
  private suspend fun noPendingWrites(): FirebaseFirestore? =
      try {
        val instance = firestore()
        withTimeoutOrNull(CHECK_TIMEOUT_MS) { instance.also { it.waitForPendingWrites().await() } }
            ?: null.also { Log.w(TAG, "Pending writes check timed out") }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failure: Exception) {
        Log.w(TAG, "Pending writes check failed", failure)
        null
      }

  companion object {
    const val CHECK_TIMEOUT_MS = 2_000L
    private const val PREFERENCES = "firestore_cache_purge"
    private const val UNCONFIRMED_KEY = "unconfirmed_uids"
    private const val TAG = "FirestoreCachePurger"
    @Volatile private var shared: FirestoreCachePurger? = null

    /**
     * The process's purger, shared by the activity's repositories and the sign-out flow so a
     * recreated activity sees a sign-out started before. Call it before anything uses Firestore.
     */
    fun shared(context: Context): FirestoreCachePurger =
        synchronized(this) {
          shared
              ?: run {
                val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                startTracking(preferences, info.firstInstallTime == info.lastUpdateTime)
                FirestoreCachePurger(FirebaseFirestore::getInstance, preferences).also {
                  shared = it
                }
              }
        }

    /**
     * Starts an empty record on a [freshInstall] only: an updated install may hold writes queued by
     * a version that recorded no account, so its record stays unknown and it never purges.
     */
    fun startTracking(preferences: SharedPreferences, freshInstall: Boolean) {
      if (freshInstall && !preferences.contains(UNCONFIRMED_KEY))
          preferences.saveSet(UNCONFIRMED_KEY, emptySet())
    }
  }
}

/**
 * Writes the unconfirmed accounts synchronously and reports whether they reached the disk. The KTX
 * `edit {}` drops that result, which the purge needs to stay conservative.
 */
@SuppressLint("UseKtx")
private fun SharedPreferences.saveSet(key: String, values: Set<String>): Boolean =
    edit().putStringSet(key, values).commit()
