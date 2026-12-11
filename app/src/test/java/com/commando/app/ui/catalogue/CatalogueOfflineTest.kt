package com.commando.app.ui.catalogue

// AI assistance: Claude Code (independent tests, #620).
import androidx.lifecycle.ViewModelStore
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.catalogue.ProductError
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.ui.orders.OrderDraftState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Confirmed catalogue pages stay usable offline, for their exact trip, store, category, query. */
@OptIn(ExperimentalCoroutinesApi::class)
class CatalogueOfflineTest {
  private val migrosTrip = catalogueTrip("trip-migros", "Migros EPFL")
  private val otherMigrosTrip = catalogueTrip("trip-migros-2", "Migros Renens")
  private val trips =
      FakeTripRepository("owner", initialTrips = listOf(migrosTrip, otherMigrosTrip))
  private val many = migrosProducts(1..120)
  private val products = StubProductRepository(RepositoryResult.Success(many))
  private var user: String? = "alice"
  private val cache = SessionCache { user }
  private val online = MutableStateFlow(true)
  private val store = ViewModelStore()
  private var count = 0

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    store.clear()
    Dispatchers.resetMain()
  }

  private fun viewModel(
      tripId: String = migrosTrip.id,
      cache: SessionCache? = this.cache,
  ): CatalogueViewModel =
      CatalogueViewModel(tripId, trips, products, OrderDraftState(tripId), 0, cache, online).also {
        store.put("catalogue-${++count}", it)
      }

  private fun content(vm: CatalogueViewModel) = vm.uiState.value.content

  private fun loaded(vm: CatalogueViewModel) = content(vm) as CatalogueContent.Loaded

  private fun failNetwork() {
    products.result = RepositoryResult.Error(ProductError.NetworkError)
  }

  @Test
  fun everyConfirmedPageIsKeptInOrderWithoutDuplicates() = runTest {
    val vm = viewModel()
    advanceUntilIdle()
    vm.loadMore()
    advanceUntilIdle()
    vm.loadMore()
    advanceUntilIdle()
    assertEquals(many, loaded(vm).products)
    for (error in listOf(ProductError.NetworkError, ProductError.Unknown)) {
      products.result = RepositoryResult.Error(error)
      online.value = error != ProductError.NetworkError
      val copy = loaded(viewModel().also { advanceUntilIdle() })
      assertEquals(many, copy.products)
      assertEquals(many.size, copy.products.distinctBy { it.id }.size)
      assertNotNull(copy.confirmedAt)
      assertNull(copy.loadMoreError)
      assertFalse(copy.isLoadingMore)
    }
  }

  @Test
  fun aThrownFirstPageIsAnUnknownFailureAndShowsTheCopy() = runTest {
    viewModel().also { advanceUntilIdle() }
    products.thrown = IllegalStateException("offline")
    val vm = viewModel()
    advanceUntilIdle()
    // The view model already treats a thrown read as ProductError.Unknown.
    assertEquals(many.take(50), loaded(vm).products)
    assertNotNull(loaded(vm).confirmedAt)
  }

  @Test
  fun copiesNeverMixBetweenTripsCategoriesOrQueries() = runTest {
    val categorised = many.take(3).map { it.copy(category = "Dairy") } + many.drop(3)
    products.result = RepositoryResult.Success(categorised)
    viewModel().also { advanceUntilIdle() }
    failNetwork()
    // Same chain, another trip: its own copy only.
    assertEquals(
        CatalogueContent.ProductsFailed(ProductError.NetworkError),
        content(viewModel(otherMigrosTrip.id).also { advanceUntilIdle() }),
    )
    val vm = viewModel()
    advanceUntilIdle()
    assertNotNull(loaded(vm).confirmedAt)
    vm.selectCategory("Dairy")
    advanceUntilIdle()
    assertEquals(CatalogueContent.ProductsFailed(ProductError.NetworkError), content(vm))
    vm.selectCategory(null)
    vm.onQueryChange("Product 1")
    advanceUntilIdle()
    assertEquals(CatalogueContent.ProductsFailed(ProductError.NetworkError), content(vm))
    // Confirm the category copy, then check it is not served for the unfiltered query.
    products.result = RepositoryResult.Success(categorised)
    val dairy = viewModel()
    advanceUntilIdle()
    dairy.selectCategory("Dairy")
    advanceUntilIdle()
    assertEquals(3, loaded(dairy).products.size)
    failNetwork()
    dairy.selectCategory(null)
    advanceUntilIdle()
    assertEquals(categorised.take(50), loaded(dairy).products)
    dairy.selectCategory("Dairy")
    advanceUntilIdle()
    assertEquals(categorised.take(3), loaded(dairy).products)
  }

  @Test
  fun searchCategoryAndLoadMoreAreRefusedOffline() = runTest {
    val vm = viewModel()
    advanceUntilIdle()
    val requests = products.requests.size
    online.value = false
    advanceUntilIdle()
    assertTrue(vm.uiState.value.offline)
    assertFalse(vm.uiState.value.canSearch)
    vm.onQueryChange("Product 2")
    vm.clearSearch()
    vm.selectCategory("Dairy")
    vm.loadMore()
    advanceUntilIdle()
    assertEquals("", vm.uiState.value.query)
    assertNull(vm.uiState.value.category)
    assertEquals(requests, products.requests.size)
    assertEquals(many.take(50), loaded(vm).products)
  }

  @Test
  fun aCopyIsNeverExtendedEvenOnline() = runTest {
    viewModel().also { advanceUntilIdle() }
    failNetwork()
    val vm = viewModel()
    advanceUntilIdle()
    val requests = products.requests.size
    products.result = RepositoryResult.Success(many)
    vm.loadMore()
    advanceUntilIdle()
    assertEquals(requests, products.requests.size)
    assertEquals(50, loaded(vm).products.size)
  }

  @Test
  fun permissionDeniedDropsTheCopy() = runTest {
    viewModel().also { advanceUntilIdle() }
    products.result = RepositoryResult.Error(ProductError.PermissionDenied)
    assertEquals(
        CatalogueContent.ProductsFailed(ProductError.PermissionDenied),
        content(viewModel().also { advanceUntilIdle() }),
    )
    failNetwork()
    assertEquals(
        CatalogueContent.ProductsFailed(ProductError.NetworkError),
        content(viewModel().also { advanceUntilIdle() }),
    )
  }

  @Test
  fun lateResultsOfAnOlderQueryNeverReplaceTheCurrentPages() = runTest {
    val vm = viewModel()
    advanceUntilIdle()
    products.gate = CompletableDeferred()
    val held = products.gate!!
    vm.onQueryChange("Product 11")
    advanceUntilIdle()
    products.gate = null
    vm.onQueryChange("Product 2")
    advanceUntilIdle()
    val current = loaded(vm)
    held.complete(Unit)
    advanceUntilIdle()
    assertEquals(current, loaded(vm))
    assertEquals("Product 2", loaded(vm).query)
    // The copy for the current query holds only its own results.
    failNetwork()
    val again = viewModel()
    advanceUntilIdle()
    again.onQueryChange("Product 2")
    advanceUntilIdle()
    assertEquals(current.products, loaded(again).products)
  }

  @Test
  fun aLatePageOfAnOlderQueryIsNotCachedUnderTheNewQuery() = runTest {
    val vm = viewModel()
    advanceUntilIdle()
    products.gate = CompletableDeferred()
    val held = products.gate!!
    vm.loadMore()
    runCurrent()
    products.gate = null
    vm.onQueryChange("Product 1")
    advanceUntilIdle()
    held.complete(Unit)
    advanceUntilIdle()
    val current = loaded(vm).products
    assertEquals("Product 1", loaded(vm).query)
    // The stub matches each word: no row of the unfiltered second page leaked in.
    assertTrue(current.all { it.name.contains("1") })
    assertEquals(current.size, current.distinctBy { it.id }.size)
    failNetwork()
    val again = viewModel()
    advanceUntilIdle()
    // The unfiltered copy holds the first page only: the cancelled page was never confirmed.
    assertEquals(many.take(50), loaded(again).products)
  }

  @Test
  fun retryReadsACopyAgainOnlineButNeverOfflineOrOverFreshPages() = runTest {
    viewModel().also { advanceUntilIdle() }
    failNetwork()
    val vm = viewModel()
    advanceUntilIdle()
    assertNotNull(loaded(vm).confirmedAt)
    val requests = products.requests.size
    online.value = false
    vm.retry()
    advanceUntilIdle()
    assertEquals(requests, products.requests.size)
    online.value = true
    advanceUntilIdle() // Reconnecting re-reads (still failing): the copy stays.
    val fresh = migrosProducts(1..3)
    products.result = RepositoryResult.Success(fresh)
    vm.retry()
    advanceUntilIdle()
    assertEquals(fresh, loaded(vm).products)
    assertNull(loaded(vm).confirmedAt)
    val afterFresh = products.requests.size
    vm.retry()
    advanceUntilIdle()
    assertEquals(afterFresh, products.requests.size)
  }

  @Test
  fun reconnectingReReadsEveryCopy() = runTest {
    viewModel().also { advanceUntilIdle() }
    failNetwork()
    online.value = false
    val vm = viewModel()
    advanceUntilIdle()
    assertNotNull(loaded(vm).confirmedAt)
    val fresh = migrosProducts(1..3)
    products.result = RepositoryResult.Success(fresh)
    val requests = products.requests.size
    online.value = true
    advanceUntilIdle()
    assertNull(loaded(vm).confirmedAt)
    assertEquals(fresh, loaded(vm).products)
    // The first model's fresh pages became a copy when the device went offline: both read again.
    assertEquals(requests + 2, products.requests.size)
  }

  @Test
  fun freshPagesGoingOfflineKeepTheirConfirmedTimeAndAreReReadOnReconnect() = runTest {
    val vm = viewModel()
    advanceUntilIdle()
    vm.loadMore()
    advanceUntilIdle()
    assertNull(loaded(vm).confirmedAt)
    online.value = false
    advanceUntilIdle()
    assertNotNull(loaded(vm).confirmedAt)
    assertEquals(many.take(100), loaded(vm).products)
    val fresh = migrosProducts(1..3)
    products.result = RepositoryResult.Success(fresh)
    val requests = products.requests.size
    online.value = true
    advanceUntilIdle()
    assertEquals(requests + 1, products.requests.size)
    assertEquals(fresh, loaded(vm).products)
    assertNull(loaded(vm).confirmedAt)
  }

  @Test
  fun permissionDeniedOnALaterPageDropsThePagesAndTheirCopy() = runTest {
    val vm = viewModel()
    advanceUntilIdle()
    products.pageError = ProductError.PermissionDenied
    vm.loadMore()
    advanceUntilIdle()
    assertEquals(CatalogueContent.ProductsFailed(ProductError.PermissionDenied), content(vm))
    // A later read that fails offline finds no copy of the refused pages.
    products.pageError = null
    failNetwork()
    assertEquals(
        CatalogueContent.ProductsFailed(ProductError.NetworkError),
        content(viewModel().also { advanceUntilIdle() }),
    )
  }

  @Test
  fun aCachedTripIsReadAgainOnReconnectAndDroppedIfNoLongerReadable() = runTest {
    viewModel().also { advanceUntilIdle() }
    trips.forcedError = TripError.NetworkError
    online.value = false
    val vm = viewModel()
    advanceUntilIdle()
    assertEquals(migrosTrip, vm.uiState.value.trip)
    trips.forcedError = TripError.NotFound
    online.value = true
    advanceUntilIdle()
    assertNull(vm.uiState.value.trip)
    assertEquals(CatalogueContent.TripFailed(TripError.NotFound), content(vm))
  }

  @Test
  fun anInvalidatedCachedTripLeavesTheFavouritesTabForTheTripError() = runTest {
    viewModel().also { advanceUntilIdle() }
    trips.forcedError = TripError.NetworkError
    online.value = false
    val vm = viewModel()
    advanceUntilIdle()
    vm.selectTab(CatalogueTab.FAVOURITES)
    assertEquals(CatalogueTab.FAVOURITES, vm.uiState.value.tab)
    trips.forcedError = TripError.PermissionDenied
    online.value = true
    advanceUntilIdle()
    assertEquals(CatalogueTab.CATALOGUE, vm.uiState.value.tab)
    assertEquals(CatalogueContent.TripFailed(TripError.PermissionDenied), content(vm))
  }

  @Test
  fun aCachedTripStaysWhileTheReconnectReadStillFails() = runTest {
    viewModel().also { advanceUntilIdle() }
    trips.forcedError = TripError.NetworkError
    online.value = false
    val vm = viewModel()
    advanceUntilIdle()
    online.value = true
    advanceUntilIdle()
    assertEquals(migrosTrip, vm.uiState.value.trip)
    assertEquals(many.take(50), loaded(vm).products)
  }

  @Test
  fun withoutACacheNothingIsMarkedOrKeptAndATripFailureIsShown() = runTest {
    val vm = viewModel(cache = null)
    advanceUntilIdle()
    online.value = false
    advanceUntilIdle()
    assertNull(loaded(vm).confirmedAt)
    online.value = true
    advanceUntilIdle()
    products.pageError = ProductError.PermissionDenied
    vm.loadMore()
    advanceUntilIdle()
    assertEquals(CatalogueContent.ProductsFailed(ProductError.PermissionDenied), content(vm))
    trips.forcedError = TripError.NetworkError
    assertEquals(
        CatalogueContent.TripFailed(TripError.NetworkError),
        content(viewModel(cache = null).also { advanceUntilIdle() }),
    )
  }

  @Test
  fun retryAndLoadMoreWaitForTheSearchInFlight() = runTest {
    val vm = viewModel()
    advanceUntilIdle()
    products.gate = CompletableDeferred()
    val held = products.gate!!
    vm.onQueryChange("Product 1")
    advanceUntilIdle()
    val requests = products.requests.size
    vm.retry()
    vm.loadMore()
    advanceUntilIdle()
    assertEquals(requests, products.requests.size)
    products.gate = null
    held.complete(Unit)
    advanceUntilIdle()
    assertEquals("Product 1", loaded(vm).query)
  }

  @Test
  fun offlineWithoutPagesRetryStillReadsAndAClosedCacheMarksNothing() = runTest {
    failNetwork()
    online.value = false
    val vm = viewModel()
    advanceUntilIdle()
    val requests = products.requests.size
    vm.retry()
    advanceUntilIdle()
    assertEquals(requests + 1, products.requests.size)
    products.result = RepositoryResult.Success(many)
    online.value = true
    val fresh = viewModel()
    advanceUntilIdle()
    user = "bob" // The session cache is closed for good: no confirmation time to show.
    online.value = false
    advanceUntilIdle()
    assertNull(loaded(fresh).confirmedAt)
  }

  @Test
  fun aCancelledFirstPageReadShowsNoError() = runTest {
    products.thrown = CancellationException("cancelled")
    val vm = viewModel()
    advanceUntilIdle()
    assertEquals(CatalogueContent.Loading, content(vm))
  }

  @Test
  fun aCachedTripIsReplacedByTheConfirmedTripOnReconnect() = runTest {
    viewModel().also { advanceUntilIdle() }
    trips.forcedError = TripError.Unknown
    online.value = false
    var reads = 0
    val counted =
        object : TripRepository by trips {
          override suspend fun getTripById(tripId: String) =
              trips.getTripById(tripId).also { reads++ }
        }
    val vm =
        CatalogueViewModel(
                migrosTrip.id,
                counted,
                products,
                OrderDraftState(migrosTrip.id),
                0,
                cache,
                online,
            )
            .also { store.put("counted", it) }
    advanceUntilIdle()
    assertEquals(1, reads)
    trips.forcedError = null
    online.value = true
    advanceUntilIdle()
    assertEquals(2, reads)
    assertEquals(migrosTrip, vm.uiState.value.trip)
    // Confirmed now: a later reconnect re-reads the pages but not the trip.
    online.value = false
    advanceUntilIdle()
    online.value = true
    advanceUntilIdle()
    assertEquals(2, reads)
  }

  @Test
  fun aClosedSessionCacheGivesNoCopy() = runTest {
    viewModel().also { advanceUntilIdle() }
    user = "bob" // Account change closes the session cache for good.
    failNetwork()
    assertEquals(
        CatalogueContent.ProductsFailed(ProductError.NetworkError),
        content(viewModel().also { advanceUntilIdle() }),
    )
    user = "alice"
    assertEquals(
        CatalogueContent.ProductsFailed(ProductError.NetworkError),
        content(viewModel().also { advanceUntilIdle() }),
    )
    assertTrue(cache.isEmpty())
  }

  @Test
  fun noCacheMeansNoCopy() = runTest {
    viewModel(cache = null).also { advanceUntilIdle() }
    failNetwork()
    assertEquals(
        CatalogueContent.ProductsFailed(ProductError.NetworkError),
        content(viewModel(cache = null).also { advanceUntilIdle() }),
    )
  }

  @Test
  fun tripReadFallsBackToItsCopyOnlyOnTransientFailures() = runTest {
    viewModel().also { advanceUntilIdle() }
    for (transient in listOf(TripError.NetworkError, TripError.Unknown)) {
      trips.forcedError = transient
      val vm = viewModel()
      advanceUntilIdle()
      assertEquals(migrosTrip, vm.uiState.value.trip)
      assertEquals(many.take(50), loaded(vm).products)
    }
    trips.forcedError = TripError.PermissionDenied
    assertEquals(
        CatalogueContent.TripFailed(TripError.PermissionDenied),
        content(viewModel().also { advanceUntilIdle() }),
    )
    trips.forcedError = TripError.NetworkError
    assertEquals(
        CatalogueContent.TripFailed(TripError.NetworkError),
        content(viewModel().also { advanceUntilIdle() }),
    )
  }

  @Test
  fun aDeletedTripDropsItsCopy() = runTest {
    viewModel().also { advanceUntilIdle() }
    trips.forcedError = TripError.NotFound
    assertEquals(
        CatalogueContent.TripFailed(TripError.NotFound),
        content(viewModel().also { advanceUntilIdle() }),
    )
    trips.forcedError = TripError.Unknown
    assertEquals(
        CatalogueContent.TripFailed(TripError.Unknown),
        content(viewModel().also { advanceUntilIdle() }),
    )
  }
}
