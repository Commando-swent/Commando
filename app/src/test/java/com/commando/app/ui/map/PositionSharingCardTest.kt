package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.commando.app.R
import com.commando.app.ui.home.HomeScreen
import com.commando.app.ui.home.HomeTripUiState
import com.commando.app.ui.navigation.AppMode
import com.commando.app.ui.theme.CommandoTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Sharing stays visible and retryable across Home loading and failure states. */
@RunWith(RobolectricTestRunner::class)
class PositionSharingCardTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun discoveryIsASeparateDisabledByDefaultControl() {
    var sharing: PositionSharingState by mutableStateOf(PositionSharingState.Off)
    var discovery by mutableStateOf(DiscoverySharingState.UNAVAILABLE)
    var requested: Boolean? = null
    compose.setContent {
      CommandoTheme {
        PositionSharingCard(
            sharing,
            {},
            discovery = discovery,
            onDiscoveryToggle = { requested = it },
        )
      }
    }
    compose
        .onNodeWithTag(PositionSharingTestTags.DISCOVERY_TOGGLE)
        .assertIsOff()
        .assertIsNotEnabled()
    compose.runOnIdle {
      sharing = PositionSharingState.Live
      discovery = DiscoverySharingState.PRIVATE
    }
    compose.onNodeWithTag(PositionSharingTestTags.DISCOVERY_TOGGLE).assertIsOff().performClick()
    compose.runOnIdle {
      assertEquals(true, requested)
      sharing = PositionSharingState.WaitingForLocation
      discovery = DiscoverySharingState.DISCOVERABLE
    }
    compose.onNodeWithTag(PositionSharingTestTags.DISCOVERY_TOGGLE).assertIsOn().performClick()
    compose.runOnIdle { assertEquals(false, requested) }
  }

  @Test
  fun failedDeletionStaysCheckedAndAllowsTheUserToRetryStopping() {
    var state: PositionSharingState by mutableStateOf(PositionSharingState.Off)
    var requested: Boolean? = null
    compose.setContent { CommandoTheme { PositionSharingCard(state, { requested = it }) } }
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).assertIsOff().performClick()
    compose.runOnIdle {
      assertEquals(true, requested)
      state = PositionSharingState.Live
    }
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).assertIsOn()
    compose.runOnIdle { state = PositionSharingState.Failed(SharingFailureReason.STOP) }
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).assertIsOn().performClick()
    compose.runOnIdle { assertEquals(false, requested) }
  }

  @Test
  fun sharingFailuresRemainVisibleAndStoppingPreventsRepeatedTaps() {
    var state: PositionSharingState by mutableStateOf(PositionSharingState.Starting)
    var text = ""
    compose.setContent {
      text = stringResource(R.string.position_sharing_starting)
      CommandoTheme { PositionSharingCard(state, {}) }
    }
    compose.onNodeWithText(text).assertExists()
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).assertIsOn()
    compose.runOnIdle { state = PositionSharingState.Stopping }
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).assertIsNotEnabled()
    val messages =
        mapOf(
            SharingFailureReason.PERMISSION to R.string.position_sharing_permission,
            SharingFailureReason.LOCATION to R.string.position_sharing_location,
            SharingFailureReason.PUBLISH to R.string.position_sharing_publish,
            SharingFailureReason.NO_TRIP to R.string.position_sharing_no_trip,
        )
    for ((reason, resource) in messages) {
      compose.runOnIdle { state = PositionSharingState.Failed(reason) }
      val expected =
          androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
              .targetContext
              .getString(resource)
      compose.onNodeWithText(expected).assertExists()
      compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).assertIsOff().assertIsEnabled()
    }
  }

  @Test
  fun waitingForTheFirstFixKeepsSharingEnabledAndCancellable() {
    var requested: Boolean? = null
    lateinit var message: String
    compose.setContent {
      message = stringResource(R.string.position_sharing_waiting_for_location)
      CommandoTheme {
        PositionSharingCard(PositionSharingState.WaitingForLocation, { requested = it })
      }
    }
    compose.onNodeWithText(message).assertIsDisplayed()
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).assertIsOn().performClick()
    compose.runOnIdle { assertEquals(false, requested) }
  }

  @Test
  fun stopRemainsReachableWhenTheHomeTripDisappearsOrFailsToLoad() {
    var home: HomeTripUiState by mutableStateOf(HomeTripUiState.Empty)
    var stopped = false
    compose.setContent {
      CommandoTheme {
        HomeScreen(
            AppMode.Commando,
            tripState = home,
            sharingControl = {
              PositionSharingCard(
                  PositionSharingState.Failed(SharingFailureReason.STOP),
                  { stopped = !it },
              )
            },
        )
      }
    }
    compose
        .onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE)
        .performScrollTo()
        .assertIsOn()
        .performClick()
    compose.runOnIdle {
      assertTrue(stopped)
      home = HomeTripUiState.Loading
    }
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).performScrollTo().assertIsOn()
  }
}
