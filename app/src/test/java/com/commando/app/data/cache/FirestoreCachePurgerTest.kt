package com.commando.app.data.cache

// AI assistance: Claude Code (#464, #542, #549).
// AI assistance: OpenAI Codex tests replacement-client configuration (#755).
import android.content.Context
import android.content.SharedPreferences
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
        every { firestoreSettings } returns FirebaseFirestoreSettings.Builder().build()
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
  private val writes = FirestoreWriteGate()
  private val purger =
      FirestoreCachePurger(
              { firestore },
              preferences,
              destructivePurgeEnabled = true,
              writes = writes,
          )
          .also { FirestoreCachePurger.startTracking(preferences, freshInstall = true) }

  private fun signOut(result: Boolean): () -> Boolean = {
    calls += "signOut"
    verify(exactly = 1) { firestore.waitForPendingWrites() } // Checked while still signed in.
    assertFalse(purger.purging.value)
    assertTrue(writes.isFrozen())
    result
  }

  @Test
  fun replacementKeepsSettingsBeforeAdmissionWhenClearingSucceeds() = runTest {
    assertReplacementKeepsSettings(Tasks.forResult(null))
  }

  @Test
  fun replacementKeepsSettingsBeforeAdmissionWhenClearingFails() = runTest {
    assertReplacementKeepsSettings(Tasks.forException(IllegalStateException("clear failed")))
  }

  private suspend fun assertReplacementKeepsSettings(clearResult: Task<Void>) {
    val settings =
        FirebaseFirestoreSettings.Builder().setHost("10.0.2.2:8080").setSslEnabled(false).build()
    every { firestore.firestoreSettings } returns settings
    every { firestore.clearPersistence() } returns clearResult
    val fresh = mockk<FirebaseFirestore>()
    lateinit var replacementPurger: FirestoreCachePurger
    every { fresh.firestoreSettings = any() } answers
        {
          assertTrue(replacementPurger.purging.value)
          assertTrue(writes.isFrozen())
          assertEquals(settings, firstArg<FirebaseFirestoreSettings>())
        }
    var first = true
    replacementPurger =
        FirestoreCachePurger(
            { if (first) firestore.also { first = false } else fresh },
            preferences,
            writes = writes,
        )
    assertTrue(replacementPurger.track("alice"))
    assertTrue(replacementPurger.signOut("alice") { true })
    verify(exactly = 1) { fresh.firestoreSettings = settings }
    assertFalse(replacementPurger.purging.value)
    assertFalse(writes.isFrozen())
  }

  @Test
  fun disabledPurgeSignsOutWithoutResolvingOrPurgingFirestore() = runTest {
    val disabled =
        FirestoreCachePurger(
            { error("Must not resolve Firestore") },
            preferences,
            destructivePurgeEnabled = false,
            writes = writes,
        )
    assertTrue(disabled.track("alice"))
    assertTrue(
        disabled.signOut("alice") {
          assertTrue(writes.isFrozen())
          true
        }
    )
    assertFalse(writes.isFrozen())
    assertFalse(disabled.purging.value)
    assertEquals(0L, testScheduler.currentTime)
  }

  @Test
  fun markerThatReachesNoDiskRefusesTheSession() = runTest {
    val failedPreferences =
        mockk<SharedPreferences> {
          every { getStringSet(any(), null) } answers { preferences.getStringSet(firstArg(), null) }
          every { edit().putStringSet(any(), any()).commit() } returns false
        }
    // Neither the record nor its removal reached the disk: the session must not write (#549).
    assertFalse(FirestoreCachePurger({ firestore }, failedPreferences).track("alice"))
  }

  @Test
  fun retryAfterADoubleFailureStaysRefusedUntilTheDiskCatchesUp() = runTest {
    // Memory already lost the record, the disk did not: a retry must not pass as unknown history.
    val failing = ControlledPreferences(preferences).apply { admits = { false } }
    val purger = FirestoreCachePurger({ firestore }, failing, writes = writes)
    assertFalse(purger.track("alice"))
    assertFalse(purger.track("alice"))
    failing.admits = { true }
    assertTrue(purger.track("alice"))
  }

  @Test
  fun recordFromABuildWithoutDurableTrackingNeverPurges() = runTest {
    // An empty record but no tracking_started flag, as written before #549.
    preferences.edit().clear().putStringSet("unconfirmed_uids", emptySet()).commit()
    val purger = FirestoreCachePurger({ firestore }, preferences, writes = writes)
    assertTrue(purger.track("bob"))
    assertTrue(purger.signOut("bob") { true })
    verify(exactly = 0) { firestore.terminate() }
  }

  @Test
  fun failedMarkerIsDroppedDurablySoNoAccountPurgesAfterARestart() = runTest {
    val failing = ControlledPreferences(preferences).apply { admits = { it == null } }
    assertTrue(FirestoreCachePurger({ firestore }, failing, writes = writes).track("alice"))
    assertFalse(preferences.contains("unconfirmed_uids"))
    // Restart from disk the way FirestoreCachePurger.shared does on a fresh install, the only
    // install that has a record to drop.
    FirestoreCachePurger.startTracking(preferences, freshInstall = true)
    val restarted = FirestoreCachePurger({ firestore }, preferences, writes = writes)
    assertTrue(restarted.track("bob"))
    assertTrue(restarted.signOut("bob") { true })
    verify(exactly = 0) { firestore.terminate() }
    verify(exactly = 0) { firestore.clearPersistence() }
  }

  @Test
  fun trackCommitsTheAccountBeforeReturning() {
    val committed = mutableListOf<Set<String>?>()
    val recording = ControlledPreferences(preferences).apply { admits = { committed.add(it) } }
    assertTrue(FirestoreCachePurger({ firestore }, recording, writes = writes).track("alice"))
    assertEquals(listOf(setOf("alice")), committed)
    assertEquals(setOf("alice"), preferences.getStringSet("unconfirmed_uids", null))
  }

  @Test
  fun productionDefaultPurgesWhenNoAccountHasPendingWrites() = runTest {
    val production = FirestoreCachePurger({ firestore }, preferences, writes = writes)
    assertTrue(production.signOut("alice", signOut(true)))
    assertEquals(listOf("signOut", "terminate"), calls)
    verifyOrder {
      firestore.waitForPendingWrites()
      firestore.terminate()
      firestore.clearPersistence()
    }
  }

  @Test
  fun admittedWriterResumingAfterSignOutCannotBeErasedByADisabledPurger() = runTest {
    val disabled = FirestoreCachePurger({ firestore }, preferences, destructivePurgeEnabled = false)
    val admitted = CompletableDeferred<Unit>()
    val enqueue = CompletableDeferred<Unit>()
    val writer = launch {
      admitted.complete(Unit)
      enqueue.await()
      calls += "enqueue"
    }
    admitted.await()
    assertTrue(
        disabled.signOut("alice") {
          calls += "signOut"
          enqueue.complete(Unit)
          true
        }
    )
    writer.join()
    assertEquals(listOf("signOut", "enqueue"), calls)
    verify(exactly = 0) { firestore.waitForPendingWrites() }
    verify(exactly = 0) { firestore.terminate() }
    verify(exactly = 0) { firestore.clearPersistence() }
  }

  @Test
  fun disabledPurgeFailedSignOutRestoresTheWriteGuard() = runTest {
    val disabled =
        FirestoreCachePurger(
            { error("Must not resolve Firestore") },
            preferences,
            destructivePurgeEnabled = false,
            writes = writes,
        )
    assertFalse(disabled.signOut("alice") { false })
    assertFalse(writes.isFrozen())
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
    assertFalse(writes.isFrozen())
  }

  @Test
  fun aPreviousAccountsPendingWritesBlockThePurgeUntilItsOwnCheckPasses() = runTest {
    every { firestore.waitForPendingWrites() } returns TaskCompletionSource<Void>().task
    purger.track("alice")
    assertTrue(purger.signOut("alice", signOut(true))) // Offline with a queued write.
    every { firestore.waitForPendingWrites() } returns Tasks.forResult(null)
    purger.track("bob")
    assertTrue(purger.signOut("bob") { true }) // Bob's queue is empty, Alice's is not.
    verify(exactly = 0) { firestore.terminate() }
    purger.track("alice")
    assertTrue(purger.signOut("alice") { true }) // Alice's write was sent: nothing is left.
    verify(exactly = 1) { firestore.terminate() }
    verify(exactly = 1) { firestore.clearPersistence() }
  }

  @Test
  fun accountRecordedBeforeAProcessDeathBlocksTheNextPurge() = runTest {
    purger.track("alice") // Alice queues a write; the process dies before she signs out.
    FirestoreCachePurger.startTracking(preferences, freshInstall = true) // Next start keeps it.
    val restarted = FirestoreCachePurger({ firestore }, preferences, destructivePurgeEnabled = true)
    restarted.track("bob")
    assertTrue(restarted.signOut("bob") { true })
    verify(exactly = 0) { firestore.terminate() }
  }

  @Test
  fun untrackedHistoryFromAnUpdatedInstallNeverPurges() = runTest {
    val updated =
        RuntimeEnvironment.getApplication().getSharedPreferences("updated", Context.MODE_PRIVATE)
    FirestoreCachePurger.startTracking(updated, freshInstall = false)
    val purger = FirestoreCachePurger({ firestore }, updated, destructivePurgeEnabled = true)
    purger.track("bob") // Alice may have queued a write before this version recorded accounts.
    assertTrue(purger.signOut("bob") { true })
    verify(exactly = 0) { firestore.terminate() }
  }

  @Test
  fun failedRecordSkipsThePurge() = runTest {
    val preferences =
        mockk<SharedPreferences> {
          every { getStringSet(any(), null) } returns emptySet()
          every { getBoolean(any(), false) } returns true // A tracked fresh install.
          every { edit().putStringSet(any(), any()).commit() } returns false
        }
    val purger = FirestoreCachePurger({ firestore }, preferences, destructivePurgeEnabled = true)
    purger.track("alice")
    assertTrue(purger.signOut("alice") { true })
    verify(exactly = 0) { firestore.terminate() }
  }

  @Test
  fun theSharedPurgerFreezesTheGateRepositoriesUseByDefault() = runTest {
    val context = RuntimeEnvironment.getApplication()
    var frozen = false
    assertTrue(
        FirestoreCachePurger.shared(context).signOut("alice") {
          frozen = FirestoreWriteGate.process.isFrozen()
          true
        }
    )
    assertTrue(frozen)
    assertFalse(FirestoreWriteGate.process.isFrozen())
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
  fun nextSessionWaitsUntilClearPersistenceFinishes() = runTest {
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
    val purger =
        FirestoreCachePurger(
            { error("No Firebase app") },
            preferences,
            destructivePurgeEnabled = true,
        )
    assertTrue(purger.signOut("alice") { true })
  }

  @Test
  fun writeAdmittedBeforeSignOutButHandedOffAfterTheFreezeIsRefused() = runTest {
    val check = TaskCompletionSource<Void>()
    every { firestore.waitForPendingWrites() } returns check.task
    every { firestore.runBatch(any()) } returns Tasks.forResult(null)
    val tripRead = CompletableDeferred<Unit>()
    // The session check passed; the repository suspends (reads a trip) before its hand-off.
    val write = async {
      tripRead.await()
      runCatching { writes.enqueue { firestore.runBatch {} } }.exceptionOrNull()
    }
    runCurrent()
    val signOut = launch { assertTrue(purger.signOut("alice") { true }) }
    runCurrent()
    assertTrue(writes.isFrozen())
    assertFalse(signOut.isCompleted)
    tripRead.complete(Unit)
    assertEquals(
        FirebaseFirestoreException.Code.UNAUTHENTICATED,
        (write.await() as FirebaseFirestoreException).code,
    )
    check.setResult(null)
    signOut.join()
    verify(exactly = 0) { firestore.runBatch(any()) }
    verify(exactly = 1) { firestore.clearPersistence() }
  }

  @Test
  fun handOffInFlightWhenSignOutStartsIsQueuedBeforeThePendingWritesCheck() {
    every { firestore.runBatch(any()) } returns Tasks.forResult(null)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val writer = thread {
      writes.enqueue {
        entered.countDown()
        release.await()
        firestore.runBatch {}
      }
    }
    entered.await()
    val signingOut = thread { runBlocking { purger.signOut("alice") { true } } }
    awaitBlocked(signingOut) // In freeze(), behind the hand-off.
    verify(exactly = 0) { firestore.waitForPendingWrites() }
    release.countDown()
    writer.join()
    signingOut.join()
    verifyOrder {
      firestore.runBatch(any())
      firestore.waitForPendingWrites()
      firestore.terminate()
    }
  }
}

/** True when [FirestoreWriteGate.enqueue] refuses writes. */
internal fun FirestoreWriteGate.isFrozen() = runCatching { enqueue {} }.isFailure

/** Real preferences whose commits [admits] may block or fail (false) with the set being saved. */
internal class ControlledPreferences(private val real: SharedPreferences) :
    SharedPreferences by real {
  @Volatile var admits: (Set<String>?) -> Boolean = { true }

  override fun edit(): SharedPreferences.Editor {
    val editor = real.edit()
    var saved: Set<String>? = null
    return object : SharedPreferences.Editor by editor {
      override fun putStringSet(key: String, values: Set<String>?) = apply {
        saved = values
        editor.putStringSet(key, values)
      }

      // Like Android, a failed commit still updates memory; only the disk write is lost.
      override fun commit(): Boolean {
        val reachedDisk = admits(saved)
        editor.commit()
        return reachedDisk
      }
    }
  }
}
