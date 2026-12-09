package com.commando.app.ui.orders

// AI assistance: Claude Code; offline copy and pending ticks (#621).
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.OrderError
import com.commando.app.data.repository.OrderRepository
import com.commando.app.data.repository.OrderResult
import com.commando.app.data.repository.ShoppingChecklistRepository
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.buildShoppingChecklist
import java.time.Instant
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the shopping checklist of one trip shows. */
sealed class ShoppingChecklistUiState {
  /** A load is in progress; previous items are no longer shown. */
  data object Loading : ShoppingChecklistUiState()

  /**
   * The products to buy; [saveError] is set when the last toggle could not be saved. [confirmedAt]
   * marks a saved copy; [syncing] lists unsent offline changes, [overridden] those the server beat.
   */
  data class Content(
      val items: List<ShoppingChecklistItem>,
      val saveError: OrderError? = null,
      val confirmedAt: Instant? = null,
      val syncing: Set<String> = emptySet(),
      val overridden: Set<String> = emptySet(),
  ) : ShoppingChecklistUiState()

  /** Offline with no saved copy of this checklist for the account. */
  data object OfflineUnavailable : ShoppingChecklistUiState()

  /** No accepted order on this trip yet. */
  data object Empty : ShoppingChecklistUiState()

  /** The load failed with [error]; [ShoppingChecklistViewModel.refresh] retries it. */
  data class Error(val error: OrderError) : ShoppingChecklistUiState()
}

/**
 * Shopping checklist of [tripId] for its owner: products of the accepted orders from
 * [orderRepository], with the purchase progress saved in [checklistRepository]. Only the latest
 * load may publish, and a load first waits for the saves already sent, so it never shows progress
 * older than a successful toggle. Results of an ended session are refused by the repository.
 * Nothing loads until [refresh] is called; navigation calls it whenever the screen resumes.
 *
 * Offline (#621), the last confirmed list from [cache] is shown, and a toggle is kept there as a
 * pending change, sent once back online if its item is unchanged; otherwise the server wins.
 * [cache] belongs to one account, so another account never sees or sends these changes.
 */
class ShoppingChecklistViewModel(
    private val orderRepository: OrderRepository,
    private val checklistRepository: ShoppingChecklistRepository,
    private val tripId: String,
    private val cache: SessionCache? = null,
    private val online: StateFlow<Boolean>? = null,
) : ViewModel() {
  private val mutableState =
      MutableStateFlow<ShoppingChecklistUiState>(ShoppingChecklistUiState.Loading)
  /** Current state of the checklist, read by the screen. */
  val uiState: StateFlow<ShoppingChecklistUiState> = mutableState.asStateFlow()
  private var loadJob: Job? = null
  private var latestLoad = 0
  private val pendingSaves = mutableSetOf<Job>()
  /** A save that failed while a reload was in progress, shown once the list is back. */
  private var unreportedSaveError: OrderError? = null
  private val copyKey = checklistCopyKey(tripId)
  private val pendingKey = checklistPendingKey(tripId)

  init {
    // Going offline shows the copy; coming back reads the list again and sends pending changes.
    online?.let {
      viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
        it.drop(1).collect { refresh() }
      }
    }
  }

  /** Reloads orders and progress, e.g. on retry or when newly accepted orders may exist. */
  fun refresh() {
    val previous = loadJob?.also { it.cancel() }
    val load = ++latestLoad
    if (online?.value == false) {
      mutableState.value = savedCopy()
      // A cancelled load may still put a failed change back to pending: show it once it ends.
      previous?.let {
        viewModelScope.launch {
          it.join()
          if (load == latestLoad) mutableState.value = savedCopy()
        }
      }
      return
    }
    mutableState.value = ShoppingChecklistUiState.Loading
    val saves = pendingSaves.toList()
    loadJob = viewModelScope.launch {
      // Reading before a pending save commits would show the item with its old state; an old
      // load may still be sending a pending change.
      previous?.join()
      saves.joinAll()
      var state = fetch()
      if (load != latestLoad) return@launch
      if (state is ShoppingChecklistUiState.Error && state.error == OrderError.NetworkError) {
        state = savedCopy(orElse = state)
      } else if (
          state is ShoppingChecklistUiState.Content || state is ShoppingChecklistUiState.Empty
      ) {
        state = sendPending((state as? ShoppingChecklistUiState.Content)?.items.orEmpty())
        ensureActive()
      }
      mutableState.value =
          (state as? ShoppingChecklistUiState.Content)?.let {
            it.copy(saveError = it.saveError ?: unreportedSaveError)
          } ?: state
      unreportedSaveError = null
    }
  }

  /**
   * Saves [item] as purchased or not; the item changes only once the save succeeded. Toggles send
   * the new value, so a repeated tap before the reply writes the same value again.
   */
  fun setPurchased(item: ShoppingChecklistItem, purchased: Boolean) {
    val shown = mutableState.value as? ShoppingChecklistUiState.Content ?: return
    // Offline, or while earlier changes wait, the change is kept to be sent once back online.
    if (online?.value == false || item.productId in shown.syncing) {
      keepPending(item, purchased)
      return
    }
    val save = viewModelScope.launch {
      val result = checklistRepository.setPurchased(tripId, item, purchased)
      if (result == OrderResult.Error(OrderError.NetworkError)) {
        keepPending(item, purchased)
        return@launch
      }
      // While a refresh is loading, it waits for this save, reads its result and shows its error.
      val content = mutableState.value as? ShoppingChecklistUiState.Content
      if (content == null) {
        if (result is OrderResult.Error) unreportedSaveError = result.error
        return@launch
      }
      mutableState.value =
          when (result) {
            is OrderResult.Error -> content.copy(saveError = result.error)
            is OrderResult.Success -> applySaved(content, item.copy(purchased = purchased))
          }
    }
    pendingSaves += save
    save.invokeOnCompletion { pendingSaves -= save }
  }

  /** Shows [saved] as confirmed; a change made offline meanwhile now starts from it. */
  private fun applySaved(
      content: ShoppingChecklistUiState.Content,
      saved: ShoppingChecklistItem,
  ): ShoppingChecklistUiState.Content {
    val confirmed =
        content.confirmedItems().map { if (it.productId == saved.productId) saved else it }
    pending()[saved.productId]?.let {
      setPending(pending() - saved.productId)
      keepPending(saved, it.purchased)
    }
    if (content.confirmedAt == null) cache?.put(copyKey, confirmed)
    return content.copy(saveError = null).withPending(confirmed)
  }

  /** Keeps [item]'s change as pending; toggling back to the server state drops it instead. */
  private fun keepPending(item: ShoppingChecklistItem, purchased: Boolean) {
    val ticks = pending()
    val base = ticks[item.productId]?.base ?: item
    setPending(
        if (purchased == base.purchased) ticks - item.productId
        else ticks + (item.productId to PendingTick(base, purchased))
    )
    val content = mutableState.value as? ShoppingChecklistUiState.Content ?: return
    mutableState.value = content.withPending(content.confirmedItems(ticks))
  }

  /** The items as last confirmed by the server, without the pending changes shown over them. */
  private fun ShoppingChecklistUiState.Content.confirmedItems(
      ticks: Map<String, PendingTick> = pending()
  ) = items.map { ticks[it.productId]?.base ?: it }

  /**
   * Sends each pending change once, against the list just read from the server: a change whose item
   * is gone or differs from the state it was made on is dropped, as the server version wins.
   */
  private suspend fun sendPending(fresh: List<ShoppingChecklistItem>): ShoppingChecklistUiState {
    var items = fresh
    val overridden = mutableSetOf<String>()
    var error: OrderError? = null
    for (productId in pending().keys) {
      // A newer load takes over; a change dropped meanwhile is not sent.
      currentCoroutineContext().ensureActive()
      val tick = pending()[productId] ?: continue
      val current = items.firstOrNull { it.productId == productId }
      // Removed before sending, so a change is never sent twice.
      setPending(pending() - productId)
      // Already on the server, e.g. a save that landed after a timeout.
      if (current?.purchased == tick.purchased) continue
      if (current != tick.base) {
        overridden += productId
        continue
      }
      // The save may commit even if this load is cancelled, so its result is always applied.
      val result =
          withContext(NonCancellable) {
            checklistRepository.setPurchased(tripId, current, tick.purchased)
          }
      when {
        result is OrderResult.Success -> items = items.map {
              if (it.productId == productId) it.copy(purchased = tick.purchased) else it
            }
        // Back to pending, unless a newer change was made meanwhile.
        result == OrderResult.Error(OrderError.NetworkError) && productId !in pending() ->
            setPending(pending() + (productId to tick))
        result is OrderResult.Error -> error = result.error
      }
    }
    currentCoroutineContext().ensureActive()
    cache?.put(copyKey, items)
    if (items.isEmpty() && overridden.isEmpty() && error == null) {
      return ShoppingChecklistUiState.Empty
    }
    return ShoppingChecklistUiState.Content(items, error, overridden = overridden)
        .withPending(items)
  }

  /** The account's saved copy with its pending changes, or [orElse] when there is none. */
  private fun savedCopy(
      orElse: ShoppingChecklistUiState = ShoppingChecklistUiState.OfflineUnavailable
  ): ShoppingChecklistUiState =
      cache?.get(copyKey)?.let {
        ShoppingChecklistUiState.Content(it.value, confirmedAt = it.confirmedAt)
            .withPending(it.value)
      } ?: orElse

  /** Shows [confirmed] with the pending changes applied and marked as syncing. */
  private fun ShoppingChecklistUiState.Content.withPending(
      confirmed: List<ShoppingChecklistItem>
  ): ShoppingChecklistUiState.Content {
    val ticks = pending()
    return copy(
        items =
            confirmed.map { item ->
              ticks[item.productId]?.let { item.copy(purchased = it.purchased) } ?: item
            },
        syncing =
            ticks.keys.filterTo(mutableSetOf()) { id -> confirmed.any { it.productId == id } },
    )
  }

  // Without a session cache (demo), nothing is kept offline.
  private fun pending() = cache?.get(pendingKey)?.value.orEmpty()

  private fun setPending(ticks: Map<String, PendingTick>) {
    if (ticks.isEmpty()) cache?.remove(pendingKey) else cache?.put(pendingKey, ticks)
  }

  private suspend fun fetch(): ShoppingChecklistUiState =
      try {
        val orders =
            when (val result = orderRepository.getOrdersForTrip(tripId)) {
              is OrderResult.Error -> return ShoppingChecklistUiState.Error(result.error)
              is OrderResult.Success -> result.data
            }
        val progress =
            when (val result = checklistRepository.getPurchasedQuantities(tripId)) {
              is OrderResult.Error -> return ShoppingChecklistUiState.Error(result.error)
              is OrderResult.Success -> result.data
            }
        val items = buildShoppingChecklist(tripId, orders, progress)
        if (items.isEmpty()) ShoppingChecklistUiState.Empty
        else ShoppingChecklistUiState.Content(items)
      } catch (_: Exception) {
        // Rethrows if this load was cancelled; any other failure becomes a retryable error.
        currentCoroutineContext().ensureActive()
        ShoppingChecklistUiState.Error(OrderError.Unknown)
      }
}

/** An offline change: the item as last confirmed by the server, and the requested state. */
internal data class PendingTick(val base: ShoppingChecklistItem, val purchased: Boolean)

internal fun checklistCopyKey(tripId: String) =
    SessionCache.key<List<ShoppingChecklistItem>>("shopping-checklist/$tripId")

internal fun checklistPendingKey(tripId: String) =
    SessionCache.key<Map<String, PendingTick>>("shopping-checklist-pending/$tripId")
