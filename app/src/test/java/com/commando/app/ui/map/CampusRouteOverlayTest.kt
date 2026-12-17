package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.commando.app.ui.theme.CommandoTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CampusRouteOverlayTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun packagedNetworkDrawsARouteAndDropsItWhenDestinationIsCleared() {
    val start = mutableStateOf<MapPosition?>(MapPosition(.23439, .47888))
    val destination = mutableStateOf<MapPosition?>(MapPosition(.25584, .42238))
    val route = hasTestTag("campus_remaining_route")
    compose.setContent {
      CommandoTheme {
        CampusRouteOverlay(
            rememberCampusRoute(start.value, destination.value),
            CampusMapViewport(MapCamera(), relief = false),
            Modifier.size(240.dp),
        )
      }
    }
    compose.waitUntil(10_000) { compose.onAllNodes(route).fetchSemanticsNodes().size == 1 }
    compose.onNode(route).assertIsDisplayed().captureToImage()
    compose.runOnIdle { start.value = null }
    compose.onNode(route).assertDoesNotExist()
    compose.runOnIdle { start.value = MapPosition(.23439, .47888) }
    compose.waitUntil(10_000) { compose.onAllNodes(route).fetchSemanticsNodes().size == 1 }
    compose.runOnIdle { destination.value = null }
    compose.onNode(route).assertDoesNotExist()
  }
}
