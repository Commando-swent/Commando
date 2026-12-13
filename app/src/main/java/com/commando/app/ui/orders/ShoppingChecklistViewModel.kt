package com.commando.app.ui.orders

// AI assistance: Claude Code; offline copy and pending ticks (#621); proposal answers (#655);
// late paid lines on a pending change (#674).
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.ShoppingChecklistRepository
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.ShoppingChecklist
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.ShoppingChecklistProposal
import com.commando.app.model.answerDeadline
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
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
   * marks a saved copy; [syncing] lists the item keys with unsent offline changes, [overridden]
   * those the server beat.
   */
  data class Content(
      val items: List<ShoppingChecklistItem>,
      val totalAmountCents: Long,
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
 * pending change with its operation ID, sent once back online if its item is unchanged; otherwise
 * the server wins. [cache] belongs to one account, so another account never sees or sends these
 * changes.
 *
 * While the screen shows it, between [followProposals] and [stopFollowingProposals], the list is
 * reloaded every [proposalRefreshMillis] as long as a proposal waits for the requester (#655), so
 * an answer or an expiry shows there. An expiry is only final once a read started at or after the
 * deadline, by [now], confirms it: an answer may land between an earlier read and the deadline.
 */
class ShoppingChecklistViewModel(
    private val orderRepository: OrderRepository,
    private val checklistRepository: ShoppingChecklistRepository,
    private val tripId: String,
    private val cache: SessionCache? = null,
    private val online: StateFlow<Boolean>? = null,
    private val proposalRefreshMillis: Long = PROPOSAL_REFRESH_MILLIS,
    private val now: () -> Instant = Instant::now,
) : ViewModel() {
  private val mutableState =
      MutableStateFlow<ShoppingChecklistUiState>(ShoppingChecklistUiState.Loading)
  /** Current state of the checklist, read by the screen. */
  val uiState: StateFlow<ShoppingChecklistUiState> = mutableState.asStateFlow()
  private var loadJob: Job? = null
  private var following: Job? = null
  private var latestLoad = 0
  private val pendingSaves = mutableSetOf<Job>()
  private val savingItems = mutableSetOf<String>()
  /** Counts the saves started, so a quiet reload that read the list before one is dropped. */
  private var savesStarted = 0
  /** A save that failed while a reload was in progress, shown once the list is back. */
  private var unreportedSaveError: OrderError? = null
  /** When the read of the shown server list started, to know if it saw an expiry as final. */
  private var shownReadStartedAt: Instant? = null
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
  fun refresh() = load(quiet = false)

  /**
   * Until [stopFollowingProposals], e.g. when the screen pauses, reloads the list every
   * [proposalRefreshMillis] while a proposal waits for an answer. The list stays shown meanwhile. A
   * reload is skipped offline, on a saved copy, and while a save, an offline change or another load
   * is in progress. Calling it again restarts the wait instead of adding a second follower.
   */
  fun followProposals() {
    following?.cancel()
    following = viewModelScope.launch {
      while (true) {
        delay(proposalRefreshMillis)
        if (shouldFollow()) load(quiet = true)
      }
    }
  }

  /** Stops the reloads started by [followProposals]. */
  fun stopFollowingProposals() {
    following?.cancel()
    following = null
  }

  /** Whether a quiet reload may run now: a proposal waits and nothing else touches the list. */
  private fun shouldFollow(): Boolean {
    val content = mutableState.value as? ShoppingChecklistUiState.Content ?: return false
    val readAt = shownReadStartedAt
    return content.items.any { item -> item.proposals.any { it.mayStillChange(readAt) } } &&
        content.confirmedAt == null &&
        online?.value != false &&
        savingItems.isEmpty() &&
        pending().isEmpty() &&
        loadJob?.isActive != true
  }

  /** Reads the list again; a [quiet] load keeps the current list shown until it is replaced. */
  private fun load(quiet: Boolean) {
    val previous = loadJob?.also { it.cancel() }
    val load = ++latestLoad
    if (online?.value == false) {
      showSavedCopy(previous, load)
      return
    }
    if (!quiet) mutableState.value = ShoppingChecklistUiState.Loading
    val saves = pendingSaves.toList()
    val savesBefore = savesStarted
    loadJob = viewModelScope.launch {
      // Reading before a pending save commits would show the item with its old state; an old
      // load may still be sending a pending change.
      previous?.join()
      saves.joinAll()
      val readStartedAt = now()
      val state = fetch()
      if (load != latestLoad) return@launch
      // A tick saved after this read would be shown undone; the next quiet reload catches up. A
      // failed quiet read keeps the list shown; an empty one means the last order left.
      if (quiet && (savesStarted != savesBefore || state.isFailedRead())) return@launch
      if (state is ShoppingChecklistUiState.Content) shownReadStartedAt = readStartedAt
      publish(withPendingSent(state))
    }
  }

  /**
   * Whether a reload may still change this proposal: it waits for an answer, or it shows as expired
   * but the list was read before its deadline, so an answer given in time may not be shown yet.
   */
  private fun ShoppingChecklistProposal.mayStillChange(readAt: Instant?) =
      status == ReplacementStatus.PENDING ||
          (status == ReplacementStatus.EXPIRED &&
              (readAt == null || readAt.isBefore(proposal.answerDeadline)))

  private fun ShoppingChecklistUiState.isFailedRead() =
      this !is ShoppingChecklistUiState.Content && this !is ShoppingChecklistUiState.Empty

  /** Shows the saved copy offline, and again once [previous], an older load, has ended. */
  private fun showSavedCopy(previous: Job?, load: Int) {
    mutableState.value = savedCopy()
    // A cancelled load may still put a failed change back to pending: show it once it ends.
    previous?.let {
      viewModelScope.launch {
        it.join()
        if (load == latestLoad) mutableState.value = savedCopy()
      }
    }
  }

  /**
   * Completes a read [state]: a lost connection shows the saved copy, and a list read from the
   * server first receives the pending offline changes.
   */
  private suspend fun withPendingSent(state: ShoppingChecklistUiState): ShoppingChecklistUiState =
      when {
        state is ShoppingChecklistUiState.Error && state.error == OrderError.NetworkError ->
            savedCopy(orElse = state)
        state is ShoppingChecklistUiState.Content || state is ShoppingChecklistUiState.Empty -> {
          val fresh = state as? ShoppingChecklistUiState.Content
          sendPending(ShoppingChecklist(fresh?.items.orEmpty(), fresh?.totalAmountCents ?: 0))
              .also { currentCoroutineContext().ensureActive() }
        }
        else -> state
      }

  /** Shows [state] with a save error that failed while it was read. */
  private fun publish(state: ShoppingChecklistUiState) {
    mutableState.value =
        (state as? ShoppingChecklistUiState.Content)?.let {
          it.copy(saveError = it.saveError ?: unreportedSaveError)
        } ?: state
    unreportedSaveError = null
  }

  /**
   * Saves [item] as purchased or not; the item changes only once the save succeeded. Taps on an
   * item whose save is still in flight are ignored, so one toggle sends one operation. A refused
   * save reloads the list, so a retry sends the server's current versions.
   */
  fun setPurchased(item: ShoppingChecklistItem, purchased: Boolean) {
    // A row with only proposed replacements has nothing to buy.
    if (item.lines.isEmpty()) return
    val shown = mutableState.value as? ShoppingChecklistUiState.Content ?: return
    // Offline, or while earlier changes wait, the change is kept to be sent once back online.
    if (online?.value == false || item.key in shown.syncing) {
      keepPending(item, purchased)
      return
    }
    if (!savingItems.add(item.key)) return
    savesStarted++
    val operationId = UUID.randomUUID().toString()
    val save = viewModelScope.launch {
      val result = checklistRepository.setPurchased(tripId, item, purchased, operationId)
      if (result == RepositoryResult.Error(OrderError.NetworkError)) {
        // Kept with its ID: a save that landed is skipped by the next load as already on the
        // server; one that commits only after that load read the list replays its receipt.
        keepPending(item, purchased, operationId)
        return@launch
      }
      // While a refresh is loading, it waits for this save, reads its result and shows its error.
      val content = mutableState.value as? ShoppingChecklistUiState.Content
      if (content == null) {
        if (result is RepositoryResult.Error) unreportedSaveError = result.error
        return@launch
      }
      when (result) {
        is RepositoryResult.Error -> {
          // A refused save (e.g. stale versions, a line no longer eligible) would fail the same
          // way on retry, so the list is read again and shown with this error.
          unreportedSaveError = result.error
          refresh()
        }
        is RepositoryResult.Success ->
            mutableState.value = applySaved(content, item.withPurchased(purchased, result.data))
      }
    }
    pendingSaves += save
    save.invokeOnCompletion {
      pendingSaves -= save
      savingItems -= item.key
    }
  }

  /** Shows [saved] as confirmed; a change made offline meanwhile now starts from it. */
  private fun applySaved(
      content: ShoppingChecklistUiState.Content,
      saved: ShoppingChecklistItem,
  ): ShoppingChecklistUiState.Content {
    val confirmed = content.confirmedItems().map { if (it.key == saved.key) saved else it }
    pending()[saved.key]?.let {
      setPending(pending() - saved.key)
      keepPending(saved, it.purchased)
    }
    if (content.confirmedAt == null) {
      cache?.put(copyKey, ShoppingChecklist(confirmed, content.totalAmountCents))
    }
    return content.copy(saveError = null).withPending(confirmed)
  }

  /** Keeps [item]'s change as pending; toggling back to the server state drops it instead. */
  private fun keepPending(
      item: ShoppingChecklistItem,
      purchased: Boolean,
      operationId: String = UUID.randomUUID().toString(),
  ) {
    val ticks = pending()
    val tick = ticks[item.key]
    val base = tick?.base ?: item
    setPending(
        if (purchased == base.purchased) ticks - item.key
        else ticks + (item.key to PendingTick(base, purchased, tick?.operationId ?: operationId))
    )
    val content = mutableState.value as? ShoppingChecklistUiState.Content ?: return
    mutableState.value = content.withPending(content.confirmedItems(ticks))
  }

  /** The items as last confirmed by the server, without the pending changes shown over them. */
  private fun ShoppingChecklistUiState.Content.confirmedItems(
      ticks: Map<String, PendingTick> = pending()
  ) = items.map { ticks[it.key]?.base ?: it }

  /**
   * Sends each pending change once, against the list just read from the server: a change whose item
   * is gone or differs from the state it was made on (e.g. a newer version) is dropped, as the
   * server version wins.
   */
  private suspend fun sendPending(fresh: ShoppingChecklist): ShoppingChecklistUiState {
    var items = fresh.items
    val overridden = mutableSetOf<String>()
    var error: OrderError? = null
    for (key in pending().keys) {
      // A newer load takes over; a change dropped meanwhile is not sent.
      currentCoroutineContext().ensureActive()
      val tick = pending()[key] ?: continue
      val current = items.firstOrNull { it.key == key }
      // Removed before sending, so a change is never sent twice.
      setPending(pending() - key)
      // Already on the server, e.g. a save that landed after a timeout. Only the lines the change
      // was made on count: a line paid later is unbought, which would look like a landed untick.
      if (tick.landedOn(current)) continue
      // Only what the save sends counts: a proposal or a skip on another line of the row (e.g. a
      // proposal that expired meanwhile) does not change this tick.
      if (current == null || current.tickData() != tick.base.tickData()) {
        overridden += key
        continue
      }
      // The save may commit even if this load is cancelled, so its result is always applied.
      val result =
          withContext(NonCancellable) {
            checklistRepository.setPurchased(tripId, current, tick.purchased, tick.operationId)
          }
      when {
        result is RepositoryResult.Success -> items = items.map {
              if (it.key == key) it.withPurchased(tick.purchased, result.data) else it
            }
        // Back to pending, unless a newer change was made meanwhile.
        result == RepositoryResult.Error(OrderError.NetworkError) && key !in pending() ->
            setPending(pending() + (key to tick))
        result is RepositoryResult.Error -> error = result.error
      }
    }
    currentCoroutineContext().ensureActive()
    cache?.put(copyKey, ShoppingChecklist(items, fresh.totalAmountCents))
    if (items.isEmpty() && overridden.isEmpty() && error == null) {
      return ShoppingChecklistUiState.Empty
    }
    return ShoppingChecklistUiState.Content(
            items,
            fresh.totalAmountCents,
            error,
            overridden = overridden,
        )
        .withPending(items)
  }

  /** The account's saved copy with its pending changes, or [orElse] when there is none. */
  private fun savedCopy(
      orElse: ShoppingChecklistUiState = ShoppingChecklistUiState.OfflineUnavailable
  ): ShoppingChecklistUiState =
      cache?.get(copyKey)?.let {
        ShoppingChecklistUiState.Content(
                it.value.items,
                it.value.totalAmountCents,
                confirmedAt = it.confirmedAt,
            )
            .withPending(it.value.items)
      } ?: orElse

  /** Shows [confirmed] with the pending changes applied and marked as syncing. */
  private fun ShoppingChecklistUiState.Content.withPending(
      confirmed: List<ShoppingChecklistItem>
  ): ShoppingChecklistUiState.Content {
    val ticks = pending()
    return copy(
        items =
            confirmed.map { item ->
              ticks[item.key]?.let { item.withPurchased(it.purchased) } ?: item
            },
        syncing = ticks.keys.filterTo(mutableSetOf()) { key -> confirmed.any { it.key == key } },
    )
  }

  // Without a session cache (demo), nothing is kept offline.
  private fun pending(): Map<String, PendingTick> = cache?.get(pendingKey)?.value.orEmpty()

  private fun setPending(ticks: Map<String, PendingTick>) {
    if (ticks.isEmpty()) cache?.remove(pendingKey) else cache?.put(pendingKey, ticks)
  }

  private suspend fun fetch(): ShoppingChecklistUiState =
      try {
        val orders =
            when (val result = orderRepository.getOrdersForTrip(tripId)) {
              is RepositoryResult.Error -> return ShoppingChecklistUiState.Error(result.error)
              is RepositoryResult.Success -> result.data
            }
        val checklist =
            when (val result = checklistRepository.getChecklist(tripId, orders)) {
              is RepositoryResult.Error -> return ShoppingChecklistUiState.Error(result.error)
              is RepositoryResult.Success -> result.data
            }
        if (checklist.items.isEmpty()) ShoppingChecklistUiState.Empty
        else ShoppingChecklistUiState.Content(checklist.items, checklist.totalAmountCents)
      } catch (_: Exception) {
        // Rethrows if this load was cancelled; any other failure becomes a retryable error.
        currentCoroutineContext().ensureActive()
        ShoppingChecklistUiState.Error(OrderError.Unknown)
      }
}

/** An offline change: the item as last confirmed, the requested state and its operation ID. */
internal data class PendingTick(
    val base: ShoppingChecklistItem,
    val purchased: Boolean,
    val operationId: String,
)

/** How often an open checklist reloads while a proposal waits for the requester's answer. */
internal const val PROPOSAL_REFRESH_MILLIS = 15_000L

internal fun checklistCopyKey(tripId: String) =
    SessionCache.key<ShoppingChecklist>("shopping-checklist/$tripId")

internal fun checklistPendingKey(tripId: String) =
    SessionCache.key<Map<String, PendingTick>>("shopping-checklist-pending/$tripId")

/**
 * The row as a tick saves it: its lines, quantities and versions, without the lines it does not buy
 * nor the save times, which a save of this app leaves unknown until the next read.
 */
private fun ShoppingChecklistItem.tickData() =
    copy(
        proposals = emptyList(),
        skipped = emptyList(),
        lines = lines.map { it.copy(updatedAt = null) },
    )

/**
 * True when every line this change was made on is in [current], already [PendingTick.purchased].
 */
private fun PendingTick.landedOn(current: ShoppingChecklistItem?) =
    current != null &&
        base.lines.all { line ->
          current.lines.any { it.orderId == line.orderId && it.purchased == purchased }
        }

/** This row with every line [purchased], and the [versions] the server returned, if any. */
private fun ShoppingChecklistItem.withPurchased(
    purchased: Boolean,
    versions: Map<String, Long> = emptyMap(),
) =
    copy(
        purchasedQuantity = if (purchased) requiredQuantity else 0,
        lines =
            lines.map {
              it.copy(purchased = purchased, version = versions[it.orderId] ?: it.version)
            },
    )
