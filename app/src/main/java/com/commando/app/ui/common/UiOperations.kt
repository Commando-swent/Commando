package com.commando.app.ui.common

// AI assistance: OpenAI Codex.
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Maps ordinary operation failures while preserving structured coroutine cancellation. */
internal inline fun <T> runUiOperation(onFailure: (Exception) -> T, operation: () -> T): T =
    try {
      operation()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (failure: Exception) {
      onFailure(failure)
    }

/** Suppresses duplicate loads before dispatch and releases the gate even for a cancelled scope. */
internal class LoadingGuard {
  private val running = AtomicBoolean(false)

  fun launch(
      scope: CoroutineScope,
      onStart: () -> Unit,
      operation: suspend CoroutineScope.() -> Unit,
  ): Job? {
    if (!running.compareAndSet(false, true)) return null
    return try {
      onStart()
      scope.launch(block = operation).also { job -> job.invokeOnCompletion { running.set(false) } }
    } catch (failure: Throwable) {
      running.set(false)
      throw failure
    }
  }
}
