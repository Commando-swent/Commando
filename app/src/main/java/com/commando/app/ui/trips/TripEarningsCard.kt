package com.commando.app.ui.trips

// AI assistance: Claude Code.
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.ui.orders.money

/** Stable selectors for the owner's earnings card and its retry action. */
object TripEarningsTestTags {
  const val CARD = "trip_earnings_card"
  const val AMOUNT = "trip_earnings_amount"
  const val RETRY = "trip_earnings_retry"
}

private val EARNINGS_SPACING = 6.dp
private val EARNINGS_PROGRESS_SIZE = 16.dp
private val EARNINGS_PROGRESS_STROKE_WIDTH = 2.dp
private val RETRY_CONTENT_PADDING = 0.dp

/** The trip owner's commission in CHF, with loading and retry states. */
@Composable
internal fun TripEarningsCard(state: TripEarningsUiState, onRetry: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  if (state is TripEarningsUiState.Content) {
    OutlinedCard(Modifier.fillMaxWidth().testTag(TripEarningsTestTags.CARD)) {
      Row(
          Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp).semantics {
            liveRegion = LiveRegionMode.Polite
          },
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
            stringResource(R.string.order_details_commission),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            money(state.earnings.totalCents),
            Modifier.testTag(TripEarningsTestTags.AMOUNT),
            style = MaterialTheme.typography.titleSmall,
        )
      }
    }
    return
  }
  TripDetailsCard(Modifier.testTag(TripEarningsTestTags.CARD)) {
    Text(
        stringResource(R.string.trip_details_earnings_title),
        modifier = Modifier.semantics { heading() },
        color = colors.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
    Column(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(EARNINGS_SPACING),
    ) {
      when (state) {
        TripEarningsUiState.Loading ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(EARNINGS_SPACING),
            ) {
              CircularProgressIndicator(
                  Modifier.size(EARNINGS_PROGRESS_SIZE),
                  strokeWidth = EARNINGS_PROGRESS_STROKE_WIDTH,
              )
              EarningsDetail(stringResource(R.string.trip_details_earnings_loading))
            }
        is TripEarningsUiState.Error -> {
          EarningsDetail(stringResource(R.string.trip_details_earnings_error))
          TextButton(
              onClick = onRetry,
              modifier = Modifier.testTag(TripEarningsTestTags.RETRY),
              contentPadding = PaddingValues(RETRY_CONTENT_PADDING),
          ) {
            Text(stringResource(R.string.trips_retry))
          }
        }
      }
    }
  }
}

@Composable
private fun EarningsDetail(text: String, modifier: Modifier = Modifier) {
  Text(
      text,
      modifier = modifier,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      style = MaterialTheme.typography.bodyMedium,
  )
}
