package com.commando.app.data.cache

// AI assistance: Claude Code (#542).
import com.google.firebase.firestore.FirebaseFirestoreException

/**
 * Makes the sign-out freeze and the hand-off of queued Firestore writes mutually exclusive (#542).
 *
 * `set`, `delete` and `WriteBatch.commit` queue their write on Firestore's serial worker before
 * they return, the same worker that runs `waitForPendingWrites`. A write handed off through
 * [enqueue] therefore either returned before [freeze], so the purge check that follows the freeze
 * counts it, or runs after the freeze and is refused before reaching the SDK. A repository may
 * check its session and suspend (encode a photo, read a trip) before calling [enqueue]: admission
 * is only final here. Transactions are not queued offline, so they need no gate.
 */
class FirestoreWriteGate {
  private val lock = Any()
  private var frozen = false

  /**
   * Runs [handOff], which must give the write to the SDK without suspending, unless writes are
   * frozen; then it throws UNAUTHENTICATED, like a session that ended. Callers await the returned
   * task outside: only the hand-off holds the lock, never the network.
   */
  fun <T> enqueue(handOff: () -> T): T =
      synchronized(lock) {
        if (frozen)
            throw FirebaseFirestoreException(
                "Writes are paused during sign-out",
                FirebaseFirestoreException.Code.UNAUTHENTICATED,
            )
        handOff()
      }

  /** After this returns, every write handed off before is queued and no new one can be. */
  fun freeze() = synchronized(lock) { frozen = true }

  /** Admits writes again once the sign-out ended, whether it purged or not. */
  fun unfreeze() = synchronized(lock) { frozen = false }

  companion object {
    /**
     * The gate of the process's default Firestore instance, whose disk cache the purge clears.
     * Repositories use it by default; tests pass their own.
     */
    val process = FirestoreWriteGate()
  }
}
