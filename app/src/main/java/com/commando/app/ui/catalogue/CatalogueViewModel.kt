package com.commando.app.ui.catalogue

// AI assistance: Claude Code (offline session copy of loaded pages, #620).
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.catalogue.MAX_PRODUCT_QUERY_LIMIT
import com.commando.app.data.repository.catalogue.MAX_SEARCH_QUERY_LENGTH
import com.commando.app.data.repository.catalogue.ProductError
import com.commando.app.data.repository.catalogue.ProductRepository
import com.commando.app.data.repository.catalogue.ProductResult
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.MAX_ORDER_ITEM_SIZE_TEXT_LENGTH
import com.commando.app.model.MAX_ORDER_PRODUCTS
import com.commando.app.model.OrderDraft
import com.commando.app.model.OrderItem
import com.commando.app.model.Product
import com.commando.app.model.ProductPage
import com.commando.app.model.Trip
import com.commando.app.ui.common.runUiOperation
import com.commando.app.ui.orders.OrderDraftState
import com.commando.app.ui.trips.tripDetailsKey
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface CatalogueContent {
  data object Loading : CatalogueContent

  /**
   * Loaded pages of the trip's chain for [query], the trimmed search these results answer. An empty
   * list for a blank [query] is a real, empty catalogue. [nextCursor] is null once every page is
   * loaded; a [loadMoreError] keeps it so the failed page can be retried.
   */
  data class Loaded(
      val products: List<Product>,
      val query: String = "",
      val nextCursor: String? = null,
      val isLoadingMore: Boolean = false,
      val loadMoreError: ProductError? = null,
      /** Exact stored [Product.category] these results are limited to; null for every category. */
      val category: String? = null,
      /** Set when these pages are the session copy confirmed then, shown because a read failed. */
      val confirmedAt: Instant? = null,
  ) : CatalogueContent {
    val canLoadMore: Boolean
      get() = nextCursor != null && !isLoadingMore
  }

  /**
   * [query] has no word the index can search, such as a single letter, or is too long: a hint, not
   * "no match".
   */
  data class UnsearchableQuery(val query: String) : CatalogueContent {
    val isTooLong: Boolean
      get() = query.length > MAX_SEARCH_QUERY_LENGTH
  }

  data class UnsupportedStore(val storeName: String) : CatalogueContent

  data class TripFailed(val error: TripError) : CatalogueContent

  data class ProductsFailed(val error: ProductError) : CatalogueContent
}

enum class CatalogueTab {
  CATALOGUE,
  FAVOURITES,
}

sealed interface FavouritesContent {
  data object Loading : FavouritesContent

  /** The trip's store does not have a supported catalogue. */
  data object Unsupported : FavouritesContent

  data class Loaded(
      val products: List<Product>,
      val unavailableProductIds: List<String> = emptyList(),
  ) : FavouritesContent {
    val count: Int
      get() = products.size + unavailableProductIds.size

    fun contains(productId: String): Boolean =
        products.any { it.id == productId } || productId in unavailableProductIds
  }

  data class Failed(val error: ProductError) : FavouritesContent
}

/** One-shot feedback after a favourite change. Only a successful removal can be undone. */
sealed interface FavouriteNotice {
  val productId: String

  data class Added(override val productId: String) : FavouriteNotice

  data class Removed(override val productId: String) : FavouriteNotice

  data class Failed(override val productId: String) : FavouriteNotice
}

data class CatalogueUiState(
    val trip: Trip? = null,
    val content: CatalogueContent = CatalogueContent.Loading,
    val query: String = "",
    /** Mirror of the shared draft's items; the draft stays the single source of truth. */
    val items: List<OrderItem> = emptyList(),
    /** Stored category values of the trip's chain, as `getCategories` returns them. */
    val categories: List<String> = emptyList(),
    /** Exact stored value the catalogue is filtered on; null shows every category. */
    val category: String? = null,
    val tab: CatalogueTab = CatalogueTab.CATALOGUE,
    val favourites: FavouritesContent = FavouritesContent.Loading,
    /** Searching and loading more are refused offline; loaded pages and the basket stay. */
    val offline: Boolean = false,
    /**
     * A new order on this trip may already be sent: the basket is locked until Review settles it.
     */
    val pendingOrder: Boolean = false,
    /** Product IDs whose optimistic favourite change is still being saved. */
    val pendingFavourites: Set<String> = emptySet(),
    /** Feedback still to show, in order: the latest failure and add, and each pending Undo. */
    val favouriteNotices: List<FavouriteNotice> = emptyList(),
    /** Chain whose catalogue is shown; null means the trip's first store. */
    val selectedStoreId: String? = null,
) {
  /** The notice the snackbar shows now; the next one waits until it is dismissed. */
  val favouriteNotice: FavouriteNotice?
    get() = favouriteNotices.firstOrNull()

  val products: List<Product>
    get() = (content as? CatalogueContent.Loaded)?.products.orEmpty()

  /** Every chain the trip visits, the named store's first; one for a legacy trip. */
  val storeIds: List<String>
    get() = trip?.storeIds.orEmpty()

  val storeId: String?
    get() = selectedStoreId ?: storeIds.firstOrNull()

  val showsFavourites: Boolean
    get() = storeId != null && favourites !is FavouritesContent.Unsupported

  fun isFavourite(productId: String): Boolean =
      (favourites as? FavouritesContent.Loaded)?.contains(productId) == true

  /** Searching needs the trip's chain; it stays possible after a failed search. */
  val canSearch: Boolean
    get() = trip != null && !offline && content !is CatalogueContent.UnsupportedStore

  val selectedCount: Long
    get() = items.sumOf { it.quantity.toLong() }

  /** Null when the total does not fit in an Int, matching the Review Order checks. */
  val estimatedCents: Int?
    get() = runCatching {
      items.fold(0) { sum, item ->
        Math.addExact(sum, Math.multiplyExact(item.unitPriceCents, item.quantity))
      }
    }
        .getOrNull()

  val hasTooManyProducts: Boolean
    get() = items.size > MAX_ORDER_PRODUCTS

  val canContinue: Boolean
    get() =
        trip != null &&
            (pendingOrder || (items.isNotEmpty() && !hasTooManyProducts && estimatedCents != null))

  fun quantityOf(productId: String): Int = items.find { it.productId == productId }?.quantity ?: 0
}

internal const val SEARCH_DEBOUNCE_MILLIS = 300L

/**
 * Searches the selected trip's chain catalogue page by page and edits the shared [OrderDraftState].
 * Pass the same draft instance to Review Order; this screen never clears it.
 */
class CatalogueViewModel(
    private val tripId: String,
    private val tripRepository: TripRepository,
    private val productRepository: ProductRepository,
    private val draft: OrderDraftState,
    private val searchDebounceMillis: Long = SEARCH_DEBOUNCE_MILLIS,
    private val cache: SessionCache? = null,
    private val online: StateFlow<Boolean> = MutableStateFlow(true),
    private val pendingIntent: Flow<Boolean> = flowOf(false),
) : ViewModel() {
  private val mutableState: MutableStateFlow<CatalogueUiState>
  val uiState: StateFlow<CatalogueUiState>
  private var searchJob: Job? = null
  private var pageJob: Job? = null
  private var categoriesJob: Job? = null
  private var favouritesJob: Job? = null
  private var categoriesFailed = false
  /** The trip shown is the session copy, read because the trip read failed: re-read it online. */
  private var tripFromCache = false
  private val removedFavourites = mutableMapOf<String, FavouriteEntry>()

  init {
    require(tripId.isNotBlank())
    // Reopening the same trip keeps its selection; another trip starts an empty draft.
    draft.startTrip(tripId)
    mutableState =
        MutableStateFlow(
            CatalogueUiState(items = itemsOf(draft.draft.value), offline = !online.value)
        )
    uiState = mutableState.asStateFlow()
    viewModelScope.launch {
      pendingIntent.collect { pending -> mutableState.update { it.copy(pendingOrder = pending) } }
    }
    viewModelScope.launch {
      online.collect { up ->
        mutableState.update { it.copy(offline = !up) }
        val loaded = mutableState.value.content as? CatalogueContent.Loaded
        // Offline, the pages shown are marked with the time the server last confirmed them.
        if (!up && loaded != null && loaded.confirmedAt == null) markAsCopy(loaded)
        // Back online, a session copy is read again; a read never writes anything.
        val copy = (mutableState.value.content as? CatalogueContent.Loaded)?.confirmedAt != null
        if (up && (copy || tripFromCache)) search(debounce = false)
      }
    }
    viewModelScope.launch {
      draft.draft.collect { current -> mutableState.update { it.copy(items = itemsOf(current)) } }
    }
    search(debounce = false)
  }

  /** Each change restarts a debounced search; results of an older query are never shown. */
  fun onQueryChange(query: String) {
    if (!online.value) return
    val previous = mutableState.value.query
    mutableState.update { it.copy(query = query) }
    if (query.trim() != previous.trim()) search(debounce = true)
  }

  fun clearSearch() = onQueryChange("")

  /** Filters on one stored [category] value, or none for null, from the first page. */
  fun selectCategory(category: String?) {
    if (category == mutableState.value.category || !online.value) return
    mutableState.update { it.copy(category = category) }
    search(debounce = false)
  }

  /**
   * Shows [storeId]'s catalogue from its first page. Products already selected from any store stay
   * in the draft; replies still in flight for the previous store are cancelled and never shown.
   */
  fun selectStore(storeId: String) {
    val state = mutableState.value
    if (storeId == state.storeId || storeId !in state.storeIds) return
    categoriesJob?.cancel()
    favouritesJob?.cancel()
    // Undo would restore a removal into the new store's favourites, so it ends with the old store.
    mutableState.update {
      it.copy(
          selectedStoreId = storeId,
          category = null,
          categories = emptyList(),
          favouriteNotices = it.favouriteNotices.filterNot { n -> n is FavouriteNotice.Removed },
      )
    }
    loadCategories(storeId)
    loadFavourites(storeId)
    search(debounce = false)
  }

  fun selectTab(tab: CatalogueTab) {
    if (tab == CatalogueTab.FAVOURITES && !mutableState.value.showsFavourites) return
    mutableState.update { it.copy(tab = tab) }
  }

  /** Retries a failed favourite load without issuing duplicate reads. */
  fun retryFavourites() {
    val state = mutableState.value
    if (state.favourites !is FavouritesContent.Failed || favouritesJob?.isActive == true) return
    state.storeId?.let(::loadFavourites)
  }

  /** Optimistically toggles one product; repeated taps wait for the current write to finish. */
  fun toggleFavourite(productId: String) {
    val state = mutableState.value
    val favourites = state.favourites as? FavouritesContent.Loaded ?: return
    if (productId in state.pendingFavourites) return
    val entry =
        favourites.products.find { it.id == productId }?.let(::FavouriteEntry)
            ?: if (productId in favourites.unavailableProductIds) FavouriteEntry(null)
            else state.products.find { it.id == productId }?.let(::FavouriteEntry) ?: return
    changeFavourite(productId, favourite = !favourites.contains(productId), entry)
  }

  /**
   * Restores the removal represented by [notice], if it is still the current feedback. The notice
   * is consumed either way; a write already in flight for the product is never duplicated.
   */
  fun undoFavourite(notice: FavouriteNotice) {
    val state = mutableState.value
    if (notice !is FavouriteNotice.Removed || state.favouriteNotice != notice) return
    dismissFavouriteNotice(notice)
    if (notice.productId in state.pendingFavourites) return
    val entry = removedFavourites[notice.productId] ?: return
    changeFavourite(notice.productId, favourite = true, entry, reportSuccess = false)
  }

  /** Drops [notice] once shown, so the next pending notice, if any, is shown. */
  fun dismissFavouriteNotice(notice: FavouriteNotice) {
    mutableState.update { it.copy(favouriteNotices = it.favouriteNotices - notice) }
  }

  /**
   * Repeats a failed first page, or reads a session copy again online; ignored while a search is
   * running or once confirmed products are loaded, so it never drops them. A failed later page is
   * retried through [loadMore].
   */
  fun retry() {
    val loaded = mutableState.value.content as? CatalogueContent.Loaded
    // A session copy can be read again online; confirmed pages are never dropped.
    if (searchJob?.isActive == true || (loaded != null && loaded.confirmedAt == null)) return
    if (!online.value && loaded != null) return
    search(debounce = false)
  }

  /** Appends the next page, or retries the page that failed; one request at a time. */
  fun loadMore() {
    val loaded = mutableState.value.content as? CatalogueContent.Loaded ?: return
    val cursor = loaded.nextCursor
    val storeId = mutableState.value.storeId
    // A pending search will replace these results; never extend them with another page.
    if (searchJob?.isActive == true || !online.value || loaded.confirmedAt != null) return
    if (!loaded.canLoadMore || cursor == null || storeId == null) return
    setLoaded { it.copy(isLoadingMore = true, loadMoreError = null) }
    pageJob = viewModelScope.launch {
      val result =
          runUiOperation(onFailure = { _ -> RepositoryResult.Error(ProductError.Unknown) }) {
            productRepository.searchProducts(
                storeId,
                loaded.query,
                cursor,
                MAX_PRODUCT_QUERY_LIMIT,
                loaded.category,
            )
          }
      // A new search cancels this job; never append a page to another query's results.
      ensureActive()
      applyPage(storeId, loaded, result)
    }
  }

  private fun applyPage(
      storeId: String,
      loaded: CatalogueContent.Loaded,
      result: ProductResult<ProductPage>,
  ) {
    // No longer readable: neither these pages nor their session copy may stay (same as page 1).
    if (result is RepositoryResult.Error && result.error == ProductError.PermissionDenied) {
      cache?.remove(pagesKey(storeId, loaded.query, loaded.category))
      mutableState.update { it.copy(content = CatalogueContent.ProductsFailed(result.error)) }
      return
    }
    setLoaded { current ->
      when (result) {
        is RepositoryResult.Success -> {
          val known = current.products.mapTo(HashSet()) { it.id }
          val page = result.data.products.filter { it.belongsTo(storeId) && it.id !in known }
          current.copy(
              products = current.products + page,
              nextCursor = result.data.nextCursor,
              isLoadingMore = false,
          )
        }
        is RepositoryResult.Error ->
            current.copy(isLoadingMore = false, loadMoreError = result.error)
      }
    }
    // Outside the state update, which may run more than once.
    val pages = mutableState.value.content as? CatalogueContent.Loaded
    if (result is RepositoryResult.Success && pages != null) confirm(storeId, pages)
  }

  fun add(productId: String) {
    if (!ownsDraft()) return
    if (quantityInDraft(productId) > 0) return increment(productId)
    val state = mutableState.value
    // Add from the list the row was drawn from, so the draft keeps the price that was shown.
    val shown =
        if (state.tab == CatalogueTab.FAVOURITES)
            (state.favourites as? FavouritesContent.Loaded)?.products.orEmpty()
        else state.products
    val product = shown.find { it.id == productId } ?: return
    draft.addItem(
        OrderItem(
            product.id,
            product.name,
            product.priceCents,
            quantity = 1,
            sizeText =
                product.sizeText?.takeIf {
                  it.isNotBlank() && it.length <= MAX_ORDER_ITEM_SIZE_TEXT_LENGTH
                },
        )
    )
  }

  fun increment(productId: String) {
    val quantity = quantityInDraft(productId)
    if (!ownsDraft() || quantity == 0 || quantity == Int.MAX_VALUE) return
    draft.updateQuantity(productId, quantity + 1)
  }

  /** Decreasing from one removes the product from the draft. */
  fun decrement(productId: String) {
    val quantity = quantityInDraft(productId)
    if (!ownsDraft() || quantity == 0) return
    draft.updateQuantity(productId, quantity - 1)
  }

  private fun search(debounce: Boolean) {
    searchJob?.cancel()
    pageJob?.cancel()
    setLoaded { it.copy(isLoadingMore = false) }
    val query = mutableState.value.query.trim()
    val category = mutableState.value.category
    if (!debounce) mutableState.update { it.copy(content = CatalogueContent.Loading) }
    searchJob = viewModelScope.launch {
      // While typing, the current results stay until the search is actually sent.
      if (debounce) {
        delay(searchDebounceMillis)
        mutableState.update { it.copy(content = CatalogueContent.Loading) }
      }
      val content =
          runUiOperation(
              onFailure = { _ -> CatalogueContent.ProductsFailed(ProductError.Unknown) }
          ) {
            loadFirstPage(query, category)
          }
      // The query changed while this request ran: its results are stale.
      ensureActive()
      mutableState.update { it.copy(content = content) }
      // The store is reachable again: read categories that failed beside an earlier request.
      val storeId = mutableState.value.storeId
      if (content is CatalogueContent.Loaded && categoriesFailed && storeId != null) {
        loadCategories(storeId)
      }
    }
  }

  private suspend fun loadFirstPage(query: String, category: String?): CatalogueContent {
    val trip =
        mutableState.value.trip?.takeUnless { tripFromCache }
            ?: when (val result = tripRepository.getTripById(tripId)) {
              is RepositoryResult.Success ->
                  result.data.also {
                    cache?.put(tripDetailsKey(tripId), it)
                    onTripLoaded(it, fromCache = false)
                  }
              is RepositoryResult.Error -> {
                // Same rule as Trip Details: only a transient failure may show the session copy.
                if (!result.error.isTransient()) {
                  cache?.remove(tripDetailsKey(tripId))
                  tripFromCache = false
                  // The trip error is shown on the Catalogue tab only.
                  mutableState.update { it.copy(trip = null, tab = CatalogueTab.CATALOGUE) }
                }
                // A trip still shown here is the cached one: a confirmed trip is never re-read.
                mutableState.value.trip
                    ?: cache?.get(tripDetailsKey(tripId))?.value?.also {
                      onTripLoaded(it, fromCache = true)
                    }
                    ?: return CatalogueContent.TripFailed(result.error)
              }
            }
    val storeId =
        mutableState.value.storeId ?: return CatalogueContent.UnsupportedStore(trip.store.name)
    val result =
        try {
          productRepository.searchProducts(
              storeId,
              query,
              cursor = null,
              MAX_PRODUCT_QUERY_LIMIT,
              category,
          )
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          // A thrown read is an unknown failure too, so it may show the session copy.
          RepositoryResult.Error(ProductError.Unknown)
        }
    return when (result) {
      // Never show, or let the requester select, a product from another chain.
      is RepositoryResult.Success ->
          CatalogueContent.Loaded(
                  result.data.products.filter { it.belongsTo(storeId) }.distinctBy { it.id },
                  query,
                  result.data.nextCursor,
                  category = category,
              )
              .also { confirm(storeId, it) }
      is RepositoryResult.Error ->
          when (result.error) {
            // No longer readable: the session copy must not be shown either.
            ProductError.PermissionDenied -> {
              cache?.remove(pagesKey(storeId, query, category))
              CatalogueContent.ProductsFailed(result.error)
            }
            ProductError.NetworkError,
            ProductError.Unknown ->
                cache?.get(pagesKey(storeId, query, category))?.let {
                  it.value.copy(confirmedAt = it.confirmedAt)
                } ?: CatalogueContent.ProductsFailed(result.error)
            ProductError.InvalidStore -> CatalogueContent.UnsupportedStore(trip.store.name)
            // Too short or too long to search, such as "a": checked before any Firestore read.
            ProductError.InvalidQuery -> CatalogueContent.UnsearchableQuery(query)
            else -> CatalogueContent.ProductsFailed(result.error)
          }
    }
  }

  /** Loads category and favourite metadata once beside the first page for a supported trip. */
  private fun onTripLoaded(trip: Trip, fromCache: Boolean) {
    tripFromCache = fromCache
    val storeId = trip.storeIds.firstOrNull()
    draft.recoverForTrip(trip.id, trip.storeIds)
    mutableState.update {
      it.copy(
          trip = trip,
          favourites =
              if (storeId == null) FavouritesContent.Unsupported else FavouritesContent.Loading,
      )
    }
    if (storeId == null) return
    loadCategories(storeId)
    loadFavourites(storeId)
  }

  /** Without categories there are no chips; a failed read is retried after a later search loads. */
  private fun loadCategories(storeId: String) {
    if (categoriesJob?.isActive == true) return
    categoriesFailed = false
    categoriesJob = viewModelScope.launch {
      val categories =
          runUiOperation(onFailure = { _ -> null }) {
            (productRepository.getCategories(storeId) as? RepositoryResult.Success)?.data
          }
      // A store switch cancels this read; its categories belong to the previous store.
      ensureActive()
      categoriesFailed = categories == null
      mutableState.update { it.copy(categories = categories.orEmpty().distinct()) }
    }
  }

  private fun loadFavourites(storeId: String) {
    if (favouritesJob?.isActive == true) return
    mutableState.update { it.copy(favourites = FavouritesContent.Loading) }
    favouritesJob = viewModelScope.launch {
      val result =
          runUiOperation(onFailure = { _ -> RepositoryResult.Error(ProductError.Unknown) }) {
            productRepository.getFavouriteProducts(storeId)
          }
      ensureActive()
      val content =
          when (result) {
            is RepositoryResult.Success ->
                FavouritesContent.Loaded(
                    result.data.products.filter { it.belongsTo(storeId) }.distinctBy { it.id },
                    result.data.unavailableProductIds
                        .filter { it.startsWith("$storeId:") }
                        .distinct(),
                )
            is RepositoryResult.Error ->
                if (result.error == ProductError.InvalidStore) FavouritesContent.Unsupported
                else FavouritesContent.Failed(result.error)
          }
      mutableState.update {
        it.copy(
            favourites = content,
            tab = if (content is FavouritesContent.Unsupported) CatalogueTab.CATALOGUE else it.tab,
        )
      }
    }
  }

  private fun changeFavourite(
      productId: String,
      favourite: Boolean,
      entry: FavouriteEntry,
      reportSuccess: Boolean = true,
  ) {
    val storeId = mutableState.value.storeId ?: return
    mutableState.update {
      it.copy(
          favourites = it.favourites.withFavourite(productId, favourite, entry),
          pendingFavourites = it.pendingFavourites + productId,
      )
    }
    viewModelScope.launch {
      val result =
          runUiOperation(onFailure = { _ -> RepositoryResult.Error(ProductError.Unknown) }) {
            productRepository.setFavourite(storeId, productId, favourite)
          }
      ensureActive()
      finishFavouriteChange(
          productId,
          favourite,
          entry,
          result is RepositoryResult.Success,
          reportSuccess,
          storeId,
      )
    }
  }

  /** Keeps a saved change, or rolls a failed one back, and reports the outcome. */
  private fun finishFavouriteChange(
      productId: String,
      favourite: Boolean,
      entry: FavouriteEntry,
      saved: Boolean,
      reportSuccess: Boolean,
      storeId: String,
  ) {
    if (saved && favourite) removedFavourites.remove(productId)
    if (saved && !favourite) removedFavourites[productId] = entry
    mutableState.update {
      it.copy(
          // After a store switch, never roll back into another store's favourites.
          favourites =
              if (saved || it.storeId != storeId) it.favourites
              else it.favourites.withFavourite(productId, !favourite, entry),
          pendingFavourites = it.pendingFavourites - productId,
          favouriteNotices =
              when {
                !saved -> it.favouriteNotices.queue(FavouriteNotice.Failed(productId))
                !reportSuccess -> it.favouriteNotices
                favourite -> it.favouriteNotices.queue(FavouriteNotice.Added(productId))
                else -> it.favouriteNotices.queue(FavouriteNotice.Removed(productId))
              },
      )
    }
  }

  /**
   * A newer failure or add confirmation replaces the older one of its type in place; any other
   * notice waits behind the queue. Each removal keeps its Undo until shown, unless a newer saved
   * change to that product makes it stale.
   */
  private fun List<FavouriteNotice>.queue(notice: FavouriteNotice): List<FavouriteNotice> {
    val current =
        if (notice is FavouriteNotice.Failed) this
        else filterNot { it !is FavouriteNotice.Failed && it.productId == notice.productId }
    val index =
        if (notice is FavouriteNotice.Removed) -1
        else current.indexOfFirst { it::class == notice::class }
    return if (index < 0) current + notice else current.toMutableList().apply { set(index, notice) }
  }

  private fun FavouritesContent.withFavourite(
      productId: String,
      favourite: Boolean,
      entry: FavouriteEntry,
  ): FavouritesContent {
    val loaded = this as? FavouritesContent.Loaded ?: return this
    if (!favourite) {
      return loaded.copy(
          products = loaded.products.filterNot { it.id == productId },
          unavailableProductIds = loaded.unavailableProductIds - productId,
      )
    }
    if (loaded.contains(productId)) return loaded
    val product = entry.product
    return if (product != null)
        loaded.copy(products = (loaded.products + product).sortedBy { it.id })
    else loaded.copy(unavailableProductIds = (loaded.unavailableProductIds + productId).sorted())
  }

  private fun setLoaded(edit: (CatalogueContent.Loaded) -> CatalogueContent.Loaded) {
    mutableState.update { state ->
      (state.content as? CatalogueContent.Loaded)?.let { state.copy(content = edit(it)) } ?: state
    }
  }

  /** Keeps the confirmed pages for this trip, store, category and query for the session. */
  private fun confirm(storeId: String, pages: CatalogueContent.Loaded) {
    cache?.put(pagesKey(storeId, pages.query, pages.category), pages)
  }

  /** Marks fresh pages as the session copy, with the time the cache confirmed them. */
  private fun markAsCopy(loaded: CatalogueContent.Loaded) {
    val storeId = mutableState.value.storeId ?: return
    val confirmedAt = cache?.get(pagesKey(storeId, loaded.query, loaded.category))?.confirmedAt
    if (confirmedAt != null) setLoaded { it.copy(confirmedAt = confirmedAt) }
  }

  private fun pagesKey(storeId: String, query: String, category: String?) =
      // Length prefixes keep two different (category, query) pairs from sharing one key.
      SessionCache.key<CatalogueContent.Loaded>(
          listOf(tripId, storeId, category ?: "\u0000", query).joinToString("") {
            "${it.length}:$it"
          }
      )

  private fun TripError.isTransient() = this == TripError.NetworkError || this == TripError.Unknown

  private fun Product.belongsTo(storeId: String) =
      this.storeId == storeId && id.isNotBlank() && name.isNotBlank() && priceCents >= 0

  private fun itemsOf(current: OrderDraft) =
      if (current.tripId == tripId) current.items else emptyList()

  private fun ownsDraft() = draft.draft.value.tripId == tripId && !mutableState.value.pendingOrder

  private fun quantityInDraft(productId: String) =
      itemsOf(draft.draft.value).find { it.productId == productId }?.quantity ?: 0

  private data class FavouriteEntry(val product: Product?)
}
