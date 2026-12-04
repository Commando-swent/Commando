package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.commando.app.data.repository.*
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
    compose.setContent { OrderProblemPanel(ProblemState(), true, { _, _ -> }, {}) }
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
          true,
          { _, _ -> },
          {},
      )
    }
    compose.onNodeWithTag(OrderProblemTestTags.SUBMIT).assertDoesNotExist()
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
      com.commando.app.ui.theme.SampleAppTheme {
        OrderProblemPanel(
            ProblemState(
                report = OrderProblem("order-123", ProblemType.NO_SHOW, "No-show", false),
                ready = true,
            ),
            true,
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
}
