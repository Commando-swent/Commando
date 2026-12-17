package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.commando.app.R
import com.commando.app.model.CommandoPosition
import com.commando.app.model.Order
import com.commando.app.model.Trip
import com.commando.app.ui.orders.orderStatusLabel
import com.commando.app.ui.trips.formatTripDeparture
import com.commando.app.ui.trips.localizedPlaceName

/** Live people share the existing campus drawing, projection and pan/zoom camera. */
@Composable
internal fun LiveCommandoMarkers(
    people: List<LiveCommando>,
    viewport: CampusMapViewport,
    onSelect: (List<String>) -> Unit,
    selectedOwner: String?,
    showStatus: Boolean = false,
    showHandoffs: Boolean = false,
    modifier: Modifier = Modifier,
) {
  BoxWithConstraints(modifier.fillMaxSize()) {
    people.forEachIndexed { index, person ->
      person.position?.campusPosition()?.let { target ->
        key(person.ownerId) {
          val animatedPoint by animatedCampusPosition(target)
          val point = viewport.project(animatedPoint)
          if (point.inViewport) {
            MapPositionPuck(
                stringResource(R.string.live_map_commando, index + 1),
                Modifier.offset(
                        maxWidth * point.x.toFloat() - MAP_POSITION_TARGET / 2,
                        maxHeight * point.y.toFloat() - MAP_POSITION_TARGET / 2,
                    )
                    .testTag(LiveMapTags.MARKER + person.ownerId),
                style = MapPositionPuckStyle.COMMANDO,
                selected = selectedOwner == person.ownerId,
                onClick = { onSelect(listOf(person.ownerId)) },
            )
            if (showStatus && (people.size == 1 || selectedOwner == person.ownerId)) {
              val badgeWidth = 128.dp.coerceAtMost(maxWidth)
              val y = maxHeight * point.y.toFloat()
              Box(
                  Modifier.width(badgeWidth)
                      .offset(
                          x =
                              (maxWidth * point.x.toFloat() - badgeWidth / 2).coerceIn(
                                  0.dp,
                                  maxWidth - badgeWidth,
                              ),
                          y = if (point.y > .78) y - 50.dp else y + 23.dp,
                      ),
                  contentAlignment = Alignment.TopCenter,
              ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                  LivePositionStatus(
                      person.position,
                      Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                          .testTag(LiveMapTags.POSITION_STATUS + person.ownerId),
                      compact = true,
                  )
                }
              }
            }
          }
        }
      }
    }
    if (showHandoffs) {
      people
          .groupBy { it.discoveryHandoffAnchor() }
          .forEach { (anchor, group) ->
            val point = anchor?.let(viewport::project)?.takeIf { it.inViewport }
            if (point != null) {
              val first = group.first()
              val handoff = first.trips.first().handoffLocation
              val colors = MaterialTheme.colorScheme
              Box(
                  Modifier.offset(
                          maxWidth * point.x.toFloat() - MAP_POSITION_TARGET / 2,
                          maxHeight * point.y.toFloat() - MAP_POSITION_TARGET / 2,
                      )
                      .size(MAP_POSITION_TARGET)
                      .wrapContentSize(Alignment.Center, unbounded = true)
              ) {
                Surface(
                    onClick = { onSelect(group.map { it.ownerId }) },
                    modifier = Modifier.testTag(LiveMapTags.HANDOFF + first.ownerId),
                    shape = CircleShape,
                    color = colors.surfaceContainerHigh,
                    contentColor = colors.onSurface,
                    border = androidx.compose.foundation.BorderStroke(1.dp, colors.outlineVariant),
                    shadowElevation = 3.dp,
                ) {
                  Row(
                      Modifier.padding(start = 5.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(7.dp),
                  ) {
                    Surface(shape = CircleShape, color = colors.primaryContainer) {
                      Icon(
                          painterResource(R.drawable.ic_map_commando_letter),
                          stringResource(R.string.live_map_handoff, localizedPlaceName(handoff)),
                          Modifier.padding(4.dp).size(19.dp),
                          tint = colors.onPrimaryContainer,
                      )
                    }
                    Text(
                        stringResource(R.string.home_trip_handoff),
                        style = MaterialTheme.typography.labelSmall,
                    )
                    if (group.size > 1) Badge { Text(group.size.toString()) }
                  }
                }
              }
            }
          }
    }
  }
}

/** Public map anchor when the commando has no live position on the campus map. */
internal fun LiveCommando.discoveryHandoffAnchor(): MapPosition? =
    if (position?.campusPosition() == null)
        trips.firstOrNull()?.handoffLocation?.let(CAMPUS_MAP_PROJECTION::project)
    else null

/** Trip actions from a tapped live marker or public handoff marker. */
@Composable
internal fun DiscoveryTripsDialog(
    title: String,
    trips: List<Trip>,
    onDismiss: () -> Unit,
    onTripDetails: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
  val locale = LocalConfiguration.current.locales[0]
  Dialog(onDismissRequest = onDismiss) {
    MapFloatingSurface(modifier.fillMaxWidth().testTag(LiveMapTags.TRIP_DIALOG)) {
      Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
          IconButton(onDismiss, Modifier.testTag(LiveMapTags.CLOSE_TRIP_DIALOG)) {
            Icon(
                painterResource(R.drawable.ic_catalogue_close),
                stringResource(R.string.trip_map_close),
                Modifier.size(20.dp),
            )
          }
        }
        Column(
            Modifier.weight(1f, fill = false)
                .heightIn(max = 240.dp)
                .verticalScroll(rememberScrollState())
        ) {
          trips.forEach { trip ->
            MapSummaryAction(
                trip.store.name,
                stringResource(R.string.live_map_handoff, localizedPlaceName(trip.handoffLocation)),
                stringResource(
                    R.string.live_map_departure,
                    formatTripDeparture(trip.scheduledAt, locale),
                ),
                { onTripDetails(trip.id) },
                Modifier.testTag(LiveMapTags.TRIP + trip.id),
            )
          }
        }
      }
    }
  }
}

/** Keeps every tracking order reachable, even when no coordinate can be projected. */
@Composable
internal fun LiveMapSummary(
    state: LiveMapState,
    selectedOwner: String?,
    onClearSelection: () -> Unit,
    onOrderDetails: (String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    focusedOrderId: String? = null,
    orderUpdates: Map<String, com.commando.app.ui.home.HomeOrderUpdate> = emptyMap(),
) {
  val mode = (state as? LiveMapState.Content)?.mode
  val scroll = key(mode, selectedOwner) { rememberScrollState() }
  MapFloatingSurface(modifier.testTag(LiveMapTags.SUMMARY)) {
    Column(
        Modifier.verticalScroll(scroll)
            .padding(
                horizontal = if (compact) 8.dp else 16.dp,
                vertical = if (compact) 4.dp else 16.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
    ) {
      when (state) {
        LiveMapState.Loading -> {
          Text(stringResource(R.string.live_map_loading))
          LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        LiveMapState.Unavailable -> {
          Text(stringResource(R.string.live_map_error))
          TextButton(onRetry, Modifier.testTag(LiveMapTags.RETRY)) {
            Text(stringResource(R.string.live_map_retry))
          }
        }
        is LiveMapState.Content -> {
          if (state.criteriaProblem != null) Text(stringResource(R.string.live_map_filters))
          else if (state.commandos.isEmpty()) {
            val empty =
                if (state.mode == LiveMapMode.TRACKING) R.string.live_map_tracking_empty
                else R.string.live_map_empty
            Text(stringResource(empty))
          }
          if (selectedOwner != null && state.commandos.size > 1)
              TextButton(onClearSelection, Modifier.testTag(LiveMapTags.ALL)) {
                Text(stringResource(R.string.live_map_all_orders))
              }
          state.commandos.forEachIndexed { index, person ->
            if (selectedOwner == null || selectedOwner == person.ownerId) {
              LiveMapPersonOrders(
                  person,
                  index + 1,
                  tracking = state.mode == LiveMapMode.TRACKING,
                  showTitle = !compact || (state.commandos.size > 1 && selectedOwner == null),
                  compact = compact,
                  focusedOrderId = focusedOrderId,
                  onOrderDetails = onOrderDetails,
                  orderUpdates = orderUpdates,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun LiveMapPersonOrders(
    person: LiveCommando,
    number: Int,
    tracking: Boolean,
    showTitle: Boolean,
    compact: Boolean,
    focusedOrderId: String?,
    orderUpdates: Map<String, com.commando.app.ui.home.HomeOrderUpdate>,
    onOrderDetails: (String) -> Unit,
) {
  Column(Modifier.fillMaxWidth().testTag(LiveMapTags.GROUP + person.ownerId)) {
    if (showTitle) {
      Text(
          stringResource(R.string.live_map_commando, number),
          style = MaterialTheme.typography.titleSmall,
      )
    }
    if (tracking) {
      if (!compact || person.position?.campusPosition() == null) {
        LivePositionStatus(
            person.position,
            Modifier.testTag(LiveMapTags.POSITION_STATUS + person.ownerId),
        )
      }
      person.orders
          .sortedBy { it.id != focusedOrderId }
          .forEach { order ->
            TrackingOrderButton(
                order,
                person.trips.firstOrNull { it.id == order.tripId },
                orderUpdates[order.id],
                { onOrderDetails(order.id) },
            )
          }
    }
  }
}

/** The regular order action uses the same store and pickup place as the order details. */
@Composable
private fun TrackingOrderButton(
    order: Order,
    trip: Trip?,
    update: com.commando.app.ui.home.HomeOrderUpdate?,
    onClick: () -> Unit,
) {
  val item = order.items.singleOrNull()?.name
  val pickup = if (trip != null) localizedPlaceName(trip.handoffLocation) else null
  val subtitle =
      when {
        pickup != null && item != null -> stringResource(R.string.live_map_trip, pickup, item)
        else -> pickup
      }
  MapSummaryAction(
      trip?.store?.name ?: item ?: stringResource(R.string.live_map_order_details),
      subtitle,
      stringResource(update?.label ?: orderStatusLabel(order.status)),
      onClick,
      Modifier.testTag(LiveMapTags.ORDER + order.id),
      actionLabel = stringResource(R.string.home_manage_order),
  )
}

@Composable
private fun MapSummaryAction(
    title: String,
    subtitle: String?,
    detail: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
) {
  Row(
      modifier
          .fillMaxWidth()
          .clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onClick)
          .padding(horizontal = 12.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Column(Modifier.weight(1f)) {
      Text(
          title,
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.primary,
      )
      listOfNotNull(subtitle, detail).forEach { line ->
        Text(
            line,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
      }
    }
    if (actionLabel != null) {
      Text(
          actionLabel,
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.primary,
      )
    } else {
      Icon(
          painterResource(R.drawable.substitution_chevron),
          null,
          Modifier.size(18.dp),
          tint = MaterialTheme.colorScheme.primary,
      )
    }
  }
}

@Composable
private fun LivePositionStatus(
    position: CommandoPosition?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
  val now by positionStatusTime(position)
  val fresh = position?.takeIf { it.isFresh(now) }
  val message =
      when {
        fresh == null -> R.string.live_map_position_missing
        fresh.campusPosition() == null -> R.string.order_tracking_off_map
        fresh.isLive(now) ->
            if (compact) R.string.live_map_live_badge else R.string.position_status_live
        else -> R.string.position_status_last_known
      }
  Text(
      stringResource(message),
      modifier,
      style = MaterialTheme.typography.bodySmall,
      textAlign = if (compact) TextAlign.Center else null,
      color =
          if (message == R.string.position_status_live || message == R.string.live_map_live_badge)
              MaterialTheme.colorScheme.primary
          else MaterialTheme.colorScheme.onSurfaceVariant,
  )
}

/** Stable selectors; full IDs stay in callbacks and semantics, never shortened for navigation. */
object LiveMapTags {
  const val SUMMARY = "live_map_summary"
  const val POSITION_STATUS = "live_map_position_status_"
  const val MARKER = "live_map_marker_"
  const val HANDOFF = "live_map_handoff_"
  const val GROUP = "live_map_group_"
  const val ORDER = "live_map_order_"
  const val TRIP_DIALOG = "live_map_trip_dialog"
  const val CLOSE_TRIP_DIALOG = "live_map_close_trip_dialog"
  const val TRIP = "live_map_trip_"
  const val RETRY = "live_map_retry"
  const val ALL = "live_map_all"
}
