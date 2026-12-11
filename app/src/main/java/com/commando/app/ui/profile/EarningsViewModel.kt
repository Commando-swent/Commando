package com.commando.app.ui.profile

// AI assistance: OpenAI Codex (#571).
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.payments.EarningsRepository
import com.commando.app.data.repository.payments.EarningsStatus
import com.commando.app.data.repository.payments.OrderEarnings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Loading, failure, or a verified earnings history for the current session. */
internal sealed interface EarningsState {
  data object Loading : EarningsState

  data object Unavailable : EarningsState

  data class Content(val orders: List<OrderEarnings>) : EarningsState {
    val totalCents: Long = orders.sumOf(OrderEarnings::amountCents)
    val pendingCents: Long =
        orders.filter { it.status == EarningsStatus.PENDING }.sumOf(OrderEarnings::amountCents)
  }
}

/** Refreshes the earnings shown in Profile without retaining results across route sessions. */
internal class EarningsViewModel(private val repository: EarningsRepository) : ViewModel() {
  private val state = MutableStateFlow<EarningsState>(EarningsState.Loading)
  val uiState = state.asStateFlow()
  private var refreshing = false

  fun refresh() {
    if (refreshing) return
    refreshing = true
    state.value = EarningsState.Loading
    viewModelScope.launch {
      try {
        state.value = EarningsState.Content(repository.load())
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        state.value = EarningsState.Unavailable
      } finally {
        refreshing = false
      }
    }
  }
}
