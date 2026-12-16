package com.commando.app.ui.trips

// AI assistance: Claude Code.
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.commando.app.R
import java.text.DateFormatSymbols
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** Rows shown in a wheel; odd, so one row sits in the middle. */
private const val VISIBLE_ROWS = 5
/** Copies of a looping wheel's values, so it can be scrolled a long way in both directions. */
private const val LOOP_COPIES = 1_000
private const val HOURS_PER_DAY = 24
private const val HOURS_PER_PERIOD = 12
private const val MINUTES_PER_HOUR = 60
private const val PERIODS_PER_DAY = 2
private const val TWO_DIGITS = "%02d"
private const val TIME_SEPARATOR = ":"
private const val FADED_ROW_ALPHA = 0.4f
private const val BAND_ALPHA = 0.16f
// In sp, so the rows grow with the user's font size.
private val ROW_HEIGHT = 40.sp
private val ROW_TEXT_SIZE = 22.sp
private val WHEEL_WIDTH = 64.dp
private val ROW_PADDING = 8.dp
private val BAND_SHAPE = RoundedCornerShape(12.dp)

/**
 * Wheels the user scrolls to pick an hour and a minute, instead of a clock dial.
 *
 * @param time the time shown in the middle row.
 * @param is24Hour shows hours 00 to 23; otherwise hours 1 to 12 plus an AM/PM wheel.
 * @param onTimeChange called each time a wheel moves to another row, with an update that changes
 *   only that wheel's part of the time. Apply it to the latest time, so that two wheels moving at
 *   once both keep their part.
 */
@Composable
internal fun TimeWheelPicker(
    time: LocalTime,
    is24Hour: Boolean,
    onTimeChange: (update: (LocalTime) -> LocalTime) -> Unit,
    modifier: Modifier = Modifier,
) {
  val locale = LocalConfiguration.current.locales[0]
  val rowHeight = with(LocalDensity.current) { ROW_HEIGHT.toDp() }
  Box(modifier, contentAlignment = Alignment.Center) {
    Box(
        Modifier.fillMaxWidth()
            .height(rowHeight)
            .clip(BAND_SHAPE)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = BAND_ALPHA))
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
      if (is24Hour) {
        Wheel(
            count = HOURS_PER_DAY,
            selected = time.hour,
            label = { TWO_DIGITS.format(locale, it) },
            description = R.string.create_trip_time_hour,
            tag = CreateTripScreenTestTags.HOUR_WHEEL,
            rowHeight = rowHeight,
        ) { hour ->
          onTimeChange { it.withHour(hour) }
        }
      } else {
        Wheel(
            count = HOURS_PER_PERIOD,
            selected = time.hour % HOURS_PER_PERIOD,
            label = { (if (it == 0) HOURS_PER_PERIOD else it).toString() },
            description = R.string.create_trip_time_hour,
            tag = CreateTripScreenTestTags.HOUR_WHEEL,
            rowHeight = rowHeight,
        ) { hour ->
          onTimeChange { it.withHour(it.hour - it.hour % HOURS_PER_PERIOD + hour) }
        }
      }
      Text(TIME_SEPARATOR, fontSize = ROW_TEXT_SIZE, fontWeight = FontWeight.Medium)
      Wheel(
          count = MINUTES_PER_HOUR,
          selected = time.minute,
          label = { TWO_DIGITS.format(locale, it) },
          description = R.string.create_trip_time_minute,
          tag = CreateTripScreenTestTags.MINUTE_WHEEL,
          rowHeight = rowHeight,
      ) { minute ->
        onTimeChange { it.withMinute(minute) }
      }
      if (!is24Hour) {
        val periods = remember(locale) { DateFormatSymbols.getInstance(locale).amPmStrings }
        Wheel(
            count = PERIODS_PER_DAY,
            selected = time.hour / HOURS_PER_PERIOD,
            label = { periods[it] },
            description = R.string.create_trip_time_period,
            tag = CreateTripScreenTestTags.PERIOD_WHEEL,
            rowHeight = rowHeight,
            looping = false,
        ) { period ->
          onTimeChange { it.withHour(it.hour % HOURS_PER_PERIOD + period * HOURS_PER_PERIOD) }
        }
      }
    }
  }
}

/**
 * One scrolling column of values that snaps its nearest row to the middle. TalkBack reads it as an
 * adjustable control named [description], so it can be changed without scrolling.
 */
@Composable
private fun Wheel(
    count: Int,
    selected: Int,
    label: (Int) -> String,
    @StringRes description: Int,
    tag: String,
    rowHeight: Dp,
    looping: Boolean = true,
    onSelected: (Int) -> Unit,
) {
  val listState =
      rememberLazyListState(if (looping) count * (LOOP_COPIES / 2) + selected else selected)
  val scope = rememberCoroutineScope()
  val onSelectedNow by rememberUpdatedState(onSelected)
  val middle by remember { derivedStateOf { listState.middleRow() } }
  LaunchedEffect(listState) {
    snapshotFlow { middle % count }.distinctUntilChanged().drop(1).collect { onSelectedNow(it) }
  }
  val name = stringResource(description)
  LazyColumn(
      state = listState,
      // Padding of half the wheel lets the first and last rows reach the middle.
      contentPadding = PaddingValues(vertical = rowHeight * (VISIBLE_ROWS / 2)),
      flingBehavior = rememberSnapFlingBehavior(listState, SnapPosition.Start),
      horizontalAlignment = Alignment.CenterHorizontally,
      modifier =
          // At least WHEEL_WIDTH, wider when a large font needs it.
          Modifier.widthIn(min = WHEEL_WIDTH)
              .height(rowHeight * VISIBLE_ROWS)
              .testTag(tag)
              .clearAndSetSemantics {
                contentDescription = name
                stateDescription = label(selected)
                progressBarRangeInfo =
                    ProgressBarRangeInfo(selected.toFloat(), 0f..(count - 1).toFloat(), count - 2)
                setProgress { target ->
                  val value = targetRow(selected, target).coerceIn(0, count - 1)
                  scope.launch { listState.animateScrollToItem(middle - selected + value) }
                  true
                }
              },
  ) {
    items(if (looping) count * LOOP_COPIES else count) { row ->
      Box(
          Modifier.height(rowHeight).padding(horizontal = ROW_PADDING),
          contentAlignment = Alignment.Center,
      ) {
        Text(
            label(row % count),
            fontSize = ROW_TEXT_SIZE,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.alpha(if (row == middle) 1f else FADED_ROW_ALPHA),
        )
      }
    }
  }
}

/**
 * Row that a TalkBack adjustment to [target] selects, moving at least one row away from [selected].
 * Android's increment can be smaller than one row (0.05 on the two-row AM/PM wheel), so rounding
 * alone would keep the current row.
 */
internal fun targetRow(selected: Int, target: Float): Int =
    when {
      target > selected -> ceil(target).toInt()
      target < selected -> floor(target).toInt()
      else -> selected
    }

/** Index of the row whose centre is closest to the middle of the wheel. */
private fun LazyListState.middleRow(): Int {
  val info = layoutInfo
  val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2
  return info.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - middle) }?.index
      ?: firstVisibleItemIndex
}
