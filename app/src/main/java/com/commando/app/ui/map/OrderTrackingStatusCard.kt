package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.commando.app.R

/** Readable tracking feedback with one contextual action, including on compact screens. */
@Composable
internal fun OrderTrackingStatusCard(
    state: OrderTrackingPresentation,
    onRecenter: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    recenterTag: String = TripMapTestTags.LOCATE,
) {
  MapFloatingSurface(
      modifier.fillMaxWidth().testTag(OrderTrackingStatusTags.CARD),
      cornerRadius = 18.dp,
  ) {
    Column(
        Modifier.verticalScroll(rememberScrollState())
            .padding(
                start = 14.dp,
                top = 6.dp,
                end = 8.dp,
                bottom = 6.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
              stringResource(state.message),
              modifier =
                  Modifier.testTag(OrderTrackingStatusTags.POSITION_STATUS).semantics {
                    liveRegion = LiveRegionMode.Polite
                  },
              style = MaterialTheme.typography.titleSmall,
              color =
                  when (state.message) {
                    R.string.order_tracking_error -> MaterialTheme.colorScheme.error
                    R.string.position_status_live -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurface
                  },
          )
          state.accuracyMeters?.let { meters ->
            Text(
                stringResource(R.string.order_tracking_accuracy, meters),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        if (state.canRecenter || state.canRetry) {
          val action =
              stringResource(
                  if (state.canRecenter) R.string.order_tracking_recenter
                  else R.string.order_tracking_retry
              )
          FilledTonalIconButton(
              onClick = if (state.canRecenter) onRecenter else onRetry,
              modifier =
                  Modifier.size(48.dp)
                      .testTag(
                          if (state.canRecenter) recenterTag else OrderTrackingStatusTags.RETRY
                      )
                      .semantics { contentDescription = action },
          ) {
            Icon(
                painterResource(
                    if (state.canRecenter) R.drawable.map_locate else R.drawable.ic_map_refresh
                ),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
            )
          }
        }
      }
      if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
  }
}

/** Stable selectors for tracking feedback and contextual actions. */
internal object OrderTrackingStatusTags {
  const val CARD = "order_tracking_status_card"
  const val POSITION_STATUS = "order_tracking_position_status"
  const val RETRY = "order_tracking_retry"
}

/** Identifies the tracked marker on the order map. */
internal object OrderTrackingTestTags {
  const val MARKER = "order_tracking_marker"
}
