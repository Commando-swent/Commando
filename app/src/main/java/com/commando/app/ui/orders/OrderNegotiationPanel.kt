package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Negotiation section #492 and offer card.
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.*
import com.commando.app.ui.components.TripItinerary
import com.commando.app.ui.trips.formatTripDeparture
import com.commando.app.ui.trips.localizedPlaceName
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay

object NegotiationTestTags {
  const val CARD = "negotiation_card"
  const val SUGGEST = "negotiation_suggest"
  const val ACCEPT = "negotiation_accept"
  const val CONFIRM_DECLINE = "confirm_decline"
  const val DECLINE = "negotiation_decline"
  const val FEE = "negotiation_fee"
  const val FEE_DOWN = "negotiation_fee_down"
  const val FEE_UP = "negotiation_fee_up"
  const val LOCATION = "negotiation_location"
  const val EDIT_HANDOFF = "negotiation_edit_handoff"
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
    embedded: Boolean = false,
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
        NegotiationContent(
            state,
            onPropose,
            onRespond,
            onRetry,
            onCheckout,
            clock,
            embedded,
        )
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
    embedded: Boolean,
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
  OfferCard(
      state,
      onRefresh = onRetry,
      onCounter = { editing = true },
      onRespond = onRespond,
      onCheckout = onCheckout,
      validNow = snapshot.acceptsTerms(offer.terms, now),
      clock = clock,
      embedded = embedded,
  )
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
        style = MaterialTheme.typography.bodySmall,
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

@Composable
private fun OfferCard(
    state: OrderNegotiationState.Content,
    onRefresh: () -> Unit,
    onCounter: () -> Unit,
    onRespond: (OrderDecision) -> Unit,
    onCheckout: ((Order, OrderTerms) -> Unit)?,
    validNow: Boolean,
    clock: Clock,
    embedded: Boolean,
) {
  val snapshot = state.snapshot
  if (snapshot.status == OfferStatus.AGREED) {
    AgreedOfferCard(state, onCheckout, clock, embedded)
    return
  }
  val offer = snapshot.offer
  val canRespond = snapshot.canRespond(state.viewerId)
  val offersOpen = snapshot.canRespond(snapshot.nextActorId)
  val colors = MaterialTheme.colorScheme
  val typography = MaterialTheme.typography
  val source =
      if (offer.proposerId == state.viewerId) R.string.negotiation_offer_yours
      else if (offer.proposerId == snapshot.trip.ownerId) R.string.negotiation_offer_commando
      else R.string.negotiation_offer_requester
  val title =
      when {
        offer.revision == 0 -> R.string.negotiation_initial_offer
        canRespond -> R.string.negotiation_received_offer
        else -> R.string.negotiation_counteroffer
      }

  Column(
      Modifier.fillMaxWidth().testTag(NegotiationTestTags.CARD),
      verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Box(Modifier.weight(1f)) { OrderNegotiationStatus(state) }
      if (
          offersOpen &&
              state.notice != NegotiationNotice.UNCERTAIN &&
              state.notice != NegotiationNotice.FAILED
      ) {
        IconButton(
            onRefresh,
            Modifier.testTag(NegotiationTestTags.REFRESH),
            enabled = state.online && !state.busy,
        ) {
          Icon(
              painterResource(R.drawable.ic_map_refresh),
              stringResource(R.string.incoming_orders_refresh),
              Modifier.size(22.dp),
              tint = colors.onSurfaceVariant,
          )
        }
      }
    }
    if (!offersOpen) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.negotiation_fee),
            Modifier.weight(1f),
            style = typography.bodyMedium,
        )
        Text(money(offer.terms.feeCents), style = typography.titleSmall, color = colors.primary)
      }
      OfferHandoffSummary(
          localizedPlaceName(offer.terms.location),
          formatTripDeparture(offer.terms.at, LocalConfiguration.current.locales[0], clock.zone),
      )
      return@Column
    }
    Text(stringResource(title), Modifier.semantics { heading() }, style = OfferTypography.title)
    Text(
        stringResource(source),
        color = colors.onSurfaceVariant,
        style = OfferTypography.supporting,
    )
    Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainer) {
      Column(
          Modifier.fillMaxWidth().padding(18.dp),
          verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        OfferSummary(
            offer.terms.feeCents,
            canRespond && state.feeDifference != null,
            state.feeDifference,
        )
        state.proposedTotal?.let {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.negotiation_total),
                Modifier.weight(1f),
                style = OfferTypography.supporting,
            )
            Text(
                stringResource(
                    R.string.negotiation_fee_with_currency,
                    localizedOfferAmount(it.toInt()),
                ),
                style = typography.titleMedium,
            )
          }
        }
        HorizontalDivider(color = colors.outlineVariant)
        OfferHandoffSummary(
            localizedPlaceName(offer.terms.location),
            formatTripDeparture(offer.terms.at, LocalConfiguration.current.locales[0], clock.zone),
        )
      }
    }
    if (canRespond) {
      if (!validNow) {
        Text(
            stringResource(R.string.negotiation_offer_unavailable),
            style = typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
      }
      OfferActions(state, validNow, clock, onCounter, onRespond)
    }
  }
}

@Composable
private fun AgreedItinerary(snapshot: OrderNegotiation, clock: Clock) {
  val locale = LocalConfiguration.current.locales[0]
  val terms = snapshot.offer.terms
  val start = snapshot.trip.scheduledAt.atZone(clock.zone)
  val end = terms.at.atZone(clock.zone)
  val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  Row(
      Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(
        stringResource(R.string.negotiation_agreed),
        Modifier.weight(1f).semantics { heading() },
        style = type.titleSmall,
        color = colors.primary,
    )
  }
  Row(
      Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(
        date.format(start),
        Modifier.weight(1f),
        style = type.labelMedium,
        color = colors.onSurfaceVariant,
    )
    Text(
        stringResource(R.string.negotiation_fee),
        style = type.bodySmall,
        color = colors.onSurfaceVariant,
    )
    Text(money(terms.feeCents), style = type.titleSmall, color = colors.primary)
  }
  TripItinerary(snapshot.trip.store.name, localizedPlaceName(terms.location), start, end)
}

@Composable
private fun AgreedOfferCard(
    state: OrderNegotiationState.Content,
    onCheckout: ((Order, OrderTerms) -> Unit)?,
    clock: Clock,
    embedded: Boolean,
) {
  val snapshot = state.snapshot
  val terms = snapshot.offer.terms
  val typography = MaterialTheme.typography
  Column(
      Modifier.fillMaxWidth().testTag(NegotiationTestTags.CARD),
      verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    if (embedded) AgreedItinerary(snapshot, clock)
    else
        OrderDetailsCard {
          Text(
              stringResource(R.string.negotiation_agreed),
              Modifier.semantics { heading() },
              style = typography.titleSmall,
          )
          Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                stringResource(R.string.negotiation_fee),
                Modifier.weight(1f),
                style = typography.bodyMedium,
            )
            Text(money(terms.feeCents), style = typography.labelLarge)
          }
          OfferHandoffSummary(
              localizedPlaceName(terms.location),
              formatTripDeparture(terms.at, LocalConfiguration.current.locales[0], clock.zone),
          )
        }
    val order = snapshot.checkoutOrder
    if (onCheckout != null && order != null && state.viewerId == order.requesterId) {
      Button(
          { onCheckout(order, terms) },
          Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(NegotiationTestTags.CHECKOUT),
          enabled = state.online && !state.busy && state.notice != NegotiationNotice.UNCERTAIN,
          shape = RoundedCornerShape(14.dp),
      ) {
        Text(stringResource(R.string.negotiation_checkout, money(order.totalCents)))
      }
    }
  }
}

@Composable
private fun OfferActions(
    state: OrderNegotiationState.Content,
    validNow: Boolean,
    clock: Clock,
    onCounter: () -> Unit,
    onRespond: (OrderDecision) -> Unit,
) {
  val snapshot = state.snapshot
  val offer = snapshot.offer
  val colors = MaterialTheme.colorScheme
  var confirming by
      remember(snapshot.editorScope(state.viewerId), state.canAct) { mutableStateOf(false) }
  if (confirming) {
    AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text(stringResource(R.string.negotiation_confirm_title)) },
        text = { Text(stringResource(R.string.negotiation_confirm_body)) },
        dismissButton = {
          TextButton({ confirming = false }) { Text(stringResource(R.string.nav_back)) }
        },
        confirmButton = {
          TextButton(
              {
                confirming = false
                onRespond(OrderDecision.REJECT)
              },
              Modifier.testTag(NegotiationTestTags.CONFIRM_DECLINE),
          ) {
            Text(stringResource(R.string.order_decision_reject), color = colors.error)
          }
        },
    )
  }
  val actionShape = RoundedCornerShape(14.dp)
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Button(
        {
          if (state.canAct && snapshot.acceptsTerms(offer.terms, clock.instant())) {
            onRespond(OrderDecision.ACCEPT)
          }
        },
        Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag(NegotiationTestTags.ACCEPT),
        enabled = state.canAct && validNow,
        shape = actionShape,
    ) {
      Text(stringResource(R.string.negotiation_accept_offer), style = OfferTypography.action)
      Spacer(Modifier.width(6.dp))
      Icon(painterResource(R.drawable.substitution_chevron), null, Modifier.size(16.dp))
    }
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      FilledTonalButton(
          onCounter,
          Modifier.weight(1f)
              .fillMaxHeight()
              .heightIn(min = 48.dp)
              .testTag(NegotiationTestTags.SUGGEST),
          enabled = state.canAct,
          shape = actionShape,
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
      ) {
        Text(
            stringResource(R.string.negotiation_make_counteroffer),
            textAlign = TextAlign.Center,
            style = OfferTypography.action,
        )
      }
      FilledTonalButton(
          { confirming = true },
          colors =
              ButtonDefaults.filledTonalButtonColors(
                  containerColor = colors.error.copy(alpha = 0.10f),
                  contentColor = colors.error,
              ),
          modifier =
              Modifier.weight(1f)
                  .fillMaxHeight()
                  .heightIn(min = 48.dp)
                  .testTag(NegotiationTestTags.DECLINE),
          enabled = state.canAct,
          shape = actionShape,
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
      ) {
        Text(
            stringResource(R.string.order_decision_reject),
            textAlign = TextAlign.Center,
            style = OfferTypography.action,
        )
      }
    }
  }
}

@Composable
private fun OfferSummary(
    cents: Int,
    incoming: Boolean,
    difference: Int?,
) {
  val colors = MaterialTheme.colorScheme
  val value = localizedOfferAmount(cents)
  val amountLabel = buildAnnotatedString {
    append(value)
    append(" ")
    append(stringResource(R.string.negotiation_currency))
    addStyle(OfferTypography.currency.toSpanStyle(), value.length + 1, length)
  }
  Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    Text(
        stringResource(if (incoming) R.string.negotiation_new_fee else R.string.negotiation_fee),
        color = colors.onSurfaceVariant,
        style = OfferTypography.supporting,
    )
    Text(
        amountLabel,
        Modifier.semantics { text = AnnotatedString(money(cents)) },
        color = colors.primary,
        style = OfferTypography.amount,
        textAlign = TextAlign.Center,
    )
    difference?.let {
      val change = (if (it > 0) "+" else "") + localizedOfferAmount(it)
      Text(
          stringResource(R.string.negotiation_change, change),
          color = colors.onSurfaceVariant,
          style = OfferTypography.supporting,
          textAlign = TextAlign.Center,
      )
    }
  }
}

@Composable
private fun OrderNegotiationStatus(content: OrderNegotiationState.Content) {
  val snapshot = content.snapshot
  val viewerId = content.viewerId
  if (!snapshot.isParticipant(viewerId)) return
  val status =
      when (snapshot.status) {
        OfferStatus.AGREED -> R.string.negotiation_agreed
        OfferStatus.DECLINED -> R.string.negotiation_declined
        OfferStatus.OPEN ->
            when {
              snapshot.trip.status == TripStatus.IN_PROGRESS -> R.string.negotiation_trip_started
              !snapshot.canRespond(snapshot.nextActorId) -> R.string.negotiation_closed
              content.canAct -> R.string.negotiation_your_turn
              snapshot.nextActorId == viewerId -> R.string.negotiation_action_unavailable
              snapshot.nextActorId == snapshot.trip.ownerId -> R.string.negotiation_waiting_owner
              else -> R.string.negotiation_waiting_requester
            }
      }
  OfferStatusPill(
      stringResource(status),
      highlighted = content.canAct || snapshot.status == OfferStatus.AGREED,
  )
}

@Composable
private fun OfferStatusPill(status: String, highlighted: Boolean) {
  val colors = MaterialTheme.colorScheme
  val statusColor = if (highlighted) colors.onPrimaryContainer else colors.onSurfaceVariant
  Surface(
      shape = RoundedCornerShape(20.dp),
      color = if (highlighted) colors.primaryContainer else colors.surfaceContainerHigh,
  ) {
    Text(
        status,
        Modifier.padding(horizontal = 9.dp, vertical = 5.dp).semantics {
          liveRegion = LiveRegionMode.Polite
        },
        color = statusColor,
        style = OfferTypography.badge,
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
