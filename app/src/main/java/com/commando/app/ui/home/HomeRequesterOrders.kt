package com.commando.app.ui.home

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.ui.components.CachedDataLabel
import com.commando.app.ui.navigation.NavigationTestTags
import com.commando.app.ui.orders.MyOrdersUiState
import com.commando.app.ui.orders.orderStatusLabel

/** Shows an actionable order first and keeps new trip discovery available. */
@Composable
internal fun HomeRequesterOrders(
    state: MyOrdersUiState,
    onViewOrder: (String) -> Unit,
    onViewAllOrders: () -> Unit,
    onRetry: () -> Unit,
    onFindTrip: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
  val content = state as? MyOrdersUiState.Content
  val active = content?.activeOrders.orEmpty()
  Column(
      modifier
          .fillMaxSize()
          .testTag(NavigationTestTags.HOME_SCREEN)
          .verticalScroll(rememberScrollState())
          .padding(20.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Text(
        stringResource(R.string.home_current_order),
        modifier = Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineMedium,
    )
    content?.confirmedAt?.let { CachedDataLabel(it) }
    val next = active.firstOrNull()
    when {
      next != null -> {
        Card(Modifier.fillMaxWidth()) {
          Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                next.trip?.store?.name ?: stringResource(R.string.my_orders_trip_unavailable),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(stringResource(orderStatusLabel(next.order.status)))
            Button(onClick = { onViewOrder(next.order.id) }) {
              Text(stringResource(R.string.notifications_view_order))
            }
          }
        }
        if (active.size > 1) {
          OutlinedButton(onClick = onViewAllOrders) {
            Text(stringResource(R.string.my_orders_title))
          }
        }
      }
      state == MyOrdersUiState.Loading -> {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(stringResource(R.string.my_orders_loading))
      }
      state is MyOrdersUiState.Error -> {
        Text(stringResource(R.string.my_orders_error))
        OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.trips_retry)) }
      }
      state == MyOrdersUiState.OfflineUnavailable -> Text(stringResource(R.string.offline_no_copy))
    }
    if (onFindTrip != null) {
      OutlinedButton(onClick = onFindTrip, modifier = Modifier.testTag(HomeTestTags.TRIP_ACTION)) {
        Text(stringResource(R.string.home_find_trip))
      }
    }
  }
}
