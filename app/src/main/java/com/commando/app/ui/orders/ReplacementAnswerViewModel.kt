package com.commando.app.ui.orders

// AI assistance: Claude Code.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.ReplacementProposal
import com.commando.app.model.ReplacementResponse
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.statusAt
import com.commando.app.ui.session.SessionGuard
import java.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Milliseconds between two countdown updates while a proposal waits for an answer. */
const val REPLACEMENT_COUNTDOWN_TICK_MILLIS = 1_000L

/**
 * The Commando's replacement [proposal] for the ordered [item], with its [photo] once loaded.
 * [answeredStatus] is the status the server returned to this device's answer; [answering] and
 * [error] describe the last answer sent from here.
 */
data class ReplacementAnswer(
    val item: OrderItem,
    val proposal: ReplacementProposal,
    val photo: ReferencePhoto? = null,
    val answeredStatus: ReplacementStatus? = null,
    val answering: Boolean = false,
    val error: OrderError? = null,
)

/** Status shown at [now]; the server's answer wins over this device's clock. */
fun ReplacementAnswer.statusAt(now: Instant): ReplacementStatus =
    answeredStatus ?: proposal.statusAt(now)

/**
 * True while no answer is known: neither stored nor returned by the server. Only the server decides
 * whether an answer is late, so this never depends on the device clock, which can be ahead.
 */
val ReplacementAnswer.answerable: Boolean
  get() = answeredStatus == null && proposal.response == ReplacementResponse.PENDING

/**
 * The requester's replacements of one order: [visible] for the requester of an accepted order, the
 * loaded [answers] in order item order, the load [error], and [now] for the countdown. [canAnswer]
 * is false once the order has left ACCEPTED, as the rules then refuse answers.
 */
data class ReplacementAnswersState(
    val visible: Boolean = false,
    val loading: Boolean = false,
    val error: OrderError? = null,
    val answers: List<ReplacementAnswer> = emptyList(),
    val now: Instant = Instant.EPOCH,
    val canAnswer: Boolean = false,
)

/**
 * Lets the requester of [orderId] see the Commando's replacement proposals and accept or decline
 * each one before its deadline (#657). [details] is the Order Details state, which decides who sees
 * the panel; [repository] is resolved on the first load. [clock] drives the countdown. A session
 * change or a hidden panel drops late results.
 */
class ReplacementAnswerViewModel(
    private val orderId: String,
    private val repository: Lazy<SubstitutionRepository>,
    currentUserId: () -> String?,
    sessionChanges: Flow<String?>,
    private val details: StateFlow<OrderDetailsUiState>,
    private val clock: () -> Instant = Instant::now,
) : ViewModel() {
  private val session = SessionGuard(currentUserId)
  private val mutable = MutableStateFlow(ReplacementAnswersState())

  /** The panel state; hidden for anyone but the requester of an accepted order. */
  val state: StateFlow<ReplacementAnswersState> = mutable.asStateFlow()

  private var items: List<OrderItem> = emptyList()
  // Bumped by every load and by hiding the panel, so a late load or answer is dropped.
  private var generation = 0
  private var countdown: Job? = null

  init {
    viewModelScope.launch { sessionChanges.collect { if (session.hasEnded(it)) clear() } }
    viewModelScope.launch {
      details.collect { latest ->
        val order = requesterOrder(latest)
        if (order == null) clear()
        else {
          items = order.items
          val first = !state.value.visible
          mutable.update {
            it.copy(visible = true, canAnswer = order.status == OrderStatus.ACCEPTED)
          }
          if (first) refresh()
        }
      }
    }
  }

  private fun requesterOrder(details: OrderDetailsUiState) =
      (details as? OrderDetailsUiState.Content)
          ?.takeIf {
            it.live &&
                !session.hasEnded() &&
                it.viewerId != null &&
                it.viewerId == session.initialUserId &&
                it.viewerId == it.order.requesterId &&
                it.order.id == orderId &&
                it.order.status in VISIBLE_STATUSES
          }
          ?.order

  private fun clear() {
    generation++
    countdown?.cancel()
    mutable.value = ReplacementAnswersState()
  }

  /** Reloads the proposals, for example after a load error or when the screen resumes. */
  fun refresh() {
    if (!state.value.visible || session.hasEnded()) return
    val request = ++generation
    mutable.update { it.copy(loading = true, error = null, now = clock()) }
    viewModelScope.launch {
      val result = repository.value.getReplacements(orderId)
      if (request != generation) return@launch
      when (result) {
        is RepositoryResult.Error ->
            mutable.update { it.copy(loading = false, error = result.error) }
        is RepositoryResult.Success -> {
          val answers = items.mapNotNull { item ->
            result.data[item.productId]?.let { ReplacementAnswer(item, it) }
          }
          mutable.update { it.copy(loading = false, answers = answers) }
          startCountdown()
          answers.forEach { loadPhoto(request, it.item.productId) }
        }
      }
    }
  }

  private suspend fun loadPhoto(request: Int, productId: String) {
    val photo = repository.value.loadReplacementPhoto(orderId, productId)
    if (request != generation) return
    // Without its photo the proposal can still be answered from its name and price.
    val bytes = (photo as? RepositoryResult.Success)?.data ?: return
    updateAnswer(productId) { it.copy(photo = ReferencePhoto(bytes)) }
  }

  // Refreshes [now] every tick until no proposal is waiting for an answer.
  private fun startCountdown() {
    countdown?.cancel()
    countdown = viewModelScope.launch {
      while (true) {
        val now = clock()
        mutable.update { it.copy(now = now) }
        if (state.value.answers.none { it.statusAt(now) == ReplacementStatus.PENDING }) break
        delay(REPLACEMENT_COUNTDOWN_TICK_MILLIS)
      }
    }
  }

  /**
   * Accepts ([accept] true) or declines the proposal for [productId] while no answer is known, even
   * when this device's clock says the deadline has passed: the server decides. Its reply replaces
   * the local status: EXPIRED when the answer was late, or the stored answer when one was already
   * given.
   */
  fun answer(productId: String, accept: Boolean) {
    val current = state.value
    val target = current.answers.firstOrNull { it.item.productId == productId } ?: return
    if (session.hasEnded() || !current.canAnswer || target.answering || !target.answerable) return
    val request = generation
    updateAnswer(productId) { it.copy(answering = true, error = null) }
    viewModelScope.launch {
      val result = repository.value.respondToReplacement(orderId, productId, accept)
      if (request != generation) return@launch
      updateAnswer(productId) {
        when (result) {
          is RepositoryResult.Success -> it.copy(answering = false, answeredStatus = result.data)
          is RepositoryResult.Error -> it.copy(answering = false, error = result.error)
        }
      }
    }
  }

  private fun updateAnswer(productId: String, change: (ReplacementAnswer) -> ReplacementAnswer) {
    mutable.update { state ->
      state.copy(
          answers = state.answers.map { if (it.item.productId == productId) change(it) else it }
      )
    }
  }

  private companion object {
    // Proposals exist only once the order is accepted; their outcome stays visible until handoff.
    val VISIBLE_STATUSES = setOf(OrderStatus.ACCEPTED, OrderStatus.READY_FOR_HANDOFF)
  }
}
