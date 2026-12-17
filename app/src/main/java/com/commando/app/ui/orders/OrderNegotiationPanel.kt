package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Negotiation section #492, reusing Order Details components.
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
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
import com.commando.app.ui.trips.localizedPlaceName
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay

object NegotiationTestTags {
  const val CARD = "negotiation_card"
  const val SUGGEST = "negotiation_suggest"
  const val ACCEPT = "negotiation_accept"
  const val DECLINE = "negotiation_decline"
  const val FEE_UP = "negotiation_fee_up"
  const val FEE_DOWN = "negotiation_fee_down"
  const val EDIT_HANDOFF = "negotiation_edit_handoff"
  const val FEE = "negotiation_fee"
  const val LOCATION = "negotiation_location"
  const val DATE = "negotiation_date"
  const val TIME = "negotiation_time"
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
  val scope = snapshot.editorScope(state.viewerId)
  var editing by
      rememberSaveable(
          scope,
          stateSaver =
              Saver<Boolean, List<String>>(
                  save = { scope + it.toString() },
                  restore = { it.dropLast(1) == scope && it.last().toBoolean() },
              ),
      ) {
        mutableStateOf(false)
      }
  // Losing permission/connectivity dismisses an unsent editor; reconnect never reopens it.
  LaunchedEffect(state.canAct) { if (!state.canAct) editing = false }
  val now = rememberOfferTime(clock, offer.terms.at)
  OrderDetailsCard(Modifier.testTag(NegotiationTestTags.CARD)) {
    Text(
        stringResource(R.string.negotiation_title, offer.revision.toLong() + 1),
        Modifier.semantics { heading() },
    )
    Text(stringResource(R.string.negotiation_fee))
    Text(money(offer.terms.feeCents), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.chat_meetup_location))
    Text(localizedPlaceName(offer.terms.location))
    Text(stringResource(R.string.chat_meetup_time))
    Text(formatTripDeparture(offer.terms.at, LocalConfiguration.current.locales[0], clock.zone))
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
          {
            if (state.canAct && snapshot.acceptsTerms(offer.terms, clock.instant()))
                onRespond(OrderDecision.ACCEPT)
          },
          Modifier.weight(1f).testTag(NegotiationTestTags.ACCEPT),
          enabled = state.canAct && snapshot.acceptsTerms(offer.terms, now),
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
  val notice =
      if (!state.online && state.notice != NegotiationNotice.UNCERTAIN) NegotiationNotice.OFFLINE
      else state.notice
  notice?.let {
    val text =
        when (it) {
          NegotiationNotice.SAVED -> R.string.negotiation_saved
          NegotiationNotice.SUPERSEDED -> R.string.negotiation_superseded
          NegotiationNotice.OFFLINE -> R.string.negotiation_offline
          NegotiationNotice.FAILED -> R.string.negotiation_failed
          NegotiationNotice.UNCERTAIN -> R.string.negotiation_uncertain
          NegotiationNotice.TRIP_FULL -> R.string.order_trip_full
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

/**
 * Identity is persisted with the values, since rememberSaveable inputs alone do not validate
 * restoration.
 */
internal fun OrderNegotiation.editorScope(viewerId: String) =
    listOf(order.id, viewerId, offer.revision.toString())

/**
 * Recompose at expiry even without a repository update; handlers also validate the clock on click.
 */
@Composable
internal fun rememberOfferTime(clock: Clock, deadline: Instant): Instant {
  var now by remember(clock, deadline) { mutableStateOf(clock.instant()) }
  LaunchedEffect(clock, deadline) {
    while (now < deadline) {
      delay(Duration.between(clock.instant(), deadline).toMillis().coerceIn(1, 1000))
      now = clock.instant()
    }
  }
  return now
}
