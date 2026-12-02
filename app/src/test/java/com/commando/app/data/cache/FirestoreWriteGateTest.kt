package com.commando.app.data.cache

// AI assistance: Claude Code (#542).
import com.google.firebase.firestore.FirebaseFirestoreException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirestoreWriteGateTest {
  private val gate = FirestoreWriteGate()

  @Test
  fun openGateRunsTheHandOffAndReturnsItsValue() {
    assertEquals("queued", gate.enqueue { "queued" })
  }

  @Test
  fun frozenGateRefusesAsUnauthenticatedWithoutRunningTheHandOff() {
    gate.freeze()
    var ran = false
    val failure = runCatching { gate.enqueue { ran = true } }.exceptionOrNull()
    assertEquals(
        FirebaseFirestoreException.Code.UNAUTHENTICATED,
        (failure as FirebaseFirestoreException).code,
    )
    assertFalse(ran)
  }

  @Test
  fun unfreezeReopensTheGate() {
    gate.freeze()
    gate.unfreeze()
    assertEquals(1, gate.enqueue { 1 })
  }

  @Test
  fun freezeReturnsOnlyAfterAHandOffRunningOnAnotherThread() {
    val events = Collections.synchronizedList(mutableListOf<String>())
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val writer = thread {
      gate.enqueue {
        entered.countDown()
        release.await()
        events += "handed off"
      }
    }
    entered.await()
    val freezer = thread {
      gate.freeze()
      events += "frozen"
    }
    awaitBlocked(freezer)
    assertTrue(events.isEmpty())
    release.countDown()
    writer.join()
    freezer.join()
    assertEquals(listOf("handed off", "frozen"), events)
  }

  @Test
  fun noConcurrentWriterHandsOffOnceFreezeReturned() {
    val handedOff = AtomicInteger()
    val start = CyclicBarrier(9)
    val writers =
        List(8) {
          thread {
            start.await()
            // Bounded, so a gate that never refuses fails the test instead of hanging it.
            var attempts = 0
            while (
                attempts++ < 1_000_000 &&
                    runCatching { gate.enqueue { handedOff.incrementAndGet() } }.isSuccess
            ) Unit
          }
        }
    start.await()
    gate.freeze()
    val atFreeze = handedOff.get()
    writers.forEach { it.join() }
    assertEquals(atFreeze, handedOff.get())
  }
}

/** Waits until [thread] is blocked on a monitor, such as the gate's lock; fails after 5 s. */
internal fun awaitBlocked(thread: Thread) {
  val deadline = System.nanoTime() + 5_000_000_000L
  while (thread.state != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.onSpinWait()
  assertEquals(Thread.State.BLOCKED, thread.state)
}
