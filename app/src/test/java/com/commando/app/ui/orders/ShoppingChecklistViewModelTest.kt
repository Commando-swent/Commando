package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. #593 paid checklist state and CAS save regressions.
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.FakeShoppingChecklistRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.orders.ShoppingChecklistRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.Location
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.ShoppingChecklist
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.model.totalCents
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShoppingChecklistViewModelTest {
  @get:Rule val main = MainDispatcherRule()
  private val now = Instant.parse("2026-12-08T12:00:00Z")
  private val place = Location("Migros", 46.52, 6.63)
  private val trip = Trip("trip-1", "owner", place, now, place, TripStatus.PUBLISHED, now, now)
  private val milk = OrderItem("migros:milk", "Milk", 190, 2)
  private var sessionUser: String? = "owner"
  private val trips = FakeTripRepository("owner", now = { now }, initialTrips = listOf(trip))
  private val checklist = FakeShoppingChecklistRepository { sessionUser }.also { it.now = now }
  private val order =
      Order("order", trip.id, "requester", listOf(milk), 0, OrderStatus.ACCEPTED, now)
  private val orders = FakeOrderRepository({ sessionUser }, listOf(order), tripRepository = trips)

  private fun viewModel(repository: ShoppingChecklistRepository = checklist) =
      ShoppingChecklistViewModel(orders, repository, trip.id)

  private fun ShoppingChecklistViewModel.content() =
      uiState.value as ShoppingChecklistUiState.Content

  @Test
  fun loadsOnlyTheRepositoryConfirmedChecklist() = runTest {
    val viewModel = viewModel()
    assertEquals(ShoppingChecklistUiState.Loading, viewModel.uiState.value)
    viewModel.refresh()
    advanceUntilIdle()

    val content = viewModel.content()
    assertEquals(listOf("migros"), content.items.map { it.storeId })
    assertEquals(order.totalCents, content.totalAmountCents)
  }

  @Test
  fun itemChangesOnlyAfterTheAtomicSaveAndPersistsItsVersion() = runTest {
    val viewModel = viewModel()
    viewModel.refresh()
    advanceUntilIdle()
    val item = viewModel.content().items.single()
    viewModel.setPurchased(item, true)
    assertFalse(viewModel.content().items.single().purchased)
    advanceUntilIdle()

    assertTrue(viewModel.content().items.single().purchased)
    assertEquals(1L, viewModel.content().items.single().lines.single().version)
    val fresh = viewModel()
    fresh.refresh()
    advanceUntilIdle()
    assertTrue(fresh.content().items.single().purchased)
  }

  @Test
  fun duplicateTapWhileSavingCreatesOnlyOneIntent() = runTest {
    val gate = CompletableDeferred<Unit>()
    var calls = 0
    val slow =
        object : ShoppingChecklistRepository by checklist {
          override suspend fun setPurchased(
              tripId: String,
              item: ShoppingChecklistItem,
              purchased: Boolean,
              operationId: String,
          ): OrderResult<Map<String, Long>> {
            calls++
            gate.await()
            return checklist.setPurchased(tripId, item, purchased, operationId)
          }
        }
    val viewModel = viewModel(slow)
    viewModel.refresh()
    advanceUntilIdle()
    val item = viewModel.content().items.single()
    viewModel.setPurchased(item, true)
    runCurrent()
    viewModel.setPurchased(item, true)
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(1, calls)
  }

  @Test
  fun saveFailureKeepsTheServerStateAndReportsTheError() = runTest {
    val refusing =
        object : ShoppingChecklistRepository by checklist {
          override suspend fun setPurchased(
              tripId: String,
              item: ShoppingChecklistItem,
              purchased: Boolean,
              operationId: String,
          ): OrderResult<Map<String, Long>> = RepositoryResult.Error(OrderError.Unknown)
        }
    val viewModel = viewModel(refusing)
    viewModel.refresh()
    advanceUntilIdle()
    viewModel.setPurchased(viewModel.content().items.single(), true)
    advanceUntilIdle()
    assertFalse(viewModel.content().items.single().purchased)
    assertEquals(OrderError.Unknown, viewModel.content().saveError)
  }

  @Test
  fun aSaveRefusedForStaleVersionsReloadsSoTheNextTickSucceeds() = runTest {
    val viewModel = viewModel()
    viewModel.refresh()
    advanceUntilIdle()
    // Another device ticks the row, so this list now holds stale versions.
    val other = viewModel()
    other.refresh()
    advanceUntilIdle()
    other.setPurchased(other.content().items.single(), true)
    advanceUntilIdle()

    viewModel.setPurchased(viewModel.content().items.single(), true)
    advanceUntilIdle()
    val reloaded = viewModel.content()
    assertEquals(OrderError.Unknown, reloaded.saveError)
    assertTrue(reloaded.items.single().purchased)
    assertEquals(1L, reloaded.items.single().lines.single().version)

    viewModel.setPurchased(reloaded.items.single(), false)
    advanceUntilIdle()
    assertEquals(null, viewModel.content().saveError)
    assertFalse(viewModel.content().items.single().purchased)
    assertEquals(2L, viewModel.content().items.single().lines.single().version)
  }

  @Test
  fun uncheckChangesOnlyItsRowAndKeepsVersionsTheServerDidNotReturn() = runTest {
    val bread = OrderItem("migros:bread", "Bread", 300, 1)
    val twoItems =
        FakeOrderRepository(
            { sessionUser },
            listOf(order.copy(items = listOf(milk, bread))),
            tripRepository = trips,
        )
    val silent =
        object : ShoppingChecklistRepository by checklist {
          override suspend fun setPurchased(
              tripId: String,
              item: ShoppingChecklistItem,
              purchased: Boolean,
              operationId: String,
          ): OrderResult<Map<String, Long>> = RepositoryResult.Success(emptyMap())
        }
    val viewModel = ShoppingChecklistViewModel(twoItems, silent, trip.id)
    viewModel.refresh()
    advanceUntilIdle()
    val (breadRow, milkRow) = viewModel.content().items
    val idle = ShoppingChecklistViewModel(twoItems, silent, trip.id)
    idle.setPurchased(milkRow, true)
    assertEquals(ShoppingChecklistUiState.Loading, idle.uiState.value)

    viewModel.setPurchased(milkRow, false)
    advanceUntilIdle()

    val (breadAfter, milkAfter) = viewModel.content().items
    assertEquals(breadRow, breadAfter)
    assertEquals(0L, milkAfter.purchasedQuantity)
    assertEquals(milkRow.lines, milkAfter.lines)
  }

  @Test
  fun noPaidLinesIsEmpty() = runTest {
    val none = FakeOrderRepository({ sessionUser }, emptyList(), tripRepository = trips)
    val viewModel = ShoppingChecklistViewModel(none, checklist, trip.id)
    viewModel.refresh()
    advanceUntilIdle()
    assertEquals(ShoppingChecklistUiState.Empty, viewModel.uiState.value)
  }

  @Test
  fun refreshAndAccountChangeRejectLateResults() = runTest {
    val viewModel = viewModel()
    viewModel.refresh()
    advanceUntilIdle()
    sessionUser = null
    viewModel.refresh()
    advanceUntilIdle()
    assertEquals(
        ShoppingChecklistUiState.Error(OrderError.NotAuthenticated),
        viewModel.uiState.value,
    )
  }

  @Test
  fun anOrderReadErrorOrAnUnexpectedFailureShowsARetryableError() = runTest {
    val offline =
        object : OrderRepository by orders {
          override suspend fun getOrdersForTrip(tripId: String): OrderResult<List<Order>> =
              RepositoryResult.Error(OrderError.NetworkError)
        }
    val broken =
        object : ShoppingChecklistRepository by checklist {
          override suspend fun getChecklist(
              tripId: String,
              orders: List<Order>,
          ): OrderResult<ShoppingChecklist> = error("unexpected")
        }
    val failures =
        listOf(
            ShoppingChecklistViewModel(offline, checklist, trip.id),
            viewModel(broken),
        )
    failures.forEach { it.refresh() }
    advanceUntilIdle()
    assertEquals(
        listOf(OrderError.NetworkError, OrderError.Unknown),
        failures.map { (it.uiState.value as ShoppingChecklistUiState.Error).error },
    )
  }

  @Test
  fun aSaveRefusedWhileTheListReloadsIsReportedOnceItIsBack() = runTest {
    val gate = CompletableDeferred<Unit>()
    val slow =
        object : ShoppingChecklistRepository by checklist {
          override suspend fun setPurchased(
              tripId: String,
              item: ShoppingChecklistItem,
              purchased: Boolean,
              operationId: String,
          ): OrderResult<Map<String, Long>> {
            gate.await()
            return RepositoryResult.Error(OrderError.PermissionDenied)
          }
        }
    val viewModel = viewModel(slow)
    viewModel.refresh()
    advanceUntilIdle()
    viewModel.setPurchased(viewModel.content().items.single(), true)
    runCurrent()
    viewModel.refresh()
    gate.complete(Unit)
    advanceUntilIdle()
    assertFalse(viewModel.content().items.single().purchased)
    assertEquals(OrderError.PermissionDenied, viewModel.content().saveError)
  }
}
