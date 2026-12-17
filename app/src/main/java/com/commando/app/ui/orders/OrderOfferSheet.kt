package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Uses the existing CHF parser and trip date/time pickers.
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.commando.app.R
import com.commando.app.model.OrderNegotiation
import com.commando.app.model.OrderTerms
import com.commando.app.model.isValidChatText
import com.commando.app.ui.trips.TripDatePickerDialog
import com.commando.app.ui.trips.TripTimePickerDialog
import com.commando.app.ui.trips.formatTripDeparture
import com.commando.app.ui.trips.localizedPlaceName
import java.math.BigDecimal
import java.text.DecimalFormatSymbols
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val FEE_STEP_CENTS = 50

/** Editor values restore for this account/order/revision, never for a superseding offer. */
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
      rememberDraftField(
          scope,
          localizedOfferAmount(initial.feeCents.coerceAtLeast(snapshot.order.commissionCents)),
      )
  var location by rememberDraftField(scope, initial.location)
  var instant by rememberDraftField(scope, initial.at.toString())
  var showHandoffEditor by rememberSaveable(scope) { mutableStateOf(false) }
  var datePicker by remember { mutableStateOf(false) }
  var timePicker by remember { mutableStateOf(false) }
  val time = Instant.parse(instant).atZone(clock.zone)
  val now = rememberOfferTime(clock, time.toInstant())
  val cents = commissionCents(fee)
  val terms = cents?.let { OrderTerms(it, location.trim(), time.toInstant()) }
  val issue = snapshot.draftIssue(terms, now)
  val valid = issue == null
  val colors = MaterialTheme.colorScheme
  val locale = LocalConfiguration.current.locales[0]
  Dialog(
      onDismissRequest = onDismiss,
      properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    BackHandler(enabled = showHandoffEditor) { showHandoffEditor = false }
    Surface(
        Modifier.widthIn(max = 480.dp).fillMaxWidth(0.94f),
        shape = RoundedCornerShape(28.dp),
        color = colors.background,
    ) {
      Column(Modifier.imePadding().padding(horizontal = 18.dp, vertical = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
              stringResource(R.string.negotiation_make_counteroffer_title),
              Modifier.weight(1f).semantics { heading() },
              style = MaterialTheme.typography.titleMedium,
          )
          IconButton(onClick = onDismiss) {
            Icon(
                painterResource(R.drawable.ic_catalogue_close),
                stringResource(R.string.nav_back),
                Modifier.size(20.dp),
            )
          }
        }
        Column(
            Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Text(
              stringResource(R.string.negotiation_counteroffer_intro),
              color = colors.onSurfaceVariant,
              style = OfferTypography.supporting,
          )
          OfferFeeEditor(
              snapshot.order.commissionCents,
              fee,
              cents,
              onFeeChange = { fee = it },
          )
          if (issue == DraftIssue.BELOW_MINIMUM)
              DraftError(
                  stringResource(
                      R.string.negotiation_minimum,
                      localizedOfferAmount(snapshot.order.commissionCents),
                  )
              )
          if (issue == DraftIssue.FEE) DraftError(stringResource(R.string.negotiation_invalid_fee))
          HorizontalDivider(color = colors.outlineVariant)
          Text(
              stringResource(R.string.negotiation_handoff),
              style = MaterialTheme.typography.titleMedium,
          )
          Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Column(Modifier.weight(1f)) {
              OfferHandoffSummary(
                  localizedPlaceName(location),
                  formatTripDeparture(time.toInstant(), locale, clock.zone),
              )
            }
            TextButton(
                onClick = { showHandoffEditor = !showHandoffEditor },
                enabled = !showHandoffEditor || location.trim().isValidChatText(),
                modifier = Modifier.testTag(NegotiationTestTags.EDIT_HANDOFF),
            ) {
              Text(
                  stringResource(
                      if (showHandoffEditor) R.string.negotiation_done
                      else R.string.negotiation_edit_handoff
                  )
              )
            }
          }
          if (showHandoffEditor) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
              TextField(
                  location,
                  { location = it },
                  Modifier.fillMaxWidth().testTag(NegotiationTestTags.LOCATION),
                  label = { Text(stringResource(R.string.chat_meetup_location)) },
                  leadingIcon = {
                    Icon(painterResource(R.drawable.ic_trip_map_pin), null, Modifier.size(20.dp))
                  },
                  isError = !location.trim().isValidChatText(),
                  shape = RoundedCornerShape(14.dp),
                  colors =
                      TextFieldDefaults.colors(
                          focusedContainerColor = colors.surfaceContainerHigh,
                          unfocusedContainerColor = colors.surfaceContainerHigh,
                          errorContainerColor = colors.surfaceContainerHigh,
                          focusedIndicatorColor = Color.Transparent,
                          unfocusedIndicatorColor = Color.Transparent,
                          errorIndicatorColor = Color.Transparent,
                      ),
              )
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OfferScheduleButton(
                    R.drawable.ic_trip_calendar,
                    stringResource(R.string.create_trip_date_label),
                    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                        .withLocale(locale)
                        .format(time),
                    onClick = { datePicker = true },
                    modifier = Modifier.weight(1f).testTag(NegotiationTestTags.DATE),
                )
                OfferScheduleButton(
                    R.drawable.ic_trip_clock,
                    stringResource(R.string.negotiation_time_short),
                    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
                        .withLocale(locale)
                        .format(time),
                    onClick = { timePicker = true },
                    modifier = Modifier.weight(1f).testTag(NegotiationTestTags.TIME),
                )
              }
            }
          }
          if (issue == DraftIssue.LOCATION)
              DraftError(stringResource(R.string.negotiation_invalid_location))
          if (issue == DraftIssue.TIME)
              DraftError(
                  stringResource(
                      R.string.negotiation_invalid_time,
                      formatTripDeparture(snapshot.trip.scheduledAt, locale, clock.zone),
                  )
              )
        }
        Button(
            {
              if (terms != null && snapshot.draftIssue(terms, clock.instant()) == null)
                  onPropose(terms)
            },
            Modifier.fillMaxWidth()
                .padding(top = 20.dp, bottom = 10.dp)
                .heightIn(min = 52.dp)
                .testTag(NegotiationTestTags.SEND),
            enabled = valid,
            shape = RoundedCornerShape(12.dp),
        ) {
          Text(stringResource(R.string.negotiation_send), style = OfferTypography.action)
          Spacer(Modifier.width(6.dp))
          Icon(painterResource(R.drawable.substitution_chevron), null, Modifier.size(16.dp))
        }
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
private fun OfferScheduleButton(
    @DrawableRes icon: Int,
    label: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier,
) {
  val colors = MaterialTheme.colorScheme
  Surface(
      onClick = onClick,
      modifier = modifier,
      shape = RoundedCornerShape(14.dp),
      color = colors.surfaceContainerHigh,
  ) {
    Column(
        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
      Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Icon(painterResource(icon), null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
        Text(label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
      }
      Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
  }
}

@Composable
private fun OfferFeeEditor(
    minimumCents: Int,
    fee: String,
    cents: Int?,
    onFeeChange: (String) -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val focus = LocalFocusManager.current
  val decrement = cents?.let { (it - minimumCents).coerceIn(0, FEE_STEP_CENTS) } ?: 0
  val downStep = if (decrement > 0) decrement else FEE_STEP_CENTS
  val step = money(FEE_STEP_CENTS)
  val feeLabel = stringResource(R.string.negotiation_your_fee)
  val separator =
      DecimalFormatSymbols.getInstance(LocalConfiguration.current.locales[0]).decimalSeparator
  val stepAmount = feeDraft(FEE_STEP_CENTS, separator)
  val amountStyle =
      OfferTypography.amount.copy(
          textAlign = TextAlign.Center,
          color = if (cents == null || cents < minimumCents) colors.error else colors.primary,
      )

  val amountMeasurement =
      rememberTextMeasurer()
          .measure(
              AnnotatedString(fee.ifBlank { "0" }),
              amountStyle,
              maxLines = 1,
              softWrap = false,
          )
  val amountWidth = with(LocalDensity.current) { amountMeasurement.size.width.toDp() + 6.dp }

  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
      Column(
          Modifier.padding(14.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Text(
            stringResource(R.string.negotiation_your_proposal)
                .uppercase(LocalConfiguration.current.locales[0]),
            color = colors.onSurfaceVariant,
            style = OfferTypography.eyebrow,
        )
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          BasicTextField(
              value = fee,
              onValueChange = onFeeChange,
              modifier =
                  Modifier.weight(1f, fill = false)
                      .width(amountWidth.coerceAtLeast(72.dp))
                      .heightIn(min = 50.dp)
                      .testTag(NegotiationTestTags.FEE)
                      .semantics { contentDescription = feeLabel },
              textStyle = amountStyle,
              singleLine = true,
              cursorBrush = SolidColor(colors.primary),
              keyboardOptions =
                  KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
              keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
              decorationBox = { field -> Box(contentAlignment = Alignment.Center) { field() } },
          )
          Text(
              stringResource(R.string.negotiation_currency),
              Modifier.padding(bottom = 6.dp),
              color = colors.onSurfaceVariant,
              style = OfferTypography.currency,
          )
        }
      }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      FeeStepButton(
          "−" + feeDraft(downStep, separator),
          stringResource(
              R.string.negotiation_fee_decrease,
              money(downStep),
          ),
          Modifier.weight(1f).testTag(NegotiationTestTags.FEE_DOWN),
          decrement > 0,
      ) {
        cents?.let { onFeeChange(feeDraft(it - decrement, separator)) }
      }
      FeeStepButton(
          "+$stepAmount",
          stringResource(R.string.negotiation_fee_increase, step),
          Modifier.weight(1f).testTag(NegotiationTestTags.FEE_UP),
          cents != null && cents <= Int.MAX_VALUE - FEE_STEP_CENTS,
      ) {
        cents?.let { onFeeChange(feeDraft(it + FEE_STEP_CENTS, separator)) }
      }
    }
  }
}

@Composable
private fun FeeStepButton(
    symbol: String,
    description: String,
    modifier: Modifier,
    enabled: Boolean,
    onClick: () -> Unit,
) {
  FilledTonalButton(
      onClick = onClick,
      modifier = modifier.heightIn(min = 48.dp).semantics { contentDescription = description },
      enabled = enabled,
      shape = RoundedCornerShape(12.dp),
  ) {
    Text(symbol, Modifier.clearAndSetSemantics {}, style = OfferTypography.action)
  }
}

@Composable
internal fun localizedOfferAmount(cents: Int): String =
    feeDraft(
        cents,
        DecimalFormatSymbols.getInstance(LocalConfiguration.current.locales[0]).decimalSeparator,
    )

private fun feeDraft(cents: Int, separator: Char): String =
    BigDecimal(cents).movePointLeft(2).toPlainString().replace('.', separator)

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

@Composable
private fun DraftError(message: String) {
  Text(
      message,
      Modifier.semantics { liveRegion = LiveRegionMode.Polite },
      color = MaterialTheme.colorScheme.error,
      style = OfferTypography.supporting,
  )
}

@Composable
internal fun OfferHandoffSummary(location: String, time: String) {
  val colors = MaterialTheme.colorScheme
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Icon(
        painterResource(R.drawable.ic_trip_map_pin),
        null,
        Modifier.size(22.dp),
        tint = colors.primary,
    )
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(location, style = OfferTypography.supporting, fontWeight = FontWeight.Bold)
      Text(time, color = colors.onSurfaceVariant, style = OfferTypography.supporting)
    }
  }
}
