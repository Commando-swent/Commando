package com.commando.app.ui.trips

// AI assistance: Claude Code.
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.DeliveryProgressRepository
import com.commando.app.data.repository.orders.DeliveryStage
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.model.Location
import com.commando.app.model.Order
import com.commando.app.model.OrderStatus
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OwnerTripProgressViewModelTest {
  @get:Rule val main = MainDispatcherRule()
  private var user: String? = OWNER
  private val sessions = MutableSharedFlow<String?>()
  private val online = MutableStateFlow(true)
  private val orders =
      MutableStateFlow<OrderResult<List<Order>>?>(
          RepositoryResult.Success(listOf(order("a"), order("b")))
      )
  private val stages = mutableMapOf<String, MutableStateFlow<OrderResult<DeliveryStage?>>>()
  private val writes = mutableListOf<Pair<String, DeliveryStage>>()
  private var writeSucceeds = true
  private var writeGate: CompletableDeferred<Unit>? = null

  private val delivery =
      object : DeliveryProgressRepository {
        override fun observe(orderId: String): Flow<OrderResult<DeliveryStage?>> = stage(orderId)

        override suspend fun update(orderId: String, state: DeliveryStage): OrderResult<Unit> {
          writes += orderId to state
          writeGate?.await()
          if (!writeSucceeds) return RepositoryResult.Error(OrderError.Unknown)
          stage(orderId).value = RepositoryResult.Success(state)
          return RepositoryResult.Success(Unit)
        }
      }

  private fun stage(id: String) =
      stages.getOrPut(id) { MutableStateFlow(RepositoryResult.Success(null)) }

  private fun model(
      status: TripStatus = TripStatus.IN_PROGRESS,
      trips: FakeTripRepository = FakeTripRepository(OWNER, initialTrips = listOf(trip(status))),
  ) =
      OwnerTripProgressViewModel(
          TRIP_ID,
          status,
          trips,
          orders,
          delivery,
          { user },
          sessions,
          online,
      )

  @Test
  fun startsShoppingWhenNoStageIsConfirmed() = runTest {
    val vm = model()
    advanceUntilIdle()
    assertEquals(CommandoTripStep.SHOPPING, vm.state.value.step)
    assertEquals(2, vm.state.value.orderCount)
  }

  @Test
  fun advanceMovesEveryActiveOrder() = runTest {
    val vm = model()
    advanceUntilIdle()
    vm.advance()
    advanceUntilIdle()
    assertEquals(
        setOf("a" to DeliveryStage.ON_THE_WAY, "b" to DeliveryStage.ON_THE_WAY),
        writes.toSet(),
    )
    assertEquals(CommandoTripStep.ON_THE_WAY, vm.state.value.step)
    assertFalse(vm.state.value.busy)
  }

  @Test
  fun lateAcceptedOrderCatchesUpWithoutMovingArrivedOrdersBackwards() = runTest {
    orders.value = RepositoryResult.Success(listOf(order("a")))
    stage("a").value = RepositoryResult.Success(DeliveryStage.ARRIVED)
    val vm = model()
    advanceUntilIdle()
    assertEquals(CommandoTripStep.ARRIVED, vm.state.value.step)

    orders.value = RepositoryResult.Success(listOf(order("a"), order("b")))
    advanceUntilIdle()
    vm.advance()
    advanceUntilIdle()
    assertEquals(listOf("b" to DeliveryStage.ON_THE_WAY), writes)

    vm.advance()
    advanceUntilIdle()
    assertEquals(
        listOf("b" to DeliveryStage.ON_THE_WAY, "b" to DeliveryStage.ARRIVED),
        writes,
    )
    assertEquals(CommandoTripStep.ARRIVED, vm.state.value.step)
  }

  @Test
  fun openTripIsClosedByTheFirstTap() = runTest {
    val vm = model(TripStatus.PUBLISHED)
    advanceUntilIdle()
    assertEquals(CommandoTripStep.OPEN, vm.state.value.step)
    vm.advance()
    advanceUntilIdle()
    assertEquals(CommandoTripStep.SHOPPING, vm.state.value.step)
  }

  @Test
  fun failedWriteKeepsTheStepAndReportsIt() = runTest {
    writeSucceeds = false
    val vm = model()
    advanceUntilIdle()
    vm.advance()
    advanceUntilIdle()
    assertEquals(CommandoTripStep.SHOPPING, vm.state.value.step)
    assertTrue(vm.state.value.updateFailed)
  }

  @Test
  fun delayKeepsTheStepAndIsShown() = runTest {
    val vm = model()
    advanceUntilIdle()
    vm.reportDelay()
    advanceUntilIdle()
    assertEquals(CommandoTripStep.SHOPPING, vm.state.value.step)
    assertTrue(vm.state.value.delayed)
  }

  @Test
  fun endTripWaitsForSettledOrders() = runTest {
    stage("a").value = RepositoryResult.Success(DeliveryStage.ARRIVED)
    stage("b").value = RepositoryResult.Success(DeliveryStage.ARRIVED)
    val vm = model()
    advanceUntilIdle()
    assertEquals(CommandoTripStep.ARRIVED, vm.state.value.step)
    assertFalse(vm.state.value.canAdvance)
    orders.value =
        RepositoryResult.Success(
            listOf(order("a", OrderStatus.DELIVERED), order("b", OrderStatus.DELIVERED))
        )
    advanceUntilIdle()
    assertTrue(vm.state.value.canAdvance)
    assertEquals(2, vm.state.value.deliveredCount)
  }

  @Test
  fun pendingOrdersBlockCompletionWithoutInflatingTheHandoffCount() = runTest {
    orders.value = RepositoryResult.Success(listOf(order("pending", OrderStatus.PENDING)))
    val vm = model(TripStatus.PUBLISHED)
    advanceUntilIdle()
    assertTrue(vm.state.value.hasPending)
    vm.syncStatus(TripStatus.IN_PROGRESS)
    advanceUntilIdle()
    assertEquals(CommandoTripStep.ARRIVED, vm.state.value.step)
    assertEquals(0, vm.state.value.orderCount)
    assertFalse(vm.state.value.canAdvance)
    vm.advance()
    assertTrue(writes.isEmpty())
    orders.value = RepositoryResult.Success(emptyList())
    advanceUntilIdle()
    assertTrue(vm.state.value.canAdvance)
  }

  @Test
  fun offlineBlocksWrites() = runTest {
    val vm = model()
    advanceUntilIdle()
    online.value = false
    advanceUntilIdle()
    vm.advance()
    vm.reportDelay()
    advanceUntilIdle()
    assertTrue(writes.isEmpty())
  }

  @Test
  fun readFailureAsksForRetry() = runTest {
    orders.value = RepositoryResult.Error(OrderError.Unknown)
    val vm = model()
    advanceUntilIdle()
    assertTrue(vm.state.value.failed)
    orders.value = RepositoryResult.Success(listOf(order("a")))
    vm.retry()
    advanceUntilIdle()
    assertFalse(vm.state.value.failed)
  }

  @Test
  fun anotherSessionStopsWrites() = runTest {
    val vm = model()
    advanceUntilIdle()
    user = "someone-else"
    sessions.emit("someone-else")
    vm.advance()
    advanceUntilIdle()
    assertTrue(writes.isEmpty())
  }

  @Test
  fun tripStatusOnlyMovesForwardWhenSyncedFromDetails() = runTest {
    val vm = model(TripStatus.PUBLISHED)
    advanceUntilIdle()
    vm.syncStatus(TripStatus.IN_PROGRESS)
    advanceUntilIdle()
    assertEquals(CommandoTripStep.SHOPPING, vm.state.value.step)
    vm.syncStatus(TripStatus.PUBLISHED)
    advanceUntilIdle()
    assertEquals(CommandoTripStep.SHOPPING, vm.state.value.step)
    vm.syncStatus(TripStatus.COMPLETED)
    advanceUntilIdle()
    assertEquals(CommandoTripStep.DONE, vm.state.value.step)
    vm.reportDelay()
    assertTrue(writes.isEmpty())
  }

  @Test
  fun delayIsBlockedUntilDeliveryReadsRecover() = runTest {
    stage("a").value = RepositoryResult.Error(OrderError.Unknown)
    val vm = model()
    advanceUntilIdle()
    assertTrue(vm.state.value.failed && vm.state.value.online)
    vm.reportDelay()
    vm.advance()
    assertTrue(writes.isEmpty())
    stage("a").value = RepositoryResult.Success(DeliveryStage.SHOPPING)
    advanceUntilIdle()
    assertFalse(vm.state.value.failed)
    vm.reportDelay()
    advanceUntilIdle()
    assertTrue(vm.state.value.delayed)
    vm.reportDelay()
    advanceUntilIdle()
    assertEquals(2, writes.size)
  }

  @Test
  fun lateBatchCompletionDoesNotRestoreProgressAfterSignOut() = runTest {
    val gate = CompletableDeferred<Unit>()
    writeGate = gate
    val vm = model()
    advanceUntilIdle()
    vm.advance()
    advanceUntilIdle()
    assertTrue(vm.state.value.busy)
    vm.reportDelay()
    vm.advance()
    assertEquals(2, writes.size)
    user = null
    sessions.emit(null)
    vm.retry()
    vm.syncStatus(TripStatus.COMPLETED)
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(CommandoTripStep.DONE, vm.state.value.step)
    assertFalse(vm.state.value.busy)
    assertFalse(vm.state.value.online)
  }

  @Test
  fun rejectedTripTransitionKeepsTheLastConfirmedStep() = runTest {
    val stored = FakeTripRepository(OWNER, initialTrips = listOf(trip(TripStatus.PUBLISHED)))
    val vm = model(TripStatus.PUBLISHED, stored)
    advanceUntilIdle()
    stored.forcedError = TripError.Unknown
    vm.advance()
    advanceUntilIdle()
    assertEquals(CommandoTripStep.OPEN, vm.state.value.step)
    assertTrue(vm.state.value.updateFailed)
  }

  @Test
  fun missingSessionNeverStartsDeliveryProgress() = runTest {
    user = null
    val vm = model()
    advanceUntilIdle()
    vm.advance()
    vm.reportDelay()
    assertFalse(vm.state.value.online)
    assertTrue(stages.isEmpty())
    assertTrue(writes.isEmpty())
  }

  private fun order(id: String, status: OrderStatus = OrderStatus.ACCEPTED) =
      Order(id, TRIP_ID, "requester-$id", emptyList(), 0, status, NOW)

  private fun trip(status: TripStatus) =
      Trip(
          id = TRIP_ID,
          ownerId = OWNER,
          store = Location("Migros EPFL", 46.52, 6.56),
          scheduledAt = NOW,
          handoffLocation = Location("CM building", 46.52, 6.57),
          status = status,
          createdAt = NOW,
          updatedAt = NOW,
      )

  private companion object {
    const val OWNER = "owner"
    const val TRIP_ID = "trip"
    val NOW: Instant = Instant.parse("2026-12-18T11:00:00Z")
  }
}
