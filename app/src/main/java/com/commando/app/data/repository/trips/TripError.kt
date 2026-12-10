package com.commando.app.data.repository.trips

import com.commando.app.data.repository.common.RepositoryResult

// AI assistance: Claude Code for the trip transition errors (#233, #449).
sealed class TripError {
  data object NotFound : TripError()

  data object NetworkError : TripError()

  data object PermissionDenied : TripError()

  data object InvalidData : TripError()

  data object Unknown : TripError()

  /**
   * The stored status is neither the transition's source nor its target, e.g. completing a
   * PUBLISHED trip.
   */
  data object InvalidTransition : TripError()

  /**
   * Completion or cancellation refused: an order of the trip is still PENDING, ACCEPTED or
   * READY_FOR_HANDOFF.
   */
  data object OrdersStillOpen : TripError()

  /** Another of the user's saved searches already has this name, ignoring case and spaces. */
  data object DuplicateName : TripError()
}

/** Typed trip outcome using the shared result implementation. */
typealias TripResult<T> = RepositoryResult<T, TripError>
