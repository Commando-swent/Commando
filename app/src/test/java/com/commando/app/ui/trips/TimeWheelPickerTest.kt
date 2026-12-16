package com.commando.app.ui.trips

// AI assistance: Claude Code.
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimeWheelPickerTest {

  @get:Rule val composeTestRule = createComposeRule()

  private var time by mutableStateOf(LocalTime.of(17, 30))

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

  private fun setContent(is24Hour: Boolean) {
    composeTestRule.setContent {
      TimeWheelPicker(time, is24Hour, { update -> time = update(time) })
    }
  }

  private fun wheel(tag: String) = composeTestRule.onNodeWithTag(tag)

  private fun SemanticsNodeInteraction.setProgress(value: Float) =
      performSemanticsAction(SemanticsActions.SetProgress) { it(value) }

  private fun SemanticsNodeInteraction.assertState(name: String, value: String) =
      assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(name)))
          .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value))
}
