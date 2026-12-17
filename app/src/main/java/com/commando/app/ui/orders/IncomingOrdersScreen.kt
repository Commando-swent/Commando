package com.commando.app.ui.orders

// AI assistance: Claude Code (incoming orders #147, checklist entry #193, offline copy #621).
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.ui.components.CachedDataLabel
import com.commando.app.ui.components.SkeletonCard
import com.commando.app.ui.components.StateCard

/** Test tags of the incoming-orders screen. */
object IncomingOrdersTestTags {
  const val LOADING = "incoming_orders_loading"
  const val EMPTY = "incoming_orders_empty"
  const val REFRESH = "incoming_orders_refresh"
  const val ERROR = "incoming_orders_error"
  const val RETRY = "incoming_orders_retry"
  const val ORDER_CARD_PREFIX = "incoming_orders_card_"
  const val OPEN_CHECKLIST = "incoming_orders_open_checklist"
  const val OFFLINE = "incoming_orders_offline"
}

// Same spacing as the My Orders and My Trips lists.
private val SCREEN_PADDING = 20.dp
private val SECTION_SPACING = 14.dp
private val HEADER_START_PADDING = 4.dp
private val HEADER_TOP_PADDING = 16.dp
private val CARD_PADDING = 16.dp
private val CARD_CONTENT_SPACING = 8.dp
private val CARD_CORNER_RADIUS = 16.dp
private val CARD_BORDER_WIDTH = 1.dp
private const val LOADING_PLACEHOLDER_COUNT = 3

/**
 * Orders placed on one trip, shown to its owner. Loads them through [viewModel] and opens an order
 * with [onOrderClick], which receives the order ID. [onOpenChecklist] opens the trip's shopping
 * checklist; its button is hidden when null.
 */
@Composable
fun IncomingOrdersScreen(
    viewModel: IncomingOrdersViewModel,
    onOrderClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenChecklist: (() -> Unit)? = null,
) {
  val state by viewModel.uiState.collectAsState()
  IncomingOrdersScreen(state, viewModel::refresh, onOrderClick, modifier, onOpenChecklist)
}

/**
 * Stateless incoming-orders list: one card per order with its trip-local number, status, count and
 * total, plus the loading, empty and error states. [onRefresh] reloads the list from the empty and
 * error states; [onOrderClick] receives the ID of the selected order. [onOpenChecklist] opens the
 * shopping checklist and is shown only when not null.
 */
@Composable
fun IncomingOrdersScreen(
    state: IncomingOrdersUiState,
    onRefresh: () -> Unit,
    onOrderClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenChecklist: (() -> Unit)? = null,
) {
  val colors = MaterialTheme.colorScheme
  Column(
      modifier.fillMaxSize().background(colors.background).padding(horizontal = SCREEN_PADDING),
      verticalArrangement = Arrangement.spacedBy(SECTION_SPACING),
  ) {
    Column(Modifier.padding(start = HEADER_START_PADDING, top = HEADER_TOP_PADDING)) {
      Text(
          stringResource(R.string.incoming_orders_title),
          color = colors.onBackground,
          style = MaterialTheme.typography.headlineMedium,
      )
      Text(
          stringResource(R.string.incoming_orders_subtitle),
          color = colors.onSurfaceVariant,
          style = MaterialTheme.typography.bodySmall,
      )
    }
    if (onOpenChecklist != null) {
      OutlinedButton(
          onClick = onOpenChecklist,
          modifier = Modifier.fillMaxWidth().testTag(IncomingOrdersTestTags.OPEN_CHECKLIST),
      ) {
        Text(stringResource(R.string.shopping_checklist_open))
      }
    }
    // A session copy is never shown as current.
    if (state is IncomingOrdersUiState.Content && state.confirmedAt != null) {
      CachedDataLabel(state.confirmedAt)
    }
    when (state) {
      IncomingOrdersUiState.OfflineUnavailable ->
          Text(
              stringResource(R.string.offline_no_copy),
              Modifier.testTag(IncomingOrdersTestTags.OFFLINE),
              color = colors.onSurfaceVariant,
          )
      IncomingOrdersUiState.Loading -> {
        val loading = stringResource(R.string.incoming_orders_loading)
        Column(
            Modifier.testTag(IncomingOrdersTestTags.LOADING).semantics {
              contentDescription = loading
            },
            verticalArrangement = Arrangement.spacedBy(SECTION_SPACING),
        ) {
          repeat(LOADING_PLACEHOLDER_COUNT) { SkeletonCard() }
        }
      }
      is IncomingOrdersUiState.Content ->
          // A saved empty copy looks and tests like an empty list read online.
          if (state.rows.isEmpty()) EmptyOrders(onRefresh)
          else
              LazyColumn(
                  verticalArrangement = Arrangement.spacedBy(SECTION_SPACING),
                  contentPadding = PaddingValues(bottom = SCREEN_PADDING),
              ) {
                itemsIndexed(state.rows, key = { _, row -> row.order.id }) { index, row ->
                  IncomingOrderCard(row, state.rows.size - index) { onOrderClick(row.order.id) }
                }
              }
      IncomingOrdersUiState.Empty -> EmptyOrders(onRefresh)
      is IncomingOrdersUiState.Error ->
          StateCard(
              tag = IncomingOrdersTestTags.ERROR,
              icon = R.drawable.ic_trip_alert_circle,
              message = stringResource(R.string.incoming_orders_error),
              action = stringResource(R.string.incoming_orders_retry),
              actionTag = IncomingOrdersTestTags.RETRY,
              onAction = onRefresh,
          )
    }
  }
}

@Composable
private fun EmptyOrders(onRefresh: () -> Unit) =
    StateCard(
        tag = IncomingOrdersTestTags.EMPTY,
        icon = R.drawable.ic_trip_shopping_bag,
        message = stringResource(R.string.incoming_orders_empty),
        action = stringResource(R.string.incoming_orders_refresh),
        actionTag = IncomingOrdersTestTags.REFRESH,
        onAction = onRefresh,
    )

/** One order: its ID, public requester name, status, item count and total. */
@Composable
private fun IncomingOrderCard(row: IncomingOrderRow, number: Int, onClick: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  // The plural only needs the category; the displayed count stays exact.
  val quantity = row.itemCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
  Card(
      onClick = onClick,
      modifier =
          Modifier.fillMaxWidth().testTag(IncomingOrdersTestTags.ORDER_CARD_PREFIX + row.order.id),
      shape = RoundedCornerShape(CARD_CORNER_RADIUS),
      colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
      border = BorderStroke(CARD_BORDER_WIDTH, colors.outlineVariant),
  ) {
    Column(
        Modifier.padding(CARD_PADDING),
        verticalArrangement = Arrangement.spacedBy(CARD_CONTENT_SPACING),
    ) {
      Text(
          stringResource(R.string.incoming_orders_order, number),
          color = colors.onSurface,
          style = MaterialTheme.typography.titleMedium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
      Text(
          stringResource(
              R.string.incoming_orders_requester,
              row.requesterName ?: stringResource(R.string.home_requester),
          ),
          color = colors.onSurfaceVariant,
          style = MaterialTheme.typography.bodyMedium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
      )
      Row(verticalAlignment = Alignment.CenterVertically) {
        OrderStatusBadge(row.order.status, row.order.expiredUnpaid)
        Spacer(Modifier.weight(1f))
        Text(
            pluralStringResource(
                R.plurals.incoming_orders_items,
                quantity,
                row.itemCount,
                money(row.totalCents),
            ),
            color = colors.onSurface,
            style = MaterialTheme.typography.bodyMedium,
        )
      }
    }
  }
}
