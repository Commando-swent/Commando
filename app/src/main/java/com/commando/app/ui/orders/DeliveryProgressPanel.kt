package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.data.repository.DeliveryStage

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
      Text(
          stringResource(
              if (!state.online) R.string.delivery_offline
              else if (state.failed) R.string.delivery_error
              else state.stage?.let { labels[it.ordinal] } ?: R.string.delivery_waiting
          )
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
  fun stage(value: DeliveryStage) = "delivery_${value.name}"
}
