package com.commando.app.ui.map

// AI assistance: OpenAI Codex. Reusable map components from Figma section 421:2073.
// Claude Code (search feedback states).
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import com.commando.app.R
import com.commando.app.ui.navigation.NavigationTestTags
import com.commando.app.ui.trips.criteriaProblemMessage
import com.commando.app.ui.trips.noMatchesMessage

internal val TRIP_MARKER_WIDTH = 96.dp
internal val GROUP_MARKER_WIDTH = 124.dp

@Composable
internal fun MapMarker(
    trip: MapTripSummary,
    selected: Boolean,
    time: String,
    groupSize: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    labelShift: Dp = 0.dp,
) {
  val description =
      stringResource(
          if (trip.isSample) R.string.trip_map_sample_marker else R.string.trip_map_marker,
          trip.store,
          time,
          trip.handoff,
      )
  Column(
      modifier
          .width(
              (if (groupSize > 1 && !selected) GROUP_MARKER_WIDTH else TRIP_MARKER_WIDTH) +
                  labelShift.coerceAtLeast(-labelShift) * 2
          )
          .heightIn(min = 48.dp)
          .testTag(MapTestTags.MARKER_PREFIX + trip.id)
          .selectable(selected, role = Role.Button, onClick = onClick)
          .semantics { contentDescription = description },
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Bottom,
  ) {
    Surface(
        modifier =
            Modifier.offset(x = labelShift).testTag(TripMapTestTags.MARKER_LABEL_PREFIX + trip.id),
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 6.dp,
        color =
            if (selected) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        border = if (selected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
      Row(
          Modifier.padding(start = 6.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Box(
            Modifier.size(24.dp).background(MaterialTheme.colorScheme.onPrimary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
          Image(painterResource(R.drawable.map_bag), null, Modifier.size(14.dp))
        }
        Text(
            time,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.ExtraBold,
        )
        if (groupSize > 1 && !selected) {
          Text(
              "+${groupSize - 1}",
              Modifier.background(MaterialTheme.colorScheme.onPrimary, CircleShape)
                  .padding(horizontal = 5.dp),
              color = MaterialTheme.colorScheme.primary,
              style = MaterialTheme.typography.labelSmall,
          )
        }
      }
    }
    Image(
        painterResource(R.drawable.map_marker_tip),
        null,
        Modifier.size(10.4.dp, 6.dp).rotate(180f),
    )
  }
}

/** Stable semantics for the real map and its Figma overlays. */
object TripMapTestTags {
  const val RELIEF = "trip_map_relief"
  const val ZOOM_IN = "trip_map_zoom_in"
  const val ZOOM_OUT = "trip_map_zoom_out"
  const val MARKER_LABEL_PREFIX = "trip_map_marker_label_"
  const val HEADER = "trip_map_header"
  const val EMPTY_REFRESH = "trip_map_empty_refresh"
  const val REFRESH = "trip_map_refresh"
  const val LOCATE = "trip_map_locate"
  const val RECENTER_COMMANDO = "trip_map_recenter_commando"
  const val NEARBY_MODE = "trip_map_nearby_mode"
  const val DELIVERIES_MODE = "trip_map_deliveries_mode"
  const val STATUS = "trip_map_status"
  const val CLEAR_FILTER = "trip_map_clear_filter"
  const val SURFACE = "trip_map_surface"
  const val OFF_MAP_PREFIX = "trip_map_off_map_"
}

/** Compact map header with separate navigation and refresh touch targets. */
@Composable
internal fun MapDiscoveryHeader(
    subtitle: String,
    onList: () -> Unit,
    onRefresh: () -> Unit,
    refreshEnabled: Boolean,
    modifier: Modifier = Modifier,
    tracking: Boolean = false,
    @StringRes titleRes: Int? = null,
    showRefresh: Boolean = true,
    backToPrevious: Boolean = tracking,
) {
  MapFloatingSurface(
      modifier.testTag(TripMapTestTags.HEADER),
      cornerRadius = 18.dp,
      color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = .96f),
  ) {
    Row(
        Modifier.heightIn(min = 64.dp).padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            stringResource(
                titleRes
                    ?: if (tracking) R.string.order_tracking_title
                    else R.string.trip_map_discovery_title
            ),
            style = MaterialTheme.typography.titleMedium,
            fontSize = 19.sp,
            lineHeight = 24.sp,
        )
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton(
            onClick = onList,
            modifier = Modifier.size(48.dp).testTag(NavigationTestTags.MAP_LIST),
            shape = RoundedCornerShape(13.dp),
            colors =
                IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
        ) {
          Icon(
              painterResource(
                  if (backToPrevious) R.drawable.ic_trip_arrow_left else R.drawable.map_list
              ),
              stringResource(if (backToPrevious) R.string.nav_back else R.string.nav_trip_list),
              Modifier.size(19.dp),
          )
        }
        if (showRefresh) {
          IconButton(
              onClick = onRefresh,
              enabled = refreshEnabled,
              modifier = Modifier.size(48.dp).testTag(TripMapTestTags.REFRESH),
          ) {
            Icon(
                painterResource(R.drawable.ic_map_refresh),
                stringResource(
                    if (tracking) R.string.order_tracking_refresh else R.string.trip_map_refresh,
                ),
                Modifier.size(19.dp),
            )
          }
        }
      }
    }
  }
}

/** Switches the visible map data without changing destination or camera. */
@Composable
internal fun CampusMapModeSelector(
    mode: LiveMapMode?,
    onModeChange: (LiveMapMode) -> Unit,
    modifier: Modifier = Modifier,
) {
  val options =
      listOf(
          Triple(LiveMapMode.DISCOVERY, R.string.live_map_mode_nearby, TripMapTestTags.NEARBY_MODE),
          Triple(
              LiveMapMode.TRACKING,
              R.string.live_map_mode_deliveries,
              TripMapTestTags.DELIVERIES_MODE,
          ),
      )
  Row(
      modifier.fillMaxWidth().selectableGroup(),
      horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    options.forEach { (value, label, tag) ->
      val selected = mode == value
      Surface(
          Modifier.weight(1f)
              .testTag(tag)
              .selectable(selected, role = Role.Tab, onClick = { onModeChange(value) }),
          shape = CircleShape,
          color =
              if (selected) MaterialTheme.colorScheme.primaryContainer
              else MaterialTheme.colorScheme.surface,
          contentColor =
              if (selected) MaterialTheme.colorScheme.onPrimaryContainer
              else MaterialTheme.colorScheme.onSurfaceVariant,
      ) {
        Box(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
          Text(
              stringResource(label),
              style = MaterialTheme.typography.labelLarge,
              textAlign = TextAlign.Center,
          )
        }
      }
    }
  }
}

@Composable
internal fun LocateMapButton(
    onClick: () -> Unit,
    loading: Boolean,
    modifier: Modifier = Modifier,
) {
  Surface(
      onClick = onClick,
      enabled = !loading,
      modifier = modifier.heightIn(min = 48.dp),
      shape = RoundedCornerShape(16.dp),
      color = MaterialTheme.colorScheme.primaryContainer,
      contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
      shadowElevation = 4.dp,
  ) {
    Row(
        Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
      else Icon(painterResource(R.drawable.map_locate), null, Modifier.size(20.dp))
      Text(stringResource(R.string.trip_map_locate), style = MaterialTheme.typography.labelLarge)
    }
  }
}

@Composable
internal fun MapRoundAction(
    icon: Int,
    description: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
) {
  Surface(
      onClick,
      modifier.size(48.dp),
      enabled = !loading,
      shape = RoundedCornerShape(15.dp),
      color = MaterialTheme.colorScheme.surfaceContainerHigh,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
      shadowElevation = 4.dp,
  ) {
    Box(contentAlignment = Alignment.Center) {
      if (loading) {
        val label = stringResource(description)
        CircularProgressIndicator(
            Modifier.size(20.dp).semantics { contentDescription = label },
            strokeWidth = 2.dp,
        )
      } else Icon(painterResource(icon), stringResource(description), Modifier.size(22.dp))
    }
  }
}

@Composable
internal fun MapLoadingPill(modifier: Modifier = Modifier) {
  MapFloatingSurface(
      modifier.testTag(TripMapTestTags.STATUS),
      cornerRadius = 20.dp,
      color = MaterialTheme.colorScheme.surfaceContainerHigh,
  ) {
    Row(
        Modifier.padding(start = 14.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Image(painterResource(R.drawable.map_loader), null, Modifier.size(18.dp))
      Text(
          stringResource(R.string.trip_map_loading),
          style = MaterialTheme.typography.bodySmall,
          fontSize = 13.sp,
          fontWeight = FontWeight.SemiBold,
      )
    }
  }
}

@Composable
internal fun MapFeedbackCard(
    state: TripMapUiState,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val error = state is TripMapUiState.Error
  val title =
      when (state) {
        is TripMapUiState.NoMatches -> noMatchesMessage(state.location)
        is TripMapUiState.InvalidCriteria -> criteriaProblemMessage(state.problem)
        TripMapUiState.SessionEnded -> stringResource(R.string.trip_map_session_ended)
        is TripMapUiState.Error -> stringResource(R.string.trip_map_error_title)
        else -> stringResource(R.string.trip_map_empty_title)
      }
  MapFloatingSurface(
      modifier
          .fillMaxWidth()
          .heightIn(min = if (error) 298.dp else 283.dp)
          .testTag(TripMapTestTags.STATUS),
      color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .97f),
      borderColor = MaterialTheme.colorScheme.outline,
  ) {
    Column(
        Modifier.verticalScroll(rememberScrollState())
            .padding(start = 25.dp, end = 25.dp, top = 29.dp, bottom = 25.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Box(
          Modifier.size(64.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
          contentAlignment = Alignment.Center,
      ) {
        Icon(
            painterResource(
                if (error) R.drawable.ic_trip_alert_circle else R.drawable.ic_trip_map_pin
            ),
            null,
            Modifier.size(28.dp),
            tint = MaterialTheme.colorScheme.onPrimary,
        )
      }
      Text(
          title,
          style = MaterialTheme.typography.titleMedium,
          fontSize = 21.sp,
          lineHeight = 28.sp,
          textAlign = TextAlign.Center,
      )
      if (state != TripMapUiState.SessionEnded) {
        Text(
            stringResource(
                if (error) R.string.trip_map_error_body else R.string.trip_map_empty_body
            ),
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (error)
            Button(
                onRefresh,
                Modifier.fillMaxWidth().height(56.dp).testTag(MapTestTags.RETRY),
            ) {
              Text(stringResource(R.string.trips_retry))
            }
        else
            OutlinedButton(
                onRefresh,
                Modifier.fillMaxWidth().height(49.dp).testTag(TripMapTestTags.EMPTY_REFRESH),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
              Text(
                  stringResource(R.string.trip_map_refresh),
                  fontSize = 15.sp,
                  color = MaterialTheme.colorScheme.onSurface,
              )
            }
      }
    }
  }
}

/**
 * Noninteractive placeholder geometry from Figma 424:3605–424:3608; these are not trip fixtures.
 */
@Composable
internal fun MapMarkerSkeletons(modifier: Modifier = Modifier) {
  val color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = .85f)
  Canvas(modifier) {
    listOf(111f to 364f, 53f to 256f, 193f to 212f, 267f to 130f).forEach { (x, y) ->
      drawRoundRect(
          color,
          Offset(size.width * x / 412, size.height * y / 749),
          Size(78.dp.toPx(), 34.dp.toPx()),
          CornerRadius(17.dp.toPx()),
      )
    }
  }
}
