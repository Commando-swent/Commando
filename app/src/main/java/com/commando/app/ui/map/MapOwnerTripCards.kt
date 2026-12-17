package com.commando.app.ui.map

// AI assistance: Claude Code. Design canvas: "Map · A — Trip pill + action card".
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.ui.trips.CommandoTripStep
import com.commando.app.ui.trips.CommandoTripTestTags
import com.commando.app.ui.trips.OwnerTripProgressState
import com.commando.app.ui.trips.TripProgressStepper
import com.commando.app.ui.trips.canReportDelay
import com.commando.app.ui.trips.label
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay

private val PILL_HEIGHT = 44.dp
private val PILL_PADDING_START = 10.dp
private val PILL_PADDING_END = 14.dp
private val PILL_DOT_BOX = 24.dp
private val PILL_DOT = 8.dp
private val PILL_GAP = 10.dp
private val CARD_PADDING = 16.dp
private val CARD_GAP = 14.dp
private val CARD_ICON_BOX = 48.dp
private val CARD_ICON = 24.dp
private val CARD_ICON_RADIUS = 14.dp
private const val MINUTE_MILLIS = 60_000L

/**
 * Pill at the top left of the map that replaces "Your trip · Route preview": a live dot, the step
 * ("Shopping") and the time left before the return ("41 min").
 *
 * @param minutesLeft Minutes until the trip's return time; null hides the time.
 */
@Composable
fun MapTripPill(
    step: CommandoTripStep,
    delayed: Boolean,
    minutesLeft: Long?,
    modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  val accent = if (delayed && step.canReportDelay) colors.error else colors.primary
  Surface(
      modifier = modifier.heightIn(min = PILL_HEIGHT).testTag(CommandoTripTestTags.MAP_PILL),
      shape = RoundedCornerShape(50),
      color = colors.surfaceContainerLow,
      border = BorderStroke(1.dp, colors.outlineVariant),
      shadowElevation = 10.dp,
  ) {
    Row(
        Modifier.padding(start = PILL_PADDING_START, end = PILL_PADDING_END),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PILL_GAP),
    ) {
      Box(
          Modifier.size(PILL_DOT_BOX).background(colors.primaryContainer, CircleShape),
          contentAlignment = Alignment.Center,
      ) {
        Box(Modifier.size(PILL_DOT).background(accent, CircleShape))
      }
      Text(
          stringResource(
              if (delayed && step.canReportDelay) R.string.delivery_delayed else step.label
          ),
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.SemiBold,
      )
      if (minutesLeft != null && step != CommandoTripStep.DONE)
          Text(
              stringResource(R.string.commando_trip_minutes_left, minutesLeft),
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
              color = accent,
          )
    }
  }
}

/**
 * Bottom card of the owner map: compact stepper, the current place with a key figure, the link to
 * its trip details.
 *
 * @param place Name of the store or handoff point the Commando is at or heading to.
 * @param atHandoff True once past the store; switches the icon and the caption.
 * @param figure Key figure on the right ("3 orders", "13:00", "1/3"); null hides it.
 * @param figureCaption Caption under [figure].
 */
@Composable
fun MapNextStopCard(
    state: OwnerTripProgressState,
    place: String,
    atHandoff: Boolean,
    figure: String?,
    figureCaption: String?,
    onManageTrip: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  MapFloatingSurface(
      modifier.fillMaxWidth().testTag(CommandoTripTestTags.MAP_NEXT_STOP),
      cornerRadius = 24.dp,
      color = colors.surfaceContainerLow,
  ) {
    Column(Modifier.padding(CARD_PADDING), verticalArrangement = Arrangement.spacedBy(CARD_GAP)) {
      TripProgressStepper(state.step, showLabels = false)
      Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        PlaceIcon(if (atHandoff) R.drawable.ic_trip_map_pin else R.drawable.ic_catalogue_store)
        Column(Modifier.weight(1f)) {
          Text(
              stringResource(state.step.caption),
              style = MaterialTheme.typography.labelSmall,
              color = colors.onSurfaceVariant,
          )
          Text(
              place,
              style = MaterialTheme.typography.titleLarge,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
          )
        }
        if (figure != null)
            Column(horizontalAlignment = Alignment.End) {
              Text(
                  figure,
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  color = colors.primary,
              )
              if (figureCaption != null)
                  Text(
                      figureCaption,
                      style = MaterialTheme.typography.labelSmall,
                      color = colors.onSurfaceVariant,
                  )
            }
      }
      if (state.hasPending) {
        Text(
            stringResource(R.string.home_order_pending),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
      }
      TextButton(onManageTrip, Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.home_manage_trip))
      }
    }
  }
}

/** Minutes from now until [until], refreshed every minute; null when [until] is null. */
@Composable
fun rememberMinutesUntil(until: Instant?, now: () -> Instant = Instant::now): Long? {
  if (until == null) return null
  var minutes by
      remember(until) {
        mutableLongStateOf(Duration.between(now(), until).toMinutes().coerceAtLeast(0))
      }
  LaunchedEffect(until) {
    while (true) {
      delay(MINUTE_MILLIS)
      minutes = Duration.between(now(), until).toMinutes().coerceAtLeast(0)
    }
  }
  return minutes
}

@Composable
private fun PlaceIcon(@DrawableRes icon: Int) {
  Surface(
      shape = RoundedCornerShape(CARD_ICON_RADIUS),
      color = MaterialTheme.colorScheme.secondaryContainer,
  ) {
    Box(Modifier.size(CARD_ICON_BOX), contentAlignment = Alignment.Center) {
      Icon(
          painterResource(icon),
          null,
          Modifier.size(CARD_ICON),
          tint = MaterialTheme.colorScheme.primary,
      )
    }
  }
}

private val CommandoTripStep.caption: Int
  get() =
      when (this) {
        CommandoTripStep.OPEN -> R.string.commando_trip_caption_first_stop
        CommandoTripStep.SHOPPING -> R.string.commando_trip_caption_at
        CommandoTripStep.ON_THE_WAY -> R.string.map_next_stop_label
        CommandoTripStep.ARRIVED -> R.string.commando_trip_caption_hand_over
        CommandoTripStep.DONE -> R.string.commando_trip_chip_done
      }
