package com.commando.app.ui.orders

// AI assistance: Claude Code.
// AI assistance: OpenAI Codex for public requester-name resolution.
// AI assistance: Claude Code (offline session copy, #621).
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.profile.PublicProfileRepository
import com.commando.app.model.Order
import com.commando.app.model.itemCount
import com.commando.app.model.totalCents
import com.commando.app.ui.common.runUiOperation
import com.commando.app.ui.session.SessionGuard
import java.time.Instant
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * One stored order plus its requester's explicitly public name, or null for the localized fallback.
 */
data class IncomingOrderRow(val order: Order, val requesterName: String? = null) {
  /** Total quantity across products; see [Order.itemCount]. */
  val itemCount: Long
    get() = order.itemCount

  /** Products plus commission, in CHF cents; see [Order.totalCents]. */
  val totalCents: Long
    get() = order.totalCents
}

/** What the incoming-orders list of one trip shows. */
sealed class IncomingOrdersUiState {
  /** A load is in progress; previous rows are no longer shown. */
  data object Loading : IncomingOrdersUiState()

  /**
   * The trip's orders, newest first, as returned by the repository. [confirmedAt] is set when these
   * rows are the session copy confirmed then, shown offline or after a network failure; the copy
   * may be empty.
   */
  data class Content(val rows: List<IncomingOrderRow>, val confirmedAt: Instant? = null) :
      IncomingOrdersUiState()

  /** The trip has no orders yet. */
  data object Empty : IncomingOrdersUiState()

  /** Offline, and this session has no confirmed copy of the list. */
  data object OfflineUnavailable : IncomingOrdersUiState()

  /** The load failed with [error]; [IncomingOrdersViewModel.refresh] retries it. */
  data class Error(val error: OrderError) : IncomingOrdersUiState()
}

/**
 * Lists the orders of [tripId] for its owner. The repository alone decides which orders it returns.
 * Each load replaces the previous rows at once and only the latest load may publish, so a late
 * reply (for example from before an account change) never reappears. With a [cache], the last
 * confirmed list stays visible, marked with its confirmation time, while [online] is false or after
 * a network failure; any other failure drops it. The cache belongs to one account, so it never
 * shows another account's orders.
 *
 * @param loadImmediately false when navigation starts the first load itself, e.g. on resume.
 */
class IncomingOrdersViewModel(
    private val orderRepository: OrderRepository,
    private val tripId: String,
    loadImmediately: Boolean = true,
    private val publicProfiles: Lazy<PublicProfileRepository>? = null,
    currentUserId: (() -> String?)? = null,
    sessionChanges: Flow<String?> = emptyFlow(),
    private val cache: SessionCache? = null,
    private val online: StateFlow<Boolean>? = null,
) : ViewModel() {
  private val mutableState = MutableStateFlow<IncomingOrdersUiState>(IncomingOrdersUiState.Loading)
  /** Current state of the list, read by the screen. */
  val uiState: StateFlow<IncomingOrdersUiState> = mutableState.asStateFlow()
  private val observationRetries = MutableStateFlow(0L)
  private val observationsAllowed = MutableStateFlow(true)
  private var loadJob: Job? = null
  private var latestLoad = 0
  private val session = currentUserId?.let(::SessionGuard)
  private val key = incomingOrdersKey(tripId)

  init {
    viewModelScope.launch {
      sessionChanges.collect { uid ->
        if (session?.hasEnded(uid) == true) {
          observationsAllowed.value = false
          loadJob?.cancel()
          latestLoad++
          mutableState.value = IncomingOrdersUiState.Error(OrderError.PermissionDenied)
        }
      }
    }
    // Going offline shows the copy; coming back reads the list again.
    online?.let {
      viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
        it.drop(1).collect { refresh() }
      }
    }
    // Navigation may own the first load through ON_RESUME, which also refreshes after Details.
    if (loadImmediately) refresh()
  }

  /**
   * Reloads orders and invalidates all public names on retry/resume. One lookup per distinct
   * requester runs in this load; missing names and failures are retried on the next refresh. Names
   * are kept only in this trip's session copy, never in a shared cache.
   */
  fun refresh() {
    observationRetries.value++
    load()
  }

  private fun load() {
    loadJob?.cancel()
    // A repository may still return after cancellation; the counter discards superseded results.
    val load = ++latestLoad
    if (session?.hasEnded() == true) {
      observationsAllowed.value = false
      mutableState.value = IncomingOrdersUiState.Error(OrderError.PermissionDenied)
      return
    }
    if (online?.value == false) {
      mutableState.value = cached() ?: IncomingOrdersUiState.OfflineUnavailable
      return
    }
    // Keep the last confirmation visible while a slow reconnect is in flight.
    mutableState.value = cached() ?: IncomingOrdersUiState.Loading
    val job =
        viewModelScope.launch(start = CoroutineStart.LAZY) {
          val fetched = fetch()
          ensureActive()
          if (load != latestLoad || session?.hasEnded() == true) return@launch
          val state = remember(fetched)
          mutableState.value = state
          if (state is IncomingOrdersUiState.Content && state.confirmedAt == null) {
            resolveRequesterNames(state)
          }
        }
    loadJob = job
    job.start()
  }

  /** Visible-route subscription; every replacement invalidates older loads and name lookups. */
  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  internal fun observeOrderUpdates(): Job = viewModelScope.launch {
    combine(observationRetries, observationsAllowed, online ?: flowOf(true)) { _, allowed, connected
          ->
          allowed to connected
        }
        .flatMapLatest { (allowed, connected) ->
          if (!allowed) emptyFlow()
          else if (!connected) flowOf(null)
          else
              flow<OrderResult<List<Order>>?> {
                try {
                  emitAll(orderRepository.observeOrdersForTrip(tripId))
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                  throw cancelled
                } catch (_: Exception) {
                  emit(RepositoryResult.Error(OrderError.Unknown))
                }
              }
        }
        .distinctUntilChanged()
        .collectLatest(::applyObservedOrders)
  }

  private suspend fun applyObservedOrders(result: OrderResult<List<Order>>?) {
    if (session?.hasEnded() == true) {
      observationsAllowed.value = false
      loadJob?.cancel()
      latestLoad++
      mutableState.value = IncomingOrdersUiState.Error(OrderError.PermissionDenied)
      return
    }
    when {
      online?.value == false || result == null -> {
        loadJob?.cancel()
        latestLoad++
        mutableState.value = cached() ?: IncomingOrdersUiState.OfflineUnavailable
      }
      result is RepositoryResult.Error -> {
        loadJob?.cancel()
        latestLoad++
        mutableState.value = remember(IncomingOrdersUiState.Error(result.error))
      }
      result is RepositoryResult.Success -> {
        val current = mutableState.value
        val unchanged =
            when (current) {
              is IncomingOrdersUiState.Content ->
                  current.confirmedAt == null && current.rows.map { it.order } == result.data
              IncomingOrdersUiState.Empty -> result.data.isEmpty()
              else -> false
            }
        if (!unchanged) {
          load()
          loadJob?.join()
        }
      }
    }
  }

  private fun cached(): IncomingOrdersUiState.Content? =
      cache?.get(key)?.let { IncomingOrdersUiState.Content(it.value, it.confirmedAt) }

  /** Saves a confirmed list, or replaces a network failure with the saved copy. */
  private fun remember(state: IncomingOrdersUiState): IncomingOrdersUiState {
    if (cache == null) return state
    return when (state) {
      is IncomingOrdersUiState.Content,
      IncomingOrdersUiState.Empty -> {
        // Names already known for a requester stay until this load's lookup replaces them, so a
        // copy saved before that lookup ends keeps them.
        val known = cached()?.rows.orEmpty().associate { it.order.requesterId to it.requesterName }
        val rows =
            (state as? IncomingOrdersUiState.Content)?.rows.orEmpty().map {
              it.copy(requesterName = it.requesterName ?: known[it.order.requesterId])
            }
        // False once the session has ended: this list belongs to the previous account.
        if (!cache.put(key, rows)) IncomingOrdersUiState.Error(OrderError.PermissionDenied)
        else (state as? IncomingOrdersUiState.Content)?.copy(rows = rows) ?: state
      }
      is IncomingOrdersUiState.Error ->
          if (state.error == OrderError.NetworkError) cached() ?: state
          else {
            // Only a known network failure may show the copy; anything else invalidates it.
            cache.remove(key)
            state
          }
      else -> state
    }
  }

  private suspend fun resolveRequesterNames(state: IncomingOrdersUiState.Content) = coroutineScope {
    val profiles = publicProfiles ?: return@coroutineScope
    // Names belong to this load; child jobs cannot block the initial order rendering.
    val resolvedNames = mutableMapOf<String, String?>()
    state.rows
        .map { it.order.requesterId }
        .distinct()
        .forEach { requesterId ->
          launch {
            val name =
                runUiOperation(onFailure = { _ -> null }) {
                  profiles.value.getDisplayName(requesterId)
                }
            ensureActive()
            if (session?.hasEnded() == true) return@launch
            resolvedNames[requesterId] = name
            val rows =
                state.rows.map { row ->
                  // A failed lookup keeps the name already known.
                  row.copy(
                      requesterName = resolvedNames[row.order.requesterId] ?: row.requesterName
                  )
                }
            mutableState.value = state.copy(rows = rows)
            // Public names are kept with the copy, under its original confirmation time.
            cache?.get(key)?.let { cache.put(key, rows, it.confirmedAt) }
          }
        }
  }

  private suspend fun fetch(): IncomingOrdersUiState =
      try {
        when (val result = orderRepository.getOrdersForTrip(tripId)) {
          is RepositoryResult.Error -> IncomingOrdersUiState.Error(result.error)
          is RepositoryResult.Success -> {
            val rows = result.data.map { IncomingOrderRow(it) }
            if (rows.isEmpty()) IncomingOrdersUiState.Empty else IncomingOrdersUiState.Content(rows)
          }
        }
      } catch (_: Exception) {
        // Rethrows if this load was cancelled; any other failure becomes a retryable error.
        currentCoroutineContext().ensureActive()
        IncomingOrdersUiState.Error(OrderError.Unknown)
      }
}

/** The session copy of one trip's incoming orders, with public requester names. */
internal fun incomingOrdersKey(tripId: String) =
    SessionCache.key<List<IncomingOrderRow>>("incoming-orders/$tripId")
