package com.commando.app.ui.orders

// AI assistance: OpenAI Codex; adapted from the existing #407 refund controller.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.PaymentResult
import com.commando.app.model.*
import com.commando.app.ui.common.runUiOperation
import com.commando.app.ui.session.SessionGuard
import kotlinx.coroutines.*

/** Refund feedback belongs to the currently authorized Order Details content. */
sealed interface RefundUiState {
  data object Hidden : RefundUiState

  data object Loading : RefundUiState

  data class Unavailable(val error: PaymentError) : RefundUiState

  data class Content(
      val payment: Payment,
      val refund: Refund?,
      val processing: Boolean = false,
      val error: PaymentError? = null,
  ) : RefundUiState
}

/** Reuses the screen's payment read; only confirmed refunds authorize paid cancellation. */
internal class OrderRefundController(
    private val orderId: String,
    private val repository: PaymentRepository,
    currentUserId: () -> String?,
    private val scope: CoroutineScope,
    private val publish: (RefundUiState) -> Unit,
) {
  private val session = SessionGuard(currentUserId)
  private var read: Job? = null
  private var processing = false
  private var ended = false
  private var current: RefundUiState = RefundUiState.Hidden

  fun cancelRead() {
    read?.cancel()
  }

  fun endSession() {
    ended = true
    cancelRead()
    current = RefundUiState.Hidden
  }

  /** Loads only the refund; [payment] is the existing server-confirmed payment result. */
  fun load(payment: PaymentResult<Payment?>, showEmpty: Boolean) {
    if (processing || !active()) return
    cancelRead()
    emit(RefundUiState.Loading)
    read = scope.launch {
      val result = safely { snapshot(payment, showEmpty) }
      currentCoroutineContext().ensureActive()
      emit(result)
    }
  }

  /** Reconciles first; pending/uncertain operations are never submitted again. */
  suspend fun beforeCancellation(payment: PaymentResult<Payment?>): Boolean {
    if (processing || !active()) return false
    processing = true
    cancelRead()
    return try {
      val result = safely {
        when (val saved = snapshot(payment, true, cancelling = true)) {
          is RefundUiState.Content -> settle(saved)
          else -> saved
        }
      }
      currentCoroutineContext().ensureActive()
      if (!active()) false
      else {
        emit(result)
        result == RefundUiState.Hidden ||
            (result is RefundUiState.Content &&
                result.error == null &&
                result.refund?.status == RefundStatus.CONFIRMED)
      }
    } finally {
      processing = false
      (current as? RefundUiState.Content)
          ?.takeIf { it.processing }
          ?.let { emit(it.copy(processing = false)) }
    }
  }

  private suspend fun settle(saved: RefundUiState.Content): RefundUiState {
    if (saved.payment.status != PaymentStatus.CONFIRMED)
        return saved.copy(error = PaymentError.NOT_CAPTURED)
    if (
        saved.refund?.status in
            listOf(RefundStatus.CONFIRMED, RefundStatus.PENDING, RefundStatus.UNCERTAIN)
    )
        return saved
    if (!active()) return RefundUiState.Hidden
    if (!repository.supportsRefundRequests)
        return RefundUiState.Unavailable(PaymentError.INELIGIBLE)
    emit(saved.copy(processing = true))
    return when (val result = repository.refundForCancellation(orderId)) {
      is RepositoryResult.Success -> saved.copy(refund = result.data)
      is RepositoryResult.Error -> saved.copy(error = result.error)
    }
  }

  private suspend fun snapshot(
      payment: PaymentResult<Payment?>,
      showEmpty: Boolean,
      cancelling: Boolean = false,
  ): RefundUiState =
      when (payment) {
        is RepositoryResult.Error -> RefundUiState.Unavailable(payment.error)
        is RepositoryResult.Success -> {
          val paid = payment.data
          when {
            paid == null || paid.status == PaymentStatus.FAILED -> RefundUiState.Hidden
            paid.status != PaymentStatus.CONFIRMED ->
                if (cancelling) RefundUiState.Content(paid, null) else RefundUiState.Hidden
            else ->
                when (val refund = repository.getRefund(orderId)) {
                  is RepositoryResult.Error -> RefundUiState.Unavailable(refund.error)
                  is RepositoryResult.Success ->
                      if (refund.data == null && !showEmpty) RefundUiState.Hidden
                      else RefundUiState.Content(paid, refund.data)
                }
          }
        }
      }

  private suspend fun safely(action: suspend () -> RefundUiState): RefundUiState =
      runUiOperation(onFailure = { _ -> RefundUiState.Unavailable(PaymentError.UNKNOWN) }) {
        action()
      }

  private fun emit(state: RefundUiState) {
    if (active()) {
      current = state
      publish(state)
    }
  }

  private fun active() = !ended && !session.initialUserId.isNullOrBlank() && !session.hasEnded()
}
