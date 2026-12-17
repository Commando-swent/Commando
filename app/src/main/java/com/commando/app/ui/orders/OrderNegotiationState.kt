package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import com.commando.app.model.*
import java.time.Instant

/** Feedback is separate from the last confirmed offer; failures never imply acceptance. */
enum class NegotiationNotice {
  SAVED,
  SUPERSEDED,
  OFFLINE,
  FAILED,
  UNCERTAIN,
  TRIP_FULL,
}

/**
 * Session-scoped presentation of a confirmed offer. Loading/unavailable states carry no private
 * terms; an ended session hides them, and uncertain writes keep new actions disabled.
 */
sealed interface OrderNegotiationState {
  data object Loading : OrderNegotiationState

  data object Unavailable : OrderNegotiationState

  data object SessionEnded : OrderNegotiationState

  data class Content(
      val snapshot: OrderNegotiation,
      val viewerId: String,
      val online: Boolean = true,
      val busy: Boolean = false,
      val notice: NegotiationNotice? = null,
      /** One-shot signal: the re-read confirmed the agreed fee, so the UI may open checkout. */
      val checkoutReady: Boolean = false,
  ) : OrderNegotiationState {
    val feeDifference: Int?
      get() =
          (snapshot.offer.terms.feeCents - snapshot.order.commissionCents).takeIf {
            snapshot.status == OfferStatus.OPEN && it != 0
          }

    /** Preview only. Checkout always requires a confirmed order. */
    val proposedTotal: Long?
      get() =
          with(snapshot) {
            if (feeDifference == null || viewerId != order.requesterId) null
            else
                (order.totalCents - order.commissionCents + offer.terms.feeCents).takeIf {
                  it in 0..Int.MAX_VALUE.toLong()
                }
          }

    val canAct: Boolean
      get() =
          online && !busy && notice != NegotiationNotice.UNCERTAIN && snapshot.canRespond(viewerId)
  }
}

/** First correction needed before an offer can be sent. */
internal enum class DraftIssue {
  FEE,
  BELOW_MINIMUM,
  LOCATION,
  TIME,
}

internal fun OrderNegotiation.draftIssue(terms: OrderTerms?, now: Instant): DraftIssue? =
    when {
      terms == null -> DraftIssue.FEE
      terms.feeCents < order.commissionCents -> DraftIssue.BELOW_MINIMUM
      !terms.location.isValidChatText() -> DraftIssue.LOCATION
      terms.at <= now || terms.at < trip.scheduledAt -> DraftIssue.TIME
      !acceptsTerms(terms, now) -> DraftIssue.FEE
      else -> null
    }
