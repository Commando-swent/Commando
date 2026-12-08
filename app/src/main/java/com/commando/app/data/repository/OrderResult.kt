package com.commando.app.data.repository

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

sealed class OrderResult<out T> {
  data class Success<T>(val data: T) : OrderResult<T>()

  data class Error(val error: OrderError) : OrderResult<Nothing>()
}
