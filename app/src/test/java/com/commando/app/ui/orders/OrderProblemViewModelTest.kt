package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderProblemRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.OrderProblem
import com.commando.app.model.OrderStatus
import com.commando.app.model.ProblemType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class OrderProblemViewModelTest {
  @get:Rule val main = MainDispatcherRule()
  private var writes = 0
  private var user: String? = "owner"
  private val sessions = MutableSharedFlow<String?>()
  private val online = MutableStateFlow(true)
  private val updates = MutableStateFlow<OrderResult<OrderProblem?>>(RepositoryResult.Success(null))
  private var reads = 0
  private var write: (suspend () -> OrderResult<Unit>)? = null
  private val repository =
      object : OrderProblemRepository {
        override fun observe(orderId: String): Flow<OrderResult<OrderProblem?>> {
          reads++
          return updates
        }

        override suspend fun report(
            orderId: String,
            type: ProblemType,
            description: String,
        ): OrderResult<Unit> {
          writes++
          write?.let {
            return it()
          }
          return RepositoryResult.Success(Unit)
        }
      }

  private val order = MutableStateFlow<ProblemOrder?>(null)

  private fun model() =
      OrderProblemViewModel("order", repository, { user }, sessions, online, order)

  @Test
  fun offlineCannotSubmit() = runTest {
    val vm = model()
    advanceUntilIdle()
    online.value = false
    advanceUntilIdle()
    vm.report(ProblemType.NO_SHOW, "Nobody here")
    advanceUntilIdle()
    assertEquals(0, writes)
  }

  @Test
  fun accountChangeDiscardsTheReportAndPreventsWrites() = runTest {
    val vm = model()
    advanceUntilIdle()
    user = "other"
    sessions.emit(user)
    advanceUntilIdle()
    vm.report(ProblemType.OTHER, "Issue")
    advanceUntilIdle()
    assertEquals(ProblemState(), vm.state.value)
    assertEquals(0, writes)
  }

  @Test
  fun confirmedReportAndResolutionReplaceTheFormState() = runTest {
    val vm = model()
    val report = OrderProblem("order", ProblemType.NO_SHOW, "Nobody here", false)
    updates.value = RepositoryResult.Success(report)
    advanceUntilIdle()
    assertEquals(report, vm.state.value.report)
    vm.report(ProblemType.OTHER, "Duplicate")
    advanceUntilIdle()
    assertEquals(0, writes)
    updates.value = RepositoryResult.Success(report.copy(resolved = true))
    advanceUntilIdle()
    assertTrue(vm.state.value.report!!.resolved)
    assertTrue(vm.state.value.ready)
  }

  @Test
  fun readFailureCanBeRetriedWithoutCreatingReport() = runTest {
    val vm = model()
    updates.value = RepositoryResult.Error(OrderError.Unknown)
    advanceUntilIdle()
    assertTrue(vm.state.value.failed)
    assertFalse(vm.state.value.ready)
    vm.report(ProblemType.OTHER, "Issue")
    vm.retry()
    advanceUntilIdle()
    assertEquals(2, reads)
    assertEquals(0, writes)
    updates.value =
        RepositoryResult.Success(OrderProblem("order", ProblemType.OTHER, "Issue", false))
    advanceUntilIdle()
    assertFalse(vm.state.value.failed)
  }

  @Test
  fun successfulSubmissionRechecksServerWithoutInventingReference() = runTest {
    val vm = model()
    advanceUntilIdle()
    vm.report(ProblemType.OTHER, "Issue")
    vm.report(ProblemType.OTHER, "Duplicate tap")
    advanceUntilIdle()
    assertEquals(1, writes)
    assertEquals(2, reads)
    assertNull(vm.state.value.report)
    assertFalse(vm.state.value.failed)
  }

  @Test
  fun failedSubmissionRemainsVisibleUntilConfirmedReportArrives() = runTest {
    val vm = model()
    advanceUntilIdle()
    write = { RepositoryResult.Error(OrderError.Unknown) }
    vm.report(ProblemType.OTHER, "Issue")
    advanceUntilIdle()
    assertTrue(vm.state.value.failed)
    assertFalse(vm.state.value.busy)
    updates.value =
        RepositoryResult.Success(OrderProblem("order", ProblemType.OTHER, "Issue", false))
    advanceUntilIdle()
    assertFalse(vm.state.value.failed)
  }

  @Test
  fun thrownFailureCanBeRetried() = runTest {
    val vm = model()
    advanceUntilIdle()
    write = { throw java.io.IOException("offline") }
    vm.report(ProblemType.OTHER, "Issue")
    advanceUntilIdle()
    assertTrue(vm.state.value.failed)
    write = null
    vm.report(ProblemType.OTHER, "Issue")
    advanceUntilIdle()
    assertEquals(2, writes)
    assertFalse(vm.state.value.failed)
  }

  @Test
  fun cancellationPropagatesWithoutReportingFailure() = runTest {
    val vm = model()
    advanceUntilIdle()
    write = { throw kotlinx.coroutines.CancellationException() }
    vm.report(ProblemType.OTHER, "Issue")
    advanceUntilIdle()
    assertFalse(vm.state.value.failed)
  }

  @Test
  fun unconfirmedOrInvalidInputCannotWrite() = runTest {
    val vm = model()
    vm.report(ProblemType.OTHER, "Issue")
    advanceUntilIdle()
    vm.report(ProblemType.OTHER, "")
    vm.report(ProblemType.OTHER, "x".repeat(501))
    advanceUntilIdle()
    assertEquals(0, writes)
  }

  @Test
  fun signedOutModelCannotReadOrRetry() = runTest {
    user = null
    val vm = model()
    advanceUntilIdle()
    vm.retry()
    vm.report(ProblemType.OTHER, "Issue")
    advanceUntilIdle()
    assertEquals(0, reads)
    assertEquals(0, writes)
  }

  @Test
  fun lateReadAndWriteAreDiscardedAfterAccountChange() = runTest {
    val vm = model()
    advanceUntilIdle()
    val pending = kotlinx.coroutines.CompletableDeferred<OrderResult<Unit>>()
    write = { pending.await() }
    vm.report(ProblemType.OTHER, "Issue")
    runCurrent()
    user = "other"
    updates.value =
        RepositoryResult.Success(OrderProblem("order", ProblemType.OTHER, "Private", false))
    pending.complete(RepositoryResult.Error(OrderError.Unknown))
    advanceUntilIdle()
    assertNull(vm.state.value.report)
    assertFalse(vm.state.value.failed)
    vm.retry()
    advanceUntilIdle()
    assertEquals(1, reads)
  }

  @Test
  fun readFailureKeepsTheLastConfirmedReport() = runTest {
    order.value = ProblemOrder(OrderStatus.DELIVERED, live = true)
    val vm = model()
    val report = OrderProblem("order", ProblemType.NO_SHOW, "Nobody here", false)
    updates.value = RepositoryResult.Success(report)
    advanceUntilIdle()
    updates.value = RepositoryResult.Error(OrderError.Unknown)
    advanceUntilIdle()
    assertEquals(report, vm.state.value.report)
    assertTrue(vm.state.value.failed)
    assertTrue(vm.state.value.visible)
  }

  @Test
  fun panelVisibilityAndFormFollowTheConfirmedOrder() = runTest {
    val vm = model()
    advanceUntilIdle()
    assertFalse(vm.state.value.visible)
    order.value = ProblemOrder(OrderStatus.READY_FOR_HANDOFF, live = false)
    advanceUntilIdle()
    assertTrue(vm.state.value.visible)
    assertFalse(vm.state.value.canReport)
    order.value = ProblemOrder(OrderStatus.ACCEPTED, live = true)
    advanceUntilIdle()
    assertTrue(vm.state.value.canReport)
    order.value = ProblemOrder(OrderStatus.DELIVERED, live = true)
    advanceUntilIdle()
    assertFalse(vm.state.value.visible)
  }

  @Test
  fun offlineStateIsExposedToHideRefresh() = runTest {
    val vm = model()
    advanceUntilIdle()
    online.value = false
    advanceUntilIdle()
    assertFalse(vm.state.value.online)
  }
}
