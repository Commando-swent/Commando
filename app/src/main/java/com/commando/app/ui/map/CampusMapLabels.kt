package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.withTranslation
import com.commando.app.ui.theme.Background
import com.commando.app.ui.theme.IllustrationCream
import com.commando.app.ui.theme.OnPrimaryContainer
import com.commando.app.ui.theme.OnSurface
import com.commando.app.ui.theme.OnSurfaceVariant
import com.commando.app.ui.theme.Primary
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** Visibility and type hierarchy for the campus, from overview to street level. */
internal enum class CampusLabelType(
    val minimumZoom: Float,
    val textSize: Int,
    val textColor: Color,
    val weight: Int = 500,
    val dot: Boolean = false,
    val road: Boolean = false,
    val maximumZoom: Float = MAX_CAMERA_ZOOM,
) {
  LANDMARK(1f, 13, OnSurface, weight = 750, dot = true),
  TRANSIT(1f, 11, Primary, weight = 700, dot = true),
  AREA(1f, 16, OnSurface, weight = 800, maximumZoom = MIN_CAMERA_ZOOM),
  MAJOR_ROAD(1.3f, 10, OnSurfaceVariant, road = true),
  PARK(1.5f, 11, OnPrimaryContainer, weight = 600),
  BUILDING(2.15f, 11, OnSurfaceVariant, weight = 650),
  POI(1.65f, 11, IllustrationCream, weight = 600, dot = true),
  LOCAL_ROAD(2.2f, 10, OnSurfaceVariant, road = true),
  DETAIL(3.5f, 10, OnSurfaceVariant, dot = true),
}

/** A geographic label and, for roads, a segment defining the baseline. */
internal data class CampusLabel(
    val type: CampusLabelType,
    val name: String,
    val anchor: MapPosition,
    val start: MapPosition = anchor,
    val end: MapPosition = anchor,
    val roofHeightMeters: Float = 0f,
) {
  val minimumZoom: Float
    get() =
        when {
          type != CampusLabelType.BUILDING -> type.minimumZoom
          name in campusHandoffBuildingCodes -> INITIAL_CAMPUS_ZOOM
          campusBuildingCode.matches(name) -> 1.55f
          else -> type.minimumZoom
        }

  companion object {
    fun decode(line: String): CampusLabel {
      val columns = line.split('\t')
      fun point(index: Int) = MapPosition(columns[index].toDouble(), columns[index + 1].toDouble())
      return CampusLabel(
          CampusLabelType.valueOf(columns[0]),
          columns[7],
          point(1),
          point(3),
          point(5),
      )
    }
  }
}

private val campusBuildingCode = Regex("[A-Z]{2,4}")
private val campusHandoffBuildingCodes = setOf("BC", "CE", "CM", "CO", "INM", "SV")

/** A text position and its optional geographic pin, both in screen pixels. */
internal data class PlacedCampusLabel(
    val label: CampusLabel,
    val center: Offset,
    val angle: Float,
    val dot: Offset? = null,
)

private data class LabelCandidate(
    val label: CampusLabel,
    val anchor: Offset,
    val roadSegment: Offset = Offset.Zero,
)

internal fun placeCampusLabels(
    labels: List<CampusLabel>,
    viewport: CampusMapViewport,
    size: Size,
    inset: Float,
    measurements: (CampusLabel) -> Pair<Float, Float>,
    reserved: List<Rect> = emptyList(),
): List<PlacedCampusLabel> {
  val available = Rect(inset, inset, size.width - inset, size.height - inset)
  if (available.width <= 0f || available.height <= 0f) return emptyList()
  val occupied = reserved.toMutableList()
  val usedNames = mutableSetOf<String>()
  fun pixels(point: MapPosition): Offset {
    val projected = viewport.project(point)
    return Offset(projected.x.toFloat() * size.width, projected.y.toFloat() * size.height)
  }
  fun fits(bounds: Rect) =
      available.contains(bounds.topLeft) &&
          available.contains(bounds.bottomRight) &&
          occupied.none { it.overlaps(bounds) }

  val visible =
      visibleLabelCandidates(labels, viewport.camera.zoom, available, ::pixels) { label ->
        pixels(label.anchor) -
            Offset(
                0f,
                (viewport.roofLift(label.anchor, label.roofHeightMeters) * size.height).toFloat(),
            )
      }
  return buildList {
    for (candidate in spreadAcrossView(visible, available)) {
      if (candidate.label.name in usedNames) continue
      val placement =
          placeLabel(candidate, available, inset, measurements(candidate.label), ::fits) ?: continue
      occupied += placement.bounds
      placement.label.dot?.let { occupied += Rect(it, inset) }
      usedNames += candidate.label.name
      add(placement.label)
    }
  }
}

private fun visibleLabelCandidates(
    labels: List<CampusLabel>,
    zoom: Float,
    frame: Rect,
    pixels: (MapPosition) -> Offset,
    labelAnchor: (CampusLabel) -> Offset,
): List<LabelCandidate> = labels.mapNotNull { label ->
  if (zoom !in label.minimumZoom..label.type.maximumZoom) return@mapNotNull null
  if (label.type.road) {
    visibleRoadSegment(pixels(label.start), pixels(label.end), frame)?.let { (start, end) ->
      LabelCandidate(label, (start + end) / 2f, end - start)
    }
  } else {
    val anchor = labelAnchor(label)
    LabelCandidate(label, anchor).takeIf { frame.contains(anchor) }
  }
}

private data class CampusLabelPlacement(val label: PlacedCampusLabel, val bounds: Rect)

private fun placeLabel(
    candidate: LabelCandidate,
    frame: Rect,
    inset: Float,
    measurements: Pair<Float, Float>,
    fits: (Rect) -> Boolean,
): CampusLabelPlacement? {
  val (label, anchor, direction) = candidate
  val (width, height) = measurements
  if (label.type.road && direction.getDistance() < width * .8f) return null
  val radians =
      if (direction.x < 0) atan2(-direction.y, -direction.x) else atan2(direction.y, direction.x)
  val padding = if (label.type == CampusLabelType.BUILDING) inset * .6f else inset
  val halfWidth = (width * abs(cos(radians)) + height * abs(sin(radians))) / 2 + padding
  val halfHeight = (width * abs(sin(radians)) + height * abs(cos(radians))) / 2 + padding * .65f
  val centers =
      when {
        label.type.road -> listOf(anchor, anchor - direction * .19f, anchor + direction * .19f)
        label.type == CampusLabelType.AREA || label.type == CampusLabelType.BUILDING ->
            listOf(anchor)
        else -> placeAroundAnchor(anchor, halfWidth, halfHeight, inset, frame, label.type.dot)
      }
  fun bounds(center: Offset) =
      Rect(center.x - halfWidth, center.y - halfHeight, center.x + halfWidth, center.y + halfHeight)
  val center = centers.firstOrNull { fits(bounds(it)) } ?: return null
  val dot = anchor.takeIf { label.type.dot && fits(Rect(anchor, inset)) }
  val placed = PlacedCampusLabel(label, center, radians * (180f / Math.PI.toFloat()), dot)
  return CampusLabelPlacement(placed, bounds(center))
}

/** Translate actual marker bounds from root coordinates into the map canvas. */
internal fun markerLabelOcclusions(
    markerBounds: Collection<Rect>,
    viewportBounds: Rect,
): List<Rect> = markerBounds.map { it.translate(-viewportBounds.topLeft) }

/**
 * Order within each feature class gives every part of the screen a turn before packing a cluster.
 */
private fun spreadAcrossView(
    visible: List<LabelCandidate>,
    available: Rect,
): List<LabelCandidate> =
    visible
        .groupBy { it.label.type }
        .toSortedMap()
        .values
        .flatMap { category ->
          val sectors =
              category
                  .sortedBy { (_, point) ->
                    (point.x - available.center.x).pow(2) + (point.y - available.center.y).pow(2)
                  }
                  .groupBy { (_, point) ->
                    val column = if (point.x < available.center.x) 0 else 1
                    val row = ((point.y - available.top) / (available.height / 3)).toInt()
                    row * 2 + column
                  }
                  .values
          (0 until sectors.maxOf { it.size }).flatMap { rank ->
            sectors.mapNotNull { it.getOrNull(rank) }
          }
        }

/** Clips the projected road before measuring its readable segment or picking its label center. */
private fun visibleRoadSegment(start: Offset, end: Offset, frame: Rect): Pair<Offset, Offset>? {
  val direction = end - start
  var lower = 0f
  var upper = 1f
  fun clip(origin: Float, step: Float, min: Float, max: Float): Boolean {
    if (step == 0f) return origin in min..max
    val near = (min - origin) / step
    val far = (max - origin) / step
    lower = maxOf(lower, minOf(near, far))
    upper = minOf(upper, maxOf(near, far))
    return upper >= lower
  }
  if (
      !clip(start.x, direction.x, frame.left, frame.right) ||
          !clip(start.y, direction.y, frame.top, frame.bottom)
  )
      return null
  return (start + direction * lower) to (start + direction * upper)
}

private fun placeAroundAnchor(
    anchor: Offset,
    halfWidth: Float,
    halfHeight: Float,
    inset: Float,
    frame: Rect,
    hasDot: Boolean,
): List<Offset> {
  if (halfWidth * 2 >= frame.width) return emptyList()
  val alignedX = anchor.x.coerceIn(frame.left + halfWidth, frame.right - halfWidth - .01f)
  val vertical = halfHeight + inset
  val outerGap = inset * 5.5f
  val candidates = mutableListOf<Offset>()
  if (!hasDot) candidates += anchor
  if (abs(alignedX - anchor.x) <= halfHeight * 2) {
    candidates += Offset(alignedX, anchor.y - vertical)
    candidates += Offset(alignedX, anchor.y + vertical)
  }
  candidates += Offset(anchor.x + halfWidth + inset, anchor.y)
  candidates += Offset(anchor.x - halfWidth - inset, anchor.y)
  // Give a point covered by a marker a second set of places just outside the marker halo.
  if (abs(alignedX - anchor.x) <= halfHeight * 2) {
    candidates += Offset(alignedX, anchor.y - halfHeight - outerGap)
    candidates += Offset(alignedX, anchor.y + halfHeight + outerGap)
  }
  candidates += Offset(anchor.x + halfWidth + outerGap, anchor.y)
  candidates += Offset(anchor.x - halfWidth - outerGap, anchor.y)
  return candidates
}

/** Keeps text at a readable screen size while the vector geometry scales under it. */
internal class CampusLabelRenderer(density: Density, typeface: Typeface) {
  private val styles =
      CampusLabelType.entries.associateWith { type ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = type.textColor.toArgb()
          textSize = with(density) { type.textSize.sp.toPx() }
          textAlign = Paint.Align.CENTER
          this.typeface = Typeface.create(typeface, type.weight, false)
        }
      }
  private val halo =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Background.toArgb()
        style = Paint.Style.STROKE
        strokeWidth = with(density) { 2.dp.toPx() }
        strokeJoin = Paint.Join.ROUND
      }
  private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
  private val dotRadius = with(density) { 1.7.dp.toPx() }

  fun measure(label: CampusLabel): Pair<Float, Float> {
    val paint = styles.getValue(label.type)
    return paint.measureText(label.name) to (paint.descent() - paint.ascent())
  }

  fun draw(canvas: Canvas, placed: PlacedCampusLabel) {
    val paint = styles.getValue(placed.label.type)
    placed.dot?.let { anchor ->
      dot.color = halo.color
      canvas.drawCircle(anchor.x, anchor.y, dotRadius + 1f, dot)
      dot.color = paint.color
      canvas.drawCircle(anchor.x, anchor.y, dotRadius, dot)
    }

    canvas.withTranslation(placed.center.x, placed.center.y) {
      if (placed.label.type.road) rotate(placed.angle)
      val baseline = -(paint.ascent() + paint.descent()) / 2
      halo.textSize = paint.textSize
      halo.typeface = paint.typeface
      halo.textAlign = paint.textAlign
      drawText(placed.label.name, 0f, baseline, halo)
      drawText(placed.label.name, 0f, baseline, paint)
    }
  }
}
