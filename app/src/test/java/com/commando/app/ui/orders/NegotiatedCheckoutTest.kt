package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Prevent displaying an agreement against a different payment order.
import com.commando.app.model.OfferStatus
import com.commando.app.model.OrderStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class NegotiatedCheckoutTest {
  private val snapshot =
      NegotiationFixture.snapshot.let {
        it.copy(status = OfferStatus.AGREED, order = it.order.copy(status = OrderStatus.ACCEPTED))
      }
  private val checkout = CheckoutUiState.Content(snapshot.order, snapshot.trip, null)
  private val offer = OrderNegotiationState.Content(snapshot, snapshot.order.requesterId)

  @Test
  fun confirmedHandoffPreservesThePersistedOrder() {
    assertEquals(checkout.copy(agreedTerms = snapshot.offer.terms), checkout.withNegotiation(offer))
  }

  @Test
  fun differentOrderCannotDisplayTheAgreement() {
    assertEquals(
        CheckoutUiState.Ineligible,
        checkout.copy(order = snapshot.order.copy(id = "other")).withNegotiation(offer),
    )
  }

  @Test
  fun changedPersistedFeeCannotDisplayTheAgreement() {
    assertEquals(
        CheckoutUiState.Ineligible,
        checkout.copy(order = snapshot.order.copy(commissionCents = 999)).withNegotiation(offer),
    )
  }

  @Test
  fun unacceptedOfferCannotReachPayment() {
    assertEquals(
        CheckoutUiState.Ineligible,
        checkout.withNegotiation(offer.copy(snapshot = snapshot.copy(status = OfferStatus.OPEN))),
    )
  }

  @Test
  fun loadingAgreementHidesPayment() {
    assertEquals(CheckoutUiState.Loading, checkout.withNegotiation(OrderNegotiationState.Loading))
  }

  @Test
  fun unavailableAgreementHidesPayment() {
    assertEquals(
        CheckoutUiState.LoadFailed,
        checkout.withNegotiation(OrderNegotiationState.Unavailable),
    )
  }

  @Test
  fun endedSessionHidesConfirmedHandoff() {
    assertEquals(
        CheckoutUiState.SessionEnded,
        checkout.withNegotiation(OrderNegotiationState.SessionEnded),
    )
  }

  @Test
  fun paymentFailureRemainsVisible() {
    assertEquals(CheckoutUiState.LoadFailed, CheckoutUiState.LoadFailed.withNegotiation(offer))
  }
}
