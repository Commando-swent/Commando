package com.commando.app.ui.common

// AI assistance: OpenAI Codex.
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UiOperationsTest {
  @Test
  fun ordinaryFailureUsesTheCallersErrorPolicy() {
    val failure = IOException("offline")
    var received: Exception? = null
    assertEquals(
        "retryable",
        runUiOperation(
            onFailure = {
              received = it
              "retryable"
            }
        ) {
          throw failure
        },
    )
    assertSame(failure, received)
  }

  @Test
  fun cancellationIsNeverConvertedToUiFailure() {
    val cancellation = CancellationException("screen left")
    var failures = 0
    try {
      runUiOperation(
          onFailure = {
            failures++
            Unit
          }
      ) {
        throw cancellation
      }
      fail("Cancellation must propagate")
    } catch (actual: CancellationException) {
      assertSame(cancellation, actual)
    }
    assertEquals(0, failures)
  }

  @Test
  fun fatalErrorsAreNotSwallowed() {
    val error = AssertionError("invariant")
    try {
      runUiOperation(onFailure = { fail("Must not map JVM errors") }) { throw error }
      fail("Error must propagate")
    } catch (actual: AssertionError) {
      assertSame(error, actual)
    }
  }

  @Test
  fun duplicateLoadIsRejectedBeforeDispatchAndSuccessReleasesTheGate() = runTest {
    val guard = LoadingGuard()
    var starts = 0
    var loads = 0
    val first = guard.launch(this, { starts++ }) { loads++ }
    assertNull(guard.launch(this, { starts++ }) { loads++ })
    assertEquals(1, starts)
    assertEquals(0, loads)
    first!!.join()
    assertEquals(1, loads)
    guard.launch(this, { starts++ }) { loads++ }!!.join()
    assertEquals(2, loads)
  }

  @Test
  fun cancellingInFlightWorkAllowsAnotherLoad() = runTest {
    val guard = LoadingGuard()
    val first = guard.launch(this, {}) { awaitCancellation() }!!
    runCurrent()
    first.cancelAndJoin()
    var loaded = false
    guard.launch(this, {}) { loaded = true }!!.join()
    assertTrue(loaded)
  }

  @Test
  fun alreadyCancelledScopeCannotLeaveTheGateLocked() = runTest {
    val guard = LoadingGuard()
    val cancelled = CoroutineScope(StandardTestDispatcher(testScheduler) + Job().apply { cancel() })
    guard.launch(cancelled, {}) { fail("Cancelled work must not run") }!!.join()
    assertNotNull(guard.launch(this, {}) {})
  }

  @Test
  fun thrownPreparationReleasesTheGate() = runTest {
    val guard = LoadingGuard()
    val failure = IllegalStateException("preparation failed")
    try {
      guard.launch(this, { throw failure }) {}
      fail("Preparation must fail")
    } catch (actual: IllegalStateException) {
      assertSame(failure, actual)
    }
    assertNotNull(guard.launch(this, {}) {})
  }

  @Test
  fun failedCoroutineReleasesTheGateWithoutHidingItsFailure() = runTest {
    val failures = mutableListOf<Throwable>()
    val scope =
        CoroutineScope(
            SupervisorJob() +
                StandardTestDispatcher(testScheduler) +
                CoroutineExceptionHandler { _, error -> failures += error }
        )
    val guard = LoadingGuard()
    val failure = IOException("offline")
    guard.launch(scope, {}) { throw failure }!!.join()
    assertEquals(listOf(failure), failures)
    assertNotNull(guard.launch(this, {}) {})
    scope.cancel()
  }
}
