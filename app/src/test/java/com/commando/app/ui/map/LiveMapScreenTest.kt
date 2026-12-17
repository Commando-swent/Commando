package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.commando.app.R
import com.commando.app.model.*
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.discoveryTrip
import java.io.File
import java.time.Instant
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real campus projection and grouped, exact-ID actions without backend or location permission. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp-mdpi")
class LiveMapScreenTest {
  @get:Rule val compose = createComposeRule()
  private val now = Instant.now()
  private val trip =
      discoveryTrip(
          "trip % 雪",
          TripLocations.stores.first(),
          CAMPUS_DISCOVERY_CENTER,
          now.plusSeconds(3600),
          "alice",
          now,
      )
  private val fix = CommandoPosition(46.523, 6.566, 20.0, now)

  private fun order(id: String) =
      Order(
          id,
          trip.id,
          "viewer",
          listOf(OrderItem("milk", "Milk", 200, 1)),
          0,
          OrderStatus.PENDING,
          now,
      )

  private var state: LiveMapState by mutableStateOf(LiveMapState.Loading)
  private var selected: String? = null
  private var retries = 0

  private fun show(useRelief: Boolean = false, mainMap: Boolean = false) {
    compose.setContent {
      CommandoTheme {
        TripMapScreen(
            TripMapUiState.Content(emptyList()),
            { retries++ },
            {},
            {},
            { selected = it },
            {},
            liveState = state,
            onMapModeChange = if (mainMap) ({}) else null,
            onOrderDetails = { selected = it },
            mapSurface = if (useRelief) null else ({ Box(it) }),
        )
      }
    }
  }

  private fun capture(name: String) {
    val image = compose.onRoot().captureToImage().asAndroidBitmap()
    val file = File("build/reports/live-map/$name.png")
    file.parentFile?.mkdirs()
    file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  @Test
  fun unconfirmedErrorsEmptyAndInvalidFiltersRemainDistinctAndRetryable() {
    show()
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    compose.onNodeWithText(context.getString(R.string.live_map_loading)).assertExists()
    compose.onAllNodesWithText(context.getString(R.string.live_map_discovery)).assertCountEquals(0)
    capture("loading")
    compose.runOnIdle { state = LiveMapState.Unavailable }
    capture("error")
    compose.onNodeWithTag(LiveMapTags.RETRY).performClick()
    compose.runOnIdle {
      assertEquals(1, retries)
      state = LiveMapState.Content(LiveMapMode.DISCOVERY, emptyList())
    }
    compose.onNodeWithText(context.getString(R.string.live_map_empty)).assertExists()
    capture("empty")
    compose.runOnIdle {
      state =
          LiveMapState.Content(LiveMapMode.DISCOVERY, emptyList(), CriteriaProblem.INVALID_RANGE)
    }
    compose.onNodeWithText(context.getString(R.string.live_map_filters)).assertExists()
    compose.onNodeWithText(context.getString(R.string.live_map_empty)).assertDoesNotExist()
  }

  @Test
  fun mainMapDismissesStaleDiscoveryAndExplainsUnavailableLocation() {
    val person = LiveCommando("alice", listOf(trip), position = fix)
    state = LiveMapState.Content(LiveMapMode.DISCOVERY, listOf(person))
    show(mainMap = true)
    compose.onNodeWithTag(LiveMapTags.MARKER + person.ownerId).performClick()
    compose.onNodeWithTag(LiveMapTags.TRIP_DIALOG).assertIsDisplayed()

    compose.runOnIdle { state = LiveMapState.Content(LiveMapMode.DISCOVERY, emptyList()) }
    compose.onNodeWithTag(LiveMapTags.TRIP_DIALOG).assertDoesNotExist()
    compose.runOnIdle { state = LiveMapState.Content(LiveMapMode.DISCOVERY, listOf(person)) }
    compose.onNodeWithTag(LiveMapTags.TRIP_DIALOG).assertDoesNotExist()
    compose.onNodeWithTag(TripMapTestTags.LOCATE).performClick()
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    compose
        .onNodeWithText(context.getString(R.string.trip_map_location_unavailable))
        .assertIsDisplayed()
  }

  @Test
  fun selectionIsExposedForCommandoMarkersAndDevicePositionStaysPassive() {
    var selectedMarker = false
    compose.setContent {
      CommandoTheme {
        androidx.compose.foundation.layout.Row {
          MapPositionPuck("Requester", style = MapPositionPuckStyle.DEVICE)

          MapPositionPuck(
              "Commando",
              style = MapPositionPuckStyle.COMMANDO,
              selected = true,
              onClick = { selectedMarker = true },
          )
          MapPositionPuck("Handoff", style = MapPositionPuckStyle.HANDOFF)
        }
      }
    }
    compose.onNodeWithContentDescription("Commando").assertIsSelected().performClick()
    compose.onNodeWithContentDescription("Requester").assertHasNoClickAction()
    compose.onNodeWithContentDescription("Handoff").assertHasNoClickAction()
    capture("markers")
    compose.runOnIdle { assertTrue(selectedMarker) }
  }

  @Test
  fun discoverySummaryDoesNotExposeTrackingActionsForASingleSelectedCommando() {
    val commando = LiveCommando("alice", listOf(trip), listOf(order("private")), fix)
    compose.setContent {
      CommandoTheme {
        LiveMapSummary(
            state = LiveMapState.Content(LiveMapMode.DISCOVERY, listOf(commando)),
            selectedOwner = commando.ownerId,
            onClearSelection = {},
            onOrderDetails = { error("Unexpected private order") },
            onRetry = {},
        )
      }
    }
    compose.onNodeWithTag(LiveMapTags.GROUP + commando.ownerId).assertExists()
    compose.onNodeWithTag(LiveMapTags.ALL).assertDoesNotExist()
    compose.onNodeWithTag(LiveMapTags.ORDER + "private").assertDoesNotExist()
    compose.onNodeWithTag(LiveMapTags.POSITION_STATUS + commando.ownerId).assertDoesNotExist()
  }

  @Test
  fun trackingShowsLastKnownFixAndKeepsOrdersWithIncompleteTripDataReachable() {
    val pickupOnly = order("pickup-only").copy(items = emptyList())
    val itemOnly = order("item-only").copy(tripId = "missing")
    val detailsOnly = pickupOnly.copy(id = "details-only", tripId = "missing")
    state =
        LiveMapState.Content(
            LiveMapMode.TRACKING,
            listOf(
                LiveCommando(
                    "alice",
                    listOf(trip),
                    listOf(pickupOnly, itemOnly, detailsOnly),
                    fix.copy(capturedAt = now.minusSeconds(45)),
                )
            ),
        )
    show()
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    compose
        .onNodeWithTag(LiveMapTags.POSITION_STATUS + "alice")
        .assertTextEquals(context.getString(R.string.position_status_last_known))
    compose
        .onNodeWithTag(LiveMapTags.ORDER + pickupOnly.id)
        .assertTextContains(trip.store.name, substring = true)
    compose
        .onNodeWithTag(LiveMapTags.ORDER + itemOnly.id)
        .assertTextContains("Milk", substring = true)
    compose.onNodeWithTag(LiveMapTags.ORDER + detailsOnly.id).performScrollTo().performClick()
    compose.runOnIdle { assertEquals(detailsOnly.id, selected) }

    compose.runOnIdle { state = LiveMapState.Content(LiveMapMode.TRACKING, emptyList()) }
    compose.onNodeWithText(context.getString(R.string.live_map_tracking_empty)).assertExists()
  }

  @Test
  fun markersSelectACommandoWhileEveryOrderSurvivesMissingAndOffMapFixes() {
    val first = LiveCommando("alice", listOf(trip), listOf(order("one % 雪"), order("two?#")), fix)
    val second =
        LiveCommando(
            "bob",
            listOf(trip.copy(ownerId = "bob")),
            listOf(order("three")),
            fix.copy(latitude = 0.0),
        )
    state = LiveMapState.Content(LiveMapMode.TRACKING, listOf(first, second))
    show()
    capture("tracking")
    compose.onNodeWithTag(LiveMapTags.MARKER + "alice").performClick()
    compose.onNodeWithTag(LiveMapTags.MARKER + "bob").assertDoesNotExist()
    compose.onNodeWithTag(LiveMapTags.ORDER + "two?#").performScrollTo().performClick()
    compose.runOnIdle { assertEquals("two?#", selected) }
    compose.onNodeWithTag(LiveMapTags.ALL).performScrollTo().performClick()
    compose.onNodeWithTag(LiveMapTags.ORDER + "three").performScrollTo().performClick()
    compose.runOnIdle {
      assertEquals("three", selected)
      state = LiveMapState.Content(LiveMapMode.TRACKING, listOf(first.copy(position = null)))
    }
    capture("missing-position")
    compose.onNodeWithTag(LiveMapTags.MARKER + "alice").assertDoesNotExist()
    compose.onNodeWithTag(LiveMapTags.ORDER + "one % 雪").performScrollTo().performClick()
    compose.runOnIdle { assertEquals("one % 雪", selected) }
  }

  @Test
  fun discoveryHandoffMarkerOpensThePublicTripWithoutALiveFix() {
    val secondTrip =
        trip.copy(
            id = "other",
            ownerId = "bob",
            handoffLocation = CAMPUS_DISCOVERY_CENTER.copy(latitude = 46.524),
        )
    state =
        LiveMapState.Content(
            LiveMapMode.DISCOVERY,
            listOf(LiveCommando("alice", listOf(trip)), LiveCommando("bob", listOf(secondTrip))),
        )
    show()
    compose.onNodeWithTag(LiveMapTags.SUMMARY).assertDoesNotExist()
    compose.onNodeWithTag(LiveMapTags.TRIP_DIALOG).assertDoesNotExist()
    compose.onNodeWithTag(LiveMapTags.MARKER + "alice").assertDoesNotExist()
    val marker = compose.onNodeWithTag(LiveMapTags.HANDOFF + "alice")
    marker.assertTextContains("Handoff point").performClick()
    compose.onNodeWithTag(LiveMapTags.TRIP_DIALOG).assertIsDisplayed()
    compose.onNodeWithTag(LiveMapTags.TRIP + secondTrip.id).assertDoesNotExist()
    compose.onNodeWithTag(LiveMapTags.CLOSE_TRIP_DIALOG).performClick()
    compose.onNodeWithTag(LiveMapTags.TRIP_DIALOG).assertDoesNotExist()
    marker.performClick()
    compose.onNodeWithTag(LiveMapTags.TRIP + trip.id).performScrollTo().performClick()
    compose.runOnIdle { assertEquals(trip.id, selected) }
  }

  @Test
  fun sharedHandoffMarkerKeepsBothCommandosTripsReachable() {
    val other = trip.copy(id = "other", ownerId = "bob")
    state =
        LiveMapState.Content(
            LiveMapMode.DISCOVERY,
            listOf(LiveCommando("alice", listOf(trip)), LiveCommando("bob", listOf(other))),
        )
    show()
    compose.onNodeWithTag(LiveMapTags.HANDOFF + "alice").performClick()
    compose.onNodeWithTag(LiveMapTags.TRIP + trip.id).assertIsDisplayed()
    compose.onNodeWithTag(LiveMapTags.TRIP + other.id).performScrollTo().performClick()
    compose.runOnIdle { assertEquals(other.id, selected) }
  }

  @Test
  fun mainMapGlidesBetweenFixesAndClearsTheMarkerWhenSharingIsLost() {
    val person = LiveCommando("alice", listOf(trip), position = fix)
    state = LiveMapState.Content(LiveMapMode.DISCOVERY, listOf(person))
    show()
    val marker = compose.onNodeWithTag(LiveMapTags.MARKER + "alice")
    fun markerX() = marker.fetchSemanticsNode().boundsInRoot.center.x
    val initialX = markerX()
    compose.mainClock.autoAdvance = false
    compose.runOnIdle {
      state =
          LiveMapState.Content(
              LiveMapMode.DISCOVERY,
              listOf(
                  person.copy(
                      position = fix.copy(longitude = 6.569),
                  )
              ),
          )
      Snapshot.sendApplyNotifications()
    }
    compose.mainClock.advanceTimeByFrame()
    compose.waitForIdle()
    repeat(8) {
      compose.mainClock.advanceTimeByFrame()
      compose.waitForIdle()
    }
    val midwayX = markerX()
    compose.mainClock.advanceTimeBy(700)
    val targetX = markerX()
    assertTrue("Expected glide from $initialX through $midwayX to $targetX", midwayX > initialX)
    assertTrue("Expected glide from $initialX through $midwayX to $targetX", midwayX < targetX)
    assertEquals(initialX + 412f * (0.003f / 0.014f), targetX, 2f)

    compose.runOnIdle {
      state = LiveMapState.Content(LiveMapMode.DISCOVERY, listOf(person.copy(position = null)))
      Snapshot.sendApplyNotifications()
    }
    compose.mainClock.advanceTimeByFrame()
    marker.assertDoesNotExist()
  }

  @Test
  fun productionCampusMapPansWithOneFingerAndCanZoomFromTheControls() {
    val person = LiveCommando("alice", listOf(trip), position = fix)
    state = LiveMapState.Content(LiveMapMode.DISCOVERY, listOf(person))
    show(useRelief = true)
    val marker = compose.onNodeWithTag(LiveMapTags.MARKER + "alice")
    val surface = compose.onNodeWithTag(TripMapTestTags.SURFACE)
    val original = marker.fetchSemanticsNode().boundsInRoot.center
    surface.performTouchInput {
      swipe(Offset(width * .25f, height * .46f), Offset(width * .4f, height * .46f))
    }
    val panned = marker.fetchSemanticsNode().boundsInRoot.center
    assertTrue(panned.x > original.x + 20f)
    compose.onNodeWithTag(TripMapTestTags.ZOOM_IN).performClick()
    val zoomed = marker.fetchSemanticsNode().boundsInRoot.center
    assertTrue(zoomed.y < panned.y)
    compose.onNodeWithTag(TripMapTestTags.ZOOM_OUT).performClick()
    val zoomedBack = marker.fetchSemanticsNode().boundsInRoot.center
    assertEquals(panned.x, zoomedBack.x, 2f)
    assertEquals(panned.y, zoomedBack.y, 2f)
    surface.performTouchInput { doubleClick(Offset(width * .3f, height * .5f)) }
    assertTrue(marker.fetchSemanticsNode().boundsInRoot.center.y < zoomedBack.y)
  }

  @Test
  @Config(qualifiers = "fr-rCH-w412dp-h917dp-mdpi")
  fun campusOpensInPlanViewAndCanSwitchToRelief() {
    val person =
        LiveCommando("alice", listOf(trip), position = fix.copy(capturedAt = now.minusSeconds(18)))
    state =
        LiveMapState.Content(LiveMapMode.TRACKING, listOf(person.copy(orders = listOf(order("A")))))
    show(useRelief = true)
    val toggle = compose.onNodeWithTag(TripMapTestTags.RELIEF)
    val marker = compose.onNodeWithTag(LiveMapTags.MARKER + "alice")
    toggle.assertIsOff()
    val planY = marker.fetchSemanticsNode().boundsInRoot.center.y
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    compose
        .onNodeWithTag(LiveMapTags.POSITION_STATUS + "alice")
        .assertTextEquals(context.getString(R.string.position_status_live))
    compose.onNodeWithTag(LiveMapTags.ORDER + "A").assertTextContains(trip.store.name)
    compose.onNodeWithTag(LiveMapTags.ORDER + "A").assertTextContains("Milk", substring = true)
    capture("campus-overview")
    toggle.performClick().assertIsOn()
    assertTrue(kotlin.math.abs(marker.fetchSemanticsNode().boundsInRoot.center.y - planY) > 1f)
    capture("campus-relief")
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
    val defaultTilt = context.getString(R.string.trip_map_tilt_degrees, 35)
    compose
        .onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription) and
                SemanticsMatcher("tilt changed") {
                  val description = it.config[SemanticsProperties.StateDescription]
                  description.startsWith(defaultTilt.substringBefore("35")) &&
                      description != defaultTilt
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
    toggle.performClick().assertIsOff()
    compose.onNodeWithTag(TripMapTestTags.ZOOM_IN).performClick()
    capture("campus-streets")
    compose.onNodeWithTag(TripMapTestTags.ZOOM_IN).performClick()
    capture("campus-buildings")
  }

  @Test
  @Config(qualifiers = "en-rUS-w917dp-h412dp-mdpi")
  fun discoveryTripLinksAndSummariesRemainReachableInLandscapeAndAfterModeChanges() {
    state =
        LiveMapState.Content(
            LiveMapMode.DISCOVERY,
            listOf(LiveCommando("alice", listOf(trip), position = fix)),
        )
    show()
    capture("discovery-landscape")
    compose.onNodeWithTag(LiveMapTags.MARKER + "alice").performClick()
    compose.onNodeWithTag(LiveMapTags.TRIP_DIALOG).assertIsDisplayed()
    compose.onNodeWithTag(LiveMapTags.TRIP + trip.id).performScrollTo().performClick()
    compose.runOnIdle {
      assertEquals(trip.id, selected)
      state = LiveMapState.Loading
    }
    compose.onNodeWithTag(LiveMapTags.TRIP + trip.id).assertDoesNotExist()
    compose.onNodeWithTag(LiveMapTags.MARKER + "alice").assertDoesNotExist()
  }
}
