package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import com.commando.app.data.repository.orders.OrderNegotiationRepository
import com.commando.app.model.OfferStatus
import com.commando.app.model.PaymentStatus
import com.commando.app.model.totalCents

/** Connects the existing negotiation UI and checkout to the repository supplied by #551. */
data class OrderNegotiationIntegration(
    val repositoryFactory: (() -> String?) -> OrderNegotiationRepository,
)

/**
 * Display confirmed handoff only when it belongs to the order and fee loaded by checkout. A
 * confirmed payment stays readable as a receipt after the order moves on (for example to
 * READY_FOR_HANDOFF); the handoff is then marked unverified, so neither the agreed nor the trip's
 * original location is shown.
 */
internal fun CheckoutUiState.withNegotiation(state: OrderNegotiationState): CheckoutUiState {
  if (this !is CheckoutUiState.Content) return this
  val receipt = status == PaymentStatus.CONFIRMED
  val unverifiedReceipt = copy(agreedTerms = null, handoffUnverified = true)
  return when (state) {
    OrderNegotiationState.Loading -> if (receipt) unverifiedReceipt else CheckoutUiState.Loading
    OrderNegotiationState.SessionEnded -> CheckoutUiState.SessionEnded
    OrderNegotiationState.Unavailable ->
        if (receipt) unverifiedReceipt else CheckoutUiState.LoadFailed
    is OrderNegotiationState.Content -> {
      val confirmed = state.snapshot.order
      when {
        state.snapshot.status == OfferStatus.AGREED &&
            (state.snapshot.checkoutOrder != null ||
                (receipt && payment?.provider == "stripe" && confirmed.status == order.status)) &&
            confirmed.id == order.id &&
            confirmed.revision == order.revision &&
            confirmed.totalCents == order.totalCents ->
            copy(agreedTerms = state.snapshot.offer.terms, handoffUnverified = false)
        receipt && state.snapshot.order.id == order.id -> unverifiedReceipt
        else -> CheckoutUiState.Ineligible
      }
    }
  }
}
