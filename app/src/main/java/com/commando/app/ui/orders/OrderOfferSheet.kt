package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Uses the existing CHF parser and trip date/time pickers.
// Claude Code: large fee stepper and quick amounts.
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.commando.app.R
import com.commando.app.model.*
import com.commando.app.ui.trips.TripDatePickerDialog
import com.commando.app.ui.trips.TripTimePickerDialog
import com.commando.app.ui.trips.formatTripDeparture
import java.math.BigDecimal
import java.time.*

/** Editor values restore for this account/order/revision, never for a superseding offer. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun OrderOfferSheet(
    snapshot: OrderNegotiation,
    viewerId: String,
    onDismiss: () -> Unit,
    onPropose: (OrderTerms) -> Unit,
    clock: Clock,
) {
  val initial = snapshot.offer.terms
  val scope = snapshot.editorScope(viewerId)
  var fee by rememberDraftField(scope, feeText(initial.feeCents))
  var location by rememberDraftField(scope, initial.location)
  var instant by rememberDraftField(scope, initial.at.toString())
  var datePicker by remember { mutableStateOf(false) }
  var timePicker by remember { mutableStateOf(false) }
  val time = Instant.parse(instant).atZone(clock.zone)
  val now = rememberOfferTime(clock, time.toInstant())
  val cents = commissionCents(fee)
  val terms = cents?.let { OrderTerms(it, location.trim(), time.toInstant()) }
  ModalBottomSheet(onDismissRequest = onDismiss) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(
          stringResource(R.string.negotiation_suggest),
          Modifier.semantics { heading() },
          style = MaterialTheme.typography.titleLarge,
      )
      FeeStepper(cents, { fee = feeText(it) })
      FlowRow(
          Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
          verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        QUICK_FEE_DELTAS_CENTS.map { initial.feeCents + it }
            .filter { it >= 0 }
            .forEach { amount ->
              FilterChip(
                  selected = cents == amount,
                  onClick = { fee = feeText(amount) },
                  label = { Text(money(amount)) },
                  shape = RoundedCornerShape(20.dp),
              )
            }
      }
      OutlinedTextField(
          fee,
          { fee = it },
          Modifier.fillMaxWidth().testTag(NegotiationTestTags.FEE),
          label = { Text(stringResource(R.string.negotiation_fee)) },
          singleLine = true,
          isError = cents == null,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
      )
      OutlinedTextField(
          location,
          { location = it },
          Modifier.fillMaxWidth().testTag(NegotiationTestTags.LOCATION),
          label = { Text(stringResource(R.string.chat_meetup_location)) },
          isError = !location.trim().isValidChatText(),
      )
      Text(formatTripDeparture(time.toInstant(), LocalConfiguration.current.locales[0], clock.zone))
      Row {
        TextButton({ datePicker = true }, Modifier.testTag(NegotiationTestTags.DATE)) {
          Text(stringResource(R.string.create_trip_date_label))
        }
        TextButton({ timePicker = true }, Modifier.testTag(NegotiationTestTags.TIME)) {
          Text(stringResource(R.string.chat_meetup_time))
        }
      }
      Text(stringResource(R.string.negotiation_validation))
      Button(
          { if (terms != null && snapshot.acceptsTerms(terms, clock.instant())) onPropose(terms) },
          Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(NegotiationTestTags.SEND),
          enabled = terms != null && snapshot.acceptsTerms(terms, now),
          shape = RoundedCornerShape(28.dp),
      ) {
        Text(
            cents?.let { stringResource(R.string.negotiation_send_for, money(it)) }
                ?: stringResource(R.string.negotiation_send)
        )
      }
      TextButton(onDismiss, Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.trip_details_cancel))
      }
    }
  }
  if (datePicker)
      TripDatePickerDialog(time.toLocalDate(), LocalDate.now(clock), { datePicker = false }) {
        instant = it.atTime(time.toLocalTime()).atZone(clock.zone).toInstant().toString()
        datePicker = false
      }
  if (timePicker)
      TripTimePickerDialog(time.toLocalTime(), { timePicker = false }) {
        instant = time.toLocalDate().atTime(it).atZone(clock.zone).toInstant().toString()
        timePicker = false
      }
}

/** Step of the −/+ fee buttons, in CHF cents. */
internal const val FEE_STEP_CENTS = 50

/** Quick amounts offered around the current offer, in CHF cents. */
internal val QUICK_FEE_DELTAS_CENTS = listOf(-FEE_STEP_CENTS, FEE_STEP_CENTS, 100, 200)

/** Editable CHF text for [cents], parsed back by [commissionCents]. */
internal fun feeText(cents: Int): String = BigDecimal(cents).movePointLeft(2).toPlainString()

/** Large amount with round −/+ buttons; an unparsable draft disables both until it is fixed. */
@Composable
private fun FeeStepper(cents: Int?, onChange: (Int) -> Unit) {
  val colors = MaterialTheme.colorScheme
  Row(
      Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    val step = money(FEE_STEP_CENTS)
    FilledTonalIconButton(
        { cents?.let { onChange(it - FEE_STEP_CENTS) } },
        Modifier.size(56.dp),
        enabled = cents != null && cents >= FEE_STEP_CENTS,
    ) {
      Icon(
          painterResource(R.drawable.ic_catalogue_minus),
          stringResource(R.string.negotiation_fee_decrease, step),
      )
    }
    Text(
        cents?.let(::money) ?: "—",
        Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        textAlign = TextAlign.Center,
        color = colors.onSurface,
        style =
            MaterialTheme.typography.headlineLarge.copy(
                fontSize = 44.sp,
                lineHeight = 50.sp,
                letterSpacing = (-1.2).sp,
                fontWeight = FontWeight.ExtraBold,
            ),
    )
    FilledTonalIconButton(
        { cents?.let { onChange(it + FEE_STEP_CENTS) } },
        Modifier.size(56.dp),
        enabled = cents != null,
    ) {
      Icon(
          painterResource(R.drawable.ic_catalogue_plus),
          stringResource(R.string.negotiation_fee_increase, step),
      )
    }
  }
}

@Composable
private fun rememberDraftField(scope: List<String>, initial: String): MutableState<String> =
    rememberSaveable(
        scope,
        stateSaver =
            listSaver(
                save = { scope + it },
                restore = { if (it.dropLast(1) == scope) it.last() else initial },
            ),
    ) {
      mutableStateOf(initial)
    }
