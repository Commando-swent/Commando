package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.commando.app.R
import com.commando.app.model.CommandoPosition
import com.commando.app.ui.theme.CommandoTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** All tracking outcomes retain useful feedback without inventing a marker. */
@RunWith(RobolectricTestRunner::class)
class OrderTrackingScreenTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun trackingFeedbackAndMarkerFollowTheCurrentStateAndRetryRemainsReachable() {
    val fix = CommandoPosition(46.521, 6.566, 30.0, Instant.now())
    var state: OrderTrackingState by mutableStateOf(OrderTrackingState.Loading)
    var retries = 0
    compose.setContent {
      CommandoTheme {
        TripMapScreen(
            TripMapUiState.Content(emptyList()),
            { retries++ },
            {},
            {},
            {},
            {},
            tracking = state,
            mapSurface = { Box(it) },
        )
      }
    }
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val cases =
        listOf(
            OrderTrackingState.Loading to R.string.order_tracking_loading,
            OrderTrackingState.Unavailable to R.string.order_tracking_error,
            OrderTrackingState.Position(null) to R.string.order_tracking_unavailable,
            OrderTrackingState.Position(fix.copy(latitude = 0.0)) to
                R.string.order_tracking_off_map,
            OrderTrackingState.Position(fix.copy(capturedAt = fix.capturedAt.minusSeconds(40))) to
                R.string.position_status_last_known,
            OrderTrackingState.Position(fix) to R.string.position_status_live,
        )
    for ((next, message) in cases) {
      compose.runOnIdle { state = next }
      compose.onAllNodesWithText(context.getString(message)).onFirst().assertExists()
      compose.onNodeWithTag(OrderTrackingStatusTags.CARD).assertExists()
      val hasCampusFix = next is OrderTrackingState.Position && next.fix?.campusPosition() != null
      if (hasCampusFix) compose.onNodeWithTag(TripMapTestTags.LOCATE).performClick()
      else compose.onNodeWithTag(TripMapTestTags.LOCATE).assertDoesNotExist()
      if (hasCampusFix) compose.onNodeWithTag(OrderTrackingTestTags.MARKER).assertExists()
      else compose.onNodeWithTag(OrderTrackingTestTags.MARKER).assertDoesNotExist()
    }
    compose.onNodeWithTag(TripMapTestTags.REFRESH).performClick()
    compose.runOnIdle {
      assertEquals(1, retries)
      state = OrderTrackingState.Unavailable
    }
    compose.onNodeWithTag(TripMapTestTags.REFRESH).assertDoesNotExist()
    compose.onNodeWithTag(OrderTrackingStatusTags.RETRY).performClick()
    compose.runOnIdle { assertEquals(2, retries) }
  }
}
