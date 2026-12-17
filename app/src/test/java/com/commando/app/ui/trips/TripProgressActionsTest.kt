package com.commando.app.ui.trips

// AI assistance: OpenAI Codex.
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.commando.app.ui.theme.CommandoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TripProgressActionsTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun tripDetailsOffersOnlyActionsForTheCurrentStep() {
    val initial = OwnerTripProgressState(CommandoTripStep.OPEN, online = true)
    val state = mutableStateOf(initial)
    var advances = 0
    var delays = 0
    val next = compose.onNodeWithTag(CommandoTripTestTags.NEXT_ACTION)
    val delay = compose.onNodeWithTag(CommandoTripTestTags.REPORT_DELAY)
    compose.setContent {
      CommandoTheme { OwnerTripProgressActions(state.value, { advances++ }, { delays++ }, {}) }
    }
    state.value = initial.copy(hasPending = true)
    next.assertIsEnabled()
    delay.assertDoesNotExist()
    state.value = initial.copy(step = CommandoTripStep.SHOPPING)
    next.assertIsEnabled().performClick()
    delay.assertIsEnabled().performClick()
    state.value = initial.copy(step = CommandoTripStep.ON_THE_WAY, busy = true)
    next.assertIsNotEnabled()
    delay.assertIsNotEnabled()
    state.value = initial.copy(step = CommandoTripStep.ARRIVED, hasPending = true)
    next.assertIsNotEnabled()
    state.value = initial.copy(step = CommandoTripStep.ARRIVED, canComplete = true)
    next.assertIsEnabled().performClick()
    compose.onNodeWithTag(TripOwnerTestTags.DISMISS).performClick()
    assertEquals(1, advances)
    next.performClick()
    compose.onNodeWithTag(TripOwnerTestTags.CONFIRM).performClick()
    delay.assertDoesNotExist()
    state.value = initial.copy(step = CommandoTripStep.DONE)
    next.assertDoesNotExist()
    delay.assertDoesNotExist()
    assertEquals(2, advances)
    assertEquals(1, delays)
  }

  @Test
  fun detailsReportHandoverCountsAndGuardOfflineActions() {
    val arriving =
        OwnerTripProgressState(
            CommandoTripStep.ARRIVED,
            orderCount = 3,
            deliveredCount = 1,
            online = true,
        )
    val state = mutableStateOf(arriving)
    compose.setContent { CommandoTheme { OwnerTripProgressActions(state.value, {}, {}, {}) } }
    val next = compose.onNodeWithTag(CommandoTripTestTags.NEXT_ACTION)
    val delay = compose.onNodeWithTag(CommandoTripTestTags.REPORT_DELAY)
    next.assertIsNotEnabled()
    compose.onNodeWithText("1 order handed over out of 3", substring = true).assertExists()
    compose.onNodeWithTag(CommandoTripTestTags.STEPPER).assertIsDisplayed()
    state.value = arriving.copy(step = CommandoTripStep.SHOPPING, delayed = true)
    compose.onNodeWithText("Delayed").assertExists()
    delay.assertDoesNotExist()
    state.value = arriving.copy(step = CommandoTripStep.SHOPPING, online = false)
    next.assertIsNotEnabled()
    delay.assertIsNotEnabled()
    state.value = arriving.copy(step = CommandoTripStep.OPEN)
    compose.onNodeWithTag(CommandoTripTestTags.STATUS_CHIP).assertIsDisplayed()
    state.value = arriving.copy(step = CommandoTripStep.DONE)
    next.assertDoesNotExist()
    compose.onNodeWithTag(CommandoTripTestTags.STATUS_CHIP).assertIsDisplayed()
  }

  @Test
  fun confirmedActionAndRetryFeedbackStaySeparate() {
    val ongoing = OwnerTripProgressState(CommandoTripStep.ON_THE_WAY, online = true)
    val state = mutableStateOf(ongoing)
    var retries = 0
    compose.setContent {
      CommandoTheme { OwnerTripProgressActions(state.value, {}, {}, { retries++ }) }
    }
    val action = compose.onNodeWithTag(CommandoTripTestTags.NEXT_ACTION)
    val retry = compose.onNodeWithTag(CommandoTripTestTags.RETRY)
    action.assertIsEnabled()
    compose.runOnIdle { state.value = ongoing.copy(failed = true) }
    action.assertIsNotEnabled()
    retry.performClick()
    assertEquals(1, retries)
    compose.runOnIdle { state.value = ongoing.copy(updateFailed = true) }
    retry.assertDoesNotExist()
    action.assertIsEnabled()
    compose.runOnIdle {
      state.value = ongoing.copy(step = CommandoTripStep.ARRIVED, delayed = true)
    }
    compose.onNodeWithText("Delayed").assertDoesNotExist()
    compose.onNodeWithTag(CommandoTripTestTags.STATUS_CHIP).assertExists()
  }

  @Test
  fun compactStepperKeepsItsStageDescriptionWithoutVisibleLabels() {
    compose.setContent {
      CommandoTheme {
        TripProgressStepper(CommandoTripStep.SHOPPING, Modifier, showLabels = false)
        TripStatusChip(
            CommandoTripStep.SHOPPING,
            delayed = false,
            modifier = Modifier.testTag("shopping_chip"),
        )
      }
    }
    compose.onNodeWithTag(CommandoTripTestTags.STEPPER).assertIsDisplayed()
    compose.onNodeWithTag("shopping_chip").assertIsDisplayed()
    compose.onNodeWithText("On the way").assertDoesNotExist()
  }
}
