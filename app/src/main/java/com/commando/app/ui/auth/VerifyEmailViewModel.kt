package com.commando.app.ui.auth

// AI assistance: Claude Code (#529).
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthRepository
import com.commando.app.model.authentication.CampusEligibility
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class VerifyEmailNotice {
  SENT,
  NOT_VERIFIED,
}

enum class VerifyEmailAction {
  CHECK,
  RESEND,
}

/** [isCampusEmail] false means the account can never qualify; only switching account helps. */
data class VerifyEmailUiState(
    val email: String? = null,
    val isCampusEmail: Boolean = true,
    val pending: VerifyEmailAction? = null,
    val notice: VerifyEmailNotice? = null,
    val error: AuthException? = null,
) {
  val isLoading
    get() = pending != null
}

/** Gate for a signed-in, not yet eligible account; navigation recreates it per account. */
class VerifyEmailViewModel(private val repository: AuthRepository) : ViewModel() {
  private val email = repository.currentUser?.email
  private val mutableState =
      MutableStateFlow(VerifyEmailUiState(email, CampusEligibility.isCampusEmail(email)))
  val uiState: StateFlow<VerifyEmailUiState> = mutableState.asStateFlow()

  /** Sends a verification link, showing SENT only on success. Ignores calls while busy. */
  fun resend() =
      perform(VerifyEmailAction.RESEND) {
        repository.sendEmailVerification().map { VerifyEmailNotice.SENT }
      }

  /**
   * Reloads verification and the token. Session observation leaves this screen only for an eligible
   * campus account; otherwise shows NOT_VERIFIED. Ignores calls while busy.
   */
  fun checkVerified() =
      perform(VerifyEmailAction.CHECK) {
        repository.reloadCurrentUser().map { user ->
          if (user != null && CampusEligibility.isEligible(user)) null
          else VerifyEmailNotice.NOT_VERIFIED
        }
      }

  /**
   * Signs out unless busy. Returns true only on success so the caller can clear the Google account
   * picker; on failure, retains this screen and exposes the repository error.
   */
  fun useDifferentEmail(): Boolean {
    if (uiState.value.isLoading) return false
    val result = repository.signOut()
    mutableState.value = uiState.value.copy(error = result.exceptionOrNull() as AuthException?)
    return result.isSuccess
  }

  private fun perform(
      pending: VerifyEmailAction,
      action: suspend () -> Result<VerifyEmailNotice?>,
  ) {
    if (uiState.value.isLoading) return
    // Set before launching so a double tap cannot send two emails.
    mutableState.value = uiState.value.copy(pending = pending, notice = null, error = null)
    viewModelScope.launch {
      val result = action()
      mutableState.value =
          uiState.value.copy(
              pending = null,
              notice = result.getOrNull(),
              error = result.exceptionOrNull() as AuthException?,
          )
    }
  }
}
