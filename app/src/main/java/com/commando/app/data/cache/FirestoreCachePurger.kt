package com.commando.app.data.cache

// AI assistance: Claude Code (#464).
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
 * no account recorded in [preferences] may still have some: an account is recorded when its
 * [FirebaseFirestore.waitForPendingWrites] check (run while it is signed in, bounded by
 * [CHECK_TIMEOUT_MS]) does not pass, and removed when a later one does. [firestore] is resolved on
 * each sign-out, since `getInstance()` returns a new instance after [FirebaseFirestore.terminate].
 */
class FirestoreCachePurger(
    private val firestore: () -> FirebaseFirestore,
    private val preferences: SharedPreferences,
) {
  private val running = MutableStateFlow(false)
  @Volatile private var frozen = false

  /** True while the cache is purged: the next session must not obtain a Firestore instance yet. */
  val purging: StateFlow<Boolean> = running.asStateFlow()

  /** True during a sign-out: repositories kept across accounts must not enqueue writes. */
  val writesFrozen: Boolean
    get() = frozen

  /**
   * Signs [uid] out and returns [signOut]'s result; purge failures are logged and never fail the
   * sign-out. A requested sign-out always runs: cancelled during the check, it signs out without
   * purging.
   */
  suspend fun signOut(uid: String, signOut: () -> Boolean): Boolean {
    frozen = true
    try {
      val confirmed =
          try {
            noPendingWrites()
          } catch (cancelled: CancellationException) {
            signOut()
            unconfirmed(uid, confirmed = false) // Unknown: kept even if the sign-out failed.
            throw cancelled
          }
      if (!signOut()) return false
      val waiting = unconfirmed(uid, confirmed != null)
      val instance = confirmed?.takeIf { waiting.isEmpty() }
      if (instance == null) {
        Log.i(TAG, "Cache purge skipped: ${waiting.size} account(s) may have pending writes")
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

  /** Records whether [uid]'s writes were confirmed and returns the accounts still unconfirmed. */
  private fun unconfirmed(uid: String, confirmed: Boolean): Set<String> {
    val stored = preferences.getStringSet(UNCONFIRMED_KEY, null).orEmpty()
    val updated = if (confirmed) stored - uid else stored + uid
    preferences.edit().putStringSet(UNCONFIRMED_KEY, updated).apply()
    return updated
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
    const val PREFERENCES = "firestore_cache_purge"
    private const val UNCONFIRMED_KEY = "unconfirmed_uids"
    private const val TAG = "FirestoreCachePurger"
  }
}
