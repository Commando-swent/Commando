package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.commando.app.data.repository.DeliveryStage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeliveryProgressPanelTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun requesterHasNoMutationControls() {
    compose.setContent {
      DeliveryProgressPanel(
          DeliveryProgressState(stage = DeliveryStage.ARRIVED, online = true),
          false,
          onUpdate = {},
      )
    }
    compose
        .onNodeWithTag(DeliveryProgressTestTags.stage(DeliveryStage.ARRIVED))
        .assertDoesNotExist()
    compose.onNodeWithText("Arrived").assertIsDisplayed()
  }

  @Test
  fun offlineOwnerControlsAreDisabled() {
    compose.setContent {
      DeliveryProgressPanel(DeliveryProgressState(confirmed = true), true, onUpdate = {})
    }
    DeliveryStage.entries.forEach {
      compose.onNodeWithTag(DeliveryProgressTestTags.stage(it)).assertIsNotEnabled()
    }
  }
}
