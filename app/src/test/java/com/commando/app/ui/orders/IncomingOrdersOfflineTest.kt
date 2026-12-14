package com.commando.app.ui.orders

// AI assistance: Claude Code (offline session copy of incoming orders, #621).
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.PublicProfileTestRepository
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.Location
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IncomingOrdersOfflineTest {
  private val now = Instant.parse("2026-10-06T12:00:00Z")
  private val trip =
      Trip(
          id = "trip-1",
          ownerId = "owner",
          store = Location("Migros", 46.52, 6.63),
          scheduledAt = now.plusSeconds(3600),
          handoffLocation = Location("EPFL", 46.52, 6.57),
          status = TripStatus.PUBLISHED,
          createdAt = now,
          updatedAt = now,
      )
  private val item = OrderItem("apple", "Apples", unitPriceCents = 150, quantity = 2)
  private val older =
      Order("older", trip.id, "requester", listOf(item), 200, OrderStatus.PENDING, now)
  private val newer = older.copy(id = "newer", createdAt = now.plusSeconds(60))

  private var sessionUser: String? = "owner"
  private val trips = FakeTripRepository("owner", now = { now }, initialTrips = listOf(trip))
  private val orders =
      FakeOrderRepository({ sessionUser }, listOf(older, newer), tripRepository = trips)
  private val cache = SessionCache { sessionUser }
  private val online = MutableStateFlow(true)
  private val profiles = PublicProfileTestRepository().apply { read = { "Public $it" } }

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun model(repository: OrderRepository = orders) =
      IncomingOrdersViewModel(
          repository,
          trip.id,
          publicProfiles = lazyOf(profiles),
          cache = cache,
          online = online,
      )

  private fun content(model: IncomingOrdersViewModel) =
      model.uiState.value as IncomingOrdersUiState.Content

  @Test
  fun offlineShowsTheConfirmedListWithItsTimeAndNamesThenReconnectReadsItAgain() = runTest {
    val model = model()
    val observation = model.observeOrderUpdates()
    advanceUntilIdle()
    assertNull(content(model).confirmedAt)
    val confirmedAt = requireNotNull(cache.get(incomingOrdersKey(trip.id))).confirmedAt

    online.value = false
    advanceUntilIdle()
    val copy = content(model)
    assertEquals(confirmedAt, copy.confirmedAt)
    assertEquals(listOf("newer", "older"), copy.rows.map { it.order.id })
    assertEquals(listOf("Public requester", "Public requester"), copy.rows.map { it.requesterName })

    sessionUser = "requester"
    orders.cancelOrder(newer.id)
    sessionUser = "owner"
    online.value = true
    advanceUntilIdle()
    val live = content(model)
    assertNull(live.confirmedAt)
    assertEquals(OrderStatus.CANCELLED, live.rows.first().order.status)
    observation.cancelAndJoin()
  }

  @Test
  fun aReconnectKeepsKnownNamesUntilTheirLookupEndsAndWhenItFails() = runTest {
    val model = model()
    advanceUntilIdle()
    online.value = false
    advanceUntilIdle()
    // Back online, the lookup is still running when the network drops again.
    val pending = CompletableDeferred<String?>()
    profiles.read = { pending.await() }
    online.value = true
    runCurrent()
    val names = listOf("Public requester", "Public requester")
    assertEquals(names, content(model).rows.map { it.requesterName })
    assertEquals(names, cache.get(incomingOrdersKey(trip.id))?.value?.map { it.requesterName })
    // A failed lookup keeps the name already known.
    pending.completeExceptionally(IllegalStateException("offline"))
    advanceUntilIdle()
    assertEquals(names, content(model).rows.map { it.requesterName })
    online.value = false
    advanceUntilIdle()
    assertEquals(names, content(model).rows.map { it.requesterName })
  }

  @Test
  fun observationNetworkFailurePreservesRowsNamesAndConfirmationTime() = runTest {
    val updates =
        MutableStateFlow<com.commando.app.data.repository.orders.OrderResult<List<Order>>?>(null)
    val repository =
        object : OrderRepository by orders {
          override fun observeOrdersForTrip(tripId: String) = updates
        }
    val vm = model(repository)
    advanceUntilIdle()
    val confirmed = requireNotNull(cache.get(incomingOrdersKey(trip.id)))
    val observer = vm.observeOrderUpdates()
    runCurrent()
    updates.value = RepositoryResult.Error(OrderError.NetworkError)
    runCurrent()
    assertEquals(confirmed.value, content(vm).rows)
    assertEquals(confirmed.confirmedAt, content(vm).confirmedAt)
    updates.value = RepositoryResult.Error(OrderError.PermissionDenied)
    runCurrent()
    assertNull(cache.get(incomingOrdersKey(trip.id)))
    observer.cancel()
  }

  @Test
  fun coldOfflineHasNoCopyAndReadsNothing() = runTest {
    online.value = false
    val model = model()
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.OfflineUnavailable, model.uiState.value)
    assertNull(cache.get(incomingOrdersKey(trip.id)))
  }

  @Test
  fun onlyANetworkFailureShowsTheCopyAndAnyOtherFailureDropsIt() = runTest {
    val model = model()
    advanceUntilIdle()

    orders.forcedError = OrderError.NetworkError
    model.refresh()
    advanceUntilIdle()
    assertNotNull(content(model).confirmedAt)

    orders.forcedError = OrderError.PermissionDenied
    model.refresh()
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.Error(OrderError.PermissionDenied), model.uiState.value)
    assertNull(cache.get(incomingOrdersKey(trip.id)))

    orders.forcedError = OrderError.NetworkError
    model.refresh()
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.Error(OrderError.NetworkError), model.uiState.value)
  }

  @Test
  fun aConfirmedEmptyListIsKeptAsAnEmptyCopy() = runTest {
    val model = model(FakeOrderRepository({ sessionUser }, tripRepository = trips))
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.Empty, model.uiState.value)

    online.value = false
    advanceUntilIdle()
    assertEquals(emptyList<IncomingOrderRow>(), content(model).rows)
    assertNotNull(content(model).confirmedAt)
  }

  @Test
  fun anotherAccountNeverSeesOrFillsTheCopy() = runTest {
    val model = model()
    advanceUntilIdle()

    // The cache belongs to the owner's session: it is emptied for good once the account changes.
    sessionUser = "other"
    online.value = false
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.OfflineUnavailable, model.uiState.value)

    // A late list from the previous session cannot be saved, so it is not shown either.
    val late =
        object : OrderRepository by orders {
          override suspend fun getOrdersForTrip(tripId: String) =
              RepositoryResult.Success(listOf(older))
        }
    online.value = true
    val second = model(late)
    advanceUntilIdle()
    assertEquals(IncomingOrdersUiState.Error(OrderError.PermissionDenied), second.uiState.value)
  }
}
