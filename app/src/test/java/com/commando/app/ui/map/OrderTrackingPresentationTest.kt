package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import com.commando.app.R
import com.commando.app.model.CommandoPosition
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** Freshness and action eligibility use the original capture rather than listener delivery time. */
class OrderTrackingPresentationTest {
  private val now = Instant.parse("2026-11-13T10:00:00Z")
  private val fix = CommandoPosition(46.521, 6.566, 30.2, now.minusSeconds(15))

  @Test
  fun freshCampusFixShowsLiveStatusConservativeAccuracyAndRecenter() {
    val shown = orderTrackingPresentation(OrderTrackingState.Position(fix), now)
    assertEquals(R.string.position_status_live, shown.message)
    assertEquals(31, shown.accuracyMeters)
    assertTrue(shown.canRecenter)
    assertFalse(shown.canRetry)
  }

  @Test
  fun liveStatusStaysStableBeforeChangingToLastKnown() {
    val state = OrderTrackingState.Position(fix)
    assertEquals(
        R.string.position_status_live,
        orderTrackingPresentation(state, now.plusSeconds(1)).message,
    )
    assertEquals(
        R.string.position_status_live,
        orderTrackingPresentation(state, fix.capturedAt.plusSeconds(29)).message,
    )
    assertEquals(
        R.string.position_status_last_known,
        orderTrackingPresentation(state, fix.capturedAt.plusSeconds(30)).message,
    )
    assertEquals(
        R.string.position_status_last_known,
        orderTrackingPresentation(state, fix.capturedAt.plusSeconds(119)).message,
    )
  }

  @Test
  fun exactExpiryRemovesCoordinatesMetadataAndRecenter() {
    val shown =
        orderTrackingPresentation(OrderTrackingState.Position(fix), fix.capturedAt.plusSeconds(120))
    assertEquals(R.string.order_tracking_unavailable, shown.message)
    assertNull(shown.fix)
    assertNull(shown.accuracyMeters)
    assertFalse(shown.canRecenter)
    assertTrue(shown.canRetry)
  }

  @Test
  fun futureAndInvalidFixesNeverOfferRecenter() {
    for (invalid in
        listOf(fix.copy(capturedAt = now.plusSeconds(1)), fix.copy(accuracyMeters = Double.NaN))) {
      val shown = orderTrackingPresentation(OrderTrackingState.Position(invalid), now)
      assertNull(shown.fix)
      assertFalse(shown.canRecenter)
    }
  }

  @Test
  fun offCampusFixRetainsFreshnessWithoutOfferingRecenter() {
    val shown =
        orderTrackingPresentation(OrderTrackingState.Position(fix.copy(latitude = 0.0)), now)
    assertEquals(R.string.order_tracking_off_map, shown.message)
    assertNotNull(shown.fix)
    assertFalse(shown.canRecenter)
  }

  @Test
  fun loadingAndFailureRemainDistinctFromAbsentSharing() {
    val loading = orderTrackingPresentation(OrderTrackingState.Loading, now)
    assertTrue(loading.loading)
    assertFalse(loading.canRetry)
    val failed = orderTrackingPresentation(OrderTrackingState.Unavailable, now)
    assertEquals(R.string.order_tracking_error, failed.message)
    assertTrue(failed.canRetry)
    val absent = orderTrackingPresentation(OrderTrackingState.Position(null), now)
    assertEquals(R.string.order_tracking_unavailable, absent.message)
    assertTrue(absent.canRetry)
  }
}
