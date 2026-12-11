package com.commando.app.ui.orders

// AI assistance: Claude Code (#490, #579).
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.model.Location
import com.commando.app.model.OrderItem
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.model.REPLACEMENT_ANSWER_WINDOW_MINUTES
import com.commando.app.model.SubstitutionPreference.ASK_ME
import com.commando.app.model.SubstitutionPreference.SKIP
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.ui.theme.CommandoTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.confirmVerified
import io.mockk.mockk
import java.time.Instant
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.map
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Compose tests of the substitution row, the "If unavailable" sheet and the save status on Review
 * order (#490). The decision logic itself is covered by the ViewModel test.
 */
/** Material's minimum touch target for clickable elements. */
private val MIN_TOUCH_TARGET = 48.dp

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h917dp-mdpi")
class SubstitutionChoicesTest {
  @get:Rule val compose = createComposeRule()
  private val shared = OrderDraftState("trip-1")
  private val orders = FakeOrderRepository({ "requester" }, newId = { "order-1" })
  private val substitutions = mockk<SubstitutionRepository>()
  private val time = Instant.parse("2030-01-01T12:00:00Z")
  private val trip =
      Trip(
          "trip-1",
          "owner",
          Location("Migros", 46.52, 6.57),
          time,
          Location("EPFL", 46.52, 6.56),
          TripStatus.PUBLISHED,
          time,
          time,
      )
  private val jpeg = byteArrayOf(1, 2, 3)
  private var encodePhoto: suspend (ProfilePhotoSource) -> ByteArray = { jpeg }
  private lateinit var choices: SubstitutionChoicesViewModel
  private lateinit var review: ReviewOrderViewModel

  private fun show(displayedTrip: Trip = trip) {
    shared.addItem(OrderItem("milk", "Milk", 220, 2))
    shared.addItem(OrderItem("bread", "Bread", 340, 1))
    shared.updateCommission(150)
    review = ReviewOrderViewModel(orders, shared, intents = OrderIntents(SavedStateHandle(), null))
    choices =
        SubstitutionChoicesViewModel(
            lazyOf(substitutions),
            review.uiState.map { it.order },
            { encodePhoto(it) },
        )
    compose.setContent {
      CommandoTheme {
        ReviewOrderRoute(
            review,
            displayedTrip,
            {},
            {},
            {},
            itemDetails = { item, enabled -> SubstitutionChoiceRow(choices, item, enabled) },
            confirmationDetails = { SubstitutionSaveStatusPanel(choices) },
        )
      }
    }
  }

  private fun tag(tag: String) = compose.onNodeWithTag(tag)

  /** The row merges its children, so its photo state is only found in the unmerged tree. */
  private fun assertRowPhoto(productId: String, text: String) {
    compose
        .onNode(
            hasAnyAncestor(hasTestTag(SubstitutionTestTags.rowPhoto(productId))) and hasText(text),
            useUnmergedTree = true,
        )
        .assertExists()
  }

  private fun pickPhoto() = compose.runOnIdle {
    choices.attachPhoto(ProfilePhotoSource.Gallery(mockk()))
  }

  private fun submit() {
    tag(ReviewOrderTags.SUBMIT).performClick()
    compose.waitUntil { review.uiState.value.order != null }
  }

  @Test
  fun rowOpensSheetAndSkipSaveUpdatesTheRow() {
    show()
    tag(SubstitutionTestTags.row("milk"))
        .assertTextContains("If unavailable:")
        .assertTextContains("Ask me")
    tag(SubstitutionTestTags.row("milk")).performClick()
    tag(SubstitutionTestTags.SHEET).assertExists()
    compose.onNodeWithText("If Milk is unavailable").assertExists()
    compose.onNodeWithText("Your Commando follows your choice while shopping.").assertExists()
    compose
        .onNodeWithText(
            "Your Commando sends a replacement with its photo and price. No answer within " +
                "$REPLACEMENT_ANSWER_WINDOW_MINUTES min: the item is skipped."
        )
        .assertExists()
    tag(SubstitutionTestTags.option(ASK_ME)).assertIsSelected()
    compose.onNodeWithText("Save preference").assertExists()

    tag(SubstitutionTestTags.option(SKIP)).performClick()
    tag(SubstitutionTestTags.option(SKIP)).assertIsSelected()
    tag(SubstitutionTestTags.SAVE).performClick()
    tag(SubstitutionTestTags.SHEET).assertDoesNotExist()
    tag(SubstitutionTestTags.row("milk")).assertTextContains("Skip it")
    tag(SubstitutionTestTags.row("bread")).assertTextContains("Ask me")
  }

  @Test
  fun rowMeetsTheMinimumTouchTarget() {
    show()
    tag(SubstitutionTestTags.row("milk")).assertHeightIsAtLeast(MIN_TOUCH_TARGET)
  }

  @Test
  fun placedOrderWritesTheSkipAndShowsSavedStatus() {
    coEvery { substitutions.setPreference(any(), any(), any()) } returns
        RepositoryResult.Success(Unit)
    show()
    tag(SubstitutionTestTags.row("milk")).performClick()
    tag(SubstitutionTestTags.option(SKIP)).performClick()
    tag(SubstitutionTestTags.SAVE).performClick()
    submit()
    compose.waitUntil { choices.uiState.value.saveStatus == SubstitutionSaveStatus.SAVED }
    tag(SubstitutionTestTags.STATUS).assertTextEquals("Substitution choices saved.")
    tag(SubstitutionTestTags.row("milk")).assertDoesNotExist()
    coVerify(exactly = 1) { substitutions.setPreference("order-1", "milk", SKIP) }
    confirmVerified(substitutions)
  }

  @Test
  fun failedWriteShowsRetryAndRetrySavesIt() {
    coEvery { substitutions.setPreference(any(), any(), any()) } returnsMany
        listOf(RepositoryResult.Error(OrderError.NetworkError), RepositoryResult.Success(Unit))
    show()
    tag(SubstitutionTestTags.row("milk")).performClick()
    tag(SubstitutionTestTags.option(SKIP)).performClick()
    tag(SubstitutionTestTags.SAVE).performClick()
    submit()
    compose.waitUntil { choices.uiState.value.saveStatus == SubstitutionSaveStatus.FAILED }
    tag(SubstitutionTestTags.RETRY).assertTextContains("Retry")
    tag(SubstitutionTestTags.STATUS)
        .assertTextEquals("Your order is placed, but some choices were not saved. You can retry.")
    tag(SubstitutionTestTags.RETRY).performClick()
    compose.waitUntil { choices.uiState.value.saveStatus == SubstitutionSaveStatus.SAVED }
    tag(SubstitutionTestTags.RETRY).assertDoesNotExist()
  }

  @Test
  fun lockedOrderShowsTheLockedTextWithoutRetry() {
    coEvery { substitutions.setPreference(any(), any(), any()) } returns
        RepositoryResult.Error(OrderError.PermissionDenied)
    show()
    tag(SubstitutionTestTags.row("milk")).performClick()
    tag(SubstitutionTestTags.option(SKIP)).performClick()
    tag(SubstitutionTestTags.SAVE).performClick()
    submit()
    compose.waitUntil { choices.uiState.value.saveStatus == SubstitutionSaveStatus.LOCKED }
    tag(SubstitutionTestTags.STATUS)
        .assertTextEquals(
            "Your substitution choices could not be saved because the order can no longer be " +
                "changed. Items without a saved choice use “Ask me first”."
        )
    tag(SubstitutionTestTags.RETRY).assertDoesNotExist()
  }

  @Test
  fun orderWithoutChoicesShowsNoStatusAndWritesNothing() {
    show()
    submit()
    compose.onNodeWithText("Your order is sent").assertExists()
    tag(SubstitutionTestTags.STATUS).assertDoesNotExist()
    confirmVerified(substitutions)
  }

  @Test
  fun rowIsDisabledWhenTheFormIsNotEditable() {
    show(displayedTrip = trip.copy(id = "trip-2"))
    tag(SubstitutionTestTags.row("milk")).assertIsNotEnabled()
  }

  @Test
  @Config(qualifiers = "fr-rCH-w412dp-h917dp-mdpi")
  fun rowIsLocalizedInFrench() {
    show()
    tag(SubstitutionTestTags.row("milk"))
        .assertTextContains("Si indisponible :")
        .assertTextContains("Me demander")
  }

  @Test
  fun photoAddedInTheSheetShowsOnTheRowAndSkipItDropsIt() {
    show()
    assertRowPhoto("milk", "Add photo")
    tag(SubstitutionTestTags.row("milk")).performClick()
    compose.onNodeWithText("Reference photo · optional").assertExists()
    compose.onNodeWithText("Only you and your Commando can see this photo.").assertExists()
    tag(SubstitutionTestTags.PHOTO_ADD).assertTextContains("Take or choose a photo").performClick()
    tag(SubstitutionTestTags.photoSource(camera = true)).assertTextContains("Take a photo")
    tag(SubstitutionTestTags.photoSource(camera = false)).performClick()
    tag(SubstitutionTestTags.photoSource(camera = false)).assertDoesNotExist()

    pickPhoto()
    tag(SubstitutionTestTags.PHOTO_REPLACE).assertExists()
    compose.onNodeWithText("Photo added").assertExists()
    tag(SubstitutionTestTags.SAVE).performClick()
    assertRowPhoto("milk", "Photo added")
    tag(SubstitutionTestTags.row("milk")).assertTextContains("Photo added")

    tag(SubstitutionTestTags.row("milk")).performClick()
    tag(SubstitutionTestTags.option(SKIP)).performClick()
    tag(SubstitutionTestTags.PHOTO_ADD).assertDoesNotExist()
    tag(SubstitutionTestTags.PHOTO_REPLACE).assertDoesNotExist()
    tag(SubstitutionTestTags.SAVE).performClick()
    assertRowPhoto("milk", "No photo needed")
  }

  @Test
  fun removeClearsThePhotoAndAnUnusablePhotoShowsAnError() {
    show()
    tag(SubstitutionTestTags.row("milk")).performClick()
    pickPhoto()
    tag(SubstitutionTestTags.PHOTO_REMOVE).assertTextContains("Remove photo").performClick()
    tag(SubstitutionTestTags.PHOTO_ADD).assertExists()
    encodePhoto = { error("Unreadable image") }
    pickPhoto()
    tag(SubstitutionTestTags.PHOTO_ERROR)
        .assertTextEquals("This photo could not be used. Try another one.")
  }

  @Test
  fun photoBeingPreparedDisablesSave() {
    encodePhoto = { awaitCancellation() }
    show()
    tag(SubstitutionTestTags.row("milk")).performClick()
    tag(SubstitutionTestTags.SAVE).assertIsEnabled()
    pickPhoto()
    tag(SubstitutionTestTags.PHOTO_PREPARING).assertTextContains("Preparing the photo…")
    tag(SubstitutionTestTags.SAVE).assertIsNotEnabled()
  }

  @Test
  fun placedOrderUploadsThePhoto() {
    coEvery { substitutions.saveReferencePhoto(any(), any(), any()) } returns
        RepositoryResult.Success(Unit)
    show()
    tag(SubstitutionTestTags.row("milk")).performClick()
    pickPhoto()
    tag(SubstitutionTestTags.SAVE).performClick()
    submit()
    compose.waitUntil { choices.uiState.value.saveStatus == SubstitutionSaveStatus.SAVED }
    coVerify(exactly = 1) { substitutions.saveReferencePhoto("order-1", "milk", jpeg) }
    confirmVerified(substitutions)
  }

  @Test
  @Config(qualifiers = "fr-rCH-w412dp-h917dp-mdpi")
  fun photoSectionIsLocalizedInFrench() {
    show()
    assertRowPhoto("milk", "Ajouter une photo")
    tag(SubstitutionTestTags.row("milk")).performClick()
    compose.onNodeWithText("Photo de référence · facultative").assertExists()
    tag(SubstitutionTestTags.PHOTO_ADD).assertTextContains("Prendre ou choisir une photo")
  }
}
