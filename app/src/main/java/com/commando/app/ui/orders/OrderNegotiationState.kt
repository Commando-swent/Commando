package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import com.commando.app.model.OrderNegotiation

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
    val canAct: Boolean
      get() =
          online && !busy && notice != NegotiationNotice.UNCERTAIN && snapshot.canRespond(viewerId)
  }
}
