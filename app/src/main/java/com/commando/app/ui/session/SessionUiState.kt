package com.commando.app.ui.session

// AI assistance: OpenAI Codex.
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthUser

/**
 * Session and recovery feedback. A refresh error remains visible while retrying and clears after
 * success or a session change. [isRefreshingToken] also covers the automatic attempts.
 */
data class SessionUiState(
    val user: AuthUser? = null,
    val signOutError: AuthException? = null,
    val tokenRefreshError: AuthException? = null,
    val isRefreshingToken: Boolean = false,
)
