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
      val viewport = CampusMapViewport(MapCamera(), viewportAspect = width / height)
      val a = viewport.project(MapPosition(.4, .4))
      val b = viewport.project(MapPosition(.6, .6))
      val pixelRatio = (b.x - a.x) * width / ((b.y - a.y) * height)
      assertEquals(expectedRatio, pixelRatio, .001)
    }
  }

  @Test
  fun croppedPortraitMapCanPanToBothCampusEdgesAtMinimumZoom() {
    val viewport = CampusMapViewport(MapCamera(), viewportAspect = .45)
    val west = viewport.gesture(center, MapPosition(3.0, .5), 1f)
    val east = viewport.gesture(center, MapPosition(-2.0, .5), 1f)
    assertEquals(0.0, viewport.copy(camera = west).project(MapPosition(0.0, .5)).x, .001)
    assertEquals(1.0, viewport.copy(camera = east).project(MapPosition(1.0, .5)).x, .001)
  }

  @Test
  fun fullMapCannotBePannedBeyondViewport() {
    assertEquals(MapCamera(), MapCamera().gesture(center, MapPosition(4.5, -3.5), 1f))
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
