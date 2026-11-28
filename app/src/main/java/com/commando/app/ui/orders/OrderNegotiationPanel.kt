package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Negotiation section #492, reusing Order Details components.
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.*
import com.commando.app.ui.trips.formatTripDeparture
import java.time.Clock

object NegotiationTestTags {
  const val CARD = "negotiation_card"
  const val SUGGEST = "negotiation_suggest"
  const val ACCEPT = "negotiation_accept"
  const val DECLINE = "negotiation_decline"
  const val FEE = "negotiation_fee"
  const val LOCATION = "negotiation_location"
  const val SEND = "negotiation_send"
  const val NOTICE = "negotiation_notice"
  const val RETRY = "negotiation_retry"
  const val CHECKOUT = "negotiation_checkout"
  const val REFRESH = "negotiation_refresh"
}

/** Renders confirmed terms only; the caller owns persistence, identity and checkout navigation. */
@Composable
fun OrderNegotiationPanel(
    state: OrderNegotiationState,
    onPropose: (OrderTerms) -> Unit,
    onRespond: (OrderDecision) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onCheckout: ((Order, OrderTerms) -> Unit)? = null,
    clock: Clock = Clock.systemDefaultZone(),
) {
  Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
    when (state) {
      OrderNegotiationState.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
      OrderNegotiationState.Unavailable -> {
        Text(stringResource(R.string.negotiation_failed))
        TextButton(onRetry, Modifier.testTag(NegotiationTestTags.RETRY)) {
          Text(stringResource(R.string.my_orders_retry))
        }
      }
      OrderNegotiationState.SessionEnded ->
          Text(stringResource(R.string.order_details_session_ended))
      is OrderNegotiationState.Content -> {
        if (!state.snapshot.isParticipant(state.viewerId)) return@Column
        NegotiationContent(state, onPropose, onRespond, onRetry, onCheckout, clock)
      }
    }
  }
}

@Composable
private fun NegotiationContent(
    state: OrderNegotiationState.Content,
    onPropose: (OrderTerms) -> Unit,
    onRespond: (OrderDecision) -> Unit,
    onRetry: () -> Unit,
    onCheckout: ((Order, OrderTerms) -> Unit)?,
    clock: Clock,
) {
  val snapshot = state.snapshot
  val offer = snapshot.offer
  var editing by
      rememberSaveable(snapshot.order.id, state.viewerId, offer.revision) { mutableStateOf(false) }
  OrderDetailsCard(Modifier.testTag(NegotiationTestTags.CARD)) {
    Text(
        stringResource(R.string.negotiation_title, offer.revision.toLong() + 1),
        Modifier.semantics { heading() },
    )
    Text(stringResource(R.string.negotiation_fee))
    Text(money(offer.terms.feeCents), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.chat_meetup_location))
    Text(offer.terms.location)
    Text(stringResource(R.string.chat_meetup_time))
    Text(formatTripDeparture(offer.terms.at, LocalConfiguration.current.locales[0]))
    val label =
        when (snapshot.status) {
          OfferStatus.AGREED -> R.string.negotiation_agreed
          OfferStatus.DECLINED -> R.string.negotiation_declined
          OfferStatus.OPEN ->
              if (snapshot.nextActorId == state.viewerId) R.string.negotiation_your_turn
              else if (snapshot.nextActorId == snapshot.trip.ownerId)
                  R.string.negotiation_waiting_owner
              else R.string.negotiation_waiting_requester
        }
    Text(stringResource(label))
  }
  if (snapshot.canRespond(state.viewerId)) {
    OutlinedButton(
        { editing = true },
        Modifier.fillMaxWidth().testTag(NegotiationTestTags.SUGGEST),
        enabled = state.canAct,
    ) {
      Text(stringResource(R.string.negotiation_suggest))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      OutlinedButton(
          { onRespond(OrderDecision.REJECT) },
          Modifier.weight(1f).testTag(NegotiationTestTags.DECLINE),
          enabled = state.canAct,
      ) {
        Text(stringResource(R.string.order_decision_reject))
      }
      Button(
          { onRespond(OrderDecision.ACCEPT) },
          Modifier.weight(1f).testTag(NegotiationTestTags.ACCEPT),
          enabled = state.canAct && snapshot.acceptsTerms(offer.terms, clock.instant()),
      ) {
        Text(stringResource(R.string.order_decision_accept))
      }
    }
  }
  val order = snapshot.checkoutOrder
  if (onCheckout != null && order != null && state.viewerId == order.requesterId) {
    Button(
        { onCheckout(order, offer.terms) },
        Modifier.fillMaxWidth().testTag(NegotiationTestTags.CHECKOUT),
        enabled = state.online && !state.busy && state.notice != NegotiationNotice.UNCERTAIN,
    ) {
      Text(stringResource(R.string.negotiation_checkout, money(order.totalCents)))
    }
  }
  val notice = if (!state.online) NegotiationNotice.OFFLINE else state.notice
  notice?.let {
    val text =
        when (it) {
          NegotiationNotice.SAVED -> R.string.negotiation_saved
          NegotiationNotice.SUPERSEDED -> R.string.negotiation_superseded
          NegotiationNotice.OFFLINE -> R.string.negotiation_offline
          NegotiationNotice.FAILED -> R.string.negotiation_failed
          NegotiationNotice.UNCERTAIN -> R.string.negotiation_uncertain
        }
    Text(
        stringResource(text),
        Modifier.testTag(NegotiationTestTags.NOTICE).semantics {
          liveRegion = LiveRegionMode.Polite
        },
    )
    if (it in setOf(NegotiationNotice.FAILED, NegotiationNotice.UNCERTAIN)) {
      TextButton(
          onRetry,
          Modifier.testTag(NegotiationTestTags.RETRY),
          enabled = state.online && !state.busy,
      ) {
        Text(stringResource(R.string.my_orders_retry))
      }
    }
  }
  if (state.notice == null && snapshot.status == OfferStatus.OPEN) {
    TextButton(
        onRetry,
        Modifier.testTag(NegotiationTestTags.REFRESH),
        enabled = state.online && !state.busy,
    ) {
      Text(stringResource(R.string.incoming_orders_refresh))
    }
  }
  if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
  if (editing && state.canAct) {
    OrderOfferSheet(
        snapshot,
        state.viewerId,
        { editing = false },
        onPropose = {
          onPropose(it)
          editing = false
        },
        clock = clock,
    )
  }
}
