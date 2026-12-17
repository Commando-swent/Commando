package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderNegotiationRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.OfferStatus
import com.commando.app.model.Order
import com.commando.app.model.OrderDecision
import com.commando.app.model.OrderNegotiation
import com.commando.app.model.OrderStatus
import com.commando.app.model.OrderTerms
import com.commando.app.model.isValidChatText
import com.commando.app.ui.common.runUiOperation
import com.commando.app.ui.session.SessionGuard
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Serializes versioned actions; lost acknowledgements retry only the original operation.
 *
 * A cold offline open has no confirmed terms and exposes retryable
 * [OrderNegotiationState.Unavailable], the same generic loading failure used for missing or
 * inaccessible data. This does not assert that the order was deleted. With confirmed terms,
 * connectivity updates the offline flag while retaining the snapshot and submission outcome.
 * Reconnection reloads confirmed terms without replaying writes. Session changes permanently end
 * this instance, even if the original account returns.
 */
class OrderNegotiationViewModel(
    private val orderId: String,
    repositoryFactory: (() -> String?) -> OrderNegotiationRepository,
    currentUserId: () -> String?,
    private val savedState: SavedStateHandle,
    private val online: StateFlow<Boolean>,
    sessionChanges: Flow<String?>,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val onConfirmed: (OrderNegotiation) -> Unit = {},
) : ViewModel() {
  private val session = SessionGuard(currentUserId)
  private val viewerId = session.initialUserId.orEmpty()
  private val repository = repositoryFactory {
    if (session.hasEnded()) null else session.initialUserId
  }
  private val mutableState = MutableStateFlow<OrderNegotiationState>(OrderNegotiationState.Loading)
  val uiState: StateFlow<OrderNegotiationState> = mutableState.asStateFlow()
  private var job: Job? = null
  private var pending = PendingNegotiation.restore(savedState, viewerId, orderId)

  init {
    viewModelScope.launch { sessionChanges.collect { if (session.hasEnded(it)) endSession() } }
    // The first emission performs the initial load; refresh() already handles the offline case.
    viewModelScope.launch {
      online.collect { connected ->
        content()?.let { mutableState.value = it.copy(online = connected) }
        refresh()
      }
    }
  }

  /** Reads never replay pending writes, including on connectivity recovery or recreation. */
  fun refresh() {
    if (!active()) return
    if (offline()) {
      // A read already in flight will publish its result; keep Loading instead of flickering.
      if (content() == null && job?.isActive != true) {
        mutableState.value = OrderNegotiationState.Unavailable
      }
      return
    }
    if (job?.isActive == true) return
    job = viewModelScope.launch { load() }
  }

  /** A remote counteroffer changes the revision; acceptance can change only the status. */
  fun onOrderChanged(order: Order) {
    val snapshot = content()?.snapshot ?: return
    val previous = snapshot.order
    if (
        snapshot.status != OfferStatus.OPEN ||
            previous.status != OrderStatus.PENDING ||
            order.id != previous.id
    )
        return
    if (
        order.revision > previous.revision ||
            (order.revision == previous.revision && order.status != OrderStatus.PENDING)
    ) {
      refresh()
    }
  }

  fun propose(terms: OrderTerms) {
    val state = actionable() ?: return
    if (state.snapshot.draftIssue(terms, clock.instant()) != null) return
    submit(PendingNegotiation(UUID.randomUUID().toString(), state.snapshot.offer.revision, terms))
  }

  fun respond(decision: OrderDecision) {
    val state = actionable() ?: return
    if (
        decision == OrderDecision.ACCEPT &&
            !state.snapshot.acceptsTerms(state.snapshot.offer.terms, clock.instant())
    )
        return
    submit(
        PendingNegotiation(
            UUID.randomUUID().toString(),
            state.snapshot.offer.revision,
            decision = decision,
        )
    )
  }

  /**
   * Pre-navigation check for the requester. Re-reads the order and sets
   * [OrderNegotiationState.Content.checkoutReady] only if the persisted order still carries the
   * agreed fee. This is not the price source: the checkout route only carries the order ID, and
   * CheckoutViewModel re-reads the order and charges its persisted total. The UI observes the flag,
   * navigates, then calls [onCheckoutHandled], so a recreated Activity never misses the result.
   */
  fun checkout() {
    if (!active() || offline() || pending != null || job?.isActive == true) return
    val current = content() ?: return
    if (current.snapshot.order.requesterId != viewerId) return
    job = viewModelScope.launch {
      load()
      if (!active()) return@launch
      val state = content() ?: return@launch
      if (state.notice != null || !state.online) return@launch
      // The read succeeded: a non-payable order means the terms or order changed, not a failure.
      mutableState.value =
          if (state.snapshot.checkoutOrder != null) state.copy(checkoutReady = true)
          else state.copy(notice = NegotiationNotice.SUPERSEDED)
    }
  }

  /** Consumes the one-shot checkout signal once the UI has navigated. */
  fun onCheckoutHandled() {
    val state = content() ?: return
    if (state.checkoutReady) mutableState.value = state.copy(checkoutReady = false)
  }

  /** Explicit retry only; an uncertain write cannot be replaced by a new proposal. */
  fun retry() {
    if (!active() || offline() || job?.isActive == true) return
    val operation = pending
    if (operation == null) refresh() else submit(operation)
  }

  /** Keep the presentation consistent with the guard without clearing a confirmed outcome. */
  private fun offline(): Boolean {
    if (online.value) return false
    content()?.let { mutableState.value = it.copy(online = false) }
    return true
  }

  private fun actionable(): OrderNegotiationState.Content? {
    if (!active() || offline() || pending != null || job?.isActive == true) return null
    return content()?.takeIf { it.canAct }
  }

  private fun submit(operation: PendingNegotiation) {
    pending = operation
    operation.save(savedState, viewerId, orderId)
    content()?.let { mutableState.value = it.copy(busy = true, notice = null) }
    job = viewModelScope.launch {
      val result = request {
        val terms = operation.terms
        val decision = operation.decision
        when {
          terms != null -> repository.propose(orderId, operation.id, operation.revision, terms)
          decision != null ->
              repository.respond(orderId, operation.id, operation.revision, decision)
          else -> RepositoryResult.Error(OrderError.InvalidData)
        }
      }
      if (!active()) return@launch
      when (result) {
        is RepositoryResult.Success -> {
          if (valid(result.data)) {
            clearPending()
            publish(result.data, NegotiationNotice.SAVED)
          } else failed(NegotiationNotice.UNCERTAIN)
        }
        is RepositoryResult.Error -> handleWriteError(result.error)
      }
    }
  }

  private suspend fun handleWriteError(error: OrderError) {
    when (error) {
      OrderError.NotAuthenticated -> endSession()
      OrderError.PermissionDenied,
      OrderError.NotFound -> {
        clearPending()
        mutableState.value = OrderNegotiationState.Unavailable
      }
      is OrderError.AlreadyDecided -> {
        clearPending()
        load(NegotiationNotice.SUPERSEDED)
      }
      OrderError.InvalidData,
      OrderError.TripUnavailable,
      OrderError.OwnTrip -> {
        clearPending()
        failed(NegotiationNotice.FAILED)
      }
      OrderError.TripFull -> {
        clearPending()
        failed(NegotiationNotice.TRIP_FULL)
      }
      else -> failed(NegotiationNotice.UNCERTAIN)
    }
  }

  private suspend fun load(notice: NegotiationNotice? = null) {
    content()?.let { mutableState.value = it.copy(busy = true) }
    val result = request { repository[orderId] }
    if (!active()) return
    when (result) {
      is RepositoryResult.Success -> {
        if (valid(result.data)) publish(result.data, notice) else unavailable()
      }
      is RepositoryResult.Error ->
          when (result.error) {
            OrderError.NotAuthenticated -> endSession()
            OrderError.PermissionDenied,
            OrderError.NotFound -> unavailable()
            else -> failed(NegotiationNotice.FAILED)
          }
    }
  }

  private suspend fun request(
      action: suspend () -> OrderResult<OrderNegotiation>
  ): OrderResult<OrderNegotiation> =
      runUiOperation(onFailure = { _ -> RepositoryResult.Error(OrderError.Unknown) }) {
        withTimeoutOrNull(REQUEST_TIMEOUT_MS) { action() }
            ?: RepositoryResult.Error(OrderError.Unknown)
      }

  private fun valid(snapshot: OrderNegotiation): Boolean =
      snapshot.order.id == orderId &&
          snapshot.order.requesterId.isNotBlank() &&
          snapshot.trip.ownerId.isNotBlank() &&
          snapshot.isParticipant(viewerId) &&
          snapshot.offer.revision >= 0 &&
          snapshot.offer.proposerId in setOf(snapshot.order.requesterId, snapshot.trip.ownerId) &&
          snapshot.offer.terms.feeCents >= 0 &&
          snapshot.offer.terms.location.isValidChatText()

  private fun publish(snapshot: OrderNegotiation, notice: NegotiationNotice?) {
    mutableState.value =
        OrderNegotiationState.Content(
            snapshot,
            viewerId,
            online.value,
            notice = if (pending != null) NegotiationNotice.UNCERTAIN else notice,
        )
    onConfirmed(snapshot)
  }

  private fun failed(notice: NegotiationNotice) {
    mutableState.value =
        content()
            ?.copy(
                busy = false,
                online = online.value,
                notice = if (pending != null) NegotiationNotice.UNCERTAIN else notice,
            ) ?: OrderNegotiationState.Unavailable
  }

  private fun unavailable() {
    clearPending()
    mutableState.value = OrderNegotiationState.Unavailable
  }

  private fun content() = mutableState.value as? OrderNegotiationState.Content

  private fun active(): Boolean {
    if (viewerId.isBlank() || session.hasEnded()) {
      endSession()
      return false
    }
    return true
  }

  private fun clearPending() {
    pending = null
    savedState.remove<ArrayList<String>>(PendingNegotiation.KEY)
  }

  private fun endSession() {
    session.hasEnded(null)
    job?.cancel()
    clearPending()
    mutableState.value = OrderNegotiationState.SessionEnded
  }

  private companion object {
    const val REQUEST_TIMEOUT_MS = 15_000L
  }
}
