package com.commando.app.ui.orders

// AI assistance: OpenAI Codex; Claude Code split this ViewModel out of the screen after review.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderProblemRepository
import com.commando.app.model.MAX_PROBLEM_DESCRIPTION_LENGTH
import com.commando.app.model.OrderProblem
import com.commando.app.model.OrderStatus
import com.commando.app.model.ProblemType
import com.commando.app.model.REPORTABLE_ORDER_STATUSES
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** The part of the order the problem panel depends on: its status and whether it is confirmed. */
data class ProblemOrder(val status: OrderStatus, val live: Boolean)

/**
 * Problem panel state.
 *
 * @property report the server-confirmed report, kept when a later read fails.
 * @property ready true once the current read is confirmed by the server.
 * @property busy true while a report is being sent.
 * @property failed true when the last read or report could not be confirmed.
 * @property online false while the device has no connection; refreshing is then pointless.
 * @property visible whether the panel is shown: a report exists or the order can be reported.
 * @property canReport whether the form is offered: no report and a confirmed reportable order.
 */
data class ProblemState(
    val report: OrderProblem? = null,
    val ready: Boolean = false,
    val busy: Boolean = false,
    val failed: Boolean = false,
    val online: Boolean = true,
    val visible: Boolean = false,
    val canReport: Boolean = false,
)

/** Read and submission state is destroyed with its authenticated navigation entry. */
class OrderProblemViewModel(
    private val orderId: String,
    private val repository: OrderProblemRepository,
    private val identity: () -> String?,
    sessions: Flow<String?>,
    private val online: StateFlow<Boolean>,
    order: Flow<ProblemOrder?> = flowOf(null),
) : ViewModel() {
  private val user = identity()
  private var ended = user == null
  private var current: ProblemOrder? = null
  private val refresh = MutableStateFlow(0)
  private val mutable = MutableStateFlow(ProblemState())
  val state = mutable.asStateFlow()

  init {
    viewModelScope.launch {
      sessions.collect {
        if (it != user) {
          ended = true
          mutable.value = ProblemState()
        }
      }
    }
    viewModelScope.launch {
      order.collect {
        current = it
        if (valid()) update { state -> state }
      }
    }
    viewModelScope.launch {
      online
          .combine(refresh) { connected, _ -> connected }
          .collectLatest { connected ->
            update { it.copy(ready = false, online = connected) }
            if (connected && valid())
                repository.observe(orderId).collect { result ->
                  if (valid())
                      update { state ->
                        when (result) {
                          is RepositoryResult.Success ->
                              state.copy(
                                  report = result.data,
                                  ready = true,
                                  failed = result.data == null && state.failed,
                              )
                          // Keep the last confirmed report: a failed read does not erase it.
                          is RepositoryResult.Error -> state.copy(ready = false, failed = true)
                        }
                      }
                }
          }
    }
  }

  private fun valid() = !ended && identity() == user

  /** Applies [change] and recomputes what the panel may show for the current order. */
  private fun update(change: (ProblemState) -> ProblemState) {
    val next = change(mutable.value)
    val reportable = current?.status in REPORTABLE_ORDER_STATUSES
    mutable.value =
        next.copy(
            visible = next.report != null || reportable,
            canReport = next.report == null && reportable && current?.live == true,
        )
  }

  /** Reloads the confirmed report, for example after a failed read. */
  fun retry() {
    if (valid()) refresh.value++
  }

  /**
   * Sends a report once the current read is confirmed and no report exists yet, then reloads it.
   * Invalid input, offline state or a second tap while busy are ignored.
   */
  fun report(type: ProblemType, description: String) {
    if (
        !valid() ||
            !online.value ||
            !state.value.ready ||
            state.value.busy ||
            state.value.report != null ||
            description.isBlank() ||
            description.length > MAX_PROBLEM_DESCRIPTION_LENGTH
    )
        return
    update { it.copy(busy = true) }
    viewModelScope.launch {
      val success =
          try {
            repository.report(orderId, type, description) is RepositoryResult.Success
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            false
          }
      if (valid()) {
        update { it.copy(busy = false, failed = !success) }
        retry()
      }
    }
  }
}
