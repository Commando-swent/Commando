package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.commando.app.R
import com.commando.app.data.location.DeviceLocationResult
import com.commando.app.data.repository.trips.TripError
import com.commando.app.model.*
import com.commando.app.ui.navigation.NavigationTestTags
import com.commando.app.ui.theme.CommandoTheme
import java.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TripMapScreenTest {
  @get:Rule val compose = createComposeRule()
  private val point = TripLocations.handoffPoints.first { it.name == "CM building" }
  private val now = Instant.parse("2026-10-28T12:00:00Z")
  private val trip =
      Trip(
          "real / % 雪",
          "owner",
          TripLocations.stores.first(),
          now.plusSeconds(3600),
          point,
          TripStatus.PUBLISHED,
          now,
          now,
      )
  private val second =
      trip.copy(
          id = "second",
          store = TripLocations.stores.last(),
          storeIds = listOfNotNull(storeIdFor(TripLocations.stores.last().name)),
      )
  private var state by mutableStateOf<TripMapUiState>(TripMapUiState.Content(listOf(trip, second)))
  private var details: String? = null
  private var refreshes = 0
  private var clears = 0
  private var locationState by mutableStateOf<MapLocationUiState>(MapLocationUiState.Idle)
  private var locate: (() -> Unit)? = null

  private fun show(
      realBackground: Boolean = false,
      useVectorMap: Boolean = false,
      fontScale: Float = 1f,
      restoration: StateRestorationTester? = null,
  ) {
    val screen: @Composable () -> Unit = {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
        CommandoTheme {
          TripMapScreen(
              state,
              { refreshes++ },
              { id -> state = (state as TripMapUiState.Content).copy(selectedTripId = id) },
              { state = (state as TripMapUiState.Content).copy(selectedTripId = null) },
              { details = it },
              {},
              selectedPoint = point,
              locationState = locationState,
              onLocate = locate,
              onClearPoint = { clears++ },
              mapSurface =
                  if (useVectorMap) null
                  else ({ if (realBackground) CampusMapBackground(it) else Box(it) }),
          )
        }
      }
    }
    if (restoration != null) restoration.setContent(screen) else compose.setContent(screen)
  }

  @Test
  fun viewportFallsBackForAnUnmeasuredOrNonCampusSurface() {
    val camera = MapCamera()
    for (aspect in listOf(0.0, Double.POSITIVE_INFINITY)) {
      assertEquals(
          CampusMapViewport(camera, false),
          screenViewport(camera, aspect, true, true, 0f, 0f),
      )
    }
    assertEquals(CampusMapViewport(camera, false), screenViewport(camera, 2.0, false, true, 0f, 0f))
    assertEquals(
        CampusMapViewport(camera, true, 2.0, 15f, 20f),
        screenViewport(camera, 2.0, true, true, 15f, 20f),
    )
  }

  @Test
  fun vectorMapRendersAndSupportsBothZoomControlsAndDoubleTap() {
    show(useVectorMap = true)
    val surface = compose.onNodeWithTag(TripMapTestTags.SURFACE)
    val before = surface.captureToImage().toPixelMap()
    assertTrue(
        (0 until before.width step 8).map { before[it, before.height / 2] }.distinct().size > 1
    )
    compose
        .onNodeWithContentDescription(
            ApplicationProvider.getApplicationContext<Context>()
                .getString(R.string.trip_map_north_up)
        )
        .assertExists()
    val zoomOut = compose.onNodeWithText("Zoom out")
    zoomOut.performClick().assertIsNotEnabled()
    val zoomIn = compose.onNodeWithText("Zoom in")
    zoomIn.performClick()
    zoomOut.assertIsEnabled()
    val after = surface.captureToImage().toPixelMap()
    assertTrue(
        (0 until before.width step 8).any {
          before[it, before.height / 2] != after[it, after.height / 2]
        }
    )
    surface.performTouchInput { doubleClick(Offset(center.x, center.y - 60)) }
    zoomOut.performClick().assertIsEnabled()
    repeat(6) { zoomIn.performClick() }
    zoomIn.assertIsNotEnabled()
  }

  @Test
  fun campusReliefRendersAndRespondsToTwoFingerTiltAndRotation() {
    show(useVectorMap = true)
    val context = ApplicationProvider.getApplicationContext<Context>()
    val planLabel = context.getString(R.string.trip_map_2d)
    val reliefLabel = context.getString(R.string.trip_map_3d)
    compose
        .onNodeWithText(planLabel)
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, planLabel))
        .performClick()
    compose
        .onNodeWithText(reliefLabel)
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, reliefLabel))
    compose.onNodeWithTag(TripMapTestTags.SURFACE).captureToImage()
    val surface = compose.onNodeWithTag(TripMapTestTags.SURFACE)
    surface.performTouchInput {
      val left = Offset(width * .34f, height * .61f)
      val right = Offset(width * .66f, height * .61f)
      down(0, left)
      down(1, right)
      for (i in 1..8) {
        val delta = Offset(0f, -height * i / 48f)
        updatePointerTo(0, left + delta)
        updatePointerTo(1, right + delta)
        move()
      }
      up(1)
      up(0)
    }
    val defaultTilt = context.getString(R.string.trip_map_tilt_degrees, DEFAULT_CAMPUS_TILT.toInt())
    compose
        .onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription) and
                SemanticsMatcher("tilt changed") {
                  val description = it.config[SemanticsProperties.StateDescription]
                  description.startsWith(
                      defaultTilt.substringBefore(DEFAULT_CAMPUS_TILT.toInt().toString())
                  ) && description != defaultTilt
                },
            useUnmergedTree = true,
        )
        .assertExists()
    surface.performTouchInput {
      val pivot = Offset(width * .5f, height * .53f)
      val radius = width * .16f
      down(0, pivot - Offset(radius, 0f))
      down(1, pivot + Offset(radius, 0f))
      for (i in 1..10) {
        val radians = i * kotlin.math.PI / 20
        val delta =
            Offset(
                radius * kotlin.math.cos(radians).toFloat(),
                radius * kotlin.math.sin(radians).toFloat(),
            )
        updatePointerTo(0, pivot - delta)
        updatePointerTo(1, pivot + delta)
        move()
      }
      up(1)
      up(0)
    }
    compose
        .onNodeWithContentDescription(
            context.getString(R.string.trip_map_rotated, 0).substringBefore("0"),
            substring = true,
        )
        .assertExists()
    compose.onNodeWithText(context.getString(R.string.trip_map_3d)).performClick()
    compose
        .onNodeWithContentDescription(context.getString(R.string.trip_map_north_up))
        .assertExists()
  }

  @Test
  fun sharedPointSelectionOpensTheActualTripIdWithoutDemoActions() {
    show()
    compose.onNodeWithTag(MapTestTags.MARKER_PREFIX + trip.id).performClick()
    compose.onNodeWithTag(MapTestTags.PAGE_PREFIX + second.id).performScrollTo().performClick()
    compose.onNodeWithTag(MapTestTags.DETAILS).performScrollTo().performClick()
    assertEquals(second.id, details)
    compose.onNodeWithTag(MapTestTags.LOCATION).assertDoesNotExist()
    compose.onNodeWithTag(MapTestTags.ALLOW).assertDoesNotExist()
  }

  @Test
  fun refreshAndClearDeliveryLocationEmitTheirCallbacks() {
    show()
    compose.onNodeWithTag(TripMapTestTags.REFRESH).performClick()
    compose.onNodeWithTag(TripMapTestTags.CLEAR_FILTER).performClick()
    assertEquals(1, refreshes)
    assertEquals(1, clears)
  }

  @Test
  fun loadingEmptyNoMatchesErrorAndSessionEndHaveDistinctFeedback() {
    show()
    val context = ApplicationProvider.getApplicationContext<Context>()
    for ((next, message) in
        listOf(
            TripMapUiState.Loading to context.getString(R.string.trip_map_loading),
            TripMapUiState.Empty to context.getString(R.string.trip_map_empty_title),
            TripMapUiState.NoMatches(point) to
                context.getString(R.string.trips_no_matches, point.name),
            TripMapUiState.Error(TripError.NetworkError) to
                context.getString(R.string.trip_map_error_title),
            TripMapUiState.SessionEnded to context.getString(R.string.trip_map_session_ended),
        )) {
      compose.runOnIdle { state = next }
      compose.onNodeWithText(message).assertIsDisplayed()
      compose.onNodeWithTag(MapTestTags.SUMMARY).assertDoesNotExist()
      if (next is TripMapUiState.Error) compose.onNodeWithTag(MapTestTags.RETRY).performClick()
    }
    assertEquals(1, refreshes)
  }

  @Test
  fun criteriaFeedbackUsesTheSharedSearchMessages() {
    show()
    val context = ApplicationProvider.getApplicationContext<Context>()
    for ((next, message) in
        listOf(
            TripMapUiState.NoMatches(null) to R.string.trips_no_matches_filters,
            TripMapUiState.InvalidCriteria(CriteriaProblem.INVALID_RANGE) to
                R.string.trips_range_invalid,
            TripMapUiState.InvalidCriteria(CriteriaProblem.EXPIRED_RANGE) to
                R.string.trips_range_expired,
        )) {
      compose.runOnIdle { state = next }
      compose
          .onNodeWithTag(TripMapTestTags.STATUS)
          .assertIsDisplayed()
          .assert(hasAnyDescendant(hasText(context.getString(message))))
      compose.onNodeWithTag(MapTestTags.SUMMARY).assertDoesNotExist()
      compose.onNodeWithTag(MapTestTags.RETRY).assertDoesNotExist()
    }
    assertEquals(0, refreshes)
  }

  @Test
  @Config(qualifiers = "en-rUS-w640dp-h320dp-land-mdpi")
  fun offscreenAndHeaderCoveredTripsRemainTouchableInLandscape() {
    val outside = trip.copy(handoffLocation = Location("Lausanne", 46.5167, 6.6291))
    val covered =
        trip.copy(
            id = "covered",
            handoffLocation = TripLocations.handoffPoints.first { it.name.contains("SwissTech") },
        )
    val trips = listOf(outside, covered)
    state = TripMapUiState.Content(trips)
    show()
    compose.onNodeWithTag(MapTestTags.MARKER_PREFIX + outside.id).assertDoesNotExist()
    for (candidate in trips) {
      compose
          .onNodeWithTag(TripMapTestTags.OFF_MAP_PREFIX + candidate.id)
          .performScrollTo()
          .performTouchInput { click() }
      compose.onNodeWithTag(MapTestTags.DETAILS).performScrollTo().performTouchInput { click() }
      assertEquals(candidate.id, details)
      compose.runOnIdle { state = TripMapUiState.Content(trips) }
    }
  }

  @Test
  @Config(qualifiers = "en-rUS-w640dp-h320dp-land-mdpi")
  fun selectorCoveredTripsRemainTouchableWithTheCmFilter() {
    val trips =
        listOf("SwissTech", "metro", "Rolex").map { name ->
          trip.copy(
              id = name,
              handoffLocation = TripLocations.handoffPoints.first { it.name.contains(name) },
          )
        }
    state = TripMapUiState.Content(trips)
    show()
    for (candidate in trips) {
      compose
          .onNodeWithTag(TripMapTestTags.OFF_MAP_PREFIX + candidate.id)
          .performScrollTo()
          .performTouchInput { click() }
      compose.onNodeWithTag(MapTestTags.DETAILS).performScrollTo().performTouchInput { click() }
      assertEquals(candidate.id, details)
      compose.runOnIdle { state = TripMapUiState.Content(trips) }
    }
  }

  @Test
  fun selectedCardOverlaysTheFullViewportBelowTheFigmaHeader() {
    state = TripMapUiState.Content(listOf(trip, second), trip.id)
    show()
    val map = compose.onNodeWithTag(TripMapTestTags.SURFACE).fetchSemanticsNode().boundsInRoot
    val header = compose.onNodeWithTag(TripMapTestTags.HEADER).fetchSemanticsNode().boundsInRoot
    val card = compose.onNodeWithTag(MapTestTags.SUMMARY).fetchSemanticsNode().boundsInRoot
    assertTrue(map.height > map.width * 1.5f)
    assertEquals(78f, header.height, 1f)
    assertEquals(map.width - 32f, card.width, 1f)
    val locate = compose.onNodeWithTag(TripMapTestTags.LOCATE).fetchSemanticsNode().boundsInRoot
    assertTrue(locate.bottom < card.top)
    assertEquals(map.bottom - 16f, card.bottom, 1f)
    assertTrue(card.top > header.bottom)
    compose.onNodeWithTag(NavigationTestTags.MAP_LIST).assertIsDisplayed()
  }

  @Test
  fun fallbackListsOnlyHiddenGroupsAmongTenTrips() {
    val hidden = trip.copy(id = "hidden", handoffLocation = Location("North", 46.5259, 6.566))
    val visible =
        (1..9).map {
          trip.copy(
              id = "visible-$it",
              handoffLocation = Location("Visible", 46.520, 6.561 + it * 0.001),
          )
        }
    state = TripMapUiState.Content(visible + hidden)
    show()
    compose.onNodeWithTag(TripMapTestTags.OFF_MAP_PREFIX + hidden.id).assertExists()
    visible.forEach {
      compose.onNodeWithTag(TripMapTestTags.OFF_MAP_PREFIX + it.id).assertDoesNotExist()
    }
  }

  @Test
  fun largeFontsKeepLocateAboveScrollableSingleAndSharedCards() {
    state = TripMapUiState.Content(listOf(trip, second), trip.id)
    show(fontScale = 2f)
    for (trips in listOf(listOf(trip, second), listOf(trip))) {
      compose.runOnIdle { state = TripMapUiState.Content(trips, trip.id) }
      val card = compose.onNodeWithTag(MapTestTags.SUMMARY).fetchSemanticsNode().boundsInRoot
      val locate = compose.onNodeWithTag(TripMapTestTags.LOCATE).fetchSemanticsNode().boundsInRoot
      val header = compose.onNodeWithTag(TripMapTestTags.HEADER).fetchSemanticsNode().boundsInRoot
      assertTrue("Locate must clear the actual card height", locate.bottom < card.top)
      assertTrue("Locate must clear the actual header", locate.top >= header.bottom)
      compose.onNodeWithTag(MapTestTags.DETAILS).performScrollTo().performTouchInput { click() }
      assertEquals(trip.id, details)
      compose.onNodeWithTag(TripMapTestTags.LOCATE).performTouchInput { click() }
      compose.waitForIdle()
      compose
          .onNodeWithText(
              ApplicationProvider.getApplicationContext<Context>()
                  .getString(R.string.trip_map_location_unavailable)
          )
          .assertIsDisplayed()
    }
  }

  @Test
  fun westernLabelStaysVisibleWithoutMovingItsGeographicPin() {
    val edge = point.copy(longitude = 6.5591)
    state = TripMapUiState.Content(listOf(trip.copy(handoffLocation = edge)))
    show(realBackground = true)
    val map = compose.onNodeWithTag(TripMapTestTags.SURFACE).getUnclippedBoundsInRoot()
    val marker =
        compose.onNodeWithTag(MapTestTags.MARKER_PREFIX + trip.id).getUnclippedBoundsInRoot()
    val label =
        compose
            .onNodeWithTag(TripMapTestTags.MARKER_LABEL_PREFIX + trip.id, useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
    val position = CAMPUS_MAP_PROJECTION.project(edge)!!
    assertEquals(
        map.left.value + (map.right - map.left).value * position.x.toFloat(),
        marker.left.value + (marker.right - marker.left).value / 2,
        1f,
    )
    assertEquals(
        map.top.value + (map.bottom - map.top).value * position.y.toFloat(),
        marker.bottom.value,
        1f,
    )
    assertTrue(label.left >= map.left)
    assertTrue(label.right <= map.right)
    compose
        .onNodeWithTag(TripMapTestTags.MARKER_LABEL_PREFIX + trip.id, useUnmergedTree = true)
        .performTouchInput { click(Offset(width - 2f, center.y)) }
    compose.onNodeWithTag(MapTestTags.SUMMARY).assertIsDisplayed()
  }

  @Test
  fun locateShowsPositionAndDeviceDistanceWithoutChangingDeliveryFilter() {
    var requests = 0
    val fix = DeviceLocation(point.latitude, point.longitude, 150f, 1000)
    locate = { requests++ }
    show()
    repeat(2) {
      compose.onNodeWithTag(TripMapTestTags.SURFACE).performTouchInput {
        doubleClick(Offset(center.x - 80, center.y + 160))
      }
    }
    compose.onNodeWithTag(TripMapTestTags.LOCATE).performClick()
    assertEquals(1, requests)
    compose.runOnIdle {
      locationState = MapLocationUiState.Resolved(DeviceLocationResult.Available(fix))
    }
    val surface = compose.onNodeWithTag(TripMapTestTags.SURFACE).fetchSemanticsNode().boundsInRoot
    val position =
        compose.onNodeWithTag(MapLocationTestTags.POSITION).fetchSemanticsNode().boundsInRoot
    assertEquals(surface.center.x, position.center.x, 1f)
    assertEquals(surface.center.y, position.center.y, 1f)
    compose.onNodeWithTag(TripMapTestTags.CLEAR_FILTER).assertIsDisplayed()
    compose.onNodeWithTag(MapTestTags.MARKER_PREFIX + trip.id).performClick()
    val context = ApplicationProvider.getApplicationContext<Context>()
    compose
        .onNodeWithText(context.getString(R.string.map_location_nearby_distance, 0))
        .assertExists()
    compose.onNodeWithTag(MapTestTags.DETAILS).performScrollTo().performClick()
    assertEquals(trip.id, details)
    assertEquals(0, clears)
  }

  @Test
  fun everyLocationFallbackKeepsTripMarkersAndSelectionUsable() {
    show()
    val context = ApplicationProvider.getApplicationContext<Context>()
    for ((result, message) in
        listOf(
            DeviceLocationResult.PermissionDenied to R.string.map_location_denied,
            DeviceLocationResult.ServicesDisabled to R.string.map_location_disabled,
            DeviceLocationResult.Unavailable to R.string.trip_map_location_unavailable,
            DeviceLocationResult.Failure to R.string.map_location_failure,
            DeviceLocationResult.NoFix to R.string.trip_map_location_unavailable,
        )) {
      compose.runOnIdle { locationState = MapLocationUiState.Resolved(result) }
      compose.onNodeWithText(context.getString(message)).assertIsDisplayed()
      compose.onNodeWithTag(MapLocationTestTags.POSITION).assertDoesNotExist()
      compose.onNodeWithTag(MapTestTags.MARKER_PREFIX + trip.id).assertExists()
    }
  }

  @Test
  fun offCampusLocationIsExplainedWithoutDrawingAFalsePosition() {
    locationState =
        MapLocationUiState.Resolved(
            DeviceLocationResult.Available(DeviceLocation(47.0, 6.56, 150f, 1000))
        )
    show()
    compose.onNodeWithTag(MapLocationTestTags.POSITION).assertDoesNotExist()
    compose
        .onNodeWithText(
            ApplicationProvider.getApplicationContext<Context>()
                .getString(R.string.map_location_outside)
        )
        .assertIsDisplayed()
    compose.onNodeWithTag(MapTestTags.MARKER_PREFIX + trip.id).performClick()
    compose.onNodeWithTag(MapTestTags.DETAILS).performScrollTo().performClick()
    compose.waitForIdle()
    assertEquals(trip.id, details)
  }

  @Test
  fun cameraPanMovesTheDotAndNewFixRecentersItAtTheSameZoom() {
    val fix = DeviceLocation(point.latitude, point.longitude, 150f, 1000)
    show(useVectorMap = true)
    val surface = compose.onNodeWithTag(TripMapTestTags.SURFACE)
    val zoomIn = compose.onNodeWithTag(TripMapTestTags.ZOOM_IN)
    repeat(5) { zoomIn.performClick() }
    zoomIn.assertIsNotEnabled()
    compose.runOnIdle {
      locationState = MapLocationUiState.Resolved(DeviceLocationResult.Available(fix))
    }
    zoomIn.assertIsNotEnabled()
    val dot = compose.onNodeWithTag(MapLocationTestTags.POSITION)
    val markerPixels = dot.captureToImage().toPixelMap()
    val markerColor = markerPixels[markerPixels.width / 2, markerPixels.height / 2]
    val blue = com.commando.app.ui.theme.MapDeviceLocationBlue
    assertEquals(blue.red, markerColor.red, .07f)
    assertEquals(blue.green, markerColor.green, .07f)
    assertEquals(blue.blue, markerColor.blue, .07f)
    val before =
        compose.onNodeWithTag(MapLocationTestTags.POSITION).fetchSemanticsNode().boundsInRoot.center
    surface.performTouchInput {
      swipe(Offset(center.x - 80, center.y + 160), Offset(center.x - 20, center.y + 160))
    }
    val after =
        compose.onNodeWithTag(MapLocationTestTags.POSITION).fetchSemanticsNode().boundsInRoot.center
    assertTrue("Dot before=$before after=$after", after.x > before.x + 10)
    compose.runOnIdle {
      locationState =
          MapLocationUiState.Resolved(
              DeviceLocationResult.Available(fix.copy(elapsedRealtimeMillis = 1001))
          )
    }
    val recentered =
        compose.onNodeWithTag(MapLocationTestTags.POSITION).fetchSemanticsNode().boundsInRoot.center
    val center = surface.fetchSemanticsNode().boundsInRoot.center
    assertEquals(center.x, recentered.x, 1f)
    assertEquals(center.y, recentered.y, 1f)
    zoomIn.assertIsNotEnabled()
  }

  @Test
  fun recenteringKeepsTripsOutsideTheNewViewportSelectable() {
    val far = trip.copy(id = "edge", handoffLocation = Location("Campus edge", 46.525, 6.572))
    state = TripMapUiState.Content(listOf(far))
    show()
    compose.onNodeWithTag(TripMapTestTags.SURFACE).performTouchInput { doubleClick(center) }
    compose.runOnIdle {
      locationState =
          MapLocationUiState.Resolved(
              DeviceLocationResult.Available(
                  DeviceLocation(point.latitude, point.longitude, 150f, 1000)
              )
          )
    }
    compose.onNodeWithTag(MapTestTags.MARKER_PREFIX + far.id).assertDoesNotExist()
    compose.onNodeWithTag(TripMapTestTags.OFF_MAP_PREFIX + far.id).performScrollTo().performClick()
    compose.onNodeWithTag(MapTestTags.DETAILS).performScrollTo().performClick()
    compose.waitForIdle()
    assertEquals(far.id, details)
  }

  @Test
  @Config(qualifiers = "en-rUS-w640dp-h320dp-land-mdpi")
  fun locationEnabledKeepsTripDetailsReachableWithLargeFontsInLandscape() {
    state = TripMapUiState.Content(listOf(trip), trip.id)
    locationState =
        MapLocationUiState.Resolved(
            DeviceLocationResult.Available(
                DeviceLocation(point.latitude, point.longitude, 150f, 1000)
            )
        )
    show(fontScale = 2f)
    compose.onNodeWithTag(MapTestTags.DETAILS).performScrollTo().performClick()
    compose.waitForIdle()
    assertEquals(trip.id, details)
  }

  @Test
  fun imprecisePositionDoesNotAdvertiseNearbyTrips() {
    val fix = DeviceLocation(point.latitude, point.longitude, 2000f, 1000)
    state = TripMapUiState.Content(listOf(trip), trip.id)
    locationState = MapLocationUiState.Resolved(DeviceLocationResult.Available(fix))
    show()
    val context = ApplicationProvider.getApplicationContext<Context>()
    compose.onNodeWithText(context.getString(R.string.map_location_imprecise)).assertIsDisplayed()
    compose
        .onNodeWithText(context.getString(R.string.map_location_nearby_distance, 0))
        .assertDoesNotExist()
    compose
        .onNodeWithText(context.resources.getQuantityString(R.plurals.trip_map_count, 1, 1))
        .assertIsDisplayed()
  }

  @Test
  fun loadingKeepsTheUserCamera() {
    assertCameraSurvives(MapLocationUiState.Loading)
  }

  @Test
  fun expiredFixKeepsTheUserCamera() {
    assertCameraSurvives(MapLocationUiState.Idle)
  }

  private fun assertCameraSurvives(next: MapLocationUiState) {
    locationState =
        MapLocationUiState.Resolved(
            DeviceLocationResult.Available(
                DeviceLocation(point.latitude, point.longitude, 150f, 1000)
            )
        )
    show()
    val marker = compose.onNodeWithTag(MapTestTags.MARKER_PREFIX + trip.id)
    compose.onNodeWithTag(TripMapTestTags.SURFACE).performTouchInput {
      swipe(Offset(center.x, center.y + 90), Offset(center.x - 60, center.y + 90))
    }
    val before = marker.fetchSemanticsNode().boundsInRoot.center
    compose.runOnIdle { locationState = next }
    val after = marker.fetchSemanticsNode().boundsInRoot.center
    assertEquals(before.x, after.x, 1f)
    assertEquals(before.y, after.y, 1f)
  }

  @Test
  fun restoredCameraKeepsUserPanInsteadOfRecenteringTheSameFix() {
    val restoration = StateRestorationTester(compose)
    locationState =
        MapLocationUiState.Resolved(
            DeviceLocationResult.Available(
                DeviceLocation(point.latitude, point.longitude, 150f, 1000)
            )
        )
    show(restoration = restoration)
    repeat(2) {
      compose.onNodeWithTag(TripMapTestTags.SURFACE).performTouchInput {
        doubleClick(Offset(center.x - 80, center.y + 160))
      }
    }
    val dot = compose.onNodeWithTag(MapLocationTestTags.POSITION)
    val initial = dot.fetchSemanticsNode().boundsInRoot.center
    compose.onNodeWithTag(TripMapTestTags.SURFACE).performTouchInput {
      swipe(Offset(center.x, center.y + 90), Offset(center.x + 60, center.y + 90))
    }
    val before = dot.fetchSemanticsNode().boundsInRoot.center
    assertTrue(before.x > initial.x + 10)
    restoration.emulateSavedInstanceStateRestore()
    val after = dot.fetchSemanticsNode().boundsInRoot.center
    assertEquals(before.x, after.x, 1f)
    assertEquals(before.y, after.y, 1f)
  }
}
