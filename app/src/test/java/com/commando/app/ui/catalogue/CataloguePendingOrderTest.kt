package com.commando.app.ui.catalogue

// AI assistance: Claude Code (pending order lock, #620).
import androidx.lifecycle.ViewModelStore
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.ui.orders.OrderDraftState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** While a new order on the trip may already be sent, the basket is locked but Review reachable. */
@OptIn(ExperimentalCoroutinesApi::class)
class CataloguePendingOrderTest {
  private val trip = catalogueTrip("trip-1", "Migros EPFL")
  private val trips = FakeTripRepository("owner", initialTrips = listOf(trip))
  private val products = StubProductRepository(RepositoryResult.Success(migrosProducts(1..3)))
  private val pending = MutableStateFlow(true)
  private val store = ViewModelStore()

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    store.clear()
    Dispatchers.resetMain()
  }

  @Test
  fun aPendingOrderLocksTheBasketAndStillOpensReview() = runTest {
    val draft = OrderDraftState(trip.id)
    val vm =
        CatalogueViewModel(trip.id, trips, products, draft, 0, pendingIntent = pending).also {
          store.put("catalogue", it)
        }
    advanceUntilIdle()
    val id = vm.uiState.value.products.first().id
    assertTrue(vm.uiState.value.pendingOrder)
    // Even an empty basket can continue to Review, where the order is retried.
    assertTrue(vm.uiState.value.canContinue)
    vm.add(id)
    vm.increment(id)
    assertTrue(draft.draft.value.items.isEmpty())
    pending.value = false
    advanceUntilIdle()
    assertFalse(vm.uiState.value.canContinue)
    vm.add(id)
    vm.increment(id)
    assertEquals(2, draft.draft.value.items.single().quantity)
    pending.value = true
    advanceUntilIdle()
    vm.decrement(id)
    assertEquals(2, draft.draft.value.items.single().quantity)
  }
}
