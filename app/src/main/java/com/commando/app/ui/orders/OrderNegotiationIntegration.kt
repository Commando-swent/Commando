package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import com.commando.app.data.repository.OrderNegotiationRepository

/** Opt-in until #487 supplies persistence. Uses the existing payment route when configured. */
data class OrderNegotiationIntegration(
    val repositoryFactory: (() -> String?) -> OrderNegotiationRepository,
)

/** Display confirmed handoff only when it belongs to the order and fee loaded by checkout. */
internal fun CheckoutUiState.withNegotiation(state: OrderNegotiationState): CheckoutUiState {
  if (this !is CheckoutUiState.Content) return this
  return when (state) {
    OrderNegotiationState.Loading -> CheckoutUiState.Loading
    OrderNegotiationState.SessionEnded -> CheckoutUiState.SessionEnded
    OrderNegotiationState.Unavailable -> CheckoutUiState.LoadFailed
    is OrderNegotiationState.Content -> {
      val confirmed = state.snapshot.checkoutOrder
      if (confirmed?.id != order.id || confirmed.commissionCents != order.commissionCents)
          CheckoutUiState.Ineligible
      else copy(agreedTerms = state.snapshot.offer.terms)
    }
  }
}
