package com.commando.app.ui.orders

// AI assistance: Claude Code; confirmed skips (#655).
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.espresso.Espresso
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.ShoppingChecklistLine
import com.commando.app.model.SubstitutionPreference.ASK_ME
import com.commando.app.model.SubstitutionPreference.SKIP
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Compose tests of [ReplacementSheet] and the checklist's "Unavailable?" action (#655). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class ReplacementSheetTest {
  @get:Rule val compose = createComposeRule()

  private val calls = mutableListOf<String>()
  private val actions =
      ReplacementSheetActions(
          onDismiss = { calls += "dismiss" },
          onRefresh = { calls += "refresh" },
          onPropose = { calls += "propose $it" },
          onCancel = { calls += "cancel" },
          onName = { calls += "name $it" },
          onPrice = { calls += "price $it" },
          onPhoto = { calls += "photo" },
          onSend = { calls += "send" },
          onSkip = { calls += "skip $it" },
      )
  private val milk =
      ShoppingChecklistItem(
          "coop:milk|Milk|250",
          "coop",
          "coop:milk",
          "Milk",
          250,
          3,
          0,
          listOf(ShoppingChecklistLine("o1", 2), ShoppingChecklistLine("o2", 1)),
      )
  private val askMe = ReplacementLine("o1", 2, ASK_ME, ReferencePhoto(byteArrayOf(1)))
  private val skip = ReplacementLine("o2", 1, SKIP)
  private val sent = ReplacementLine("o3", 1, ASK_ME, replacementSent = true)
  private val proposed =
      sent.copy(orderId = "o4", proposedName = "Oat milk", proposedPriceCents = 200)
  private val validForm = ReplacementForm("o1", "Oat milk", "2.40", ReferencePhoto(byteArrayOf(1)))

  private fun tag(tag: String) = compose.onNodeWithTag(tag)

  @Test
  fun loadingAndErrorStates() {
    var sheet by mutableStateOf(ReplacementSheetState(milk))
    compose.setContent { MaterialTheme { ReplacementSheet(sheet, actions) } }
    compose.onNodeWithText("Milk is unavailable").assertIsDisplayed()
    tag(ReplacementTestTags.LOADING).assertIsDisplayed()
    sheet = sheet.copy(loading = false, error = OrderError.NetworkError)
    compose.onNodeWithText("The orders could not be loaded.").assertExists()
    tag(ReplacementTestTags.RETRY).performClick()
    compose.runOnIdle { assertEquals(listOf("refresh"), calls) }
  }

  @Test
  fun eachOrderShowsItsChoiceAndProposal() {
    compose.setContent {
      MaterialTheme {
        ReplacementSheet(
            ReplacementSheetState(milk, false, listOf(askMe, skip, sent, proposed)),
            actions,
        )
      }
    }
    compose.onNodeWithText("Order 1 · 2 to buy").assertExists()
    compose.onAllNodesWithText("Choice: Ask me first").assertCountEquals(3)
    tag(ReplacementTestTags.REFERENCE_PHOTO + 0).assertExists()
    compose.onNodeWithText("Choice: Skip it").assertExists()
    compose.onNodeWithText("Do not buy a replacement.").assertExists()
    tag(ReplacementTestTags.PROPOSE + 1).assertDoesNotExist()
    tag(ReplacementTestTags.PROPOSE + 2).assertDoesNotExist()
    compose.onNodeWithText("A replacement was already proposed for this order.").assertExists()
    compose.onNodeWithText("Proposed: Oat milk, CHF 2.00").assertExists()
    compose
        .onNodeWithText("Proposal sent. The answer or the expiry shows on your shopping list.")
        .assertExists()
    tag(ReplacementTestTags.PROPOSE + 0).performScrollTo().performClick()
    compose.runOnIdle { assertEquals(listOf("propose o1"), calls) }
  }

  @Test
  fun aSkipItLineIsConfirmedAsNotBought() {
    var line by mutableStateOf(skip)
    compose.setContent {
      MaterialTheme { ReplacementSheet(ReplacementSheetState(milk, false, listOf(line)), actions) }
    }
    tag(ReplacementTestTags.SKIP_ERROR + 0).assertDoesNotExist()
    tag(ReplacementTestTags.SKIP + 0).assertTextEquals("Confirm it is not bought").performClick()
    compose.runOnIdle { assertEquals(listOf("skip o2"), calls) }
    line = skip.copy(skipping = true)
    tag(ReplacementTestTags.SKIP + 0).assertIsNotEnabled()
    line = skip.copy(skipError = OrderError.NetworkError)
    tag(ReplacementTestTags.SKIP_ERROR + 0)
        .assertTextEquals("The skip could not be saved. Try again.")
    tag(ReplacementTestTags.SKIP + 0).assertIsEnabled()
    line = skip.copy(skipped = true)
    tag(ReplacementTestTags.SKIPPED + 0)
        .assertTextEquals("Skipped: not bought, and the requester is not charged for it.")
    tag(ReplacementTestTags.SKIP + 0).assertDoesNotExist()
    compose.onNodeWithText("Do not buy a replacement.").assertDoesNotExist()
  }

  @Test
  fun formSendsOnlyWhenValidAndShowsErrors() {
    var form by mutableStateOf(validForm.copy(price = "2.60", photoFailed = true))
    compose.setContent {
      MaterialTheme {
        ReplacementSheet(ReplacementSheetState(milk, false, listOf(askMe), form = form), actions)
      }
    }
    tag(ReplacementTestTags.PHOTO_PREVIEW).assertExists()
    tag(ReplacementTestTags.PHOTO_ERROR).assertExists()
    form = form.copy(preparingPhoto = true)
    tag(ReplacementTestTags.PHOTO_PREVIEW).assertDoesNotExist()
    compose.onNodeWithText("At most CHF 2.50, the price paid").assertExists()
    tag(ReplacementTestTags.SEND).performScrollTo().assertIsNotEnabled()
    tag(ReplacementTestTags.NAME).performTextReplacement("Soy milk")
    tag(ReplacementTestTags.PRICE).performTextReplacement("2.40")
    form = validForm.copy(error = OrderError.PermissionDenied)
    tag(ReplacementTestTags.SEND_ERROR)
        .assertTextEquals("The proposal could not be sent. Try again.")
    tag(ReplacementTestTags.SEND).performScrollTo().assertIsEnabled().performClick()
    tag(ReplacementTestTags.CANCEL).performClick()
    compose.runOnIdle {
      // The field shows the form's name again after each change, so only the first one matters.
      assertEquals("name Soy milk", calls.first())
      assertEquals(
          listOf("price 2.40", "send", "cancel"),
          calls.filterNot { it.startsWith("name") },
      )
    }
  }

  @Test
  fun viewModelSheetProposesAndReportsItsClosing() {
    val repository = mockk<SubstitutionRepository>()
    coEvery { repository.getPreferences(any()) } returns RepositoryResult.Success(emptyMap())
    coEvery { repository.loadReferencePhoto(any(), any()) } returns RepositoryResult.Success(null)
    coEvery { repository.loadReplacementPhoto(any(), any()) } returns RepositoryResult.Success(null)
    val vm = ReplacementProposalViewModel(lazyOf(repository)) { byteArrayOf(1) }
    vm.open(milk)
    compose.setContent { MaterialTheme { ReplacementSheet(vm) { calls += "closed" } } }
    tag(ReplacementTestTags.PROPOSE + 0).performScrollTo().performClick()
    tag(ReplacementTestTags.NAME).performTextReplacement("Oat milk")
    tag(ReplacementTestTags.PRICE).performTextReplacement("2")
    tag(ReplacementTestTags.CAMERA).performScrollTo().performClick()
    tag(ReplacementTestTags.GALLERY).performScrollTo().performClick()
    compose.runOnIdle {
      assertEquals("Oat milk", vm.uiState.value!!.form!!.name)
      assertEquals("2", vm.uiState.value!!.form!!.price)
    }
    tag(ReplacementTestTags.CANCEL).performScrollTo().performClick()
    compose.runOnIdle { assertNull(vm.uiState.value!!.form) }
    Espresso.pressBack() // Dismisses the sheet.
    compose.runOnIdle {
      assertNull(vm.uiState.value)
      assertEquals(listOf("closed"), calls)
    }
  }

  @Test
  fun checklistViewModelScreenForwardsTheUnavailableItem() {
    val checklist = mockk<ShoppingChecklistViewModel>(relaxed = true)
    every { checklist.uiState } returns
        MutableStateFlow(ShoppingChecklistUiState.Content(listOf(milk), totalAmountCents = 750))
    compose.setContent {
      MaterialTheme { ShoppingChecklistScreen(checklist, onItemUnavailable = { calls += it.key }) }
    }
    // The action has its own description and does not tick the row.
    tag(ShoppingChecklistTestTags.UNAVAILABLE_PREFIX + milk.key)
        .assertContentDescriptionEquals("Mark Milk as unavailable")
        .performClick()
    compose.runOnIdle { assertEquals(listOf(milk.key), calls) }
    verify(exactly = 0) { checklist.setPurchased(any(), any()) }
  }
}
