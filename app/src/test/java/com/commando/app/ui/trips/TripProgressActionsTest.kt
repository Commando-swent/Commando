package com.commando.app.ui.trips

// AI assistance: OpenAI Codex.
import androidx.compose.runtime.mutableStateOf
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
    next.assertIsNotEnabled()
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
    delay.assertDoesNotExist()
    state.value = initial.copy(step = CommandoTripStep.DONE)
    next.assertDoesNotExist()
    delay.assertDoesNotExist()
    assertEquals(2, advances)
    assertEquals(1, delays)
  }
}
