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
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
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

/** Motion summed for the current pointer set until it is classified as a tilt or a transform. */
private class GestureClassifier(private val relief: Boolean) {
  private var participants = 0
  private var totalPan = Offset.Zero
  private var totalZoom = 1f
  private var totalRotation = 0f
  var gesture: MapGesture? = null
    private set

  /** Starts over whenever a finger is added or lifted. */
  fun track(pointers: Int) {
    if (pointers == participants) return
    participants = pointers
    gesture = null
    totalPan = Offset.Zero
    totalZoom = 1f
    totalRotation = 0f
  }

  /** Accumulates motion and picks the gesture once the larger motion exceeds [slop]. */
  fun classify(pan: Offset, zoom: Float, rotation: Float, radius: Float, slop: Float) {
    totalPan += pan
    totalZoom *= zoom
    totalRotation += rotation
    val zoomMotion = abs(1 - totalZoom) * radius
    val rotationMotion = abs(totalRotation) * PI.toFloat() * radius / 180f
    if (maxOf(totalPan.getDistance(), zoomMotion, rotationMotion) <= slop) return
    val otherMotion = maxOf(abs(totalPan.x), zoomMotion, rotationMotion)
    val tilt = relief && participants == 2 && abs(totalPan.y) > TILT_DOMINANCE * otherMotion
    gesture = if (tilt) MapGesture.TILT else MapGesture.TRANSFORM
  }
}

/** A parallel two-finger vertical drag tilts. Pinching, twisting or dragging the map pans/zooms. */
internal suspend fun PointerInputScope.detectCampusMapGestures(
    relief: Boolean,
    onCameraChange: (MapPosition, MapPosition, Float, Float, Float) -> Unit,
) = awaitEachGesture {
  awaitFirstDown(requireUnconsumed = false)
  val classifier = GestureClassifier(relief)
  do {
    val event = awaitPointerEvent()
    if (event.changes.any { it.isConsumed }) break
    val pointers = event.changes.count { it.pressed && it.previousPressed }
    classifier.track(pointers)
    if (pointers == 0 || size.width == 0 || size.height == 0) continue

    val pan = event.calculatePan()
    val zoom = event.calculateZoom()
    val rotation = if (relief) event.calculateRotation() else 0f
    if (classifier.gesture == null) {
      val radius = event.calculateCentroidSize(useCurrent = false)
      classifier.classify(pan, zoom, rotation, radius, viewConfiguration.touchSlop)
    }
    val gesture = classifier.gesture ?: continue
    applyGesture(gesture, event, pan, zoom, rotation, onCameraChange)
    event.changes.forEach { if (it.positionChanged()) it.consume() }
  } while (event.changes.any { it.pressed })
}

private fun AwaitPointerEventScope.applyGesture(
    gesture: MapGesture,
    event: PointerEvent,
    pan: Offset,
    zoom: Float,
    rotation: Float,
    onCameraChange: (MapPosition, MapPosition, Float, Float, Float) -> Unit,
) {
  when (gesture) {
    MapGesture.TILT -> {
      val tiltDelta = -pan.y / size.height * TILT_DEGREES_PER_VIEWPORT
      if (tiltDelta != 0f) onCameraChange(ViewCenter, ViewCenter, 1f, 0f, tiltDelta)
    }
    MapGesture.TRANSFORM ->
        if (pan != Offset.Zero || zoom != 1f || rotation != 0f) {
          val start = event.calculateCentroid(useCurrent = false)
          onCameraChange(viewportPosition(start), viewportPosition(start + pan), zoom, rotation, 0f)
        }
  }
}

private fun AwaitPointerEventScope.viewportPosition(point: Offset) =
    MapPosition(point.x.toDouble() / size.width, point.y.toDouble() / size.height)
