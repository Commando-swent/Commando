package com.commando.app.ui.session

// AI assistance: OpenAI Codex.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthRepository
import com.commando.app.model.authentication.CampusEligibility
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Session state consumed by the app's navigation root, independent of the login form. The
 * repository owns the session; navigation responds to [uiState] and clears its authenticated back
 * stack when the user becomes null.
 */
class SessionViewModel(private val repository: AuthRepository) : ViewModel() {
  private val mutableState = MutableStateFlow(SessionUiState(user = repository.currentUser))
  val uiState: StateFlow<SessionUiState> = mutableState.asStateFlow()

  // Account whose ID token was refreshed in this process; see init.
  private var refreshedUid: String? = null

  init {
    viewModelScope.launch {
      repository.observeAuthState().collect { user ->
        // Once per account: a token minted before verification is denied writes until it expires.
        if (user != null && user.uid != refreshedUid && CampusEligibility.isEligible(user)) {
          refreshedUid = user.uid
          launch { repository.reloadCurrentUser() }
        }
        mutableState.update { state ->
          state.copy(
              user = user,
              signOutError = if (user != state.user) null else state.signOutError,
          )
        }
      }
    }
  }

  /** Returns success so provider cleanup runs only after repository sign-out succeeds. */
  fun signOut(): Boolean {
    mutableState.update { it.copy(signOutError = null) }
    return try {
      repository
          .signOut()
          .onFailure { error ->
            mutableState.update {
              it.copy(signOutError = error as? AuthException ?: AuthException.Unknown(error))
            }
          }
          .isSuccess
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      mutableState.update {
        it.copy(signOutError = error as? AuthException ?: AuthException.Unknown(error))
      }
      false
    }
  }

  fun clearSignOutError() {
    mutableState.update { it.copy(signOutError = null) }
  }
}
