package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Prevent displaying an agreement against a different payment order.
import com.commando.app.model.OfferStatus
import com.commando.app.model.OrderStatus
import com.commando.app.model.Payment
import com.commando.app.model.PaymentMethod
import com.commando.app.model.PaymentStatus
import com.commando.app.model.totalCents
import org.junit.Assert.assertEquals
import org.junit.Test

class NegotiatedCheckoutTest {
  private val snapshot =
      NegotiationFixture.snapshot.let {
        it.copy(status = OfferStatus.AGREED, order = it.order.copy(status = OrderStatus.ACCEPTED))
      }
  private val checkout = CheckoutUiState.Content(snapshot.order, snapshot.trip, null)
  private val offer = OrderNegotiationState.Content(snapshot, snapshot.order.requesterId)
  private val paidCheckout =
      checkout.copy(
          payment =
              Payment(
                  snapshot.order.id,
                  snapshot.order.id,
                  snapshot.order.requesterId,
                  snapshot.order.totalCents,
                  PaymentMethod.TWINT,
                  PaymentStatus.CONFIRMED,
              )
      )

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
  fun confirmedReceiptStaysReadableAfterTheOrderMovesToHandoff() {
    val handoff = snapshot.order.copy(status = OrderStatus.READY_FOR_HANDOFF)
    val paid = paidCheckout.copy(order = handoff)
    assertEquals(
        paid.copy(handoffUnverified = true),
        paid.withNegotiation(offer.copy(snapshot = snapshot.copy(order = handoff))),
    )
  }

  @Test
  fun stripeReceiptShowsOnlyTheMatchingAgreedRevisionAfterHandoff() {
    val handoff = snapshot.order.copy(status = OrderStatus.READY_FOR_HANDOFF)
    val paid =
        paidCheckout.copy(
            order = handoff,
            payment = paidCheckout.payment!!.copy(provider = "stripe"),
        )
    val persisted = offer.copy(snapshot = snapshot.copy(order = handoff))
    assertEquals(paid.copy(agreedTerms = snapshot.offer.terms), paid.withNegotiation(persisted))

    val changed = handoff.copy(revision = handoff.revision + 1)
    assertEquals(
        paid.copy(handoffUnverified = true),
        paid.withNegotiation(persisted.copy(snapshot = snapshot.copy(order = changed))),
    )
    assertEquals(
        paid.copy(handoffUnverified = true),
        paid.withNegotiation(
            persisted.copy(
                snapshot = snapshot.copy(order = handoff.copy(status = OrderStatus.DELIVERED))
            )
        ),
    )
  }

  @Test
  fun confirmedReceiptDropsTheAgreedHandoffWhenItCannotBeVerified() {
    val paid = paidCheckout.copy(agreedTerms = snapshot.offer.terms)
    val handoff = snapshot.order.copy(status = OrderStatus.READY_FOR_HANDOFF)
    val moved = offer.copy(snapshot = snapshot.copy(order = handoff))
    assertEquals(
        paid.copy(agreedTerms = null, handoffUnverified = true),
        paid.withNegotiation(moved),
    )
  }

  @Test
  fun confirmedReceiptStaysReadableWhileTheAgreementReloads() {
    val unverified = paidCheckout.copy(handoffUnverified = true)
    assertEquals(unverified, paidCheckout.withNegotiation(OrderNegotiationState.Loading))
    assertEquals(unverified, paidCheckout.withNegotiation(OrderNegotiationState.Unavailable))
  }

  @Test
  fun confirmedReceiptForAnotherOrderIsIneligible() {
    val other = offer.copy(snapshot = snapshot.copy(order = snapshot.order.copy(id = "other")))
    assertEquals(CheckoutUiState.Ineligible, paidCheckout.withNegotiation(other))
  }

  @Test
  fun paymentFailureRemainsVisible() {
    assertEquals(CheckoutUiState.LoadFailed, CheckoutUiState.LoadFailed.withNegotiation(offer))
  }
}
