package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.commando.app.data.repository.orders.DeliveryStage
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp-night")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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
    compose
        .onNodeWithTag(DeliveryProgressTestTags.stage(DeliveryStage.SHOPPING))
        .assertIsNotEnabled()
    compose
        .onNodeWithTag(DeliveryProgressTestTags.stage(DeliveryStage.DELAYED))
        .assertIsNotEnabled()
    compose.onNodeWithTag(DeliveryProgressTestTags.CHANGE_STAGE).assertIsNotEnabled()
  }

  @Test
  fun captureEnglish() {
    capture("en")
  }

  @Test
  @Config(qualifiers = "fr-rFR-w320dp-h700dp-night")
  fun captureFrench() {
    capture("fr")
  }

  private fun capture(language: String) {
    compose.setContent {
      com.commando.app.ui.theme.CommandoTheme {
        DeliveryProgressPanel(
            DeliveryProgressState(stage = DeliveryStage.SHOPPING, confirmed = true, online = true),
            true,
            onUpdate = {},
        )
      }
    }
    val output = File("build/reports/delivery-progress/$language.png")
    output.parentFile?.mkdirs()
    output.outputStream().use {
      compose
          .onRoot()
          .captureToImage()
          .asAndroidBitmap()
          .compress(Bitmap.CompressFormat.PNG, 100, it)
    }
  }

  @Test
  fun nextActionReportsArrivalWhenOnTheWay() {
    var selected: DeliveryStage? = null
    compose.setContent {
      DeliveryProgressPanel(
          DeliveryProgressState(stage = DeliveryStage.ON_THE_WAY, confirmed = true, online = true),
          true,
          onUpdate = { selected = it },
      )
    }
    compose.onNodeWithTag(DeliveryProgressTestTags.stage(DeliveryStage.ARRIVED)).performClick()
    org.junit.Assert.assertEquals(DeliveryStage.ARRIVED, selected)
  }

  @Test
  fun delayedDeliveryLetsOwnerChooseWhereToResume() {
    var selected: DeliveryStage? = null
    compose.setContent {
      DeliveryProgressPanel(
          DeliveryProgressState(stage = DeliveryStage.DELAYED, confirmed = true, online = true),
          true,
          onUpdate = { selected = it },
      )
    }
    compose.onNodeWithTag(DeliveryProgressTestTags.STATUS).assertTextEquals("Delayed")
    compose.onNodeWithTag(DeliveryProgressTestTags.CHANGE_STAGE).performClick()
    org.junit.Assert.assertNull(selected)
    compose.onNodeWithTag(DeliveryProgressTestTags.option(DeliveryStage.ON_THE_WAY)).performClick()
    org.junit.Assert.assertEquals(DeliveryStage.ON_THE_WAY, selected)
  }

  @Test
  fun arrivedOrderKeepsSecondaryActionsWithoutAPrimaryAction() {
    compose.setContent {
      DeliveryProgressPanel(
          DeliveryProgressState(stage = DeliveryStage.ARRIVED, confirmed = true, online = true),
          true,
          onUpdate = {},
      )
    }
    listOf(DeliveryStage.SHOPPING, DeliveryStage.ON_THE_WAY, DeliveryStage.ARRIVED).forEach { stage
      ->
      compose.onNodeWithTag(DeliveryProgressTestTags.stage(stage)).assertDoesNotExist()
    }
    compose.onNodeWithTag(DeliveryProgressTestTags.CHANGE_STAGE).assertIsEnabled()
    compose.onNodeWithTag(DeliveryProgressTestTags.stage(DeliveryStage.DELAYED)).assertIsEnabled()
  }

  @Test
  fun stagePickerOmitsTheCurrentStage() {
    compose.setContent {
      DeliveryProgressPanel(
          DeliveryProgressState(stage = DeliveryStage.SHOPPING, confirmed = true, online = true),
          true,
          onUpdate = {},
      )
    }
    compose.onNodeWithTag(DeliveryProgressTestTags.CHANGE_STAGE).performClick()
    compose
        .onNodeWithTag(DeliveryProgressTestTags.option(DeliveryStage.SHOPPING))
        .assertDoesNotExist()
    compose
        .onNodeWithTag(DeliveryProgressTestTags.option(DeliveryStage.ON_THE_WAY))
        .assertIsDisplayed()
  }

  @Test
  fun failedReadShowsRetryAndInvokesItOnce() {
    var retries = 0
    compose.setContent {
      DeliveryProgressPanel(
          DeliveryProgressState(failed = true, online = true),
          false,
          {},
          { retries++ },
      )
    }
    compose.onNodeWithText("Refresh").performClick()
    org.junit.Assert.assertEquals(1, retries)
  }

  @Test
  fun offlineFailureCannotRetry() {
    compose.setContent { DeliveryProgressPanel(DeliveryProgressState(failed = true), false, {}) }
    compose.onNodeWithText("Refresh").assertIsNotEnabled()
  }

  @Test
  fun busyOwnerCannotSendAnotherStage() {
    compose.setContent {
      DeliveryProgressPanel(
          DeliveryProgressState(confirmed = true, online = true, busy = true),
          true,
          {},
      )
    }
    compose
        .onNodeWithTag(DeliveryProgressTestTags.stage(DeliveryStage.SHOPPING))
        .assertIsNotEnabled()
    compose
        .onNodeWithTag(DeliveryProgressTestTags.stage(DeliveryStage.DELAYED))
        .assertIsNotEnabled()
    compose.onNodeWithTag(DeliveryProgressTestTags.CHANGE_STAGE).assertIsNotEnabled()
  }

  @Test
  fun failedUpdateKeepsTheConfirmedStageVisible() {
    compose.setContent {
      DeliveryProgressPanel(
          DeliveryProgressState(
              stage = DeliveryStage.SHOPPING,
              confirmed = true,
              online = true,
              updateFailed = true,
          ),
          true,
          {},
      )
    }
    compose.onNodeWithTag(DeliveryProgressTestTags.STATUS).assertTextEquals("Shopping")
    compose
        .onNodeWithTag(DeliveryProgressTestTags.FEEDBACK)
        .assertTextEquals("Progress not updated. Try again.")
        .assertIsDisplayed()
    compose.onNodeWithText("Refresh").assertDoesNotExist()
  }

  @Test
  fun busyUpdateIsShownAndAnnouncedPolitely() {
    compose.setContent {
      DeliveryProgressPanel(
          DeliveryProgressState(
              stage = DeliveryStage.SHOPPING,
              confirmed = true,
              online = true,
              busy = true,
          ),
          true,
          {},
      )
    }
    compose.onNodeWithTag(DeliveryProgressTestTags.STATUS).assertTextEquals("Shopping")
    compose
        .onNodeWithTag(DeliveryProgressTestTags.FEEDBACK)
        .assertTextEquals("Updating delivery progress…")
        .assert(
            SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.LiveRegion,
                androidx.compose.ui.semantics.LiveRegionMode.Polite,
            )
        )
  }

  @Test
  fun requesterHearsRemoteStageChangesPolitely() {
    var state by
        androidx.compose.runtime.mutableStateOf(
            DeliveryProgressState(stage = DeliveryStage.SHOPPING, confirmed = true, online = true)
        )
    compose.setContent { DeliveryProgressPanel(state, false, {}) }
    compose.onNodeWithTag(DeliveryProgressTestTags.STATUS).assertTextEquals("Shopping")
    state = state.copy(stage = DeliveryStage.ARRIVED)
    compose
        .onNodeWithTag(DeliveryProgressTestTags.STATUS)
        .assertTextEquals("Arrived")
        .assert(
            SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.LiveRegion,
                androidx.compose.ui.semantics.LiveRegionMode.Polite,
            )
        )
  }

  @Test
  fun unconfirmedOwnerCannotMutateProgress() {
    compose.setContent { DeliveryProgressPanel(DeliveryProgressState(online = true), true, {}) }
    compose
        .onNodeWithTag(DeliveryProgressTestTags.stage(DeliveryStage.SHOPPING))
        .assertIsNotEnabled()
    compose
        .onNodeWithTag(DeliveryProgressTestTags.stage(DeliveryStage.DELAYED))
        .assertIsNotEnabled()
    compose.onNodeWithTag(DeliveryProgressTestTags.CHANGE_STAGE).assertIsNotEnabled()
  }
}
