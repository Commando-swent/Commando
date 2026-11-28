package com.commando.app.data.repository

// AI assistance: OpenAI Codex.
import com.commando.app.model.OrderStatus
import com.google.firebase.firestore.FirebaseFirestoreException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CancellationReadBackTest {
  private val source = OrderStatus.ACCEPTED
  private val lost = IOException("Cancellation response lost")

  private fun stored(status: OrderStatus) =
      OrderFirestoreDocument("order", mapOf("status" to status.name))

  @Test
  fun acknowledgedWriteDoesNotReadAgain() = runTest {
    val terminal = stored(OrderStatus.CANCELLED)
    assertSame(
        terminal,
        reconcileCancellationAfterNetworkFailure(source, { terminal }) { error("Unexpected read") },
    )
  }

  @Test
  fun timeoutAfterCommitOnlyReadsThePersistedOrder() = runTest {
    var writes = 0
    val terminal = stored(OrderStatus.CANCELLED)
    val result =
        reconcileCancellationAfterNetworkFailure(
            source,
            {
              writes++
              throw FirebaseFirestoreException(
                  "Timeout",
                  FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
              )
            },
        ) {
          terminal
        }
    assertSame(terminal, result)
    assertEquals(1, writes)
  }

  @Test
  fun competingHandoffIsReturnedForConflictClassification() = runTest {
    val handoff = stored(OrderStatus.READY_FOR_HANDOFF)
    assertSame(
        handoff,
        reconcileCancellationAfterNetworkFailure(source, { throw lost }) { handoff },
    )
  }

  @Test
  fun unchangedOrderKeepsOriginalNetworkError() = runTest {
    val result = runCatching {
      reconcileCancellationAfterNetworkFailure(source, { throw lost }) { stored(source) }
    }
    assertSame(lost, result.exceptionOrNull())
  }

  @Test
  fun readBackDenialTakesPrecedenceAfterTheSessionChanges() = runTest {
    val denied =
        FirebaseFirestoreException("Denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
    val result = runCatching {
      reconcileCancellationAfterNetworkFailure(source, { throw lost }) { throw denied }
    }
    assertSame(denied, result.exceptionOrNull())
  }

  @Test
  fun writeDenialNeverTriggersNetworkRecovery() = runTest {
    val denied =
        FirebaseFirestoreException("Denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
    val result = runCatching {
      reconcileCancellationAfterNetworkFailure(source, { throw denied }) {
        error("Unexpected read")
      }
    }
    assertSame(denied, result.exceptionOrNull())
  }

  @Test
  fun cancelledCoroutineDoesNotReadBackOrRetry() = runTest {
    val cancelled = CancellationException()
    val result = runCatching {
      reconcileCancellationAfterNetworkFailure(source, { throw cancelled }) {
        error("Unexpected read")
      }
    }
    assertSame(cancelled, result.exceptionOrNull())
  }
}
