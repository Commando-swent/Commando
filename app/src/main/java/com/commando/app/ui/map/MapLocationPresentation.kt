package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.runtime.saveable.listSaver
import com.commando.app.model.DeviceLocation
import com.commando.app.model.Location

internal const val LOCATION_CAMERA_ZOOM = 2f
internal const val MAX_CAMERA_ZOOM = 6f
internal const val MIN_CAMERA_ZOOM = 1f
internal const val INITIAL_CAMPUS_ZOOM = 1.22f
private const val VIEWPORT_CENTER = 0.5

/** Camera transform shared by the vector ground, trip pins and device position. */
@ConsistentCopyVisibility
internal data class MapCamera
private constructor(
    val center: MapPosition,
    val zoom: Float,
) {
  constructor() : this(MapPosition(VIEWPORT_CENTER, VIEWPORT_CENTER), MIN_CAMERA_ZOOM)

  companion object {
    /** Saves viewport framing across activity recreation without retaining a location fix. */
    val Saver =
        listSaver<MapCamera, Double>(
            save = { listOf(it.center.x, it.center.y, it.zoom.toDouble()) },
            restore = { MapCamera(MapPosition(it[0], it[1]), it[2].toFloat()) },
        )

    /** Keeps the drawing covering the viewport, including when recentering near campus edges. */
    fun centeredAt(
        center: MapPosition,
        zoom: Float,
        horizontalScale: Double = 1.0,
        verticalScale: Double = 1.0,
    ): MapCamera {
      val boundedZoom = zoom.coerceIn(MIN_CAMERA_ZOOM, MAX_CAMERA_ZOOM)
      val horizontalMargin = VIEWPORT_CENTER / (boundedZoom * horizontalScale)
      val verticalMargin = VIEWPORT_CENTER / (boundedZoom * verticalScale)
      return MapCamera(
          MapPosition(
              center.x.coerceIn(horizontalMargin, 1 - horizontalMargin),
              center.y.coerceIn(verticalMargin, 1 - verticalMargin),
          ),
          boundedZoom,
      )
    }
  }

  /** Keeps the geographic point under the start of a gesture under the end of that gesture. */
  fun gesture(
      from: MapPosition,
      to: MapPosition,
      zoomFactor: Float,
      horizontalScale: Double = 1.0,
      verticalScale: Double = 1.0,
  ): MapCamera {
    val nextZoom = (zoom * zoomFactor).coerceIn(MIN_CAMERA_ZOOM, MAX_CAMERA_ZOOM)
    return centeredAt(
        MapPosition(
            center.x + (from.x - VIEWPORT_CENTER) / zoom - (to.x - VIEWPORT_CENTER) / nextZoom,
            center.y + (from.y - VIEWPORT_CENTER) / zoom - (to.y - VIEWPORT_CENTER) / nextZoom,
        ),
        nextZoom,
        horizontalScale,
        verticalScale,
    )
  }

  /** Projects geographic fractions into the visible camera without scaling labels. */
  fun project(point: MapPosition) =
      MapPosition(
          (point.x - center.x) * zoom + VIEWPORT_CENTER,
          (point.y - center.y) * zoom + VIEWPORT_CENTER,
      )
}

/** Only in-campus fixes can recenter the bundled geographic drawing. */
internal fun DeviceLocation.campusPosition(): MapPosition? =
    CAMPUS_MAP_PROJECTION.project(Location("", latitude, longitude))

/** Whether a projected anchor is inside the current visible viewport. */
internal val MapPosition.inViewport: Boolean
  get() = x in 0.0..1.0 && y in 0.0..1.0
