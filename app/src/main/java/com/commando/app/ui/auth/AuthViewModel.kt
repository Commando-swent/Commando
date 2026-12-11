package com.commando.app.ui.auth

// AI assistance: Claude Code (#397).
import android.util.Patterns
import androidx.credentials.Credential
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthRepository
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.CampusEligibility
import com.commando.app.ui.common.runUiOperation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class AuthMode {
  LOGIN,
  SIGN_UP,
}

enum class FieldError {
  REQUIRED,
  INVALID_EMAIL,
  NOT_CAMPUS_EMAIL,
  PASSWORD_MISMATCH,
}

/** Shared check for the trimmed email of every authentication form. */
internal fun validateEmail(email: String): FieldError? =
    when {
      email.isBlank() -> FieldError.REQUIRED
      !Patterns.EMAIL_ADDRESS.matcher(email).matches() -> FieldError.INVALID_EMAIL
      else -> null
    }

data class AuthUiState(
    val mode: AuthMode = AuthMode.LOGIN,
    val fullName: String = "",
    val email: String = "",
    val password: String = "",
    val confirmation: String = "",
    val fullNameError: FieldError? = null,
    val emailError: FieldError? = null,
    val passwordError: FieldError? = null,
    val confirmationError: FieldError? = null,
    val isLoading: Boolean = false,
    val authError: AuthException? = null,
    val user: AuthUser? = null,
)

/**
 * Form state shared by login and sign-up; the repository owns authentication and sessions.
 *
 * @param repository Shared authentication/session boundary.
 * @param initialMode Form selected on Welcome, applied only when this ViewModel is created.
 */
class AuthViewModel(
    private val repository: AuthRepository,
    initialMode: AuthMode = AuthMode.LOGIN,
) : ViewModel() {
  private val mutableState = MutableStateFlow(AuthUiState(mode = initialMode))
  val uiState = mutableState.asStateFlow()

  fun updateFullName(fullName: String) = edit { copy(fullName = fullName, fullNameError = null) }

  fun updateEmail(email: String) = edit { copy(email = email, emailError = null) }

  fun updatePassword(password: String) = edit {
    copy(password = password, passwordError = null, confirmationError = null)
  }

  fun updateConfirmation(confirmation: String) = edit {
    copy(confirmation = confirmation, confirmationError = null)
  }

  fun switchMode(mode: AuthMode) {
    if (mode != uiState.value.mode) {
      edit { AuthUiState(mode = mode, email = email) }
    }
  }

  private fun edit(change: AuthUiState.() -> AuthUiState) {
    val state = uiState.value
    if (!state.isLoading && state.user == null) {
      mutableState.value = state.change().copy(authError = null)
    }
  }

  fun submitEmail() {
    val state = uiState.value
    if (state.isLoading || state.user != null) return
    val email = state.email.trim()
    val checked =
        state.copy(
            fullNameError =
                if (state.mode == AuthMode.SIGN_UP && state.fullName.isBlank()) FieldError.REQUIRED
                else null,
            emailError =
                validateEmail(email)
                    ?: FieldError.NOT_CAMPUS_EMAIL.takeIf {
                      state.mode == AuthMode.SIGN_UP && !CampusEligibility.isCampusEmail(email)
                    },
            passwordError = if (state.password.isBlank()) FieldError.REQUIRED else null,
            confirmationError =
                when {
                  state.mode == AuthMode.LOGIN -> null
                  state.confirmation.isBlank() -> FieldError.REQUIRED
                  state.confirmation != state.password -> FieldError.PASSWORD_MISMATCH
                  else -> null
                },
            authError = null,
        )
    mutableState.value = checked
    if (
        checked.fullNameError != null ||
            checked.emailError != null ||
            checked.passwordError != null ||
            checked.confirmationError != null
    )
        return
    authenticate {
      if (state.mode == AuthMode.SIGN_UP) {
        repository.signUpWithEmail(email, state.password, state.fullName.trim()).getOrThrow()
      } else {
        repository.signInWithEmail(email, state.password).getOrThrow()
      }
    }
  }

  /** Credential acquisition is injected by the UI; null means the account picker was dismissed. */
  fun signInWithGoogle(requestCredential: suspend () -> Credential?) {
    authenticate { requestCredential()?.let { repository.signInWithGoogle(it).getOrThrow() } }
  }

  private fun authenticate(operation: suspend () -> AuthUser?) {
    val state = uiState.value
    if (state.isLoading || state.user != null) return
    // Set this before launching so even two clicks in the same UI frame cannot submit twice.
    mutableState.value = state.copy(isLoading = true, authError = null)
    viewModelScope.launch {
      try {
        runUiOperation(
            onFailure = { error ->
              mutableState.value =
                  uiState.value.copy(
                      authError = error as? AuthException ?: AuthException.Unknown(error)
                  )
            }
        ) {
          val user = operation()
          if (user != null) {
            mutableState.value = uiState.value.copy(user = user, password = "", confirmation = "")
          }
        }
      } finally {
        mutableState.value = uiState.value.copy(isLoading = false)
      }
    }
  }
}
