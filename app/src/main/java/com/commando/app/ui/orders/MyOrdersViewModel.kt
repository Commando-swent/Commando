package com.commando.app.ui.orders

// AI assistance: Claude (Anthropic) and OpenAI Codex.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.Order
import com.commando.app.model.OrderStatus
import com.commando.app.model.Trip
import com.commando.app.model.itemCount
import java.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/** One My Orders row: the stored order and its trip, or null when the trip could not be read. */
data class MyOrderRow(val order: Order, val trip: Trip?) {
  /** Total quantity across products; see [Order.itemCount]. */
  val itemCount: Long
    get() = order.itemCount
}

sealed class MyOrdersUiState {
  data object Loading : MyOrdersUiState()

  data class Content(val rows: List<MyOrderRow>, val confirmedAt: Instant? = null) :
      MyOrdersUiState() {
    /** Orders needing action first, most recent first within each status. */
    internal val activeOrders: List<MyOrderRow>
      get() = activeStatuses.flatMap { status ->
        rows.filter { it.order.status == status }.sortedByDescending { it.order.createdAt }
      }
  }

  data object OfflineUnavailable : MyOrdersUiState()

  data object Empty : MyOrdersUiState()

  data class Error(val error: OrderError) : MyOrdersUiState()

  /** Rows of another requester are never shown; they are replaced by Loading until reloaded. */
  fun forRequester(requesterId: String): MyOrdersUiState =
      if (this is Content && rows.any { it.order.requesterId != requesterId }) Loading else this
}

/**
 * Lists the supplied requester's orders from the shared repository. Changing the requester clears
 * the previous rows at once, and only the latest load may publish its result.
 */
class MyOrdersViewModel(
    private val orderRepository: OrderRepository,
    private val tripRepository: TripRepository,
    private var requesterId: String,
    loadImmediately: Boolean = true,
    private val cache: SessionCache? = null,
    private val online: StateFlow<Boolean>? = null,
    observeConnectivityAutomatically: Boolean = true,
) : ViewModel() {
  private val mutableState = MutableStateFlow<MyOrdersUiState>(MyOrdersUiState.Loading)
  val uiState: StateFlow<MyOrdersUiState> = mutableState.asStateFlow()
  private var loadJob: Job? = null
  private var latestLoad = 0

  init {
    // Navigation may own the first load through ON_RESUME, as well as refreshes on return.
    if (observeConnectivityAutomatically) {
      viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
        reloadsOnReconnect().collect()
      }
    }
    if (loadImmediately) load()
  }

  fun setRequester(requesterId: String) {
    if (requesterId == this.requesterId) return
    this.requesterId = requesterId
    load()
  }

  /**
   * Reloads on each connectivity change after the current one while collected. Routes collect it
   * only while displaying order state.
   */
  internal fun reloadsOnReconnect(): Flow<Boolean> =
      online?.drop(1)?.onEach { load() } ?: emptyFlow()

  fun retry() {
    load()
  }

  private fun load() {
    loadJob?.cancel()
    // A repository may still return after cancellation; the counter discards superseded results.
    val load = ++latestLoad
    val requester = requesterId
    val key = historyKey(requester)
    fun cached(): MyOrdersUiState.Content? =
        cache?.get(key)?.let { MyOrdersUiState.Content(it.value, it.confirmedAt) }
    if (online?.value == false) {
      mutableState.value = cached() ?: MyOrdersUiState.OfflineUnavailable
      return
    }
    // Keep the last confirmation visible while a potentially slow reconnect is in flight.
    mutableState.value = cached() ?: MyOrdersUiState.Loading
    loadJob = viewModelScope.launch {
      val state = fetch(requester)
      if (load != latestLoad) return@launch
      mutableState.value =
          when {
            cache == null -> state
            // Only a known temporary failure can reuse the saved rows. Unknown does not
            // establish that fallback is safe, so discard the copy before a later offline load.
            state is MyOrdersUiState.Error && state.error != OrderError.NetworkError -> {
              cache.remove(key)
              state
            }
            online?.value == false -> cached() ?: MyOrdersUiState.OfflineUnavailable
            state is MyOrdersUiState.Error -> cached() ?: state
            else -> {
              val rows = (state as? MyOrdersUiState.Content)?.rows.orEmpty()
              reconcileSavedOrderDetails(cache, requester, rows)
              if (cache.put(key, rows)) state else MyOrdersUiState.Loading
            }
          }
    }
  }

  private fun reconcileSavedOrderDetails(
      cache: SessionCache,
      requesterId: String,
      rows: List<MyOrderRow>,
  ) {
    val confirmed = rows.associateBy { it.order.id }
    cache.removeMatching<Pair<Order, Trip>>(ORDER_DETAILS_CACHE_PREFIX) { (order, trip) ->
      val latest = confirmed[order.id]
      order.requesterId == requesterId && (latest?.order != order || latest.trip != trip)
    }
  }

  private suspend fun fetch(requester: String): MyOrdersUiState =
      try {
        when (val result = orderRepository.getMyOrders()) {
          is RepositoryResult.Error -> MyOrdersUiState.Error(result.error)
          is RepositoryResult.Success -> {
            // The repository scopes by session; this also guards against a session/route mismatch.
            val orders = result.data.filter { it.requesterId == requester }
            if (orders.isEmpty()) MyOrdersUiState.Empty
            else {
              // ponytail: one sequential trip lookup per distinct trip; batch if lists grow.
              val trips = orders.map { it.tripId }.distinct().associateWith { findTrip(it) }
              MyOrdersUiState.Content(orders.map { MyOrderRow(it, trips[it.tripId]) })
            }
          }
        }
      } catch (_: Exception) {
        // Rethrows if this load was cancelled; a stray cancellation (e.g. timeout) is an error.
        currentCoroutineContext().ensureActive()
        MyOrdersUiState.Error(OrderError.Unknown)
      }

  /** A missing or unreadable trip keeps the order visible without its trip summary. */
  private suspend fun findTrip(tripId: String): Trip? =
      try {
        (tripRepository.getTripById(tripId) as? RepositoryResult.Success)?.data
      } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
      }
}

internal fun historyKey(uid: String) = SessionCache.key<List<MyOrderRow>>("my-orders/$uid")

private val activeStatuses =
    listOf(OrderStatus.READY_FOR_HANDOFF, OrderStatus.ACCEPTED, OrderStatus.PENDING)
