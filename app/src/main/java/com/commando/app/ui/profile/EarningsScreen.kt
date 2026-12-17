package com.commando.app.ui.profile

// AI assistance: OpenAI Codex (#571).
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.data.repository.payments.EarningsStatus
import com.commando.app.data.repository.payments.OrderEarnings
import com.commando.app.ui.orders.money
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Stable semantics for the earnings UI tests. */
internal object EarningsTestTags {
  const val SCREEN = "earnings_screen"
  const val LOADING = "earnings_loading"
  const val SANDBOX_NOTICE = "earnings_sandbox_notice"
}

/** Shows settled order totals and the status of transfers to the Stripe connected account. */
@Composable
internal fun EarningsScreen(
    state: EarningsState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOrder: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
  ProfileSettingsPage(R.string.earnings_title, onBack, modifier.testTag(EarningsTestTags.SCREEN)) {
    Surface(
        modifier =
            Modifier.fillMaxWidth().padding(top = 12.dp).testTag(EarningsTestTags.SANDBOX_NOTICE),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
      Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            stringResource(R.string.earnings_sandbox_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            stringResource(R.string.earnings_sandbox_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    when (state) {
      EarningsState.Loading ->
          CircularProgressIndicator(Modifier.padding(top = 20.dp).testTag(EarningsTestTags.LOADING))
      EarningsState.Unavailable ->
          Text(
              stringResource(R.string.earnings_unavailable),
              Modifier.padding(top = 20.dp),
              color = MaterialTheme.colorScheme.error,
          )
      is EarningsState.Content -> {
        EarningsSummary(state, Modifier.padding(top = 20.dp))
        if (state.orders.isEmpty()) {
          Text(stringResource(R.string.earnings_empty), Modifier.padding(top = 16.dp))
        } else {
          Text(
              stringResource(R.string.earnings_activity),
              Modifier.padding(top = 20.dp, bottom = 8.dp).semantics { heading() },
              style = MaterialTheme.typography.titleMedium,
          )
          Surface(
              modifier = Modifier.fillMaxWidth(),
              shape = MaterialTheme.shapes.large,
              color = MaterialTheme.colorScheme.surfaceContainer,
          ) {
            Column(Modifier.padding(horizontal = 8.dp)) {
              state.orders.forEachIndexed { index, order ->
                if (index > 0) HorizontalDivider()
                EarningsRow(order, { onOrder(order.orderId) })
              }
            }
          }
        }
      }
    }
    if (state != EarningsState.Loading) {
      TextButton(onClick = onRefresh) { Text(stringResource(R.string.earnings_refresh)) }
    }
  }
}

@Composable
private fun EarningsSummary(state: EarningsState.Content, modifier: Modifier = Modifier) {
  Surface(
      modifier = modifier.fillMaxWidth(),
      shape = MaterialTheme.shapes.large,
      color = MaterialTheme.colorScheme.primaryContainer,
      contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
  ) {
    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(
          stringResource(R.string.earnings_total_label),
          style = MaterialTheme.typography.labelLarge,
      )
      Text(
          money(state.totalCents),
          style = MaterialTheme.typography.headlineLarge,
      )
      Text(
          stringResource(R.string.earnings_total_pending, money(state.pendingCents)),
          style = MaterialTheme.typography.bodyMedium,
      )
    }
  }
}

private const val ORDER_REFERENCE_LENGTH = 6

@Composable
private fun EarningsRow(order: OrderEarnings, onOrder: () -> Unit, modifier: Modifier = Modifier) {
  val status =
      when (order.status) {
        EarningsStatus.PENDING -> R.string.earnings_pending
        EarningsStatus.SENT -> R.string.earnings_sent
        EarningsStatus.NO_PAYOUT -> R.string.earnings_no_payout
      }
  val updated =
      DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
          .withLocale(LocalConfiguration.current.locales[0])
          .withZone(ZoneId.systemDefault())
          .format(order.updatedAt)
  TextButton(onClick = onOrder, modifier = modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth()) {
      Text(
          stringResource(R.string.earnings_order, order.orderId.takeLast(ORDER_REFERENCE_LENGTH)),
          style = MaterialTheme.typography.labelLarge,
      )
      Text(
          stringResource(R.string.earnings_updated, updated),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Text(
          stringResource(
              R.string.earnings_amount_status,
              money(order.amountCents),
              stringResource(status),
          ),
          style = MaterialTheme.typography.bodyMedium,
      )
    }
  }
}
