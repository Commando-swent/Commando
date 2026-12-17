package com.commando.app.data.repository.orders

import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.model.Order

sealed class OrderError {
  /** The order cannot currently be closed for nonpayment. Refresh its status. */
  data object ExpiryUnavailable : OrderError()

  data object NotAuthenticated : OrderError()

  data object NotFound : OrderError()

  data object PermissionDenied : OrderError()

  data object InvalidData : OrderError()

  /** Creation was rejected because the authenticated requester owns the persisted trip. */
  data object OwnTrip : OrderError()

  /**
   * The persisted trip no longer accepts new orders, including trips awaiting counter migration.
   */
  data object TripUnavailable : OrderError()

  /** Acceptance lost the last-place race or the trip was already full. */
  data object TripFull : OrderError()

  /**
   * An authorized operation conflicts with persisted status or revision; the order need not be
   * terminal.
   */
  data class AlreadyDecided(val persistedOrder: Order) : OrderError()

  /** Handoff needs a confirmed, unrefunded payment matching the stored order and total (#420). */
  data object PaymentNotConfirmed : OrderError()

  /** A replacement still awaits the requester’s answer. */
  data object HandoffReplacementPending : OrderError()

  /** Stripe has yet to confirm the refund of the difference. */
  data object HandoffRefundPending : OrderError()

  /** Stripe reported a definitive failure for the refund of the difference. */
  data object HandoffRefundFailed : OrderError()

  /** The requester history could not be confirmed by the server. */
  data object NetworkError : OrderError()

  data object Unknown : OrderError()
}

/** Typed order outcome using the shared result implementation. */
typealias OrderResult<T> = RepositoryResult<T, OrderError>
