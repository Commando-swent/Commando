package com.commando.app.ui.catalogue

// AI assistance: Claude Code (#592).
import com.commando.app.data.repository.catalogue.ProductError
import com.commando.app.data.repository.catalogue.ProductRepository
import com.commando.app.data.repository.catalogue.ProductResult
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.FavouriteProducts
import com.commando.app.model.Product
import com.commando.app.ui.orders.OrderDraftState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogueMultiStoreTest {
  private val trip =
      catalogueTrip("trip-multi", "Migros EPFL").copy(storeIds = listOf("migros", "coop"))
  private val milk = Product("migros:1", "migros", "Oat drink", 220)
  private val coopMilk = Product("coop:1", "coop", "Oat drink", 210)
  private val products = StubProductRepository(RepositoryResult.Success(listOf(milk, coopMilk)))
  private val draft = OrderDraftState(trip.id)

  @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

  @After fun tearDown() = Dispatchers.resetMain()

  private fun viewModel(repository: ProductRepository = products) =
      CatalogueViewModel(
          trip.id,
          FakeTripRepository("owner", initialTrips = listOf(trip)),
          repository,
          draft,
          0,
      )

  private fun shown(vm: CatalogueViewModel) =
      (vm.uiState.value.content as CatalogueContent.Loaded).products

  @Test
  fun switchingStoresScopesEveryReadAndKeepsTheBasketAcrossStores() = runTest {
    val vm = viewModel()
    advanceUntilIdle()
    assertEquals(listOf("migros", "coop"), vm.uiState.value.storeIds)
    assertEquals(listOf(milk), shown(vm))
    vm.add(milk.id)
    vm.selectCategory("Dairy")
    vm.selectStore("coop")
    advanceUntilIdle()
    assertEquals(listOf(coopMilk), shown(vm))
    assertNull(vm.uiState.value.category)
    assertEquals("coop", products.requests.last().storeId)
    assertEquals(listOf("migros", "coop"), products.categoryRequests)
    assertEquals(listOf("migros", "coop"), products.favouriteRequests)
    vm.add(coopMilk.id)
    vm.selectStore("migros")
    advanceUntilIdle()
    assertEquals(listOf(milk), shown(vm))
    // Product IDs carry their chain, so the two oat drinks never collide in the basket.
    assertEquals(listOf("migros:1", "coop:1"), draft.draft.value.items.map { it.productId })
    assertEquals(listOf("migros:1", "coop:1"), vm.uiState.value.items.map { it.productId })
  }

  @Test
  fun storesOutsideTheTripAndTheCurrentStoreAreIgnored() = runTest {
    val vm = viewModel()
    vm.selectStore("coop") // The trip is not loaded yet.
    advanceUntilIdle()
    val requests = products.requests.size
    vm.selectStore("denner")
    vm.selectStore("migros")
    advanceUntilIdle()
    assertEquals("migros", vm.uiState.value.storeId)
    assertEquals(requests, products.requests.size)
  }

  @Test
  fun aSlowReplyForThePreviousStoreIsNeverShown() = runTest {
    products.gate = CompletableDeferred()
    val vm = viewModel()
    runCurrent()
    vm.selectStore("coop")
    runCurrent()
    assertTrue(vm.uiState.value.content is CatalogueContent.Loading)
    products.gate!!.complete(Unit)
    advanceUntilIdle()
    assertEquals(listOf("migros", "coop"), products.requests.map { it.storeId })
    assertEquals(listOf(coopMilk), shown(vm))
  }

  @Test
  fun aFailedFavouriteWriteForThePreviousStoreDoesNotEditTheNewStoreFavourites() = runTest {
    val write = CompletableDeferred<Unit>()
    val repository =
        object : ProductRepository by products {
          override suspend fun setFavourite(
              storeId: String,
              productId: String,
              favourite: Boolean,
          ): ProductResult<Unit> {
            write.await()
            return RepositoryResult.Error(ProductError.Unknown)
          }
        }
    products.favourites = RepositoryResult.Success(FavouriteProducts(listOf(milk), emptyList()))
    val vm = viewModel(repository)
    advanceUntilIdle()
    vm.toggleFavourite(milk.id)
    vm.selectStore("coop")
    advanceUntilIdle()
    write.complete(Unit)
    advanceUntilIdle()
    val favourites = vm.uiState.value.favourites as FavouritesContent.Loaded
    assertTrue(favourites.products.isEmpty())
    assertEquals(FavouriteNotice.Failed(milk.id), vm.uiState.value.favouriteNotice)
  }

  @Test
  fun switchingStoresEndsThePreviousStoreUndo() = runTest {
    products.favourites = RepositoryResult.Success(FavouriteProducts(listOf(milk), emptyList()))
    val vm = viewModel()
    advanceUntilIdle()
    vm.toggleFavourite(milk.id)
    advanceUntilIdle()
    val removed = FavouriteNotice.Removed(milk.id)
    assertEquals(removed, vm.uiState.value.favouriteNotice)
    vm.selectStore("coop")
    vm.undoFavourite(removed)
    advanceUntilIdle()
    assertNull(vm.uiState.value.favouriteNotice)
    assertEquals(1, products.favouriteChanges.size)
  }
}
