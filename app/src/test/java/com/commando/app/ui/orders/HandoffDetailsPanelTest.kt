package com.commando.app.ui.orders

// AI assistance: Claude Code (#557).
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.commando.app.model.OrderStatus
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp")
class HandoffDetailsPanelTest {
  @get:Rule val compose = createComposeRule()
  private val calls = mutableListOf<String>()

  private fun show(
      state: HandoffDetailsState,
      status: OrderStatus = OrderStatus.ACCEPTED,
      isRequester: Boolean = true,
      embedded: Boolean = false,
  ) {
    compose.setContent {
      HandoffDetailsPanel(
          state,
          status,
          isRequester,
          onStart = { calls += "start" },
          onEdit = { calls += "edit" },
          onDraft = { calls += "draft:$it" },
          onCancel = { calls += "cancel" },
          onSave = { calls += "save" },
          onRetry = { calls += "retry" },
          embedded = embedded,
      )
    }
  }

  @Test
  fun pendingOrderHidesPrivateInstructions() {
    show(HandoffDetailsState(), OrderStatus.PENDING)
    compose
        .onNodeWithText("Precise instructions appear once the order is accepted.")
        .assertDoesNotExist()
    compose.onNodeWithTag(HandoffDetailsTestTags.CARD).assertDoesNotExist()
    assertEquals(emptyList<String>(), calls)
  }

  @Test
  fun endedOrderShowsNothing() {
    show(HandoffDetailsState(instructions = "By the café"), OrderStatus.DELIVERED)
    compose.onNodeWithTag(HandoffDetailsTestTags.CARD).assertDoesNotExist()
    assertEquals(emptyList<String>(), calls)
  }

  @Test
  fun activeOrderStartsAndRequesterCanEdit() {
    show(HandoffDetailsState(instructions = "By the café", online = true))
    compose.onNodeWithText("By the café").assertIsDisplayed()
    compose.onNodeWithTag(HandoffDetailsTestTags.EDIT).assertIsEnabled().performClick()
    assertEquals(listOf("start", "edit"), calls)
  }

  @Test
  fun tripOwnerReadsWithoutEdit() {
    show(HandoffDetailsState(instructions = "", online = true), isRequester = false)
    compose.onNodeWithText("No precise instructions yet.").assertIsDisplayed()
    compose.onNodeWithTag(HandoffDetailsTestTags.EDIT).assertDoesNotExist()
  }

  @Test
  fun embeddedEmptyInstructionsHideTheOwnersPanel() {
    show(
        HandoffDetailsState(instructions = "", online = true),
        isRequester = false,
        embedded = true,
    )
    compose.onNodeWithTag(HandoffDetailsTestTags.CARD).assertDoesNotExist()
    assertEquals(listOf("start"), calls)
  }

  @Test
  fun embeddedRequesterCanAddTheFirstInstructions() {
    show(HandoffDetailsState(instructions = "", online = true), embedded = true)
    compose.onNodeWithTag(HandoffDetailsTestTags.TEXT).assertDoesNotExist()
    compose.onNodeWithTag(HandoffDetailsTestTags.EDIT).assertIsEnabled().performClick()
  }

  @Test
  fun embeddedOwnerKeepsAnEmptyCachedCopy() {
    show(
        HandoffDetailsState(instructions = "", cachedAt = Instant.EPOCH, online = true),
        isRequester = false,
        embedded = true,
    )
    compose.onNodeWithTag(HandoffDetailsTestTags.CARD).assertIsDisplayed()
    compose.onNodeWithTag(HandoffDetailsTestTags.RETRY).assertIsDisplayed()
  }

  @Test
  fun offlineCopyIsMarkedAndReadOnly() {
    show(
        HandoffDetailsState(
            instructions = "By the café",
            cachedAt = Instant.parse("2026-12-07T13:32:00Z"),
            online = false,
        )
    )
    compose.onNodeWithText("By the café").assertIsDisplayed()
    compose.onNodeWithText("Read-only while offline", substring = true).assertIsDisplayed()
    compose.onNodeWithTag(HandoffDetailsTestTags.EDIT).assertIsNotEnabled()
    compose.onNodeWithTag(HandoffDetailsTestTags.RETRY).assertDoesNotExist()
  }

  @Test
  fun editorShowsCounterAndSendsActions() {
    show(HandoffDetailsState(instructions = "", draft = "By the café", online = true))
    compose.onNodeWithText("Visible only to you and your commando · 11 / 200").assertIsDisplayed()
    compose.onNodeWithTag(HandoffDetailsTestTags.FIELD).performTextReplacement("North")
    compose.onNodeWithTag(HandoffDetailsTestTags.SAVE).performClick()
    compose.onNodeWithTag(HandoffDetailsTestTags.CANCEL).performClick()
    assertEquals(listOf("start", "draft:North", "save", "cancel"), calls)
  }

  @Test
  fun failedSaveIsAnnouncedAndOfflineSaveIsDisabled() {
    show(HandoffDetailsState(instructions = "", draft = "x", saveFailed = true, online = false))
    compose.onNodeWithTag(HandoffDetailsTestTags.SAVE_ERROR).assertIsDisplayed()
    compose.onNodeWithTag(HandoffDetailsTestTags.SAVE).assertIsNotEnabled()
  }

  @Test
  fun failedReadOffersRetry() {
    show(HandoffDetailsState(failed = true))
    compose.onNodeWithTag(HandoffDetailsTestTags.RETRY).performClick()
    assertEquals(listOf("start", "retry"), calls)
  }

  @Test
  fun readyForHandoffOrderShowsTheInstructions() {
    show(
        HandoffDetailsState(instructions = "By the café", online = true),
        OrderStatus.READY_FOR_HANDOFF,
    )
    compose.onNodeWithText("By the café").assertIsDisplayed()
  }

  @Test
  fun cachedCopyCannotBeEditedEvenOnline() {
    show(
        HandoffDetailsState(
            instructions = "By the café",
            cachedAt = Instant.parse("2026-12-07T13:32:00Z"),
            online = true,
        )
    )
    compose.onNodeWithTag(HandoffDetailsTestTags.EDIT).assertIsNotEnabled()
    compose.onNodeWithText("Read-only while offline", substring = true).assertDoesNotExist()
    compose.onNodeWithTag(HandoffDetailsTestTags.RETRY).performClick()
    assertEquals(listOf("start", "retry"), calls)
  }

  @Test
  fun confirmedTextCannotBeEditedOffline() {
    show(HandoffDetailsState(instructions = "By the café", online = false))
    compose.onNodeWithTag(HandoffDetailsTestTags.EDIT).assertIsNotEnabled()
  }

  @Test
  fun savingLocksTheEditor() {
    show(HandoffDetailsState(instructions = "", draft = "x", saving = true, online = true))
    compose.onNodeWithTag(HandoffDetailsTestTags.FIELD).assertIsNotEnabled()
    compose.onNodeWithTag(HandoffDetailsTestTags.SAVE).assertIsNotEnabled()
    compose.onNodeWithTag(HandoffDetailsTestTags.CANCEL).assertIsNotEnabled()
  }
}
