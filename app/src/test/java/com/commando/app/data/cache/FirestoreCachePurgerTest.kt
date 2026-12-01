package com.commando.app.data.cache

// AI assistance: Claude Code (#464).
import android.content.Context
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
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
  private val preferences =
      RuntimeEnvironment.getApplication().getSharedPreferences("purge", Context.MODE_PRIVATE)
  private val purger = FirestoreCachePurger({ firestore }, preferences)

  private fun signOut(result: Boolean): () -> Boolean = {
    calls += "signOut"
    verify(exactly = 1) { firestore.waitForPendingWrites() } // Checked while still signed in.
    assertFalse(purger.purging.value)
    assertTrue(purger.writesFrozen)
    result
  }

  @Test
  fun withoutPendingWritesSignsOutThenTerminatesAndClears() = runTest {
    every { firestore.clearPersistence() } answers
        {
          assertTrue(purger.purging.value)
          Tasks.forResult(null)
        }
    assertTrue(purger.signOut("alice", signOut(true)))
    assertEquals(listOf("signOut", "terminate"), calls)
    verifyOrder {
      firestore.waitForPendingWrites()
      firestore.terminate()
      firestore.clearPersistence()
    }
    assertFalse(purger.purging.value)
    assertFalse(purger.writesFrozen)
  }

  @Test
  fun aPreviousAccountsPendingWritesBlockThePurgeUntilItsOwnCheckPasses() = runTest {
    every { firestore.waitForPendingWrites() } returns TaskCompletionSource<Void>().task
    assertTrue(purger.signOut("alice", signOut(true))) // Offline with a queued write.
    every { firestore.waitForPendingWrites() } returns Tasks.forResult(null)
    assertTrue(purger.signOut("bob") { true }) // Bob's queue is empty, Alice's is not.
    verify(exactly = 0) { firestore.terminate() }
    assertTrue(purger.signOut("alice") { true }) // Alice's write was sent: nothing is left.
    verify(exactly = 1) { firestore.terminate() }
    verify(exactly = 1) { firestore.clearPersistence() }
  }

  @Test
  fun pendingWritesSkipThePurgeWithinTheTimeout() = runTest {
    every { firestore.waitForPendingWrites() } returns TaskCompletionSource<Void>().task
    assertTrue(purger.signOut("alice", signOut(true)))
    assertEquals(FirestoreCachePurger.CHECK_TIMEOUT_MS, testScheduler.currentTime)
    assertEquals(listOf("signOut"), calls)
    verify(exactly = 0) { firestore.terminate() }
    verify(exactly = 0) { firestore.clearPersistence() }
  }

  @Test
  fun failedPurgeStillCompletesTheSignOut() = runTest {
    every { firestore.clearPersistence() } returns Tasks.forException(IllegalStateException())
    assertTrue(purger.signOut("alice", signOut(true)))
    assertFalse(purger.purging.value)
  }

  @Test
  fun hangingPurgeIsBoundedAndReleasesTheNextSession() = runTest {
    // The local clear is not timed out: reopening the gate would let the next session use its
    // files.
    val cleared = TaskCompletionSource<Void>()
    every { firestore.clearPersistence() } returns cleared.task
    val job = launch { assertTrue(purger.signOut("alice", signOut(true))) }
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
    val job = launch { purger.signOut("alice", signOut(true)) }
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
    val job = launch { purger.signOut("alice", signOut(true)) }
    runCurrent()
    job.cancel()
    runCurrent()
    assertEquals(listOf("signOut"), calls)
    verify(exactly = 0) { firestore.terminate() }
  }

  @Test
  fun failedSignOutKeepsTheCache() = runTest {
    assertFalse(purger.signOut("alice", signOut(false)))
    verify(exactly = 0) { firestore.terminate() }
  }

  @Test
  fun missingFirestoreStillSignsOut() = runTest {
    val purger = FirestoreCachePurger({ error("No Firebase app") }, preferences)
    assertTrue(purger.signOut("alice") { true })
  }
}
