package com.commando.app.data.cache

// AI assistance: Claude Code (#464, #542, #549).
// AI assistance: OpenAI Codex preserves client settings after termination (#755).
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
 * Signs out, then deletes Firestore's disk cache, which every account on the device shares (#464).
 * See docs/session-cache.md. Clearing also deletes unconfirmed writes, so the purge runs only when
 * no account may still have some:
 * - [track] durably records an account before its session may write, or durably makes the history
 *   unknown, which disables purging on this device (#549);
 * - a sign-out removes its account once its [FirebaseFirestore.waitForPendingWrites] check passed;
 * - [writes] is frozen for the whole sign-out, so no write is queued after the check started
 *   (#542).
 *
 * [destructivePurgeEnabled] is a test seam that keeps the cache, as before #549.
 */
class FirestoreCachePurger
internal constructor(
    private val firestore: () -> FirebaseFirestore,
    private val preferences: SharedPreferences,
    private val destructivePurgeEnabled: Boolean = true,
    private val writes: FirestoreWriteGate = FirestoreWriteGate.process,
) {
  private val running = MutableStateFlow(false)
  @Volatile private var trackingLost = false

  /** True while the cache is purged: the next session must not obtain a Firestore instance yet. */
  val purging: StateFlow<Boolean> = running.asStateFlow()

  /**
   * Durably records [uid] before its session may write (#549); it blocks on disk, so call it off
   * the main thread. If the record cannot be saved, it is durably dropped instead: an unknown
   * history never purges, even after a process death. False only when neither reached the disk, and
   * then the session must not start.
   */
  @Synchronized
  fun track(uid: String): Boolean {
    // Unknown history never purges. A failed commit updates memory but not the disk, so this
    // commit reports whether the disk caught up before the session may write (#549 review).
    val stored =
        preferences.getStringSet(UNCONFIRMED_KEY, null)?.toSet()
            ?: return preferences.saveSet(UNCONFIRMED_KEY, null)
    if (preferences.saveSet(UNCONFIRMED_KEY, stored + uid)) return true
    trackingLost = true
    return preferences.saveSet(UNCONFIRMED_KEY, null)
  }

  /**
   * Signs [uid] out and returns [signOut]'s result; purge failures never fail the sign-out. A
   * requested sign-out always runs: cancelled during the check, it signs out without purging.
   */
  suspend fun signOut(uid: String, signOut: () -> Boolean): Boolean {
    writes.freeze()
    try {
      if (!destructivePurgeEnabled) {
        Log.i(TAG, "Cache purge disabled")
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
          val settings = instance.firestoreSettings
          try {
            instance.terminate().await()
            instance.clearPersistence().await()
          } finally {
            // terminate unregisters the SDK instance. Configure its replacement before the
            // next session is admitted, including when persistence clearing fails.
            val replacement = firestore()
            if (replacement !== instance) replacement.firestoreSettings = settings
          }
        } catch (failure: Exception) {
          Log.w(TAG, "Firestore cache purge failed", failure)
        } finally {
          running.value = false
        }
      }
      return true
    } finally {
      writes.unfreeze()
    }
  }

  /**
   * Removes [uid], whose writes were confirmed; true when the record is known and now empty. A
   * record without [STARTED_KEY] comes from a build whose tracking was best effort: unknown.
   */
  @Synchronized
  private fun confirm(uid: String): Boolean {
    if (!preferences.getBoolean(STARTED_KEY, false)) return false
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
    private const val STARTED_KEY = "tracking_started"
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
     * Starts an empty record once, on a [freshInstall] only: an updated install may hold writes
     * queued by a version that recorded no account, so its record stays unknown and it never
     * purges. [STARTED_KEY] is saved in the same commit, so a record [track] dropped later is never
     * recreated: `firstInstallTime == lastUpdateTime` stays true until the next update.
     */
    fun startTracking(preferences: SharedPreferences, freshInstall: Boolean) {
      if (freshInstall && !preferences.contains(STARTED_KEY)) preferences.startRecord()
    }

    @SuppressLint("UseKtx")
    private fun SharedPreferences.startRecord() =
        edit().putStringSet(UNCONFIRMED_KEY, emptySet()).putBoolean(STARTED_KEY, true).commit()
  }
}

/**
 * Writes the unconfirmed accounts synchronously, or removes them when [values] is null, and reports
 * whether that reached the disk. The KTX `edit {}` drops that result, which the purge needs to stay
 * conservative.
 */
@SuppressLint("UseKtx")
private fun SharedPreferences.saveSet(key: String, values: Set<String>?): Boolean =
    edit().putStringSet(key, values).commit()
