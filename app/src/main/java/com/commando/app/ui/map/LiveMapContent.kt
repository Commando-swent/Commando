package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.commando.app.R
import com.commando.app.model.CommandoPosition
import com.commando.app.model.Location
import com.commando.app.model.Trip
import com.commando.app.ui.trips.formatTripDeparture
import com.commando.app.ui.trips.localizedPlaceName

private val LIVE_MARKER_SIZE = 48.dp

/** Live people share the existing campus drawing, projection and pan/zoom camera. */
@Composable
internal fun LiveCommandoMarkers(
    people: List<LiveCommando>,
    viewport: CampusMapViewport,
    onSelect: (List<String>) -> Unit,
    showHandoffs: Boolean,
    modifier: Modifier = Modifier,
) {
  BoxWithConstraints(modifier.fillMaxSize()) {
    people.forEachIndexed { index, person ->
      person.position?.let { fix ->
        CAMPUS_MAP_PROJECTION.project(Location("", fix.latitude, fix.longitude))?.let {
          val point = viewport.project(it)
          if (point.inViewport) {
            FilledIconButton(
                { onSelect(listOf(person.ownerId)) },
                Modifier.offset(
                        maxWidth * point.x.toFloat() - LIVE_MARKER_SIZE / 2,
                        maxHeight * point.y.toFloat() - LIVE_MARKER_SIZE / 2,
                    )
                    .size(LIVE_MARKER_SIZE)
                    .testTag(LiveMapTags.MARKER + person.ownerId),
            ) {
              Icon(
                  painterResource(R.drawable.ic_live_commando),
                  stringResource(R.string.live_map_commando, index + 1),
              )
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
              FilledIconButton(
                  onClick = { onSelect(group.map { it.ownerId }) },
                  modifier =
                      Modifier.offset(
                              maxWidth * point.x.toFloat() - LIVE_MARKER_SIZE / 2,
                              maxHeight * point.y.toFloat() - LIVE_MARKER_SIZE / 2,
                          )
                          .size(LIVE_MARKER_SIZE)
                          .testTag(LiveMapTags.HANDOFF + first.ownerId),
                  colors =
                      IconButtonDefaults.filledIconButtonColors(
                          containerColor = MaterialTheme.colorScheme.primaryContainer,
                          contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                      ),
              ) {
                BadgedBox(badge = { if (group.size > 1) Badge { Text(group.size.toString()) } }) {
                  Icon(
                      painterResource(R.drawable.ic_trip_map_pin),
                      stringResource(R.string.live_map_handoff, localizedPlaceName(handoff)),
                      Modifier.size(20.dp),
                  )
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

@Composable
private fun MapSummaryAction(
    title: String,
    subtitle: String?,
    detail: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
  Row(
      modifier
          .fillMaxWidth()
          .clickable(role = Role.Button, onClick = onClick)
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
    Icon(
        painterResource(R.drawable.substitution_chevron),
        null,
        Modifier.size(18.dp),
        tint = MaterialTheme.colorScheme.primary,
    )
  }
}

/** Keeps every tracking order reachable, even when no coordinate can be projected. */
@Composable
internal fun LiveMapSummary(
    state: LiveMapState,
    selectedOwner: String?,
    onClearSelection: () -> Unit,
    onTripDetails: (String) -> Unit,
    onOrderDetails: (String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
  MapFloatingSurface(modifier.testTag(LiveMapTags.SUMMARY)) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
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
          Text(
              stringResource(
                  if (state.mode == LiveMapMode.TRACKING) R.string.live_map_tracking
                  else R.string.live_map_discovery
              ),
              style = MaterialTheme.typography.titleMedium,
          )
          if (state.criteriaProblem != null) Text(stringResource(R.string.live_map_filters))
          else if (state.commandos.isEmpty()) Text(stringResource(R.string.live_map_empty))
          if (selectedOwner != null)
              TextButton(onClearSelection, Modifier.testTag(LiveMapTags.ALL)) {
                Text(stringResource(R.string.live_map_all))
              }
          state.commandos.forEachIndexed { index, person ->
            if (selectedOwner == null || selectedOwner == person.ownerId) {
              Column(Modifier.fillMaxWidth().testTag(LiveMapTags.GROUP + person.ownerId)) {
                Text(
                    stringResource(R.string.live_map_commando, index + 1),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    stringResource(
                        when {
                          person.position == null -> R.string.live_map_position_missing
                          CAMPUS_MAP_PROJECTION.project(
                              Location("", person.position.latitude, person.position.longitude)
                          ) == null -> R.string.order_tracking_off_map
                          else -> R.string.order_tracking_live
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (state.mode == LiveMapMode.TRACKING)
                    person.orders.forEach { order ->
                      TextButton(
                          { onOrderDetails(order.id) },
                          Modifier.testTag(LiveMapTags.ORDER + order.id),
                      ) {
                        Text(stringResource(R.string.live_map_order, order.id.take(8)))
                      }
                    }
                else
                    person.trips.forEach { trip ->
                      TextButton(
                          { onTripDetails(trip.id) },
                          Modifier.testTag(LiveMapTags.TRIP + trip.id),
                      ) {
                        Text(
                            stringResource(
                                R.string.live_map_trip,
                                trip.store.name,
                                localizedPlaceName(trip.handoffLocation),
                            )
                        )
                      }
                    }
              }
            }
          }
        }
      }
    }
  }
}

/** Stable selectors; full IDs stay in callbacks and semantics, never shortened for navigation. */
object LiveMapTags {
  const val HANDOFF = "live_map_handoff_"
  const val TRIP_DIALOG = "live_map_trip_dialog"
  const val CLOSE_TRIP_DIALOG = "live_map_close_trip_dialog"
  const val SUMMARY = "live_map_summary"
  const val MARKER = "live_map_marker_"
  const val GROUP = "live_map_group_"
  const val ORDER = "live_map_order_"
  const val TRIP = "live_map_trip_"
  const val RETRY = "live_map_retry"
  const val ALL = "live_map_all"
}

private fun CommandoPosition.campusPosition() =
    CAMPUS_MAP_PROJECTION.project(Location("", latitude, longitude))
