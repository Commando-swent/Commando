package com.commando.app.ui.trips

// AI assistance: Claude Code.
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
class TimeWheelPickerTest {

  @get:Rule val composeTestRule = createComposeRule()

  private var time by mutableStateOf(LocalTime.of(17, 30))
  private lateinit var view: View

  @Test
  fun twentyFourHours_showsHourAndMinuteWheelsOnly() {
    setContent(is24Hour = true)

    wheel(CreateTripScreenTestTags.HOUR_WHEEL).assertState("Hour", "17")
    wheel(CreateTripScreenTestTags.MINUTE_WHEEL).assertState("Minute", "30")
    wheel(CreateTripScreenTestTags.PERIOD_WHEEL).assertDoesNotExist()
  }

  @Test
  fun adjustingTheHourWheel_keepsTheMinute() {
    setContent(is24Hour = true)

    wheel(CreateTripScreenTestTags.HOUR_WHEEL).setProgress(8f)

    composeTestRule.runOnIdle { assertEquals(LocalTime.of(8, 30), time) }
    wheel(CreateTripScreenTestTags.HOUR_WHEEL).assertState("Hour", "08")
  }

  @Test
  fun swipingTheMinuteWheelUp_movesToALaterMinute() {
    setContent(is24Hour = true)

    wheel(CreateTripScreenTestTags.MINUTE_WHEEL).performTouchInput { swipeUp() }

    composeTestRule.runOnIdle {
      assertEquals(17, time.hour)
      assertTrue("minute ${time.minute}", time.minute > 30)
    }
  }

  @Test
  fun twelveHours_splitsTheHourBetweenTheHourAndPeriodWheels() {
    setContent(is24Hour = false)
    wheel(CreateTripScreenTestTags.HOUR_WHEEL).assertState("Hour", "5")
    wheel(CreateTripScreenTestTags.PERIOD_WHEEL).assertState("AM or PM", "PM")

    wheel(CreateTripScreenTestTags.PERIOD_WHEEL).setProgress(0f)
    composeTestRule.runOnIdle { assertEquals(LocalTime.of(5, 30), time) }
    wheel(CreateTripScreenTestTags.HOUR_WHEEL).setProgress(0f)

    composeTestRule.runOnIdle { assertEquals(LocalTime.of(0, 30), time) }
    wheel(CreateTripScreenTestTags.HOUR_WHEEL).assertState("Hour", "12")
  }

  // Native graphics, so Compose can tell which nodes are on screen.
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Test
  fun talkBackIncrementAndDecrement_switchThePeriod() {
    setContent(is24Hour = false)

    wheel(CreateTripScreenTestTags.PERIOD_WHEEL)
        .performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    composeTestRule.runOnIdle { assertEquals(LocalTime.of(5, 30), time) }
    wheel(CreateTripScreenTestTags.PERIOD_WHEEL).assertState("AM or PM", "AM")

    wheel(CreateTripScreenTestTags.PERIOD_WHEEL)
        .performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    composeTestRule.runOnIdle { assertEquals(LocalTime.of(17, 30), time) }
    wheel(CreateTripScreenTestTags.PERIOD_WHEEL).assertState("AM or PM", "PM")
  }

  // Native graphics, so Compose can tell which nodes are on screen.
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Test
  fun talkBackIncrementAndDecrement_moveTheHourByOne() {
    setContent(is24Hour = true)

    wheel(CreateTripScreenTestTags.HOUR_WHEEL)
        .performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    composeTestRule.runOnIdle { assertEquals(LocalTime.of(18, 30), time) }

    wheel(CreateTripScreenTestTags.HOUR_WHEEL)
        .performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    composeTestRule.runOnIdle { assertEquals(LocalTime.of(17, 30), time) }
  }

  @Test
  fun hourAndMinuteMovingTogether_keepBothParts() {
    setContent(is24Hour = true)
    composeTestRule.mainClock.autoAdvance = false

    wheel(CreateTripScreenTestTags.HOUR_WHEEL).setProgress(18f)
    wheel(CreateTripScreenTestTags.MINUTE_WHEEL).setProgress(35f)
    composeTestRule.mainClock.autoAdvance = true

    composeTestRule.runOnIdle { assertEquals(LocalTime.of(18, 35), time) }
    wheel(CreateTripScreenTestTags.HOUR_WHEEL).assertState("Hour", "18")
    wheel(CreateTripScreenTestTags.MINUTE_WHEEL).assertState("Minute", "35")
  }

  @Test
  fun targetRow_movesAtLeastOneRowTowardTheTarget() {
    assertEquals(1, targetRow(selected = 0, target = 0.05f))
    assertEquals(0, targetRow(selected = 1, target = 0.95f))
    assertEquals(8, targetRow(selected = 17, target = 8f))
    assertEquals(3, targetRow(selected = 3, target = 3f))
  }

  @Test
  fun dialogWithSeconds_returnsTheTimeInWholeMinutes() {
    var picked: LocalTime? = null
    composeTestRule.setContent {
      TripTimePickerDialog(
          LocalTime.of(17, 30, 40, 500),
          onDismiss = {},
          onTimePicked = { picked = it },
      )
    }

    composeTestRule.onNodeWithText("OK").performClick()

    composeTestRule.runOnIdle { assertEquals(LocalTime.of(17, 30), picked) }
  }

  private fun setContent(is24Hour: Boolean) {
    // Compose only builds accessibility nodes while an accessibility service is running.
    Shadows.shadowOf(
            ApplicationProvider.getApplicationContext<Context>()
                .getSystemService(AccessibilityManager::class.java)
        )
        .apply {
          setEnabled(true)
          setTouchExplorationEnabled(true)
          setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        }
    composeTestRule.setContent {
      view = LocalView.current
      TimeWheelPicker(time, is24Hour, { update -> time = update(time) })
    }
  }

  /** Sends [action] through Android's accessibility node provider, as TalkBack does. */
  private fun SemanticsNodeInteraction.performAccessibilityAction(action: Int) {
    val id = fetchSemanticsNode().id
    composeTestRule.runOnIdle {
      assertTrue(view.accessibilityNodeProvider.performAction(id, action, null))
    }
  }

  private fun wheel(tag: String) = composeTestRule.onNodeWithTag(tag)

  private fun SemanticsNodeInteraction.setProgress(value: Float) =
      performSemanticsAction(SemanticsActions.SetProgress) { it(value) }

  private fun SemanticsNodeInteraction.assertState(name: String, value: String) =
      assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(name)))
          .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value))
}
