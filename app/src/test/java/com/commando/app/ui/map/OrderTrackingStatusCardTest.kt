package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.commando.app.R
import com.commando.app.model.CommandoPosition
import com.commando.app.ui.theme.CommandoTheme
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Contextual actions, live metadata updates and compact/large-text scrolling. */
@RunWith(RobolectricTestRunner::class)
class OrderTrackingStatusCardTest {
  @get:Rule val compose = createComposeRule()
  private val now = Instant.parse("2026-11-13T10:00:00Z")
  private val fix = CommandoPosition(46.521, 6.566, 30.0, now.minusSeconds(15))
  private val context
    get() = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun displayedPositionBecomesLastKnownThenExpiresWithTheComposeClock() {
    compose.mainClock.autoAdvance = false
    val start = compose.mainClock.currentTime
    val clock =
        object : Clock() {
          override fun getZone(): ZoneId = ZoneOffset.UTC

          override fun withZone(zone: ZoneId): Clock = this

          override fun instant(): Instant = now.plusMillis(compose.mainClock.currentTime - start)
        }
    val state = OrderTrackingState.Position(fix)
    compose.setContent {
      val time by positionStatusTime(fix, clock)
      CommandoTheme { OrderTrackingStatusCard(orderTrackingPresentation(state, time), {}, {}) }
    }

    val status = compose.onNodeWithTag(OrderTrackingStatusTags.POSITION_STATUS)
    status.assertTextEquals(context.getString(R.string.position_status_live))
    compose.mainClock.advanceTimeBy(15_100)
    status.assertTextEquals(context.getString(R.string.position_status_last_known))
    compose.mainClock.advanceTimeBy(CommandoPosition.MAX_AGE.toMillis())
    status.assertTextEquals(context.getString(R.string.order_tracking_unavailable))
  }

  @Test
  fun liveCardShowsStatusAndAccuracyAndInvokesOnlyRecenter() {
    var centers = 0
    var retries = 0
    compose.setContent {
      CommandoTheme {
        OrderTrackingStatusCard(
            orderTrackingPresentation(OrderTrackingState.Position(fix), now),
            { centers++ },
            { retries++ },
        )
      }
    }
    compose
        .onNodeWithTag(OrderTrackingStatusTags.POSITION_STATUS)
        .assertTextEquals(context.getString(R.string.position_status_live))
    compose.onNodeWithText(context.getString(R.string.order_tracking_accuracy, 30)).assertExists()
    compose.onNodeWithTag(OrderTrackingStatusTags.RETRY).assertDoesNotExist()
    compose
        .onNodeWithTag(TripMapTestTags.LOCATE)
        .assertContentDescriptionEquals(context.getString(R.string.order_tracking_recenter))
        .assertHeightIsEqualTo(48.dp)
        .performClick()
    compose.runOnIdle {
      assertEquals(1, centers)
      assertEquals(0, retries)
    }
  }

  @Test
  fun lostPositionClearsMetadataAndRetryInvokesOnlyRefresh() {
    var state: OrderTrackingState by mutableStateOf(OrderTrackingState.Position(fix))
    var retries = 0
    compose.setContent {
      CommandoTheme {
        OrderTrackingStatusCard(
            orderTrackingPresentation(state, now),
            { error("Unexpected recenter") },
            { retries++ },
        )
      }
    }
    compose.runOnIdle { state = OrderTrackingState.Unavailable }
    compose.onNodeWithText(context.getString(R.string.position_status_live)).assertDoesNotExist()
    compose.onNodeWithTag(TripMapTestTags.LOCATE).assertDoesNotExist()
    compose.onNodeWithTag(OrderTrackingStatusTags.RETRY).performClick()
    compose.runOnIdle { assertEquals(1, retries) }
  }

  @Test
  fun loadingNeverExposesAnActionOrOldCoordinates() {
    compose.setContent {
      CommandoTheme {
        OrderTrackingStatusCard(orderTrackingPresentation(OrderTrackingState.Loading, now), {}, {})
      }
    }
    compose.onNodeWithText(context.getString(R.string.position_status_live)).assertDoesNotExist()
    compose.onNodeWithTag(OrderTrackingStatusTags.RETRY).assertDoesNotExist()
    compose.onNodeWithTag(TripMapTestTags.LOCATE).assertDoesNotExist()
  }

  @Test
  fun largeTextOnACompactCardKeepsRecenterReachableByScrolling() {
    var centers = 0
    compose.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
        CommandoTheme {
          OrderTrackingStatusCard(
              orderTrackingPresentation(OrderTrackingState.Position(fix), now),
              { centers++ },
              {},
              Modifier.width(280.dp).heightIn(max = 180.dp),
          )
        }
      }
    }
    compose
        .onNodeWithTag(TripMapTestTags.LOCATE)
        .performScrollTo()
        .assertIsDisplayed()
        .performClick()
    compose.runOnIdle { assertEquals(1, centers) }
  }
}
