package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Claude Code split status, error and saving feedback after review.
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.data.repository.orders.DeliveryStage

private val deliverySteps =
    listOf(DeliveryStage.SHOPPING, DeliveryStage.ON_THE_WAY, DeliveryStage.ARRIVED)

@get:StringRes
private val DeliveryStage.label: Int
  get() =
      when (this) {
        DeliveryStage.SHOPPING -> R.string.delivery_shopping
        DeliveryStage.ON_THE_WAY -> R.string.delivery_on_the_way
        DeliveryStage.ARRIVED -> R.string.delivery_arrived
        DeliveryStage.DELAYED -> R.string.delivery_delayed
      }

/** Confirmed progress for both participants, with controls for the Commando only. */
@Composable
fun DeliveryProgressPanel(
    state: DeliveryProgressState,
    owner: Boolean,
    onUpdate: (DeliveryStage) -> Unit,
    onRetry: () -> Unit = {},
) {
  val colors = MaterialTheme.colorScheme
  val status =
      when {
        !state.online -> R.string.delivery_offline
        state.failed -> R.string.delivery_error
        state.stage != null -> state.stage.label
        state.confirmed -> R.string.delivery_not_started
        else -> R.string.delivery_waiting
      }
  val showReadNotice = !state.online || state.failed || (state.stage == null && !state.confirmed)
  val showTrack = owner && !state.failed
  val currentOnTrack = state.stage in deliverySteps && state.online
  OrderDetailsCard(contentPadding = 12.dp, spacing = 10.dp) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Text(
          stringResource(R.string.delivery_title),
          Modifier.weight(1f).semantics { heading() },
          style = MaterialTheme.typography.titleSmall,
      )
      if (!showReadNotice && (!showTrack || !currentOnTrack)) {
        val delayed = state.stage == DeliveryStage.DELAYED
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = if (delayed) colors.errorContainer else colors.secondaryContainer,
            contentColor = if (delayed) colors.onErrorContainer else colors.onSecondaryContainer,
        ) {
          Text(
              stringResource(status),
              Modifier.deliveryAnnouncement(DeliveryProgressTestTags.STATUS)
                  .padding(horizontal = 9.dp, vertical = 5.dp),
              style = MaterialTheme.typography.labelMedium,
          )
        }
      }
    }
    if (showTrack) DeliverySteps(state.stage, currentOnTrack)
    if (showReadNotice) {
      Text(
          stringResource(status),
          Modifier.deliveryAnnouncement(DeliveryProgressTestTags.STATUS),
          style = MaterialTheme.typography.bodySmall,
          color = colors.onSurfaceVariant,
      )
    }
    val feedback =
        when {
          state.busy -> R.string.delivery_updating
          state.updateFailed -> R.string.delivery_update_error
          else -> null
        }
    if (feedback != null) {
      Text(
          stringResource(feedback),
          Modifier.deliveryAnnouncement(DeliveryProgressTestTags.FEEDBACK),
          color = if (state.busy) colors.onSurfaceVariant else colors.error,
          style = MaterialTheme.typography.bodySmall,
      )
    }
    if (state.failed) {
      TextButton(onClick = onRetry, enabled = state.online) {
        Text(stringResource(R.string.delivery_retry))
      }
    }
    if (owner) DeliveryStageActions(state, onUpdate)
  }
}

private fun Modifier.deliveryAnnouncement(tag: String) =
    testTag(tag).semantics { liveRegion = LiveRegionMode.Polite }

@Composable
private fun DeliverySteps(stage: DeliveryStage?, announceCurrent: Boolean) {
  val colors = MaterialTheme.colorScheme
  val currentIndex = deliverySteps.indexOf(stage)
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    deliverySteps.forEachIndexed { index, step ->
      val current = index == currentIndex
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier.fillMaxWidth()
                .height(5.dp)
                .background(
                    when {
                      current -> colors.primary
                      index < currentIndex -> colors.primary.copy(alpha = .55f)
                      else -> colors.outlineVariant
                    },
                    MaterialTheme.shapes.extraLarge,
                )
        )
        Text(
            stringResource(step.label),
            if (current && announceCurrent)
                Modifier.deliveryAnnouncement(DeliveryProgressTestTags.STATUS)
            else Modifier,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
            color = if (current) colors.primary else colors.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun DeliveryStageActions(state: DeliveryProgressState, onUpdate: (DeliveryStage) -> Unit) {
  val enabled = state.confirmed && state.online && !state.busy && !state.failed
  var editing by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(enabled) { if (!enabled) editing = false }
  val next =
      when (state.stage) {
        null -> DeliveryStage.SHOPPING
        DeliveryStage.SHOPPING -> DeliveryStage.ON_THE_WAY
        DeliveryStage.ON_THE_WAY -> DeliveryStage.ARRIVED
        DeliveryStage.ARRIVED,
        DeliveryStage.DELAYED -> null
      }
  val delayed = state.stage == DeliveryStage.DELAYED
  if (next != null || delayed) {
    Button(
        onClick = { if (next != null) onUpdate(next) else editing = true },
        modifier =
            Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag(
                    next?.let(DeliveryProgressTestTags::stage)
                        ?: DeliveryProgressTestTags.CHANGE_STAGE
                ),
        enabled = enabled,
    ) {
      Text(
          stringResource(
              when (next) {
                DeliveryStage.SHOPPING -> R.string.map_start_shopping
                DeliveryStage.ON_THE_WAY -> R.string.delivery_action_leave
                DeliveryStage.ARRIVED -> R.string.commando_trip_action_arrived
                else -> R.string.delivery_action_resume
              }
          ),
          Modifier.weight(1f),
      )
      Spacer(Modifier.width(8.dp))
      Icon(painterResource(R.drawable.substitution_chevron), null, Modifier.size(18.dp))
    }
  }
  if (!delayed) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      TextButton(
          onClick = { onUpdate(DeliveryStage.DELAYED) },
          enabled = enabled,
          modifier = Modifier.testTag(DeliveryProgressTestTags.stage(DeliveryStage.DELAYED)),
          contentPadding = PaddingValues(horizontal = 8.dp),
      ) {
        Text(stringResource(R.string.commando_trip_report_delay))
      }
      TextButton(
          onClick = { editing = true },
          enabled = enabled,
          modifier = Modifier.testTag(DeliveryProgressTestTags.CHANGE_STAGE),
          colors =
              ButtonDefaults.textButtonColors(
                  contentColor = MaterialTheme.colorScheme.onSurfaceVariant
              ),
          contentPadding = PaddingValues(horizontal = 8.dp),
      ) {
        Text(stringResource(R.string.delivery_change_stage))
      }
    }
  }
  if (editing && enabled) {
    DeliveryStagePicker(state.stage, { editing = false }) { stage ->
      editing = false
      onUpdate(stage)
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeliveryStagePicker(
    current: DeliveryStage?,
    onDismiss: () -> Unit,
    onSelect: (DeliveryStage) -> Unit,
) {
  ModalBottomSheet(
      onDismissRequest = onDismiss,
      sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
  ) {
    Column(
        Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp),
    ) {
      Text(
          stringResource(R.string.delivery_change_stage),
          Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { heading() },
          style = MaterialTheme.typography.titleLarge,
      )
      deliverySteps
          .filterNot { it == current }
          .forEach { stage ->
            Surface(
                onClick = { onSelect(stage) },
                modifier = Modifier.fillMaxWidth().testTag(DeliveryProgressTestTags.option(stage)),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
              Row(
                  Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                  verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                    stringResource(stage.label),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Icon(painterResource(R.drawable.substitution_chevron), null, Modifier.size(18.dp))
              }
            }
          }
    }
  }
}

object DeliveryProgressTestTags {
  const val STATUS = "delivery_status"
  const val FEEDBACK = "delivery_feedback"
  const val CHANGE_STAGE = "delivery_change_stage"

  fun stage(value: DeliveryStage) = "delivery_${value.name}"

  fun option(value: DeliveryStage) = "delivery_option_${value.name}"
}
