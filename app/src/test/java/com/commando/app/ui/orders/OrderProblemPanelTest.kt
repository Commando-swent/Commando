package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.commando.app.R
import com.commando.app.model.OrderProblem
import com.commando.app.model.ProblemType
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OrderProblemPanelTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun noSubmissionUntilConfirmedRead() {
    compose.setContent { OrderProblemPanel(ProblemState(canReport = true), { _, _ -> }, {}) }
    compose.onNodeWithTag(OrderProblemTestTags.EXPAND).performClick()
    compose.onNodeWithTag(OrderProblemTestTags.DESCRIPTION).performTextInput("Missing milk")
    compose.onNodeWithTag(OrderProblemTestTags.SUBMIT).assertIsNotEnabled()
  }

  @Test
  fun existingReportShowsReferenceInsteadOfAnotherForm() {
    compose.setContent {
      OrderProblemPanel(
          ProblemState(
              report = OrderProblem("order-1", ProblemType.NO_SHOW, "Nobody here", false),
              ready = true,
          ),
          { _, _ -> },
          {},
      )
    }
    compose.onNodeWithTag(OrderProblemTestTags.SUBMIT).assertDoesNotExist()
    compose.onNodeWithTag(OrderProblemTestTags.REFERENCE).performClick()
    compose.onNodeWithText("Reference: order-1").assertExists()
  }

  @Test
  fun captureEnglish() {
    capture("en")
  }

  @Test
  @Config(qualifiers = "fr-rFR-w320dp-h700dp")
  fun captureFrench() {
    capture("fr")
  }

  private fun capture(language: String) {
    compose.setContent {
      com.commando.app.ui.theme.CommandoTheme {
        OrderProblemPanel(
            ProblemState(
                report = OrderProblem("order-123", ProblemType.NO_SHOW, "No-show", false),
                ready = true,
            ),
            { _, _ -> },
            {},
        )
      }
    }
    val output = File("build/reports/order-problems/$language.png")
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
  fun selectedTypeAndDescriptionAreSubmitted() {
    var selected: Pair<ProblemType, String>? = null
    compose.setContent {
      OrderProblemPanel(
          ProblemState(ready = true, canReport = true),
          { type, description -> selected = type to description },
          {},
      )
    }
    compose.onNodeWithTag(OrderProblemTestTags.EXPAND).performClick()
    compose.onNodeWithText("Other").performClick()
    compose.onNodeWithTag(OrderProblemTestTags.DESCRIPTION).performTextInput("Issue")
    compose.onNodeWithTag(OrderProblemTestTags.SUBMIT).performClick()
    org.junit.Assert.assertEquals(ProblemType.OTHER to "Issue", selected)
  }

  @Test
  fun problemTypesExposeASingleRadioSelection() {
    compose.setContent {
      OrderProblemPanel(ProblemState(ready = true, canReport = true), { _, _ -> }, {})
    }
    compose.onNodeWithTag(OrderProblemTestTags.EXPAND).performClick()
    val context =
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
    val missing = compose.onNodeWithText(context.getString(R.string.problem_missing))
    val other = compose.onNodeWithText(context.getString(R.string.problem_other))
    val radioRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    missing.assert(radioRole).assertIsSelected()
    other.assert(radioRole).assertIsNotSelected().performClick().assertIsSelected()
    missing.assertIsNotSelected()
  }

  @Test
  fun overlongDescriptionIsNotAccepted() {
    compose.setContent {
      OrderProblemPanel(ProblemState(ready = true, canReport = true), { _, _ -> }, {})
    }
    compose.onNodeWithTag(OrderProblemTestTags.EXPAND).performClick()
    compose.onNodeWithTag(OrderProblemTestTags.DESCRIPTION).performTextInput("x".repeat(501))
    compose.onNodeWithTag(OrderProblemTestTags.SUBMIT).assertIsNotEnabled()
  }

  @Test
  fun busyFormPreventsEditingAndDuplicateSubmit() {
    compose.setContent {
      OrderProblemPanel(ProblemState(ready = true, busy = true, canReport = true), { _, _ -> }, {})
    }
    compose.onNodeWithTag(OrderProblemTestTags.EXPAND).performClick()
    compose.onNodeWithTag(OrderProblemTestTags.DESCRIPTION).assertIsNotEnabled()
    compose.onNodeWithTag(OrderProblemTestTags.SUBMIT).assertIsNotEnabled()
    compose.onNodeWithText("Other").assertIsNotEnabled()
  }

  @Test
  fun failureExposesRefreshCallback() {
    var retries = 0
    compose.setContent {
      OrderProblemPanel(ProblemState(failed = true), { _, _ -> }, { retries++ })
    }
    compose.onNodeWithText("Refresh").performClick()
    org.junit.Assert.assertEquals(1, retries)
    compose.onNodeWithTag(OrderProblemTestTags.SUBMIT).assertDoesNotExist()
  }

  @Test
  fun typeChoiceIsAnnouncedAsSelectedRadioButton() {
    compose.setContent {
      OrderProblemPanel(ProblemState(ready = true, canReport = true), { _, _ -> }, {})
    }
    compose.onNodeWithTag(OrderProblemTestTags.EXPAND).performClick()
    compose.onNodeWithText("Missing items").assertIsSelected()
    compose.onNodeWithText("Other").assertIsNotSelected().performClick()
    compose.onNodeWithText("Other").assertIsSelected()
    compose.onNodeWithText("Missing items").assertIsNotSelected()
  }

  @Test
  fun offlineHidesUselessRefresh() {
    compose.setContent {
      OrderProblemPanel(ProblemState(failed = true, online = false), { _, _ -> }, {})
    }
    compose.onNodeWithText("Refresh").assertDoesNotExist()
  }

  @Test
  fun notReportableOrderShowsNoForm() {
    compose.setContent { OrderProblemPanel(ProblemState(ready = true), { _, _ -> }, {}) }
    compose.onNodeWithTag(OrderProblemTestTags.SUBMIT).assertDoesNotExist()
  }

  @Test
  fun resolvedReportShowsResolutionAndKeepsReference() {
    compose.setContent {
      OrderProblemPanel(
          ProblemState(OrderProblem("order", ProblemType.OTHER, "Issue", true), ready = true),
          { _, _ -> },
          {},
      )
    }
    compose.onNodeWithText("Resolved by confirmed receipt, refund or cancellation.").assertExists()
    compose.onNodeWithTag(OrderProblemTestTags.REFERENCE).performClick()
    compose.onNodeWithText("Reference: order").assertExists()
    compose.onNodeWithText("Refresh").assertDoesNotExist()
  }
}
