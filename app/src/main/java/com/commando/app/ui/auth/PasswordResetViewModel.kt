package com.commando.app.ui.auth

// AI assistance: Claude Code (#397).
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * @param sentTo Trimmed email of the last accepted request; non-null shows the neutral
 *   confirmation, which never says whether an account exists.
 */
data class PasswordResetUiState(
    val email: String = "",
    val emailError: FieldError? = null,
    val isLoading: Boolean = false,
    val error: AuthException? = null,
    val sentTo: String? = null,
)

/** Requests password-reset emails; never signs in, signs out or changes the session. */
class PasswordResetViewModel(private val repository: AuthRepository, initialEmail: String = "") :
    ViewModel() {
  private val mutableState = MutableStateFlow(PasswordResetUiState(email = initialEmail))
  /** The form and the last request's outcome; only this ViewModel changes it. */
  val uiState = mutableState.asStateFlow()

  /** Replaces the email and clears its errors; ignored while a request runs. */
  fun updateEmail(email: String) {
    val state = uiState.value
    if (!state.isLoading) {
      mutableState.value = state.copy(email = email, emailError = null, error = null)
    }
  }

  /** Sends the email, or sends it again from the confirmation; ignored while a request runs. */
  fun submit() {
    val state = uiState.value
    if (state.isLoading) return
    val email = state.email.trim()
    val emailError = validateEmail(email)
    // Set loading before launching so two clicks in the same frame cannot submit twice.
    mutableState.value =
        state.copy(emailError = emailError, error = null, isLoading = emailError == null)
    if (emailError != null) return
    viewModelScope.launch {
      val result = repository.sendPasswordResetEmail(email)
      val current = uiState.value
      mutableState.value =
          current.copy(
              isLoading = false,
              sentTo = if (result.isSuccess) email else current.sentTo,
              error =
                  result.exceptionOrNull()?.let {
                    it as? AuthException ?: AuthException.Unknown(it)
                  },
          )
    }
  }
}
