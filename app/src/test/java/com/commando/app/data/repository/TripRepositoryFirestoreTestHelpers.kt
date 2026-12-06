package com.commando.app.data.repository

import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.trips.TripResult

internal fun <T> TripResult<T>.successData(): T =
    when (this) {
      is RepositoryResult.Success -> data
      is RepositoryResult.Error -> error("Expected success, got $error")
    }

internal fun String.parseEmulatorHostAndPort(): Pair<String, Int> {
  val separatorIndex = lastIndexOf(':')
  check(separatorIndex > 0) { "Emulator host must have the form host:port" }
  return substring(0, separatorIndex) to substring(separatorIndex + 1).toInt()
}
