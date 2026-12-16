package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.ui.theme.MapCommandoNeonGreen
import com.commando.app.ui.theme.MapDeviceLocationBlue

internal val MAP_POSITION_TARGET = 48.dp

/** Appearance of a location marker at a fixed screen size. */
internal enum class MapPositionPuckStyle {
  DEFAULT,
  DEVICE,
  COMMANDO,
}

/** Screen-sized location marker with a high-contrast ring and an optional selection action. */
@Composable
internal fun MapPositionPuck(
    description: String,
    modifier: Modifier = Modifier,
    style: MapPositionPuckStyle = MapPositionPuckStyle.DEFAULT,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
  val scheme = MaterialTheme.colorScheme
  val accent =
      when (style) {
        MapPositionPuckStyle.DEFAULT -> scheme.primary
        MapPositionPuckStyle.DEVICE -> MapDeviceLocationBlue
        MapPositionPuckStyle.COMMANDO -> MapCommandoNeonGreen
      }
  val coreRadius =
      when (style) {
        MapPositionPuckStyle.DEFAULT -> 9.dp
        MapPositionPuckStyle.DEVICE -> 7.dp
        MapPositionPuckStyle.COMMANDO -> 10.5.dp
      }
  val action =
      if (onClick == null) Modifier
      else Modifier.selectable(selected = selected, role = Role.Button, onClick = onClick)
  Box(
      modifier.size(MAP_POSITION_TARGET).then(action).semantics {
        contentDescription = description
      },
      contentAlignment = Alignment.Center,
  ) {
    Canvas(Modifier.matchParentSize()) {
      val haloRadius = if (selected) 21.dp.toPx() else 18.dp.toPx()
      val radius = coreRadius.toPx()
      drawCircle(accent.copy(alpha = if (selected) .25f else .16f), haloRadius)
      drawCircle(scheme.onPrimary.copy(alpha = .24f), haloRadius, style = Stroke(1.dp.toPx()))
      drawCircle(
          scheme.scrim.copy(alpha = .52f),
          radius + 3.dp.toPx(),
          center = center + Offset(0f, 2.dp.toPx()),
      )
      val rim = if (style == MapPositionPuckStyle.COMMANDO) Color.White else scheme.onSurface
      drawCircle(rim, radius + 2.5.dp.toPx())
      drawCircle(accent, radius)
      if (style == MapPositionPuckStyle.DEFAULT) drawCircle(scheme.onPrimary, 2.4.dp.toPx())
    }
    if (style == MapPositionPuckStyle.COMMANDO) {
      Icon(
          painterResource(R.drawable.ic_map_commando_letter),
          contentDescription = null,
          modifier = Modifier.size(18.dp),
          tint = scheme.onPrimary,
      )
    }
  }
}
