package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class CampusMapLabelsTest {
  private val center = MapPosition(.5, .5)
  private val size = Size(400f, 820f)
  private val labels =
      listOf(
          CampusLabel(CampusLabelType.LANDMARK, "Esplanade", center),
          CampusLabel(CampusLabelType.POI, "Piano", MapPosition(.44, .46)),
          CampusLabel(CampusLabelType.BUILDING, "Batochime", MapPosition(.55, .53)),
          CampusLabel(CampusLabelType.DETAIL, "Place Alan Turing", MapPosition(.46, .56)),
      )

  private fun place(zoom: Float, reserved: List<Rect> = emptyList()): List<PlacedCampusLabel> {
    val viewport = CampusMapViewport(MapCamera.centeredAt(center, zoom), relief = false)
    return placeCampusLabels(labels, viewport, size, 5f, { 62f to 12f }, reserved)
  }

  @Test
  fun zoomRevealsCafesThenBuildingsAndLocalLandmarks() {
    assertEquals(listOf("Esplanade"), place(1.22f).map { it.label.name })
    assertEquals(listOf("Esplanade", "Piano"), place(1.83f).map { it.label.name })
    assertEquals(
        setOf("Esplanade", "Piano", "Batochime"),
        place(2.75f).map { it.label.name }.toSet(),
    )
    assertEquals(labels.map { it.name }.toSet(), place(3.8f).map { it.label.name }.toSet())
  }

  @Test
  fun markerAndHigherPriorityLabelsReserveTheirScreenSpace() {
    val overlapping = listOf(labels.first(), labels[1].copy(anchor = center), labels[2])
    val viewport = CampusMapViewport(MapCamera.centeredAt(center, 3f), relief = false)
    val mask = Rect(188f, 397f, 212f, 423f)
    val layout = placeCampusLabels(overlapping, viewport, size, 5f, { 62f to 12f }, listOf(mask))
    assertTrue(layout.any { it.label.name == "Esplanade" })
    assertTrue(layout.any { it.label.name == "Piano" })
    assertTrue(layout.all { it.dot == null || !mask.contains(it.dot) })
    for (label in layout) {
      val text =
          Rect(
              label.center.x - 31,
              label.center.y - 6,
              label.center.x + 31,
              label.center.y + 6,
          )
      assertFalse(text.overlaps(mask))
    }
  }

  @Test
  fun measuredTripMarkerSuppressesABuildingLabelAtItsAnchor() {
    val building = CampusLabel(CampusLabelType.BUILDING, "CM", center)
    val viewport = CampusMapViewport(MapCamera.centeredAt(center, 3f), relief = false)
    val mapBounds = Rect(30f, 50f, 430f, 870f)
    val tripMarker = Rect(180f, 420f, 280f, 465f)
    val measured = markerLabelOcclusions(listOf(tripMarker), mapBounds)

    assertEquals(
        listOf(building),
        placeCampusLabels(listOf(building), viewport, size, 4f, { 20f to 12f }).map { it.label },
    )
    assertTrue(
        placeCampusLabels(listOf(building), viewport, size, 4f, { 20f to 12f }, measured).isEmpty()
    )
  }

  @Test
  fun landmarksShareTheCampusViewAndCloseZoomShowsOnlyLocalDetails() {
    val campus =
        File("src/main/res/raw/campus_labels.tsv").useLines { it.map(CampusLabel::decode).toList() }
    fun labelsAround(center: MapPosition, zoom: Float): List<String> {
      val viewport =
          CampusMapViewport(
              MapCamera.centeredAt(center, zoom),
              relief = false,
              viewportAspect = .54,
          )
      return placeCampusLabels(campus, viewport, size, 4f, { it.name.length * 5.5f to 13f }).map {
        it.label.name
      }
    }
    val landmarks = listOf("SwissTech", "Esplanade", "Rolex Learning Center")
    assertTrue(labelsAround(MapPosition(.54, .52), 1.5f).containsAll(landmarks))
    assertFalse("EPFL" in labelsAround(MapPosition(.56, .72), 3f))
    val close = labelsAround(MapPosition(.444, .33), MAX_CAMERA_ZOOM)
    assertTrue(close.toString(), close.size > 4)
    assertTrue(close.toString(), "SwissTech" in close && "Migros" in close)
    assertFalse("Rolex Learning Center" in close)
  }

  @Test
  fun campusBuildingCodesProgressFromHandoffBuildingsToSmallerBlocks() {
    val campus =
        File("src/main/res/raw/campus_labels.tsv").useLines { it.map(CampusLabel::decode).toList() }
    fun buildingsAt(zoom: Float): Set<String> {
      val viewport =
          CampusMapViewport(
              MapCamera.centeredAt(center, zoom),
              relief = false,
              viewportAspect = .54,
          )
      return placeCampusLabels(campus, viewport, size, 4f, { it.name.length * 5f to 12f })
          .filter { it.label.type == CampusLabelType.BUILDING }
          .map { it.label.name }
          .toSet()
    }
    val overview = buildingsAt(INITIAL_CAMPUS_ZOOM)
    assertTrue(overview.toString(), overview.containsAll(listOf("CM", "CO", "SV")))
    assertFalse("BM" in overview)
    val blocks = buildingsAt(1.83f)
    assertTrue(blocks.toString(), "BM" in blocks && blocks.size > overview.size)
  }

  @Test
  fun buildingLabelInReliefSitsOnItsRoof() {
    val building = CampusLabel(CampusLabelType.BUILDING, "CM", center, roofHeightMeters = 20f)
    val viewport = CampusMapViewport(MapCamera.centeredAt(center, 3f), relief = true)
    val label = placeCampusLabels(listOf(building), viewport, size, 4f, { 16f to 12f }).single()
    val ground = viewport.project(center).y * size.height
    assertEquals(
        ground - viewport.roofLift(center, 20f) * size.height,
        label.center.y.toDouble(),
        .001,
    )
  }
}
