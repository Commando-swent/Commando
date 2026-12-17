package com.commando.app.ui.trips

// AI assistance: OpenAI Codex.
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.commando.app.ui.home.*
import com.commando.app.ui.home.HomeTestTags
import com.commando.app.ui.map.*
import com.commando.app.ui.orders.NegotiationFixture
import com.commando.app.ui.theme.CommandoTheme
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp")
class OwnerProgressUiTest {
  @get:Rule val compose = createComposeRule()
  private val state =
      mutableStateOf(OwnerTripProgressState(CommandoTripStep.SHOPPING, online = true))
  private val tags = CommandoTripTestTags

  private fun tag(name: String) = compose.onNodeWithTag(name)

  @Test
  fun homeRespectsConnectivityAndSettlement() {
    compose.setContent {
      CommandoTheme {
        HomeCurrentTrip(
            HomeTripUiState.Content(NegotiationFixture.trip),
            {},
            {},
            Modifier,
            state.value,
        )
      }
    }
    tag(tags.STATUS_CHIP).assertIsDisplayed()
    tag(tags.STEPPER).assertIsDisplayed()
    tag(tags.NEXT_ACTION).assertDoesNotExist()
    tag(tags.REPORT_DELAY).assertDoesNotExist()
    tag(HomeTestTags.MANAGE_TRIP).assertIsEnabled()
  }

  @Test
  fun delayAndErrorsKeepActionsConsistent() {
    var retries = 0
    compose.setContent {
      CommandoTheme { OwnerTripProgressActions(state.value, {}, {}, { retries++ }) }
    }
    state.value = state.value.copy(step = CommandoTripStep.OPEN)
    tag(tags.REPORT_DELAY).assertDoesNotExist()
    tag(tags.NEXT_ACTION).assertIsEnabled()
    state.value = state.value.copy(step = CommandoTripStep.ON_THE_WAY)
    tag(tags.REPORT_DELAY).assertIsEnabled()
    state.value = state.value.copy(delayed = true)
    tag(tags.REPORT_DELAY).assertDoesNotExist()
    tag(tags.NEXT_ACTION).assertIsEnabled()
    state.value = state.value.copy(failed = true)
    tag(tags.NEXT_ACTION).assertIsNotEnabled()
    tag(tags.RETRY).performClick()
    Assert.assertEquals(1, retries)
    state.value = state.value.copy(failed = false, updateFailed = true)
    tag(tags.NEXT_ACTION).assertIsEnabled()
  }

  @Test
  fun mapPillAndMenu() {
    var opened = 0
    compose.setContent {
      CommandoTheme {
        val step = state.value.step
        val handoff = step >= CommandoTripStep.ON_THE_WAY
        TripMapScreen(
            TripMapUiState.Content(emptyList()),
            {},
            {},
            {},
            {},
            {},
            mapSurface = {},
            ownerHeader = {
              MapTripPill(
                  step,
                  state.value.delayed,
                  rememberMinutesUntil(java.time.Instant.ofEpochSecond(2460)) {
                    java.time.Instant.EPOCH
                  },
              )
            },
            ownerControls = {
              MapNextStopCard(
                  state.value,
                  if (handoff) "CM" else "Migros",
                  handoff,
                  "12:00",
                  "return",
                  { opened++ },
              )
            },
        )
      }
    }
    compose.onNodeWithText("Route preview").assertDoesNotExist()
    compose.onNodeWithText("41 min").assertIsDisplayed()
    tag(tags.MAP_PILL).assertHasNoClickAction()
    compose.onNodeWithText("Migros").assertIsDisplayed()
    state.value = state.value.copy(step = CommandoTripStep.ON_THE_WAY)
    compose.onNodeWithText("CM").assertIsDisplayed()
    tag(tags.NEXT_ACTION).assertDoesNotExist()
    compose.onNodeWithText("Manage my trip").performClick()
    Assert.assertEquals(1, opened)
    for (stage in CommandoTripStep.entries) {
      state.value = state.value.copy(step = stage, delayed = stage.canReportDelay)
      tag(tags.MAP_NEXT_STOP).assertIsDisplayed()
    }
  }
}
