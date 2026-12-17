package com.commando.app.ui.home

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.CommandoPosition
import com.commando.app.model.Location
import com.commando.app.ui.map.CAMPUS_MAP_PROJECTION
import com.commando.app.ui.map.CampusMapViewport
import com.commando.app.ui.map.CampusVectorMap
import com.commando.app.ui.map.MAP_POSITION_TARGET
import com.commando.app.ui.map.MapCamera
import com.commando.app.ui.map.MapPosition
import com.commando.app.ui.map.MapPositionPuck
import com.commando.app.ui.map.MapPositionPuckStyle
import com.commando.app.ui.map.campusPosition
import com.commando.app.ui.map.isLive
import com.commando.app.ui.map.positionStatusTime

/** The preview uses the authorized fix when available and otherwise frames the pickup point. */
@Composable
internal fun HomeOrderMapPreview(
    handoff: Location?,
    position: CommandoPosition?,
    showArrow: Boolean,
    modifier: Modifier = Modifier,
) {
  val now by positionStatusTime(position)
  val fix = position?.takeIf { it.isFresh(now) }
  val livePoint = fix?.campusPosition()
  val pickup = handoff?.let(CAMPUS_MAP_PROJECTION::project)
  val point = livePoint ?: pickup
  val status =
      when {
        livePoint != null && fix.isLive(now) -> R.string.position_status_live
        livePoint != null -> R.string.position_status_last_known
        pickup != null -> R.string.home_trip_handoff
        else -> R.string.trip_map_title
      }

  BoxWithConstraints(modifier.fillMaxWidth().height(174.dp).clipToBounds()) {
    val aspect = (maxWidth.value / maxHeight.value).toDouble()
    val initial =
        CampusMapViewport(
            MapCamera(),
            relief = true,
            viewportAspect = aspect.takeIf { it > 0 && it.isFinite() } ?: 1.0,
        )
    val viewport = initial.copy(camera = initial.centeredAt(point ?: MapPosition(.5, .5), 2.45f))
    CampusVectorMap(viewport, Modifier.matchParentSize(), listOfNotNull(point))
    if (point != null) {
      val screen = viewport.project(point)
      MapPositionPuck(
          description =
              stringResource(
                  if (livePoint != null) R.string.order_tracking_marker
                  else R.string.home_trip_handoff
              ),
          modifier =
              Modifier.offset(
                  maxWidth * screen.x.toFloat() - MAP_POSITION_TARGET / 2,
                  maxHeight * screen.y.toFloat() - MAP_POSITION_TARGET / 2,
              ),
          style =
              if (livePoint != null) MapPositionPuckStyle.COMMANDO
              else MapPositionPuckStyle.HANDOFF,
          selected = livePoint != null,
      )
    }

    Surface(
        Modifier.align(Alignment.BottomStart).padding(10.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
      Text(
          stringResource(status),
          Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
          style = MaterialTheme.typography.labelMedium,
          color =
              if (status == R.string.position_status_live) MaterialTheme.colorScheme.primary
              else MaterialTheme.colorScheme.onSurface,
      )
    }
    if (showArrow) {
      Surface(
          Modifier.align(Alignment.TopEnd).padding(10.dp).size(34.dp),
          shape = CircleShape,
          color = MaterialTheme.colorScheme.surface,
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(painterResource(R.drawable.substitution_chevron), null, Modifier.size(19.dp))
        }
      }
    }
  }
}
