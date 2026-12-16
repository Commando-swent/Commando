package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.commando.app.ui.theme.MapDeviceLocationBlue

internal val MAP_POSITION_TARGET = 48.dp

/** Marks the requester with a screen-sized blue dot. */
@Composable
internal fun MapPositionPuck(description: String, modifier: Modifier = Modifier) {
  val scheme = MaterialTheme.colorScheme
  Canvas(modifier.size(MAP_POSITION_TARGET).semantics { contentDescription = description }) {
    val haloRadius = 18.dp.toPx()
    val radius = 7.dp.toPx()
    drawCircle(MapDeviceLocationBlue.copy(alpha = .16f), haloRadius)
    drawCircle(scheme.onPrimary.copy(alpha = .24f), haloRadius, style = Stroke(1.dp.toPx()))
    drawCircle(
        scheme.scrim.copy(alpha = .52f),
        radius + 3.dp.toPx(),
        center = center + Offset(0f, 2.dp.toPx()),
    )
    drawCircle(scheme.onSurface, radius + 2.5.dp.toPx())
    drawCircle(MapDeviceLocationBlue, radius)
  }
}
