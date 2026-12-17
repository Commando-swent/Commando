package com.commando.app.ui.components

// AI assistance: OpenAI Codex.
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.commando.app.ui.theme.CommandoTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExpandableRowTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun disabledDisclosureStillShowsItsSupportingText() {
    compose.setContent {
      CommandoTheme {
        ExpandableRow(
            title = "Articles",
            expanded = false,
            onToggle = { error("Disabled disclosure cannot be opened") },
            modifier = Modifier.testTag("disclosure"),
            supportingText = "Reconnecting",
            enabled = false,
        )
      }
    }
    compose.onNodeWithTag("disclosure").assertIsNotEnabled()
    compose.onNodeWithText("Reconnecting").assertIsDisplayed()
  }
}
