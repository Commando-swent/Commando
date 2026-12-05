package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.*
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
  private val updates = MutableStateFlow<OrderResult<DeliveryStage?>>(OrderResult.Success(null))
  private var writes = 0
  private var succeeds = true
  private val repository =
      object : DeliveryProgressRepository {
        override fun observe(orderId: String) = updates

        override suspend fun update(orderId: String, state: DeliveryStage): OrderResult<Unit> {
          writes++
          return if (succeeds) OrderResult.Success(Unit) else OrderResult.Error(OrderError.Unknown)
        }
      }

  private fun model() = DeliveryProgressViewModel("order", repository, { user }, sessions, online)

  @Test
  fun showsConfirmedStage() = runTest {
    val vm = model()
    updates.value = OrderResult.Success(DeliveryStage.ARRIVED)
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
    updates.value = OrderResult.Success(DeliveryStage.DELAYED)
    online.value = true
    advanceUntilIdle()
    assertEquals(DeliveryStage.DELAYED, vm.state.value.stage)
  }

  @Test
  fun failedMutationKeepsConfirmedState() = runTest {
    val vm = model()
    updates.value = OrderResult.Success(DeliveryStage.SHOPPING)
    advanceUntilIdle()
    succeeds = false
    vm.update(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    assertEquals(DeliveryStage.SHOPPING, vm.state.value.stage)
    assertTrue(vm.state.value.failed)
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
    updates.value = OrderResult.Success(DeliveryStage.ARRIVED)
    advanceUntilIdle()
    assertNull(vm.state.value.stage)
    vm.update(DeliveryStage.ARRIVED)
    assertEquals(0, writes)
  }
}
