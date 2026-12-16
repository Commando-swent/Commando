package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChanged
import kotlin.math.PI
import kotlin.math.abs

private const val TILT_DEGREES_PER_VIEWPORT = 150f
private const val TILT_DOMINANCE = 1.5f
private val ViewCenter = MapPosition(.5, .5)

private enum class MapGesture {
  TRANSFORM,
  TILT,
}

/** A parallel two-finger vertical drag tilts. Pinching, twisting or dragging the map pans/zooms. */
internal suspend fun PointerInputScope.detectCampusMapGestures(
    relief: Boolean,
    onCameraChange: (MapPosition, MapPosition, Float, Float, Float) -> Unit,
) = awaitEachGesture {
  awaitFirstDown(requireUnconsumed = false)
  var participants = 0
  var gesture: MapGesture? = null
  var totalPan = Offset.Zero
  var totalZoom = 1f
  var totalRotation = 0f

  fun viewportPosition(point: Offset) =
      MapPosition(point.x.toDouble() / size.width, point.y.toDouble() / size.height)

  do {
    val event = awaitPointerEvent()
    if (event.changes.any { it.isConsumed }) break
    val pointers = event.changes.count { it.pressed && it.previousPressed }
    if (pointers != participants) {
      participants = pointers
      gesture = null
      totalPan = Offset.Zero
      totalZoom = 1f
      totalRotation = 0f
    }
    if (pointers == 0 || size.width == 0 || size.height == 0) continue

    val pan = event.calculatePan()
    val zoom = event.calculateZoom()
    val rotation = if (relief) event.calculateRotation() else 0f
    if (gesture == null) {
      totalPan += pan
      totalZoom *= zoom
      totalRotation += rotation
      val radius = event.calculateCentroidSize(useCurrent = false)
      val zoomMotion = abs(1 - totalZoom) * radius
      val rotationMotion = abs(totalRotation) * PI.toFloat() * radius / 180f
      val slop = viewConfiguration.touchSlop
      if (maxOf(totalPan.getDistance(), zoomMotion, rotationMotion) > slop) {
        val vertical = abs(totalPan.y)
        val otherMotion = maxOf(abs(totalPan.x), zoomMotion, rotationMotion)
        gesture =
            if (relief && pointers == 2 && vertical > TILT_DOMINANCE * otherMotion) MapGesture.TILT
            else MapGesture.TRANSFORM
      }
    }

    when (gesture) {
      MapGesture.TILT -> {
        val tiltDelta = -pan.y / size.height * TILT_DEGREES_PER_VIEWPORT
        if (tiltDelta != 0f) onCameraChange(ViewCenter, ViewCenter, 1f, 0f, tiltDelta)
      }
      MapGesture.TRANSFORM -> {
        if (pan != Offset.Zero || zoom != 1f || rotation != 0f) {
          val start = event.calculateCentroid(useCurrent = false)
          onCameraChange(viewportPosition(start), viewportPosition(start + pan), zoom, rotation, 0f)
        }
      }
      null -> Unit
    }
    if (gesture != null) {
      event.changes.forEach { if (it.positionChanged()) it.consume() }
    }
  } while (event.changes.any { it.pressed })
}
