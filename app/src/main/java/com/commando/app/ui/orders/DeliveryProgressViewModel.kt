package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.DeliveryProgressRepository
import com.commando.app.data.repository.DeliveryStage
import com.commando.app.data.repository.OrderResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** Only confirmed progress is displayed; reconnect reattaches the server listener. */
class DeliveryProgressViewModel(
    private val orderId: String,
    private val repository: DeliveryProgressRepository,
    private val currentUserId: () -> String?,
    sessionChanges: Flow<String?>,
    private val online: StateFlow<Boolean>,
) : ViewModel() {
  private val refresh = MutableStateFlow(0)
  private val user = currentUserId()
  private var ended = user == null
  private val mutable = MutableStateFlow(DeliveryProgressState())
  val state = mutable.asStateFlow()

  init {
    viewModelScope.launch {
      sessionChanges.collect {
        if (it != user) {
          ended = true
          mutable.value = DeliveryProgressState()
        }
      }
    }
    viewModelScope.launch {
      online
          .combine(refresh) { connected, _ -> connected }
          .collectLatest { connected ->
            mutable.value = mutable.value.copy(online = connected, confirmed = false)
            if (connected && validSession())
                repository.observe(orderId).collect { result ->
                  if (validSession())
                      mutable.value =
                          when (result) {
                            is OrderResult.Success ->
                                mutable.value.copy(
                                    stage = result.data,
                                    confirmed = true,
                                    failed = false,
                                )
                            is OrderResult.Error ->
                                mutable.value.copy(stage = null, confirmed = false, failed = true)
                          }
                }
          }
    }
  }

  /** Reattaches a failed read without repeating a mutation. */
  fun retry() {
    if (validSession()) refresh.value++
  }

  private fun validSession() = !ended && currentUserId() == user

  /**
   * Duplicate taps and offline writes are blocked; uncertain writes are retried by target state.
   */
  fun update(stage: DeliveryStage) {
    if (!validSession() || !online.value || !state.value.confirmed || state.value.busy) return
    mutable.value = state.value.copy(busy = true, failed = false)
    viewModelScope.launch {
      val success =
          try {
            repository.update(orderId, stage) is OrderResult.Success
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            false
          }
      if (validSession()) mutable.value = state.value.copy(busy = false, failed = !success)
    }
  }
}

/** Read state never predicts success from the callable response. */
data class DeliveryProgressState(
    val stage: DeliveryStage? = null,
    val confirmed: Boolean = false,
    val busy: Boolean = false,
    val failed: Boolean = false,
    val online: Boolean = false,
)
