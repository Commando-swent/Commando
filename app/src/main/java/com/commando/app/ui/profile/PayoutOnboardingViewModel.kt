package com.commando.app.ui.profile

// AI assistance: OpenAI Codex (#484).
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.PayoutOnboarding
import com.commando.app.data.repository.PayoutOnboardingRepository
import com.commando.app.data.repository.PayoutSetupStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Keeps the last verified provider state when a refresh fails. */
internal data class PayoutOnboardingState(
    val status: PayoutSetupStatus? = null,
    val busy: Boolean = false,
    val unavailable: Boolean = false,
    val onboardingUrl: String? = null,
)

/** Coordinates setup, refreshing and the single-use browser handoff. */
internal class PayoutOnboardingViewModel(private val repository: PayoutOnboardingRepository) :
    ViewModel() {
  private val state = MutableStateFlow(PayoutOnboardingState())
  val uiState = state.asStateFlow()

  /** Recheck Stripe each time the destination returns to the foreground. */
  fun refresh() = load { PayoutOnboarding(repository.status(), null) }

  /** Request a fresh link even when a previous visit to Stripe was interrupted. */
  fun startOrResume() = load { repository.startOrResume() }

  /** Clear the URL so recomposition or rotation cannot reopen the same onboarding link. */
  fun linkHandled(opened: Boolean) {
    state.update { it.copy(onboardingUrl = null, unavailable = !opened) }
  }

  private fun load(operation: suspend () -> PayoutOnboarding) {
    if (state.value.busy || state.value.onboardingUrl != null) return
    state.update { it.copy(busy = true, unavailable = false) }
    viewModelScope.launch {
      try {
        val result = operation()
        state.value =
            PayoutOnboardingState(status = result.status, onboardingUrl = result.onboardingUrl)
      } catch (error: CancellationException) {
        throw error
      } catch (_: Exception) {
        state.update { it.copy(busy = false, unavailable = true) }
      }
    }
  }
}
