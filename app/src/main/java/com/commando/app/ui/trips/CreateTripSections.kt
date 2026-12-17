package com.commando.app.ui.trips

// AI assistance: Claude Code. Card layout of the trip creation form: one tap per choice instead of
// a menu or dialog for each field.
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.Location
import com.commando.app.model.TripLocations
import java.time.LocalDate
import java.time.LocalTime

/** Today and the next days offered as chips; any later day goes through the calendar. */
private const val QUICK_DAYS = 5L

/** A titled card that groups related fields of the trip form. */
@Composable
internal fun FormSection(
    @StringRes title: Int,
    @DrawableRes icon: Int,
    content: @Composable ColumnScope.() -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  Surface(
      shape = FieldShape,
      color = colors.surfaceContainerLow,
      border = BorderStroke(1.dp, colors.outlineVariant),
  ) {
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(
          Modifier.semantics(mergeDescendants = true) { heading() },
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(painterResource(icon), null, Modifier.size(20.dp), tint = colors.primary)
        Text(
            stringResource(title),
            style = tripTextStyle(15, 20, FontWeight.Bold),
            color = colors.onSurface,
        )
      }
      content()
    }
  }
}

/** One card per store, so several stores can be ticked without reopening a menu. */
@Composable
internal fun StoreCards(selected: List<Location>, enabled: Boolean, onToggle: (Location) -> Unit) {
  val colors = MaterialTheme.colorScheme
  Row(
      Modifier.testTag(CreateTripScreenTestTags.STORE_FIELD),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    TripLocations.stores.forEach { store ->
      val checked = store in selected
      Surface(
          checked = checked,
          onCheckedChange = { onToggle(store) },
          enabled = enabled,
          shape = FieldShape,
          color = if (checked) colors.primaryContainer else colors.surfaceContainer,
          border = BorderStroke(1.dp, if (checked) colors.primary else colors.outlineVariant),
          modifier =
              Modifier.weight(1f).testTag(CreateTripScreenTestTags.locationOption(store.name)),
      ) {
        Row(
            Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
          Spacer(Modifier.width(10.dp))
          Text(
              store.name,
              style = tripTextStyle(14, 20, FontWeight.SemiBold),
              color = if (checked) colors.onPrimaryContainer else colors.onSurface,
          )
        }
      }
    }
  }
}

/** Chips for today and the next few days, then one that opens the calendar for any other day. */
@Composable
internal fun DayChips(
    selected: LocalDate?,
    today: LocalDate,
    enabled: Boolean,
    onSelect: (LocalDate) -> Unit,
    onOpenCalendar: () -> Unit,
) {
  val days = (0 until QUICK_DAYS).map(today::plusDays)
  val otherDay = selected?.takeIf { it !in days }
  Row(
      Modifier.horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    days.forEachIndexed { index, day ->
      FilterChip(
          selected = day == selected,
          onClick = { onSelect(day) },
          label = { ChipText(formatDate(day, today)) },
          enabled = enabled,
          modifier = Modifier.testTag(CreateTripScreenTestTags.dayOption(index)),
      )
    }
    FilterChip(
        selected = otherDay != null,
        onClick = onOpenCalendar,
        label = {
          ChipText(
              otherDay?.let { formatDate(it, today) }
                  ?: stringResource(R.string.create_trip_date_placeholder)
          )
        },
        leadingIcon = {
          Icon(painterResource(R.drawable.ic_trip_calendar), null, Modifier.size(18.dp))
        },
        enabled = enabled,
        modifier = Modifier.testTag(CreateTripScreenTestTags.DATE_FIELD),
    )
  }
}

/** Chip labels use the form's 14sp text, not the theme's larger label style. */
@Composable
private fun ChipText(text: String) {
  Text(text, style = tripTextStyle(14, 20, FontWeight.Medium))
}

/** The shopping and return times side by side; each opens the time wheel. */
@Composable
internal fun TimeRange(
    state: CreateTripUiState,
    enabled: Boolean,
    onPickTime: () -> Unit,
    onPickReturnTime: () -> Unit,
) {
  // Same height for both tiles when a translated label wraps.
  Row(
      Modifier.height(IntrinsicSize.Min),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    TimeTile(
        label = R.string.create_trip_time_label,
        value = state.time,
        isError = state.timeError != null,
        enabled = enabled,
        onClick = onPickTime,
        tag = CreateTripScreenTestTags.TIME_FIELD,
        modifier = Modifier.weight(1f),
    )
    Icon(
        painterResource(R.drawable.ic_trip_arrow_left),
        null,
        Modifier.size(20.dp).rotate(180f),
        tint = MaterialTheme.colorScheme.outline,
    )
    TimeTile(
        label = R.string.create_trip_return_time_label,
        value = state.returnTime,
        isError = state.returnTimeError != null,
        enabled = enabled,
        onClick = onPickReturnTime,
        tag = CreateTripScreenTestTags.RETURN_TIME_FIELD,
        modifier = Modifier.weight(1f),
    )
  }
  state.timeError?.let { FieldMessage(null, it, CreateTripScreenTestTags.TIME_ERROR) }
  FieldMessage(
      R.string.create_trip_return_helper,
      state.returnTimeError,
      CreateTripScreenTestTags.RETURN_TIME_ERROR,
  )
}

@Composable
private fun TimeTile(
    @StringRes label: Int,
    value: LocalTime?,
    isError: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier,
) {
  val colors = MaterialTheme.colorScheme
  Surface(
      onClick = onClick,
      enabled = enabled,
      shape = FieldShape,
      color = colors.surfaceContainer,
      border =
          if (isError) BorderStroke(1.5.dp, colors.error)
          else BorderStroke(1.dp, colors.outlineVariant),
      modifier = modifier.fillMaxHeight().testTag(tag),
  ) {
    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
      Text(
          stringResource(label),
          style = tripTextStyle(12, 16, FontWeight.Medium),
          color = colors.onSurfaceVariant,
      )
      Text(
          value?.format(TimeFormatter) ?: stringResource(R.string.create_trip_time_placeholder),
          style = tripTextStyle(if (value != null) 20 else 15, 28, FontWeight.Bold),
          color = if (value != null) colors.onSurface else colors.onSurfaceVariant,
      )
    }
  }
}

/**
 * Every meeting point as a chip in one row that scrolls sideways, like the day chips, so the whole
 * form fits on one phone screen.
 */
@Composable
internal fun HandoffChips(selected: Location?, enabled: Boolean, onSelect: (Location) -> Unit) {
  Row(
      Modifier.horizontalScroll(rememberScrollState())
          .testTag(CreateTripScreenTestTags.HANDOFF_LOCATION_FIELD),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    TripLocations.handoffPoints.forEach { point ->
      FilterChip(
          selected = point == selected,
          onClick = { onSelect(point) },
          label = { ChipText(localizedPlaceName(point)) },
          enabled = enabled,
          modifier = Modifier.testTag(CreateTripScreenTestTags.locationOption(point.name)),
      )
    }
  }
}

/** The order capacity between minus and plus buttons; the number can still be typed. */
@Composable
internal fun CapacityStepper(
    capacity: String,
    error: CreateTripError?,
    enabled: Boolean,
    onChange: (String) -> Unit,
) {
  val count = capacity.toIntOrNull()
  Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
          stringResource(R.string.create_trip_capacity_label),
          style = tripTextStyle(14, 20, FontWeight.SemiBold),
          color = MaterialTheme.colorScheme.onSurface,
      )
      FieldMessage(
          R.string.create_trip_capacity_helper,
          error,
          CreateTripScreenTestTags.CAPACITY_ERROR,
      )
    }
    StepButton(
        R.drawable.ic_catalogue_minus,
        R.string.create_trip_capacity_decrease,
        enabled = enabled && count != null && count > 1,
        tag = CreateTripScreenTestTags.CAPACITY_DECREASE,
    ) {
      count?.let { onChange((it - 1).toString()) }
    }
    OutlinedTextField(
        value = capacity,
        onValueChange = onChange,
        enabled = enabled,
        singleLine = true,
        isError = error != null,
        textStyle = tripTextStyle(16, 22, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.width(64.dp).testTag(CreateTripScreenTestTags.CAPACITY_FIELD),
    )
    StepButton(
        R.drawable.ic_catalogue_plus,
        R.string.create_trip_capacity_increase,
        // A typed Int.MAX_VALUE would overflow to a negative capacity.
        enabled = enabled && count != Int.MAX_VALUE,
        tag = CreateTripScreenTestTags.CAPACITY_INCREASE,
    ) {
      onChange(((count ?: 0) + 1).toString())
    }
  }
}

@Composable
private fun StepButton(
    @DrawableRes icon: Int,
    @StringRes description: Int,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
  OutlinedIconButton(onClick = onClick, enabled = enabled, modifier = Modifier.testTag(tag)) {
    Icon(painterResource(icon), stringResource(description), Modifier.size(20.dp))
  }
}
