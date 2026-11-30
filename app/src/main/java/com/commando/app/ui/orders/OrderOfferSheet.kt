package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Uses the existing CHF parser and trip date/time pickers.
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.*
import com.commando.app.ui.trips.TripDatePickerDialog
import com.commando.app.ui.trips.TripTimePickerDialog
import com.commando.app.ui.trips.formatTripDeparture
import java.math.BigDecimal
import java.time.*

/** Editor values restore for this account/order/revision, never for a superseding offer. */
@OptIn(ExperimentalMaterial3Api::class)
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
  var fee by
      rememberDraftField(scope, BigDecimal(initial.feeCents).movePointLeft(2).toPlainString())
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
          style = MaterialTheme.typography.titleLarge,
      )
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
          Modifier.fillMaxWidth().testTag(NegotiationTestTags.SEND),
          enabled = terms != null && snapshot.acceptsTerms(terms, now),
      ) {
        Text(stringResource(R.string.negotiation_send))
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
