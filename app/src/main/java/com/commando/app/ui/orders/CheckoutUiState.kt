package com.commando.app.ui.orders

// AI assistance: Claude Code (checkout UI, #419).
import com.commando.app.data.repository.PaymentError
import com.commando.app.model.Order
import com.commando.app.model.OrderStatus
import com.commando.app.model.OrderTerms
import com.commando.app.model.Payment
import com.commando.app.model.PaymentMethod
import com.commando.app.model.PaymentStatus
import com.commando.app.model.Trip
import java.time.Instant

/**
 * What the checkout screen renders. It depends only on persisted models, so the screen is built and
 * tested independently of the checkout ViewModel and navigation.
 */
sealed interface CheckoutUiState {
  data object Loading : CheckoutUiState

  /**
   * A requester's persisted order, trip and payment. [error] is the latest request failure; it
   * never replaces the persisted [payment], so an uncertain result is never shown as confirmed.
   */
  data class Content(
      val order: Order,
      val trip: Trip,
      val payment: Payment?,
      val selectedMethod: PaymentMethod = payment?.method ?: PaymentMethod.TWINT,
      val processing: Boolean = false,
      val error: PaymentError? = null,
      /** Server-confirmed handoff from negotiation; never used to replace the persisted price. */
      val agreedTerms: OrderTerms? = null,
      /**
       * Negotiation is active but its handoff can no longer be verified (e.g. a paid receipt after
       * READY_FOR_HANDOFF). The trip's original location may be wrong, so it is not shown.
       */
      val handoffUnverified: Boolean = false,
      val providerMethods: Set<PaymentMethod>? = null,
      val providerNeedsRefresh: Boolean = false,
      val providerFailed: Boolean = false,
  ) : CheckoutUiState {
    val status: PaymentStatus?
      get() = payment?.status

    /** PENDING and UNCERTAIN keep their method; the screen only re-reads their status. */
    val methodLocked: Boolean
      get() = status == PaymentStatus.PENDING || status == PaymentStatus.UNCERTAIN

    val method: PaymentMethod
      get() =
          payment?.takeIf { methodLocked || status == PaymentStatus.CONFIRMED }?.method
              ?: selectedMethod

    /** An UNKNOWN failure may have committed server-side; re-read before offering another try. */
    val needsReconciliation: Boolean
      get() = error == PaymentError.UNKNOWN

    val deadlinePassed: Boolean
      get() = deadlinePassedAt(Instant.now())

    internal fun deadlinePassedAt(now: Instant): Boolean =
        error == PaymentError.PAYMENT_DEADLINE_PASSED ||
            order.paymentDueAt?.let { now >= it } == true

    /** Existing Stripe requests can reopen the same intent, including after a lost reply. */
    val canResumeProvider: Boolean
      get() =
          !deadlinePassed &&
              providerMethods != null &&
              !providerNeedsRefresh &&
              method in providerMethods

    /** Other errors (ineligible, denied, signed out) have their own states; retrying can't help. */
    val canPay: Boolean
      get() =
          !processing &&
              !deadlinePassed &&
              order.status == OrderStatus.ACCEPTED &&
              status != PaymentStatus.CONFIRMED &&
              (providerMethods == null || method in providerMethods || providerNeedsRefresh) &&
              (error == null ||
                  error in RETRYABLE_ERRORS ||
                  (error == PaymentError.UNKNOWN && canResumeProvider))
  }

  /** The viewer is not the requester, or the order can no longer be paid. */
  data object Ineligible : CheckoutUiState

  data object NotFound : CheckoutUiState

  data object SessionEnded : CheckoutUiState

  data object LoadFailed : CheckoutUiState
}

/** Rejections a new attempt may fix; UNKNOWN is reconciled by a status read instead. */
private val RETRYABLE_ERRORS =
    setOf(PaymentError.INVALID_DATA, PaymentError.NOT_CAPTURED, PaymentError.PAYMENT_METHOD_LIMIT)
