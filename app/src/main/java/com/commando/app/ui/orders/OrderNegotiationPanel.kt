package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Negotiation section #492, reusing Order Details components.
// Claude Code: bidding-style offer card and actions.
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
  NegotiationOfferCard(snapshot, state.viewerId, clock)
  if (snapshot.canRespond(state.viewerId)) {
    val acceptable = snapshot.acceptsTerms(offer.terms, now)
    // Accepting is the dominant action, priced like the offer it accepts.
    Button(
        {
          if (state.canAct && snapshot.acceptsTerms(offer.terms, clock.instant()))
              onRespond(OrderDecision.ACCEPT)
        },
        Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(NegotiationTestTags.ACCEPT),
        enabled = state.canAct && acceptable,
        shape = RoundedCornerShape(28.dp),
    ) {
      Text(
          stringResource(R.string.negotiation_accept_for, money(offer.terms.feeCents)),
          style = MaterialTheme.typography.labelLarge,
      )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      OutlinedButton(
          { onRespond(OrderDecision.REJECT) },
          Modifier.weight(1f).heightIn(min = 52.dp).testTag(NegotiationTestTags.DECLINE),
          enabled = state.canAct,
          shape = RoundedCornerShape(26.dp),
      ) {
        Text(stringResource(R.string.order_decision_reject))
      }
      FilledTonalButton(
          { editing = true },
          Modifier.weight(1f).heightIn(min = 52.dp).testTag(NegotiationTestTags.SUGGEST),
          enabled = state.canAct,
          shape = RoundedCornerShape(26.dp),
          colors =
              ButtonDefaults.filledTonalButtonColors(
                  containerColor = MaterialTheme.colorScheme.primaryContainer,
                  contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
              ),
      ) {
        Text(stringResource(R.string.negotiation_counter))
      }
    }
  }
  val order = snapshot.checkoutOrder
  if (onCheckout != null && order != null && state.viewerId == order.requesterId) {
    Button(
        { onCheckout(order, offer.terms) },
        Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(NegotiationTestTags.CHECKOUT),
        enabled = state.online && !state.busy && state.notice != NegotiationNotice.UNCERTAIN,
        shape = RoundedCornerShape(28.dp),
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
 * Offer card in the style of ride bidding apps: who proposed, the fee in large type, then the
 * meeting point and time. Shows the confirmed offer only; it never edits or derives terms.
 */
@Composable
private fun NegotiationOfferCard(snapshot: OrderNegotiation, viewerId: String, clock: Clock) {
  val colors = MaterialTheme.colorScheme
  val offer = snapshot.offer
  val ownerOffer = offer.proposerId == snapshot.trip.ownerId
  val proposer =
      when (offer.proposerId) {
        viewerId -> R.string.negotiation_offer_yours
        snapshot.trip.ownerId -> R.string.negotiation_offer_owner
        else -> R.string.negotiation_offer_requester
      }
  Surface(
      Modifier.fillMaxWidth().testTag(NegotiationTestTags.CARD),
      shape = RoundedCornerShape(28.dp),
      color = colors.surfaceContainer,
      border = BorderStroke(1.dp, colors.outlineVariant),
  ) {
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
      Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Box(
            Modifier.size(48.dp)
                .background(
                    if (ownerOffer) colors.primary else colors.primaryContainer,
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
          Icon(
              painterResource(
                  if (ownerOffer) R.drawable.ic_trip_shopping_bag else R.drawable.ic_catalogue_cart
              ),
              null,
              Modifier.size(22.dp),
              tint = if (ownerOffer) colors.onPrimary else colors.onPrimaryContainer,
          )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
              stringResource(proposer),
              Modifier.semantics { heading() },
              style = MaterialTheme.typography.titleMedium,
          )
          Text(
              stringResource(R.string.negotiation_title, offer.revision.toLong() + 1),
              style = MaterialTheme.typography.bodySmall,
              color = colors.onSurfaceVariant,
          )
        }
      }
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            stringResource(R.string.negotiation_fee),
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
        )
        Text(
            money(offer.terms.feeCents),
            style =
                MaterialTheme.typography.headlineLarge.copy(
                    fontSize = 44.sp,
                    lineHeight = 50.sp,
                    letterSpacing = (-1.2).sp,
                    fontWeight = FontWeight.ExtraBold,
                ),
        )
      }
      NegotiationTermRow(
          R.drawable.ic_trip_map_pin,
          stringResource(R.string.chat_meetup_location),
          localizedPlaceName(offer.terms.location),
      )
      NegotiationTermRow(
          R.drawable.ic_trip_clock,
          stringResource(R.string.chat_meetup_time),
          formatTripDeparture(offer.terms.at, LocalConfiguration.current.locales[0], clock.zone),
      )
      NegotiationStatusPill(snapshot, viewerId)
    }
  }
}

@Composable
private fun NegotiationTermRow(@DrawableRes icon: Int, label: String, value: String) {
  val colors = MaterialTheme.colorScheme
  Row(
      Modifier.fillMaxWidth()
          .background(colors.surfaceContainerHigh, RoundedCornerShape(18.dp))
          .padding(horizontal = 14.dp, vertical = 12.dp)
          .semantics(mergeDescendants = true) {},
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Icon(painterResource(icon), null, Modifier.size(20.dp), tint = colors.primary)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
      Text(value, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
    }
  }
}

/** Whose turn it is, or the closed outcome; highlighted when the viewer must respond. */
@Composable
private fun NegotiationStatusPill(snapshot: OrderNegotiation, viewerId: String) {
  val colors = MaterialTheme.colorScheme
  val yourTurn = snapshot.status == OfferStatus.OPEN && snapshot.nextActorId == viewerId
  val label =
      when (snapshot.status) {
        OfferStatus.AGREED -> R.string.negotiation_agreed
        OfferStatus.DECLINED -> R.string.negotiation_declined
        OfferStatus.OPEN ->
            if (yourTurn) R.string.negotiation_your_turn
            else if (snapshot.nextActorId == snapshot.trip.ownerId)
                R.string.negotiation_waiting_owner
            else R.string.negotiation_waiting_requester
      }
  val (container, content) =
      when {
        yourTurn -> colors.primary to colors.onPrimary
        snapshot.status == OfferStatus.AGREED ->
            colors.primaryContainer to colors.onPrimaryContainer
        snapshot.status == OfferStatus.DECLINED -> colors.errorContainer to colors.onErrorContainer
        else -> colors.secondaryContainer to colors.onSecondaryContainer
      }
  Surface(shape = RoundedCornerShape(16.dp), color = container, contentColor = content) {
    Text(
        stringResource(label),
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        style = MaterialTheme.typography.labelMedium,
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
