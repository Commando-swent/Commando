package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Claude Code split status, error and saving feedback after review.
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.data.repository.orders.DeliveryStage

/** Confirmed progress for both participants, with controls for the Commando only. */
@Composable
fun DeliveryProgressPanel(
    state: DeliveryProgressState,
    owner: Boolean,
    onUpdate: (DeliveryStage) -> Unit,
    onRetry: () -> Unit = {},
) {
  val labels =
      listOf(
          R.string.delivery_shopping,
          R.string.delivery_on_the_way,
          R.string.delivery_arrived,
          R.string.delivery_delayed,
      )
  Card(Modifier.fillMaxWidth()) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(stringResource(R.string.delivery_title), style = MaterialTheme.typography.titleMedium)
      // The confirmed stage stays visible; write feedback is announced separately.
      Text(
          stringResource(
              if (!state.online) R.string.delivery_offline
              else if (state.failed) R.string.delivery_error
              else state.stage?.let { labels[it.ordinal] } ?: R.string.delivery_waiting
          ),
          // Remote stage changes (e.g. Shopping → Arrived) are announced to the requester too.
          Modifier.testTag(DeliveryProgressTestTags.STATUS).semantics {
            liveRegion = LiveRegionMode.Polite
          },
      )
      val feedback =
          when {
            state.busy -> R.string.delivery_updating
            state.updateFailed -> R.string.delivery_update_error
            else -> null
          }
      if (feedback != null)
          Text(
              stringResource(feedback),
              Modifier.testTag(DeliveryProgressTestTags.FEEDBACK).semantics {
                liveRegion = LiveRegionMode.Polite
              },
              color =
                  if (state.updateFailed && !state.busy) MaterialTheme.colorScheme.error
                  else MaterialTheme.colorScheme.onSurfaceVariant,
              style = MaterialTheme.typography.bodyMedium,
          )
      if (state.failed)
          TextButton(onClick = onRetry, enabled = state.online) {
            Text(stringResource(R.string.delivery_retry))
          }
      if (owner)
          DeliveryStage.entries.forEach { stage ->
            OutlinedButton(
                onClick = { onUpdate(stage) },
                enabled = state.confirmed && state.online && !state.busy,
                modifier = Modifier.fillMaxWidth().testTag(DeliveryProgressTestTags.stage(stage)),
            ) {
              Text(stringResource(labels[stage.ordinal]))
            }
          }
    }
  }
}

/** Language-independent selectors shared with UI tests. */
object DeliveryProgressTestTags {
  const val STATUS = "delivery_status"
  const val FEEDBACK = "delivery_feedback"

  fun stage(value: DeliveryStage) = "delivery_${value.name}"
}
