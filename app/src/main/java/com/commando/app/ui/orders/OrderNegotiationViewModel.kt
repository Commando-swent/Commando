package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.*
import com.commando.app.model.*
import com.commando.app.ui.session.SessionGuard
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Serializes versioned actions. A lost acknowledgement is retried with the original operation. */
class OrderNegotiationViewModel(
    private val orderId: String,
    repositoryFactory: (() -> String?) -> OrderNegotiationRepository,
    currentUserId: () -> String?,
    private val savedState: SavedStateHandle,
    private val online: StateFlow<Boolean>,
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
    refresh()
  }

  /** Reads never replay pending writes, including on connectivity recovery or recreation. */
  fun refresh() {
    if (!active() || job?.isActive == true) return
    if (!online.value) {
      if (content() == null) mutableState.value = OrderNegotiationState.Unavailable
      return
    }
    job = viewModelScope.launch { load() }
  }

  fun propose(terms: OrderTerms) {
    val state = actionable() ?: return
    if (!state.snapshot.acceptsTerms(terms, clock.instant())) return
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

  /** Explicit retry only; an uncertain write cannot be replaced by a new proposal. */
  fun retry() {
    if (!active() || !online.value || job?.isActive == true) return
    val operation = pending
    if (operation == null) refresh() else submit(operation)
  }

  private fun actionable(): OrderNegotiationState.Content? {
    if (!active() || !online.value || pending != null || job?.isActive == true) return null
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
          else -> OrderResult.Error(OrderError.InvalidData)
        }
      }
      if (!active()) return@launch
      when (result) {
        is OrderResult.Success -> {
          if (valid(result.data)) {
            clearPending()
            publish(result.data, NegotiationNotice.SAVED)
          } else failed(NegotiationNotice.UNCERTAIN)
        }
        is OrderResult.Error -> handleWriteError(result.error)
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
      OrderError.OwnTrip -> {
        clearPending()
        failed(NegotiationNotice.FAILED)
      }
      else -> failed(NegotiationNotice.UNCERTAIN)
    }
  }

  private suspend fun load(notice: NegotiationNotice? = null) {
    content()?.let { mutableState.value = it.copy(busy = true) }
    val result = request { repository[orderId] }
    if (!active()) return
    when (result) {
      is OrderResult.Success -> {
        if (valid(result.data)) publish(result.data, notice) else unavailable()
      }
      is OrderResult.Error ->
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
      try {
        withTimeoutOrNull(REQUEST_TIMEOUT_MS) { action() } ?: OrderResult.Error(OrderError.Unknown)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        OrderResult.Error(OrderError.Unknown)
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
