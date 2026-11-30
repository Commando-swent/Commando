package com.commando.app.data.cache

// AI assistance: Claude Code (#464).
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
 * Signs out, then deletes Firestore's disk cache, which every account on the device shares, so the
 * next account cannot find the previous one's documents there (#464).
 *
 * Clearing the cache also deletes the writes the server has not confirmed. Firestore keeps them per
 * user, so they are checked while the account is still signed in: the purge runs only when
 * [FirebaseFirestore.waitForPendingWrites] completes within [CHECK_TIMEOUT_MS]. Otherwise (usually
 * offline with queued writes) the cache is kept, the skip is logged, and the session binding (#463)
 * still hides it. Only this network-dependent check is bounded; the local terminate and clear keep
 * [purging] true until they end, so the next session never opens the files they still use.
 *
 * [firestore] is resolved on each sign-out: after [FirebaseFirestore.terminate],
 * `FirebaseFirestore.getInstance()` returns a new instance.
 */
class FirestoreCachePurger(private val firestore: () -> FirebaseFirestore) {
  private val running = MutableStateFlow(false)

  /** True while the cache is purged: the next session must not obtain a Firestore instance yet. */
  val purging: StateFlow<Boolean> = running.asStateFlow()

  /**
   * Returns [signOut]'s result; purge failures are logged and never fail the sign-out. A requested
   * sign-out always runs: cancelled during the check, it signs out without purging.
   */
  suspend fun signOut(signOut: () -> Boolean): Boolean {
    val confirmed =
        try {
          noPendingWrites()
        } catch (cancelled: CancellationException) {
          signOut()
          throw cancelled
        }
    if (!signOut()) return false
    // ponytail: waitForPendingWrites() ignores writes issued after it started, so one issued while
    // the check runs (at most CHECK_TIMEOUT_MS, the user tapped sign-out) would be lost. Re-check
    // per user if a feature starts writing during sign-out.
    if (confirmed == null) {
      Log.i(TAG, "Firestore cache purge skipped: pending writes could not be confirmed")
      return true
    }
    // Set before anything suspends, so the next session cannot start in between.
    running.value = true
    withContext(NonCancellable) {
      try {
        confirmed.terminate().await()
        confirmed.clearPersistence().await()
      } catch (failure: Exception) {
        Log.w(TAG, "Firestore cache purge failed", failure)
      } finally {
        running.value = false
      }
    }
    return true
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
    private const val TAG = "FirestoreCachePurger"
  }
}
