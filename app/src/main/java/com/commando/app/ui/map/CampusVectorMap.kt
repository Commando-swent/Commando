package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.Typeface
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import com.commando.app.R
import com.commando.app.ui.theme.Background
import com.commando.app.ui.theme.OnPrimary
import com.commando.app.ui.theme.Outline
import com.commando.app.ui.theme.Primary
import com.commando.app.ui.theme.PrimaryContainer
import com.commando.app.ui.theme.Surface
import com.commando.app.ui.theme.SurfaceContainerHigh
import com.commando.app.ui.theme.SurfaceContainerHighest

// Longitude degrees are shorter at the campus latitude; compare the two geographic spans.
private const val CAMPUS_ASPECT = 0.963
private const val VECTOR_EXTENT = 2048f
private val VECTOR_BOUNDS =
    floatArrayOf(0f, 0f, VECTOR_EXTENT, 0f, VECTOR_EXTENT, VECTOR_EXTENT, 0f, VECTOR_EXTENT)

/** Applies one perspective to the ground, building footprints and all marker anchors. */
internal data class CampusMapViewport(
    val camera: MapCamera,
    val viewportAspect: Double = CAMPUS_ASPECT,
) {
  private val horizontalScale = maxOf(1.0, CAMPUS_ASPECT / viewportAspect)
  private val verticalScale = maxOf(1.0, viewportAspect / CAMPUS_ASPECT)

  private val framedCamera =
      MapCamera.centeredAt(camera.center, camera.zoom, horizontalScale, verticalScale)

  fun project(point: MapPosition): MapPosition {
    val flat = framedCamera.project(point)
    return MapPosition(
        .5 + (flat.x - .5) * horizontalScale,
        .5 + (flat.y - .5) * verticalScale,
    )
  }

  private fun flatTouch(point: MapPosition): MapPosition =
      MapPosition(.5 + (point.x - .5) / horizontalScale, .5 + (point.y - .5) / verticalScale)

  /** Recenters on the visible midpoint while retaining MapCamera's edge bounds. */
  fun centeredAt(point: MapPosition, zoom: Float): MapCamera {
    val flatCenter = flatTouch(MapPosition(.5, .5))
    return MapCamera.centeredAt(
        MapPosition(
            point.x - (flatCenter.x - .5) / zoom,
            point.y - (flatCenter.y - .5) / zoom,
        ),
        zoom,
        horizontalScale,
        verticalScale,
    )
  }

  /** Keeps the point beneath the user's fingers stationary during a pinch or double tap. */
  fun gesture(
      from: MapPosition,
      to: MapPosition,
      zoomFactor: Float,
      nextView: CampusMapViewport = this,
  ): MapCamera =
      framedCamera.gesture(
          flatTouch(from),
          nextView.flatTouch(to),
          zoomFactor,
          horizontalScale,
          verticalScale,
      )
}

private data class CampusBuilding(
    val footprint: List<MapPosition>,
    val courtyards: List<List<MapPosition>>,
)

private data class CampusLandCover(val boundary: List<MapPosition>, val kind: String)

private val GROUND_CORNERS =
    listOf(
        MapPosition(0.0, 0.0),
        MapPosition(1.0, 0.0),
        MapPosition(1.0, 1.0),
        MapPosition(0.0, 1.0),
    )

private enum class CampusPathType(val color: Color, val width: Float, val casing: Color? = null) {
  MAJOR(lerp(SurfaceContainerHighest, Outline, .42f), 16f, Background),
  STREET(lerp(SurfaceContainerHigh, Outline, .24f), 8f, Background),
  WALK(lerp(SurfaceContainerHigh, Outline, .62f), 1.8f),
  RAIL(lerp(Outline, Primary, .32f), 2.5f),
}

/** Redraws the offline vector paths and buildings in plan or perspective. */
@Composable
internal fun CampusVectorMap(
    viewport: CampusMapViewport,
    modifier: Modifier = Modifier,
    markerAnchors: List<MapPosition> = emptyList(),
    labelOcclusions: List<Rect> = emptyList(),
) {
  val resources = LocalResources.current
  val context = LocalContext.current
  val labelFont =
      remember(context) {
        ResourcesCompat.getFont(context, R.font.plus_jakarta_sans) ?: Typeface.DEFAULT
      }
  val buildings =
      remember(resources) {
        resources.openRawResource(R.raw.campus_buildings).bufferedReader().useLines { lines ->
          lines
              .map { line ->
                val rings = line.split(" | ").map { coordinates(it.split(' ')) }
                CampusBuilding(rings.first(), rings.drop(1))
              }
              .toList()
        }
      }
  val landCover =
      remember(resources) {
        resources.openRawResource(R.raw.campus_land_cover).bufferedReader().useLines { lines ->
          lines
              .map { line ->
                val values = line.split(' ')
                CampusLandCover(outline(values), values.first())
              }
              .toList()
        }
      }
  val pathsByType =
      remember(resources) {
        val paths = CampusPathType.entries.associateWith { AndroidPath() }
        resources.openRawResource(R.raw.campus_paths).bufferedReader().useLines { lines ->
          lines.forEach { line ->
            val values = line.split(' ')
            val path = paths.getValue(CampusPathType.valueOf(values.first().uppercase()))
            val points = outline(values)
            val first = points.first()
            path.moveTo(first.x.toFloat() * VECTOR_EXTENT, first.y.toFloat() * VECTOR_EXTENT)
            for (index in 1 until points.size) {
              val point = points[index]
              path.lineTo(point.x.toFloat() * VECTOR_EXTENT, point.y.toFloat() * VECTOR_EXTENT)
            }
          }
        }
        paths
      }
  val labels =
      remember(resources) {
        resources.openRawResource(R.raw.campus_labels).bufferedReader().useLines { lines ->
          lines.map(CampusLabel::decode).toList()
        }
      }
  val pathPaints = remember {
    CampusPathType.entries.associateWith { type ->
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = type.color.toArgb()
        style = Paint.Style.STROKE
        strokeWidth = type.width
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
      }
    }
  }
  val roadCasings =
      remember(pathPaints) {
        CampusPathType.entries.mapNotNull { type ->
          type.casing?.let { casing ->
            type to
                Paint(pathPaints.getValue(type)).apply {
                  color = casing.toArgb()
                  strokeWidth = type.width + 3f
                }
          }
        }
      }
  val density = LocalDensity.current
  val labelRenderer = remember(density, labelFont) { CampusLabelRenderer(density, labelFont) }
  val colors = CampusReliefColors
  val description = stringResource(R.string.trip_map_north_up)
  Box(
      modifier
          .semantics { contentDescription = description }
          .drawWithCache {
            fun toPixels(point: MapPosition) =
                Offset(point.x.toFloat() * size.width, point.y.toFloat() * size.height)
            val destination =
                GROUND_CORNERS.flatMap {
                      val point = toPixels(viewport.project(it))
                      listOf(point.x, point.y)
                    }
                    .toFloatArray()
            val matrix =
                Matrix().apply {
                  setPolyToPoly(VECTOR_BOUNDS, 0, destination, 0, GROUND_CORNERS.size)
                }
            val markerClearance = 24.dp.toPx()
            val reserved = markerAnchors.map { point ->
              val center = toPixels(viewport.project(point))
              Rect(
                  center.x - markerClearance,
                  center.y - markerClearance,
                  center.x + markerClearance,
                  center.y + markerClearance,
              )
            }
            val visibleLabels =
                placeCampusLabels(
                    labels,
                    viewport,
                    size,
                    4.dp.toPx(),
                    labelRenderer::measure,
                    reserved + labelOcclusions,
                )
            val terrain = landCover.map { area ->
              val path = polygon(area.boundary.map { toPixels(viewport.project(it)) })
              val color =
                  when (area.kind) {
                    "W" -> colors.water
                    "F" -> colors.wood
                    else -> colors.grass
                  }
              path to color
            }
            val paths = buildings.map { building ->
              polygon(building.footprint.map { toPixels(viewport.project(it)) }).apply {
                fillType = PathFillType.EvenOdd
                building.courtyards.forEach { courtyard ->
                  addPath(polygon(courtyard.map { toPixels(viewport.project(it)) }))
                }
              }
            }
            val stroke = Stroke(width = .55.dp.toPx())
            onDrawBehind {
              drawRect(colors.ground)
              terrain.forEach { (path, color) -> drawPath(path, color) }
              drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                val level = native.save()
                native.concat(matrix)
                roadCasings.forEach { (type, paint) ->
                  native.drawPath(pathsByType.getValue(type), paint)
                }
                pathsByType.forEach { (type, path) ->
                  if (type != CampusPathType.WALK || viewport.camera.zoom >= 1.5f) {
                    native.drawPath(path, pathPaints.getValue(type))
                  }
                }
                native.restoreToCount(level)
              }
              paths.forEach { building ->
                drawPath(building, colors.roof)
                drawPath(building, colors.edge, style = stroke)
              }
              drawIntoCanvas { canvas ->
                visibleLabels.forEach { labelRenderer.draw(canvas.nativeCanvas, it) }
              }
            }
          }
  )
}

private fun polygon(points: List<Offset>) =
    Path().apply {
      moveTo(points.first().x, points.first().y)
      points.drop(1).forEach { lineTo(it.x, it.y) }
      close()
    }

private fun outline(values: List<String>): List<MapPosition> = coordinates(values.drop(1))

private fun coordinates(values: List<String>): List<MapPosition> =
    values.chunked(2).map { (x, y) -> MapPosition(x.toDouble(), y.toDouble()) }

private object CampusReliefColors {
  val ground = Surface
  val grass = PrimaryContainer
  val wood = lerp(PrimaryContainer, Primary, .16f)
  val water = lerp(OnPrimary, Outline, .42f)
  val roof = lerp(SurfaceContainerHighest, Outline, .26f)
  val edge = lerp(roof, Outline, .43f)
}
