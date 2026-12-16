package com.commando.app.ui.map

// AI assistance: OpenAI Codex.

import com.commando.app.model.*
import org.junit.Assert.*
import org.junit.Test

class MapLocationPresentationTest {
  private val center = MapPosition(.5, .5)
  private val fix = DeviceLocation(46.521, 6.566, 150f, 1000)

  @Test
  fun campusPositionRejectsOffCampusAndInvalidCoordinates() {
    assertNotNull(fix.campusPosition())
    assertNull(fix.copy(latitude = 47.0).campusPosition())
    assertNull(fix.copy(longitude = Double.NaN).campusPosition())
  }

  @Test
  fun viewportRejectsAnchorsOutsideItsBounds() {
    assertTrue(MapPosition(0.0, 1.0).inViewport)
    assertFalse(MapPosition(-.01, .5).inViewport)
    assertFalse(MapPosition(.5, 1.01).inViewport)
  }

  @Test
  fun cameraCentersTheFixAndPreservesRelativeMarkerGeometry() {
    val point = fix.campusPosition()!!
    val camera = MapCamera.centeredAt(point, LOCATION_CAMERA_ZOOM)
    assertEquals(MapPosition(.5, .5), camera.project(point))
    val projected = camera.project(MapPosition(point.x + .1, point.y - .1))
    assertEquals(.7, projected.x, .000001)
    assertEquals(.3, projected.y, .000001)
    assertEquals(MapPosition(.3, .4), MapCamera().project(MapPosition(.3, .4)))
  }

  @Test
  fun reliefRecentersTheFixAndReversesThePerspectiveForGestures() {
    val point = MapPosition(.4, .6)
    val initial = CampusMapViewport(MapCamera(), relief = true)
    val camera = initial.centeredAt(point, LOCATION_CAMERA_ZOOM)
    val viewport = initial.copy(camera = camera)
    assertEquals(.5, viewport.project(point).x, .000001)
    assertEquals(.5, viewport.project(point).y, .000001)
    val flat = camera.project(point)
    val touch = viewport.flatTouch(viewport.project(point))
    assertEquals(flat.x, touch.x, .000001)
    assertEquals(flat.y, touch.y, .000001)
  }

  @Test
  fun cameraPanAndZoomAreBounded() {
    assertEquals(
        MapCamera.centeredAt(MapPosition(.45, .55), 2f),
        MapCamera().gesture(center, MapPosition(.6, .4), 2f),
    )
    assertEquals(
        MapCamera.centeredAt(MapPosition(1.0 / 12, 11.0 / 12), 6f),
        MapCamera().gesture(center, MapPosition(4.5, -3.5), 20f),
    )
    assertEquals(
        1f,
        MapCamera.centeredAt(MapPosition(.5, .5), 2f).gesture(center, center, .1f).zoom,
    )
  }

  @Test
  fun planRetainsTheSameGeographicProportionsInPortraitAndLandscape() {
    val expectedRatio = .963
    for ((width, height) in listOf(412.0 to 917.0, 917.0 to 412.0)) {
      val viewport = CampusMapViewport(MapCamera(), relief = false, viewportAspect = width / height)
      val a = viewport.project(MapPosition(.4, .4))
      val b = viewport.project(MapPosition(.6, .6))
      val pixelRatio = (b.x - a.x) * width / ((b.y - a.y) * height)
      assertEquals(expectedRatio, pixelRatio, .001)
    }
  }

  @Test
  fun croppedPortraitMapCanPanToBothCampusEdgesAtMinimumZoom() {
    val viewport = CampusMapViewport(MapCamera(), relief = false, viewportAspect = .45)
    val west = viewport.gesture(center, MapPosition(3.0, .5), 1f)
    val east = viewport.gesture(center, MapPosition(-2.0, .5), 1f)
    assertEquals(0.0, viewport.copy(camera = west).project(MapPosition(0.0, .5)).x, .001)
    assertEquals(1.0, viewport.copy(camera = east).project(MapPosition(1.0, .5)).x, .001)
  }

  @Test
  fun zoomInReliefKeepsTheSameGeographicPointUnderThePinch() {
    val viewport =
        CampusMapViewport(
            MapCamera.centeredAt(center, INITIAL_CAMPUS_ZOOM),
            relief = true,
        )
    val landmark = MapPosition(.54, .48)
    val anchor = viewport.project(landmark)
    val target = MapPosition(anchor.x + .04, anchor.y + .03)
    val camera = viewport.gesture(anchor, target, 1.6f)
    val projected = viewport.copy(camera = camera).project(landmark)
    assertEquals(target.x, projected.x, .000001)
    assertEquals(target.y, projected.y, .000001)
  }

  @Test
  fun fullMapCannotBePannedBeyondViewport() {
    assertEquals(MapCamera(), MapCamera().gesture(center, MapPosition(4.5, -3.5), 1f))
  }

  @Test
  fun changingHeadingAndTiltKeepsTheGestureAnchorAndItsInverse() {
    val original =
        CampusMapViewport(MapCamera.centeredAt(center, 3f), relief = true, viewportAspect = .52)
    val next = original.copy(heading = 115f, tilt = 60f)
    val landmark = MapPosition(.54, .48)
    val anchor = original.project(landmark)
    val reframed = next.copy(camera = original.gesture(anchor, anchor, 1f, next))
    val projected = reframed.project(landmark)
    assertEquals(anchor.x, projected.x, .000001)
    assertEquals(anchor.y, projected.y, .000001)
    val originalPlane = reframed.camera.project(landmark)
    val inverted = reframed.flatTouch(projected)
    assertEquals(originalPlane.x, inverted.x, .000001)
    assertEquals(originalPlane.y, inverted.y, .000001)
    assertEquals(0.0, reframed.copy(tilt = 0f).roofLift(landmark, 20f), .000001)
  }

  @Test
  fun edgeRecenteringKeepsDrawingAcrossViewport() {
    val camera = MapCamera.centeredAt(MapPosition(0.0, 1.0), 2f)
    assertEquals(MapPosition(.25, .75), camera.center)
    assertEquals(0.0, camera.project(MapPosition(0.0, 0.0)).x, .000001)
    assertEquals(1.0, camera.project(MapPosition(1.0, 1.0)).y, .000001)
  }

  @Test
  fun zoomingOutReboundsAnOffCenterCamera() {
    val camera = MapCamera.centeredAt(MapPosition(.25, .75), 2f).gesture(center, center, .5f)
    assertEquals(MapCamera(), camera)
  }
}
