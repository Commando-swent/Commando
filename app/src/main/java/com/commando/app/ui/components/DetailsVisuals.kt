package com.commando.app.ui.components

// AI assistance: OpenAI Codex. Uses the Home illustrations, typography and campus renderer.
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.commando.app.R
import com.commando.app.model.Location
import com.commando.app.ui.map.*

internal const val DETAILS_HANDOFF_MAP_TAG = "details_handoff_map"

/** Illustration is decorative; the title and supplied badge carry the actual persisted data. */
@Composable
internal fun DetailsHero(
    eyebrow: String,
    title: String,
    @DrawableRes illustration: Int,
    badge: @Composable () -> Unit = {},
) {
  val colors = MaterialTheme.colorScheme
  Surface(shape = RoundedCornerShape(32.dp), color = colors.surfaceContainer) {
    Box(Modifier.fillMaxWidth().clipToBounds()) {
      Canvas(Modifier.matchParentSize()) {
        drawRect(Brush.linearGradient(listOf(colors.primaryContainer, colors.surfaceContainer)))
        val center = Offset(size.width * .92f, size.height * .12f)
        for (radius in listOf(.35f, .56f, .78f)) {
          drawCircle(
              colors.primary.copy(alpha = .12f),
              size.width * radius,
              center,
              style = Stroke(1.dp.toPx()),
          )
        }
      }
      Column(
          Modifier.fillMaxWidth().padding(22.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Image(painterResource(R.drawable.home_logo), null, Modifier.size(32.dp))
            Text(
                eyebrow,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
            )
            badge()
          }
          Image(painterResource(illustration), null, Modifier.size(126.dp))
        }
        Text(
            title,
            Modifier.fillMaxWidth().semantics { heading() },
            style =
                MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 40.sp,
                    lineHeight = 46.sp,
                    letterSpacing = (-1.2).sp,
                    fontWeight = FontWeight.ExtraBold,
                ),
            color = colors.onSurface,
        )
      }
    }
  }
}

/** The large clock repeats the accessible full timestamp, so screen readers hear it once. */
@Composable
internal fun DetailsTimeTile(
    label: String,
    timestamp: String,
    clock: String,
    modifier: Modifier = Modifier,
) {
  Surface(
      modifier = modifier,
      shape = RoundedCornerShape(24.dp),
      color = MaterialTheme.colorScheme.surfaceContainer,
  ) {
    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(
          label,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Text(
          clock,
          Modifier.clearAndSetSemantics {},
          style =
              MaterialTheme.typography.headlineMedium.copy(fontSize = 36.sp, lineHeight = 44.sp),
          color = MaterialTheme.colorScheme.primary,
      )
      Text(
          timestamp,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

/** Public handoff point only. No GPS subscription, live claim or fabricated off-campus marker. */
@Composable
internal fun DetailsHandoffMap(location: Location, label: String, value: String) {
  val point = CAMPUS_MAP_PROJECTION.project(location)
  val colors = MaterialTheme.colorScheme
  Surface(shape = RoundedCornerShape(28.dp), color = colors.surfaceContainer) {
    Column {
      if (point != null) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().height(148.dp).clipToBounds().testTag(DETAILS_HANDOFF_MAP_TAG)
        ) {
          val initial =
              CampusMapViewport(
                  MapCamera(),
                  relief = true,
                  viewportAspect = (maxWidth / maxHeight).toDouble(),
              )
          val viewport = initial.copy(camera = initial.centeredAt(point, 2.6f))
          CampusVectorMap(viewport, Modifier.matchParentSize(), listOf(point))
          val screen = viewport.project(point)
          MapPositionPuck(
              stringResource(R.string.trip_details_handoff),
              style = MapPositionPuckStyle.HANDOFF,
              modifier =
                  Modifier.offset(
                      maxWidth * screen.x.toFloat() - MAP_POSITION_TARGET / 2,
                      maxHeight * screen.y.toFloat() - MAP_POSITION_TARGET / 2,
                  ),
          )
        }
      }
      Row(
          Modifier.fillMaxWidth().padding(18.dp).semantics(mergeDescendants = true) {},
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Box(
            Modifier.size(40.dp).background(colors.primary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
          Icon(
              painterResource(R.drawable.ic_trip_map_pin),
              null,
              Modifier.size(22.dp),
              tint = colors.onPrimary,
          )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
          Text(value, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
        }
      }
    }
  }
}
