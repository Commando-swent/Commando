package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import com.commando.app.model.CommandoPosition
import com.commando.app.model.Location

private const val MARKER_GLIDE_MILLIS = 650

/** Animates geographic coordinates, so camera changes keep the icon attached to the map. */
@Composable
internal fun animatedCampusPosition(target: MapPosition): State<MapPosition> {
  val offset =
      animateOffsetAsState(
          Offset(target.x.toFloat(), target.y.toFloat()),
          tween(durationMillis = MARKER_GLIDE_MILLIS, easing = LinearOutSlowInEasing),
          label = "live commando position",
      )
  return remember(offset) {
    derivedStateOf { MapPosition(offset.value.x.toDouble(), offset.value.y.toDouble()) }
  }
}

internal fun CommandoPosition.campusPosition(): MapPosition? =
    CAMPUS_MAP_PROJECTION.project(Location("", latitude, longitude))
