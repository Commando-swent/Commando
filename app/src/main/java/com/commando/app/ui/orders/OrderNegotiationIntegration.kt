package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import com.commando.app.data.repository.OrderNegotiationRepository
import com.commando.app.model.PaymentStatus

/** Opt-in until #487 supplies persistence. Uses the existing payment route when configured. */
data class OrderNegotiationIntegration(
    val repositoryFactory: (() -> String?) -> OrderNegotiationRepository,
)

/**
 * Display confirmed handoff only when it belongs to the order and fee loaded by checkout. A
 * confirmed payment stays readable as a receipt after the order moves on (for example to
 * READY_FOR_HANDOFF); the agreed handoff is then hidden because it can no longer be verified.
 */
internal fun CheckoutUiState.withNegotiation(state: OrderNegotiationState): CheckoutUiState {
  if (this !is CheckoutUiState.Content) return this
  val receipt = status == PaymentStatus.CONFIRMED
  return when (state) {
    OrderNegotiationState.Loading -> if (receipt) this else CheckoutUiState.Loading
    OrderNegotiationState.SessionEnded -> CheckoutUiState.SessionEnded
    OrderNegotiationState.Unavailable -> if (receipt) this else CheckoutUiState.LoadFailed
    is OrderNegotiationState.Content -> {
      val confirmed = state.snapshot.checkoutOrder
      when {
        confirmed?.id == order.id && confirmed.commissionCents == order.commissionCents ->
            copy(agreedTerms = state.snapshot.offer.terms)
        receipt && state.snapshot.order.id == order.id -> copy(agreedTerms = null)
        else -> CheckoutUiState.Ineligible
      }
    }
  }
}
