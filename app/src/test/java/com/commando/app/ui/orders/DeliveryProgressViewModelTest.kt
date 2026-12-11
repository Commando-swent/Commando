package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.DeliveryProgressRepository
import com.commando.app.data.repository.orders.DeliveryStage
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeliveryProgressViewModelTest {
  @get:Rule val main = MainDispatcherRule()
  private var user: String? = "owner"
  private val sessions = MutableSharedFlow<String?>()
  private val online = MutableStateFlow(true)
  private val updates =
      MutableStateFlow<OrderResult<DeliveryStage?>>(RepositoryResult.Success(null))
  private var writes = 0
  private var succeeds = true
  private var reads = 0
  private var write: (suspend () -> OrderResult<Unit>)? = null
  private val repository =
      object : DeliveryProgressRepository {
        override fun observe(orderId: String): Flow<OrderResult<DeliveryStage?>> {
          reads++
          return updates
        }

        override suspend fun update(orderId: String, state: DeliveryStage): OrderResult<Unit> {
          writes++
          write?.let {
            return it()
          }
          return if (succeeds) RepositoryResult.Success(Unit)
          else RepositoryResult.Error(OrderError.Unknown)
        }
      }

  private fun model() = DeliveryProgressViewModel("order", repository, { user }, sessions, online)

  @Test
  fun showsConfirmedStage() = runTest {
    val vm = model()
    updates.value = RepositoryResult.Success(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    assertEquals(DeliveryStage.ARRIVED, vm.state.value.stage)
  }

  @Test
  fun doesNotPredictSuccessfulStage() = runTest {
    val vm = model()
    advanceUntilIdle()
    vm.update(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    assertEquals(1, writes)
    assertNull(vm.state.value.stage)
  }

  @Test
  fun duplicateTapsSubmitOnce() = runTest {
    val vm = model()
    advanceUntilIdle()
    vm.update(DeliveryStage.ARRIVED)
    vm.update(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    assertEquals(1, writes)
  }

  @Test
  fun offlinePreventsWrite() = runTest {
    val vm = model()
    advanceUntilIdle()
    online.value = false
    advanceUntilIdle()
    vm.update(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    assertEquals(0, writes)
  }

  @Test
  fun reconnectLoadsNewConfirmedState() = runTest {
    val vm = model()
    advanceUntilIdle()
    online.value = false
    advanceUntilIdle()
    updates.value = RepositoryResult.Success(DeliveryStage.DELAYED)
    online.value = true
    advanceUntilIdle()
    assertEquals(DeliveryStage.DELAYED, vm.state.value.stage)
  }

  @Test
  fun failedMutationKeepsConfirmedState() = runTest {
    val vm = model()
    updates.value = RepositoryResult.Success(DeliveryStage.SHOPPING)
    advanceUntilIdle()
    succeeds = false
    vm.update(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    assertEquals(DeliveryStage.SHOPPING, vm.state.value.stage)
    assertTrue(vm.state.value.confirmed)
    assertTrue(vm.state.value.updateFailed)
    assertFalse(vm.state.value.failed)
  }

  @Test
  fun listenerConfirmationBeforeLostReplyIsNotAnError() = runTest {
    val vm = model()
    updates.value = RepositoryResult.Success(DeliveryStage.SHOPPING)
    advanceUntilIdle()
    val reply = CompletableDeferred<OrderResult<Unit>>()
    write = { reply.await() }
    vm.update(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    updates.value = RepositoryResult.Success(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    reply.complete(RepositoryResult.Error(OrderError.Unknown))
    advanceUntilIdle()
    assertEquals(DeliveryStage.ARRIVED, vm.state.value.stage)
    assertFalse(vm.state.value.updateFailed)
    assertFalse(vm.state.value.busy)
  }

  @Test
  fun listenerConfirmationAfterLostReplyClearsTheError() = runTest {
    val vm = model()
    updates.value = RepositoryResult.Success(DeliveryStage.SHOPPING)
    advanceUntilIdle()
    succeeds = false
    vm.update(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    assertTrue(vm.state.value.updateFailed)
    updates.value = RepositoryResult.Success(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    assertEquals(DeliveryStage.ARRIVED, vm.state.value.stage)
    assertFalse(vm.state.value.updateFailed)
  }

  @Test
  fun successfulReplyKeepsANewerListenerFailure() = runTest {
    val vm = model()
    updates.value = RepositoryResult.Success(DeliveryStage.SHOPPING)
    advanceUntilIdle()
    val reply = CompletableDeferred<OrderResult<Unit>>()
    write = { reply.await() }
    vm.update(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    updates.value = RepositoryResult.Error(OrderError.Unknown)
    advanceUntilIdle()
    reply.complete(RepositoryResult.Success(Unit))
    advanceUntilIdle()
    assertTrue(vm.state.value.failed)
    assertFalse(vm.state.value.confirmed)
    assertFalse(vm.state.value.updateFailed)
    assertFalse(vm.state.value.busy)
  }

  @Test
  fun listenerFailureBeforeFailedReplyKeepsBothSignals() = runTest {
    val vm = model()
    updates.value = RepositoryResult.Success(DeliveryStage.SHOPPING)
    advanceUntilIdle()
    val reply = CompletableDeferred<OrderResult<Unit>>()
    write = { reply.await() }
    vm.update(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    updates.value = RepositoryResult.Error(OrderError.Unknown)
    advanceUntilIdle()
    reply.complete(RepositoryResult.Error(OrderError.Unknown))
    advanceUntilIdle()
    assertTrue(vm.state.value.failed)
    assertTrue(vm.state.value.updateFailed)
  }

  @Test
  fun accountRoundTripCannotRestorePrivateState() = runTest {
    val vm = model()
    advanceUntilIdle()
    user = "other"
    sessions.emit(user)
    advanceUntilIdle()
    user = "owner"
    sessions.emit(user)
    updates.value = RepositoryResult.Success(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    assertNull(vm.state.value.stage)
    vm.update(DeliveryStage.ARRIVED)
    assertEquals(0, writes)
  }

  @Test
  fun failedReadClearsOldStateAndRetryReattachesWithoutWriting() = runTest {
    val vm = model()
    updates.value = RepositoryResult.Success(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    updates.value = RepositoryResult.Error(OrderError.Unknown)
    advanceUntilIdle()
    assertNull(vm.state.value.stage)
    assertFalse(vm.state.value.confirmed)
    assertTrue(vm.state.value.failed)
    vm.update(DeliveryStage.DELAYED)
    vm.retry()
    advanceUntilIdle()
    assertEquals(2, reads)
    assertEquals(0, writes)
    updates.value = RepositoryResult.Success(DeliveryStage.DELAYED)
    advanceUntilIdle()
    assertFalse(vm.state.value.failed)
    assertTrue(vm.state.value.confirmed)
  }

  @Test
  fun signedOutModelCannotReadRetryOrWrite() = runTest {
    user = null
    val vm = model()
    advanceUntilIdle()
    vm.retry()
    vm.update(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    assertEquals(0, reads)
    assertEquals(0, writes)
  }

  @Test
  fun thrownWriteFailureKeepsConfirmedStageAndAllowsRetry() = runTest {
    val vm = model()
    updates.value = RepositoryResult.Success(DeliveryStage.SHOPPING)
    advanceUntilIdle()
    write = { throw java.io.IOException("offline") }
    vm.update(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    assertTrue(vm.state.value.updateFailed)
    assertFalse(vm.state.value.busy)
    assertEquals(DeliveryStage.SHOPPING, vm.state.value.stage)
    write = null
    vm.update(DeliveryStage.DELAYED)
    advanceUntilIdle()
    assertEquals(2, writes)
    assertFalse(vm.state.value.updateFailed)
  }

  @Test
  fun cancelledWriteIsNotReportedAsRepositoryFailure() = runTest {
    val vm = model()
    advanceUntilIdle()
    write = { throw kotlinx.coroutines.CancellationException() }
    vm.update(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    assertFalse(vm.state.value.failed)
  }

  @Test
  fun accountChangeDiscardsLateReadAndWriteResults() = runTest {
    val vm = model()
    advanceUntilIdle()
    val pending = kotlinx.coroutines.CompletableDeferred<OrderResult<Unit>>()
    write = { pending.await() }
    vm.update(DeliveryStage.ARRIVED)
    runCurrent()
    user = "other"
    updates.value = RepositoryResult.Success(DeliveryStage.ARRIVED)
    pending.complete(RepositoryResult.Error(OrderError.Unknown))
    advanceUntilIdle()
    assertNull(vm.state.value.stage)
    assertFalse(vm.state.value.failed)
    vm.retry()
    advanceUntilIdle()
    assertEquals(1, reads)
  }
}
