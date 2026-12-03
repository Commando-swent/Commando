// AI assistance: Claude Code (#546).
package com.commando.app.ui.profile

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.commando.app.R
import com.commando.app.model.Location
import com.commando.app.model.TripLocations
import com.commando.app.ui.theme.SampleAppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rUS-w412dp-h830dp-mdpi")
class UsualDeliveryLocationScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val ce = TripLocations.handoffPoints[4]
  private val state = mutableStateOf(UsualDeliveryLocationUiState())
  private val picked = mutableListOf<Location?>()

  private fun string(id: Int) = compose.activity.getString(id)

  private fun option(index: Int) =
      compose.onNodeWithTag(UsualDeliveryLocationTestTags.OPTION_PREFIX + index).performScrollTo()

  private fun showPicker(initial: UsualDeliveryLocationUiState) {
    state.value = initial
    compose.setContent {
      SampleAppTheme { UsualDeliveryLocationScreen(state.value, { picked += it }, {}) }
    }
  }

  @Test
  fun listsTheNineHandoffPointsWithTheCurrentOneMarked() {
    showPicker(UsualDeliveryLocationUiState(ce))
    TripLocations.handoffPoints.forEachIndexed { index, point ->
      option(index).assert(hasText(point.name))
      if (point == ce)
          option(index).assertIsSelected().assert(hasText(string(R.string.usual_location_current)))
      else option(index).assertIsNotSelected()
    }
    compose.onAllNodesWithText(string(R.string.usual_location_current)).assertCountEquals(1)
  }

  @Test
  fun tappingAPointReportsIt() {
    showPicker(UsualDeliveryLocationUiState())
    option(2).performClick()
    compose.runOnIdle { assertEquals(listOf(TripLocations.handoffPoints[2]), picked) }
  }

  @Test
  fun clearIsDisabledWithoutAPoint() {
    showPicker(UsualDeliveryLocationUiState())
    compose
        .onNodeWithTag(UsualDeliveryLocationTestTags.CLEAR)
        .performScrollTo()
        .assertIsNotEnabled()
  }

  @Test
  fun clearReportsNullWhenAPointIsSet() {
    showPicker(UsualDeliveryLocationUiState(ce))
    compose
        .onNodeWithTag(UsualDeliveryLocationTestTags.CLEAR)
        .performScrollTo()
        .assertIsEnabled()
        .performClick()
    compose.runOnIdle { assertEquals(listOf<Location?>(null), picked) }
  }

  @Test
  fun saveErrorIsAPoliteLiveRegionShownOnlyAfterAFailure() {
    showPicker(UsualDeliveryLocationUiState(ce))
    compose.onNodeWithTag(UsualDeliveryLocationTestTags.ERROR).assertDoesNotExist()
    compose.runOnIdle { state.value = UsualDeliveryLocationUiState(ce, saveFailed = true) }
    compose
        .onNodeWithTag(UsualDeliveryLocationTestTags.ERROR)
        .performScrollTo()
        .assertTextEquals(string(R.string.usual_location_save_failed))
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
  }

  @Test
  fun helperTextIsShown() {
    showPicker(UsualDeliveryLocationUiState())
    compose.onNodeWithText(string(R.string.usual_location_help)).performScrollTo()
  }
}
