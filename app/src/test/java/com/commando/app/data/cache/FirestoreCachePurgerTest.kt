package com.commando.app.data.cache

// AI assistance: Claude Code (#464).
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.FirebaseFirestore
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirestoreCachePurgerTest {
  private val calls = mutableListOf<String>()
  private val firestore =
      mockk<FirebaseFirestore> {
        every { waitForPendingWrites() } returns Tasks.forResult(null)
        every { terminate() } answers
            {
              calls += "terminate"
              Tasks.forResult(null)
            }
        every { clearPersistence() } returns Tasks.forResult(null)
      }
  private val purger = FirestoreCachePurger { firestore }

  private fun signOut(result: Boolean): () -> Boolean = {
    calls += "signOut"
    verify(exactly = 1) { firestore.waitForPendingWrites() } // Checked while still signed in.
    assertFalse(purger.purging.value)
    result
  }

  @Test
  fun withoutPendingWritesSignsOutThenTerminatesAndClears() = runTest {
    every { firestore.clearPersistence() } answers
        {
          assertTrue(purger.purging.value)
          Tasks.forResult(null)
        }
    assertTrue(purger.signOut(signOut(true)))
    assertEquals(listOf("signOut", "terminate"), calls)
    verifyOrder {
      firestore.waitForPendingWrites()
      firestore.terminate()
      firestore.clearPersistence()
    }
    assertFalse(purger.purging.value)
  }

  @Test
  fun pendingWritesSkipThePurgeWithinTheTimeout() = runTest {
    every { firestore.waitForPendingWrites() } returns TaskCompletionSource<Void>().task
    assertTrue(purger.signOut(signOut(true)))
    assertEquals(FirestoreCachePurger.CHECK_TIMEOUT_MS, testScheduler.currentTime)
    assertEquals(listOf("signOut"), calls)
    verify(exactly = 0) { firestore.terminate() }
    verify(exactly = 0) { firestore.clearPersistence() }
  }

  @Test
  fun failedPurgeStillCompletesTheSignOut() = runTest {
    every { firestore.clearPersistence() } returns Tasks.forException(IllegalStateException())
    assertTrue(purger.signOut(signOut(true)))
    assertFalse(purger.purging.value)
  }

  @Test
  fun hangingPurgeIsBoundedAndReleasesTheNextSession() = runTest {
    // The local clear is not timed out: reopening the gate would let the next session use its
    // files.
    val cleared = TaskCompletionSource<Void>()
    every { firestore.clearPersistence() } returns cleared.task
    val job = launch { assertTrue(purger.signOut(signOut(true))) }
    advanceTimeBy(10 * FirestoreCachePurger.CHECK_TIMEOUT_MS)
    assertTrue(purger.purging.value)
    cleared.setException(IllegalStateException())
    runCurrent()
    assertFalse(purger.purging.value)
    assertTrue(job.isCompleted)
  }

  @Test
  fun cancelledPurgeReleasesTheNextSession() = runTest {
    val cleared = TaskCompletionSource<Void>()
    every { firestore.clearPersistence() } returns cleared.task
    val job = launch { purger.signOut(signOut(true)) }
    runCurrent()
    assertTrue(purger.purging.value)
    job.cancel()
    runCurrent()
    assertTrue(purger.purging.value) // The clear still runs; the gate waits for it.
    cleared.setResult(null)
    runCurrent()
    assertFalse(purger.purging.value)
  }

  @Test
  fun cancelledCheckStillSignsOutWithoutPurging() = runTest {
    every { firestore.waitForPendingWrites() } returns TaskCompletionSource<Void>().task
    val job = launch { purger.signOut(signOut(true)) }
    runCurrent()
    job.cancel()
    runCurrent()
    assertEquals(listOf("signOut"), calls)
    verify(exactly = 0) { firestore.terminate() }
  }

  @Test
  fun failedSignOutKeepsTheCache() = runTest {
    assertFalse(purger.signOut(signOut(false)))
    verify(exactly = 0) { firestore.terminate() }
  }

  @Test
  fun missingFirestoreStillSignsOut() = runTest {
    val purger = FirestoreCachePurger { error("No Firebase app") }
    assertTrue(purger.signOut { true })
  }
}
