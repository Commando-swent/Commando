package com.commando.app.ui.orders

// AI assistance: Claude Code.
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.model.OrderItem
import com.commando.app.model.ReplacementProposal
import com.commando.app.model.ReplacementResponse
import com.commando.app.model.ReplacementStatus
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp")
class ReplacementAnswerPanelTest {
  @get:Rule val compose = createComposeRule()

  private val start = Instant.parse("2026-12-10T12:00:00Z")
  private val milk = OrderItem("milk", "Milk", 230, 2)
  private val bread = OrderItem("bread", "Bread", 400, 1)

  private fun answer(item: OrderItem, name: String, response: ReplacementResponse) =
      ReplacementAnswer(
          item,
          ReplacementProposal(item.productId, name, 210, response, start),
          photo = ReferencePhoto(byteArrayOf(1)),
      )

  @Test
  fun hiddenOrEmptyPanelShowsNothing() {
    var state by mutableStateOf(ReplacementAnswersState())
    compose.setContent { ReplacementAnswerPanel(state, { _, _ -> }, {}) }
    compose.onNodeWithTag(ReplacementAnswerTestTags.PANEL).assertDoesNotExist()
    state = ReplacementAnswersState(visible = true)
    compose.onNodeWithTag(ReplacementAnswerTestTags.PANEL).assertDoesNotExist()
  }

  @Test
  fun loadingAndErrorWithRetry() {
    var retries = 0
    var state by mutableStateOf(ReplacementAnswersState(visible = true, loading = true))
    compose.setContent { ReplacementAnswerPanel(state, { _, _ -> }, { retries++ }) }
    compose.onNodeWithTag(ReplacementAnswerTestTags.LOADING).assertIsDisplayed()

    state = ReplacementAnswersState(visible = true, error = OrderError.NetworkError)
    compose.onNodeWithTag(ReplacementAnswerTestTags.ERROR).assertIsDisplayed()
    compose.onNodeWithTag(ReplacementAnswerTestTags.RETRY).performClick()
    assertEquals(1, retries)
  }

  @Test
  fun pendingProposalShowsItsPriceTimeLeftAndAnswers() {
    val answers = mutableListOf<Pair<String, Boolean>>()
    var state by
        mutableStateOf(
            ReplacementAnswersState(
                visible = true,
                answers = listOf(answer(milk, "Oat milk", ReplacementResponse.PENDING)),
                now = start.plusSeconds(48),
                canAnswer = true,
            )
        )
    compose.setContent {
      ReplacementAnswerPanel(state, { id, accept -> answers += id to accept }, {})
    }

    compose.onNodeWithText("Oat milk").assertIsDisplayed()
    compose.onNodeWithText("Instead of Milk").assertIsDisplayed()
    compose.onNodeWithText("CHF 2.10 each instead of CHF 2.30 · ×2").assertIsDisplayed()
    compose
        .onNodeWithTag(ReplacementAnswerTestTags.status("milk"))
        .assertTextEquals("Answer within 4:12, or the item is skipped.")
    compose.onNodeWithTag(ReplacementAnswerTestTags.accept("milk")).performClick()
    compose.onNodeWithTag(ReplacementAnswerTestTags.decline("milk")).performClick()
    assertEquals(listOf("milk" to true, "milk" to false), answers)

    // While an answer is on its way, both buttons are disabled; a failed one says so.
    state =
        state.copy(
            answers =
                listOf(state.answers[0].copy(answering = true, error = OrderError.PermissionDenied))
        )
    compose.onNodeWithTag(ReplacementAnswerTestTags.accept("milk")).assertIsNotEnabled()
    compose.onNodeWithTag(ReplacementAnswerTestTags.decline("milk")).assertIsNotEnabled()
    compose.onNodeWithText("Your answer could not be sent. Try again.").assertIsDisplayed()

    // Once the order has left ACCEPTED, a pending proposal can no longer be answered.
    state = state.copy(canAnswer = false)
    compose.onNodeWithTag(ReplacementAnswerTestTags.accept("milk")).assertDoesNotExist()
  }

  @Test
  fun answeredAndExpiredProposalsShowTheirOutcome() {
    // The server replied EXPIRED to a late answer.
    val expired =
        answer(milk, "Oat milk", ReplacementResponse.PENDING)
            .copy(answeredStatus = ReplacementStatus.EXPIRED)
    val accepted = answer(bread, "Rye bread", ReplacementResponse.ACCEPTED)
    var state by
        mutableStateOf(
            ReplacementAnswersState(
                visible = true,
                answers = listOf(expired, accepted),
                now = start.plusSeconds(600),
                canAnswer = true,
            )
        )
    compose.setContent { ReplacementAnswerPanel(state, { _, _ -> }, {}) }
    compose
        .onNodeWithTag(ReplacementAnswerTestTags.status("milk"))
        .assertTextEquals("No answer in time: the item is skipped.")
    compose.onNodeWithTag(ReplacementAnswerTestTags.accept("milk")).assertDoesNotExist()
    compose
        .onNodeWithTag(ReplacementAnswerTestTags.status("bread"))
        .assertTextEquals("Accepted: your Commando buys this replacement.")

    // The server's answer wins over the local clock.
    state =
        state.copy(
            now = start,
            answers = listOf(expired.copy(answeredStatus = ReplacementStatus.DECLINED), accepted),
        )
    compose
        .onNodeWithTag(ReplacementAnswerTestTags.status("milk"))
        .assertTextEquals("Declined: the item is skipped.")
  }

  @Test
  fun lateOnThisClockStillOffersAnAnswerUntilTheServerSaysExpired() {
    val late = answer(milk, "Oat milk", ReplacementResponse.PENDING)
    val answers = mutableListOf<Boolean>()
    var state by
        mutableStateOf(
            ReplacementAnswersState(
                visible = true,
                answers = listOf(late),
                // This device's clock is past the deadline; the server may not be.
                now = start.plusSeconds(600),
                canAnswer = true,
            )
        )
    compose.setContent { ReplacementAnswerPanel(state, { _, accept -> answers += accept }, {}) }
    compose
        .onNodeWithTag(ReplacementAnswerTestTags.status("milk"))
        .assertTextEquals(
            "The time to answer looks over. Answer to check: if it is too late, the item is skipped."
        )
    compose.onNodeWithTag(ReplacementAnswerTestTags.accept("milk")).performClick()
    assertEquals(listOf(true), answers)

    state = state.copy(answers = listOf(late.copy(answeredStatus = ReplacementStatus.EXPIRED)))
    compose
        .onNodeWithTag(ReplacementAnswerTestTags.status("milk"))
        .assertTextEquals("No answer in time: the item is skipped.")
    compose.onNodeWithTag(ReplacementAnswerTestTags.accept("milk")).assertDoesNotExist()
  }

  @Test
  fun countdownNeverGoesBelowZero() {
    assertEquals("5:00", countdown(start, start.plusSeconds(300)))
    assertEquals("0:09", countdown(start, start.plusSeconds(9)))
    assertEquals("0:00", countdown(start.plusSeconds(10), start))
  }
}
