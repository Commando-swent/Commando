package com.commando.app.ui.session

// AI assistance: OpenAI Codex.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthRepository
import com.commando.app.model.authentication.CampusEligibility
import com.commando.app.ui.common.runUiOperation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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

  private var sessionUid: String? = null
  private var sessionGeneration = 0L
  private var refreshed = false
  private var refreshStarted = false
  private var refreshJob: Job? = null

  init {
    viewModelScope.launch {
      repository.observeAuthState().collect { user ->
        if (user?.uid != sessionUid) {
          resetRefresh(user?.uid)
        }
        if (user != null && CampusEligibility.isEligible(user) && !refreshStarted) {
          refreshToken()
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

  private fun resetRefresh(uid: String?) {
    sessionGeneration++
    refreshJob?.cancel()
    refreshJob = null
    sessionUid = uid
    refreshed = false
    refreshStarted = false
    mutableState.update { it.copy(tokenRefreshError = null, isRefreshingToken = false) }
  }

  /** Retries a failed token refresh; active and successful refreshes are never duplicated. */
  fun retryTokenRefresh() {
    if (
        !refreshed &&
            refreshJob?.isActive != true &&
            repository.currentUser?.let(CampusEligibility::isEligible) == true
    ) {
      refreshToken()
    }
  }

  private fun refreshToken() {
    val generation = sessionGeneration
    refreshStarted = true
    mutableState.update { it.copy(isRefreshingToken = true) }
    refreshJob = viewModelScope.launch {
      try {
        // Bound automatic retries: reload can re-emit auth state, including on failure.
        repeat(3) { attempt ->
          val result = repository.reloadCurrentUser()
          currentCoroutineContext().ensureActive()
          if (generation != sessionGeneration) return@launch
          val error = result.exceptionOrNull()
          if (error is CancellationException) throw error
          if (result.isSuccess) {
            refreshed = true
            mutableState.update { it.copy(tokenRefreshError = null) }
            return@launch
          }
          if (attempt < 2) delay(1_000L)
          else
              mutableState.update {
                it.copy(tokenRefreshError = error as? AuthException ?: AuthException.Unknown(error))
              }
        }
      } finally {
        if (generation == sessionGeneration) {
          mutableState.update { it.copy(isRefreshingToken = false) }
        }
      }
    }
  }

  /** Returns success so provider cleanup runs only after repository sign-out succeeds. */
  fun signOut(): Boolean {
    mutableState.update { it.copy(signOutError = null) }
    return runUiOperation(
        onFailure = { error ->
          mutableState.update {
            it.copy(signOutError = error as? AuthException ?: AuthException.Unknown(error))
          }
          false
        }
    ) {
      repository
          .signOut()
          .onSuccess { resetRefresh(null) }
          .onFailure { error ->
            mutableState.update {
              it.copy(signOutError = error as? AuthException ?: AuthException.Unknown(error))
            }
          }
          .isSuccess
    }
  }

  fun clearSignOutError() {
    mutableState.update { it.copy(signOutError = null) }
  }
}
