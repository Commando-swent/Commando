package com.commando.app.ui.trips

// AI assistance: Claude Code. Figma/Design canvas: "Trips · A — Stepper card", "Map · A".
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.data.repository.orders.DeliveryStage
import com.commando.app.model.TripTransition

private val STEPPER_GAP = 6.dp
private val STEPPER_BAR_HEIGHT = 6.dp
private val STEPPER_LABEL_GAP = 8.dp
private val CHIP_PADDING_H = 12.dp
private val CHIP_PADDING_V = 6.dp
private val CHIP_DOT = 7.dp
private val ACTION_HEIGHT = 56.dp
private val ACTION_PROGRESS = 20.dp
private val ACTION_ICON = 20.dp
private val TOUCH_TARGET = 44.dp

/** Steps drawn by the stepper, in order; [CommandoTripStep.OPEN] fills none of them. */
private val STEPPER_STEPS =
    listOf(
        CommandoTripStep.SHOPPING,
        CommandoTripStep.ON_THE_WAY,
        CommandoTripStep.ARRIVED,
        CommandoTripStep.DONE,
    )

/** Test tags of the trip progress components. */
object CommandoTripTestTags {
  const val STEPPER = "commando_trip_stepper"
  const val STATUS_CHIP = "commando_trip_status_chip"
  const val NEXT_ACTION = "commando_trip_next_action"
  const val REPORT_DELAY = "commando_trip_report_delay"
  const val RETRY = "commando_trip_retry"
  const val MAP_PILL = "commando_trip_map_pill"
  const val MAP_NEXT_STOP = "commando_trip_map_next_stop"
}

/**
 * Four bars (Shopping, On the way, Arrived, Done); a bar fills once its step is reached and the
 * current step's label is highlighted.
 *
 * @param showLabels False for the compact version of the map card.
 */
@Composable
fun TripProgressStepper(
    step: CommandoTripStep,
    modifier: Modifier = Modifier,
    showLabels: Boolean = true,
) {
  val colors = MaterialTheme.colorScheme
  val current = stringResource(step.label)
  Row(
      modifier.fillMaxWidth().testTag(CommandoTripTestTags.STEPPER).semantics {
        contentDescription = current
      },
      horizontalArrangement = Arrangement.spacedBy(STEPPER_GAP),
  ) {
    STEPPER_STEPS.forEach { item ->
      val reached = step.ordinal >= item.ordinal
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(STEPPER_LABEL_GAP)) {
        Box(
            Modifier.fillMaxWidth()
                .height(STEPPER_BAR_HEIGHT)
                .background(
                    if (reached) colors.primary else colors.outlineVariant,
                    RoundedCornerShape(STEPPER_BAR_HEIGHT / 2),
                )
        )
        if (showLabels)
            Text(
                stringResource(item.label),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color =
                    when {
                      item == step -> colors.primary
                      reached -> colors.onSecondaryContainer
                      else -> colors.outline
                    },
                maxLines = 1,
            )
      }
    }
  }
}

/** Rounded status chip with a dot: "Open for orders", "Shopping now", … or "Delayed". */
@Composable
fun TripStatusChip(step: CommandoTripStep, delayed: Boolean, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  val (container, content) =
      when {
        delayed && step.canReportDelay -> colors.errorContainer to colors.onErrorContainer
        step == CommandoTripStep.DONE -> colors.surfaceContainerHighest to colors.onSurfaceVariant
        step == CommandoTripStep.OPEN -> colors.secondaryContainer to colors.onSecondaryContainer
        else -> colors.primaryContainer to colors.primary
      }
  Surface(modifier.testTag(CommandoTripTestTags.STATUS_CHIP), RoundedCornerShape(50), container) {
    Row(
        Modifier.padding(horizontal = CHIP_PADDING_H, vertical = CHIP_PADDING_V),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CHIP_PADDING_V),
    ) {
      Box(Modifier.size(CHIP_DOT).background(content, CircleShape))
      Text(
          stringResource(
              if (delayed && step.canReportDelay) R.string.delivery_delayed else step.chipLabel
          ),
          style = MaterialTheme.typography.labelMedium,
          fontWeight = FontWeight.SemiBold,
          color = content,
      )
    }
  }
}

/**
 * Full-width primary button whose label is the next step ("Start shopping", "Done — I'm on my way",
 * …). Shows a spinner while [OwnerTripProgressState.busy]; draws nothing once the trip is done.
 */
@Composable
fun TripNextActionButton(
    state: OwnerTripProgressState,
    onAdvance: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val action = state.nextAction ?: return
  val completing = action == CommandoTripAction.Transition(TripTransition.COMPLETE)
  var confirmEnd by rememberSaveable(completing, state.canAdvance) { mutableStateOf(false) }
  Button(
      onClick = { if (completing) confirmEnd = true else onAdvance() },
      enabled = state.canAdvance,
      modifier =
          modifier.fillMaxWidth().height(ACTION_HEIGHT).testTag(CommandoTripTestTags.NEXT_ACTION),
      shape = RoundedCornerShape(50),
      colors =
          ButtonDefaults.buttonColors(
              containerColor = MaterialTheme.colorScheme.primary,
              contentColor = MaterialTheme.colorScheme.onPrimary,
          ),
  ) {
    if (state.busy) {
      CircularProgressIndicator(Modifier.size(ACTION_PROGRESS), strokeWidth = 2.dp)
      Spacer(Modifier.width(STEPPER_LABEL_GAP))
      Text(stringResource(R.string.delivery_updating), maxLines = 1)
    } else {
      Text(
          stringResource(action.label),
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
      )
      Spacer(Modifier.width(STEPPER_LABEL_GAP))
      Icon(
          painterResource(R.drawable.substitution_chevron),
          null,
          Modifier.size(ACTION_ICON),
      )
    }
  }
  if (confirmEnd && completing && state.canAdvance) {
    TripTransitionConfirmation(
        TripTransition.COMPLETE,
        onConfirm = {
          confirmEnd = false
          onAdvance()
        },
        onDismiss = { confirmEnd = false },
    )
  }
}

/**
 * Line under the next-action button: what the tap will do, or the error to fix, plus "Report delay"
 * while shopping or on the way.
 */
@Composable
fun TripActionHint(
    state: OwnerTripProgressState,
    onReportDelay: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    when {
      state.failed ->
          TextButton(onRetry, Modifier.testTag(CommandoTripTestTags.RETRY)) {
            Text(stringResource(R.string.delivery_error))
          }
      state.updateFailed ->
          Text(
              stringResource(R.string.delivery_update_error),
              Modifier.weight(1f),
              style = MaterialTheme.typography.bodySmall,
              color = colors.error,
          )
      else ->
          Text(
              state.hint(),
              Modifier.weight(1f),
              style = MaterialTheme.typography.bodySmall,
              color = colors.onSurfaceVariant,
          )
    }
    if (state.step.canReportDelay && !state.delayed)
        TextButton(
            onReportDelay,
            Modifier.heightIn(min = TOUCH_TARGET).testTag(CommandoTripTestTags.REPORT_DELAY),
            enabled = state.online && !state.busy && !state.failed,
        ) {
          Text(
              stringResource(R.string.commando_trip_report_delay),
              fontWeight = FontWeight.SemiBold,
          )
        }
  }
}

@Composable
private fun OwnerTripProgressState.hint(): String =
    when (step) {
      CommandoTripStep.OPEN ->
          stringResource(
              if (hasPending) R.string.commando_pending_start else R.string.commando_trip_hint_open
          )
      CommandoTripStep.SHOPPING -> stringResource(R.string.commando_trip_hint_shopping)
      CommandoTripStep.ON_THE_WAY -> stringResource(R.string.commando_trip_hint_on_the_way)
      CommandoTripStep.ARRIVED ->
          if (canComplete) stringResource(R.string.commando_trip_hint_can_end)
          else if (hasPending) stringResource(R.string.commando_pending_end)
          else
              pluralStringResource(
                  R.plurals.commando_trip_hint_handover,
                  deliveredCount,
                  deliveredCount,
                  orderCount,
              )
      CommandoTripStep.DONE -> stringResource(R.string.commando_trip_hint_done)
    }

@get:StringRes
internal val CommandoTripStep.label: Int
  get() =
      when (this) {
        CommandoTripStep.OPEN -> R.string.home_trip_open
        CommandoTripStep.SHOPPING -> R.string.delivery_shopping
        CommandoTripStep.ON_THE_WAY -> R.string.delivery_on_the_way
        CommandoTripStep.ARRIVED -> R.string.delivery_arrived
        CommandoTripStep.DONE -> R.string.commando_trip_step_done
      }

@get:StringRes
private val CommandoTripStep.chipLabel: Int
  get() =
      when (this) {
        CommandoTripStep.OPEN -> R.string.commando_trip_chip_open
        CommandoTripStep.SHOPPING -> R.string.home_trip_shopping
        CommandoTripStep.ON_THE_WAY -> R.string.delivery_on_the_way
        CommandoTripStep.ARRIVED -> R.string.commando_trip_chip_arrived
        CommandoTripStep.DONE -> R.string.commando_trip_chip_done
      }

@get:StringRes
private val CommandoTripAction.label: Int
  get() =
      when (this) {
        is CommandoTripAction.Transition ->
            if (transition == TripTransition.CLOSE) R.string.map_start_shopping
            else R.string.commando_trip_action_end
        is CommandoTripAction.Deliver ->
            if (stage == DeliveryStage.ARRIVED) R.string.commando_trip_action_arrived
            else R.string.commando_trip_action_on_the_way
      }

/**
 * Stepper, next-action button and hint, in the order of the Home trip card (Design canvas "Trips ·
 * A"). The stepper goes under the card header; the button and the hint end the card.
 */
@Composable
fun OwnerTripProgressActions(
    state: OwnerTripProgressState,
    onAdvance: () -> Unit,
    onReportDelay: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
  Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(STEPPER_LABEL_GAP)) {
    TripStatusChip(state.step, state.delayed)
    TripProgressStepper(state.step)
    TripNextActionButton(state, onAdvance)
    TripActionHint(state, onReportDelay, onRetry)
  }
}
