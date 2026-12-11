package com.commando.app.data.repository.common

// AI assistance: OpenAI Codex.
/** A repository outcome with domain-specific errors; cancellation is never an error payload. */
sealed interface RepositoryResult<out T, out E> {
  data class Success<out T>(val data: T) : RepositoryResult<T, Nothing>

  data class Error<out E>(val error: E) : RepositoryResult<Nothing, E>
}
