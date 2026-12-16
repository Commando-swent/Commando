package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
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

  private fun show() {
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
            onOrderDetails = { selected = it },
            mapSurface = { Box(it) },
        )
      }
    }
  }

  private fun capture(name: String) {
    val image = compose.onRoot().captureToImage().asAndroidBitmap()
    val file = File("build/reports/live-map/$name.png")
    file.parentFile.mkdirs()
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
  fun selectionIsExposedForCommandoMarkersAndDevicePositionStaysPassive() {
    var selectedMarker = false
    compose.setContent {
      CommandoTheme {
        androidx.compose.foundation.layout.Row {
          MapPositionPuck(
              "Commando",
              style = MapPositionPuckStyle.COMMANDO,
              selected = true,
              onClick = { selectedMarker = true },
          )
          MapPositionPuck("Requester", style = MapPositionPuckStyle.DEVICE)
        }
      }
    }
    compose.onNodeWithContentDescription("Commando").assertIsSelected().performClick()
    compose.onNodeWithContentDescription("Requester").assertHasNoClickAction()
    compose.onRoot().captureToImage()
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
    marker.performClick()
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
    val pixels = marker.captureToImage().toPixelMap()
    assertTrue(
        (0 until pixels.height).any { y ->
          (0 until pixels.width).any { x ->
            pixels[x, y].toArgb() == com.commando.app.ui.theme.MapCommandoNeonGreen.toArgb()
          }
        }
    )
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
