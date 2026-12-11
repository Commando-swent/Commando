package com.commando.app.ui.orders

// AI assistance: Claude Code; confirmed skips (#655).
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.model.MAX_REPLACEMENT_NAME_LENGTH
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.ShoppingChecklistLine
import com.commando.app.model.SubstitutionPreference
import com.commando.app.model.SubstitutionPreference.ASK_ME
import com.commando.app.model.SubstitutionPreference.SKIP
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Tests of [ReplacementProposalViewModel]: loading an item's orders and proposing (#655). */
class ReplacementProposalViewModelTest {
  @get:Rule val main = MainDispatcherRule()

  private val substitutions = mockk<SubstitutionRepository>()
  private val source = ProfilePhotoSource.Gallery(mockk())
  private val jpeg = byteArrayOf(1, 2, 3)
  private val milk =
      ShoppingChecklistItem(
          key = "coop:milk|Milk|250",
          storeId = "coop",
          productId = "coop:milk",
          name = "Milk",
          unitPriceCents = 250,
          requiredQuantity = 3,
          purchasedQuantity = 0,
          lines = listOf(ShoppingChecklistLine("early", 2), ShoppingChecklistLine("late", 1)),
      )

  private fun viewModel(encodePhoto: suspend (ProfilePhotoSource) -> ByteArray = { jpeg }) =
      ReplacementProposalViewModel(lazyOf(substitutions), encodePhoto)

  @Before
  fun setUp() {
    coEvery { substitutions.getPreferences("early") } returns RepositoryResult.Success(emptyMap())
    coEvery { substitutions.getPreferences("late") } returns
        RepositoryResult.Success(mapOf("coop:milk" to SKIP))
    coEvery { substitutions.loadReferencePhoto(any(), any()) } returns
        RepositoryResult.Success(null)
    coEvery { substitutions.loadReferencePhoto("early", "coop:milk") } returns
        RepositoryResult.Success(jpeg)
    coEvery { substitutions.loadReplacementPhoto(any(), any()) } returns
        RepositoryResult.Success(null)
  }

  /** Opens milk's sheet, starts a proposal for "early" and fills a valid form. */
  private fun ReplacementProposalViewModel.fillValidForm() {
    open(milk)
    main.dispatcher.scheduler.advanceUntilIdle()
    startProposal("early")
    attachPhoto(source)
    main.dispatcher.scheduler.advanceUntilIdle()
    setName(" Oat milk ")
    setPrice("2,5")
  }

  @Test
  fun open_loadsEachOrderChoiceAndPhoto() =
      runTest(main.dispatcher) {
        coEvery { substitutions.loadReplacementPhoto("late", "coop:milk") } returns
            RepositoryResult.Success(jpeg)
        val vm = viewModel()
        vm.open(milk)
        assertTrue(vm.uiState.value!!.loading)
        advanceUntilIdle()
        val sheet = vm.uiState.value!!
        assertFalse(sheet.loading)
        assertNull(sheet.error)
        val (early, late) = sheet.lines
        assertEquals("early", early.orderId)
        assertEquals(2, early.quantity)
        assertEquals(ASK_ME, early.preference)
        assertArrayEquals(jpeg, early.referencePhoto!!.bytes)
        assertFalse(early.replacementSent)
        assertEquals(SKIP, late.preference)
        assertNull(late.referencePhoto)
        assertTrue(late.replacementSent)
      }

  @Test
  fun loadError_isShownAndRefreshRetries() =
      runTest(main.dispatcher) {
        coEvery { substitutions.getPreferences("late") } returns
            RepositoryResult.Error(OrderError.NetworkError)
        val vm = viewModel()
        vm.open(milk)
        advanceUntilIdle()
        assertEquals(OrderError.NetworkError, vm.uiState.value!!.error)
        assertEquals(emptyList<ReplacementLine>(), vm.uiState.value!!.lines)

        coEvery { substitutions.getPreferences("late") } returns
            RepositoryResult.Success(emptyMap())
        vm.refresh()
        advanceUntilIdle()
        assertNull(vm.uiState.value!!.error)
        assertEquals(ReplacementLine("late", 1, ASK_ME), vm.uiState.value!!.lines[1])
      }

  @Test
  fun closingDropsALateLoad() =
      runTest(main.dispatcher) {
        val gate = CompletableDeferred<OrderResult<Map<String, SubstitutionPreference>>>()
        coEvery { substitutions.getPreferences("early") } coAnswers { gate.await() }
        val vm = viewModel()
        vm.open(milk)
        advanceUntilIdle()
        vm.close()
        gate.complete(RepositoryResult.Success(emptyMap()))
        advanceUntilIdle()
        assertNull(vm.uiState.value)
      }

  @Test
  fun form_canBeSentOnlyWithPhotoValidNameAndPriceUpToThePricePaid() =
      runTest(main.dispatcher) {
        val vm = viewModel()
        vm.fillValidForm()
        val form = vm.uiState.value!!.form!!
        assertEquals(250, form.sendablePriceCents(250))
        assertEquals(250, form.copy(price = "2.50").sendablePriceCents(250))
        assertEquals(0, form.copy(price = "0").sendablePriceCents(250))
        assertNull(form.copy(photo = null).sendablePriceCents(250))
        assertNull(form.copy(preparingPhoto = true).sendablePriceCents(250))
        assertNull(form.copy(sending = true).sendablePriceCents(250))
        assertNull(form.copy(name = "  ").sendablePriceCents(250))
        assertNull(form.copy(price = "2.51").sendablePriceCents(250))
        assertNull(form.copy(price = "two").sendablePriceCents(250))

        vm.setName("x".repeat(MAX_REPLACEMENT_NAME_LENGTH + 1))
        assertEquals(MAX_REPLACEMENT_NAME_LENGTH, vm.uiState.value!!.form!!.name.length)
      }

  @Test
  fun send_storesTheProposalAndShowsItOnItsLine() =
      runTest(main.dispatcher) {
        coEvery {
          substitutions.proposeReplacement("early", "coop:milk", " Oat milk ", 250, jpeg)
        } returns RepositoryResult.Success(Unit)
        val vm = viewModel()
        vm.fillValidForm()
        vm.send()
        assertTrue(vm.uiState.value!!.form!!.sending)
        advanceUntilIdle()
        coVerify(exactly = 1) {
          substitutions.proposeReplacement(any(), any(), any(), any(), any())
        }
        val sheet = vm.uiState.value!!
        assertNull(sheet.form)
        val (early, late) = sheet.lines
        assertTrue(early.replacementSent)
        assertEquals("Oat milk", early.proposedName)
        assertEquals(250, early.proposedPriceCents)
        assertFalse(late.replacementSent)
      }

  @Test
  fun failedSend_keepsTheFormWithItsError() =
      runTest(main.dispatcher) {
        coEvery { substitutions.proposeReplacement(any(), any(), any(), any(), any()) } returns
            RepositoryResult.Error(OrderError.PermissionDenied)
        val vm = viewModel()
        vm.fillValidForm()
        vm.send()
        advanceUntilIdle()
        val form = vm.uiState.value!!.form!!
        assertFalse(form.sending)
        assertEquals(OrderError.PermissionDenied, form.error)
        assertEquals(" Oat milk ", form.name)
      }

  @Test
  fun invalidFormIsNotSentAndASendingSheetStaysOpenUntilItsResult() =
      runTest(main.dispatcher) {
        val gate = CompletableDeferred<OrderResult<Unit>>()
        coEvery { substitutions.proposeReplacement(any(), any(), any(), any(), any()) } coAnswers
            {
              gate.await()
            }
        val vm = viewModel()
        vm.fillValidForm()
        vm.setPrice("9")
        vm.send()
        advanceUntilIdle()
        coVerify(exactly = 0) {
          substitutions.proposeReplacement(any(), any(), any(), any(), any())
        }
        vm.setPrice("2")
        vm.send()
        advanceUntilIdle()
        assertTrue(vm.uiState.value!!.saving)
        // The Commando sees whether the proposal was sent before the sheet can close.
        assertFalse(vm.close())
        gate.complete(RepositoryResult.Success(Unit))
        advanceUntilIdle()
        assertTrue(vm.uiState.value!!.lines.single { it.orderId == "early" }.replacementSent)
        assertFalse(vm.uiState.value!!.saving)
        assertTrue(vm.close())
        assertNull(vm.uiState.value)
      }

  @Test
  fun unusablePhotoKeepsThePreviousOneAndCancelDropsALateEncoding() =
      runTest(main.dispatcher) {
        var encode: suspend (ProfilePhotoSource) -> ByteArray = { jpeg }
        val vm = viewModel { encode(it) }
        vm.fillValidForm()
        encode = { error("unreadable") }
        vm.attachPhoto(source)
        advanceUntilIdle()
        val form = vm.uiState.value!!.form!!
        assertTrue(form.photoFailed)
        assertArrayEquals(jpeg, form.photo!!.bytes)

        val gate = CompletableDeferred<ByteArray>()
        encode = { gate.await() }
        vm.attachPhoto(source)
        assertTrue(vm.uiState.value!!.form!!.preparingPhoto)
        vm.cancelProposal()
        assertNull(vm.uiState.value!!.form)
        vm.startProposal("early")
        gate.complete(byteArrayOf(9))
        advanceUntilIdle()
        assertEquals(ReplacementForm("early"), vm.uiState.value!!.form)
      }

  @Test
  fun actionsWithoutAnOpenSheetOrFormChangeNothing() =
      runTest(main.dispatcher) {
        val vm = viewModel()
        vm.refresh()
        vm.startProposal("early")
        vm.cancelProposal()
        vm.setName("Oat milk")
        vm.attachPhoto(source)
        vm.send()
        assertNull(vm.uiState.value)

        vm.open(milk)
        advanceUntilIdle()
        vm.setPrice("2")
        vm.attachPhoto(source)
        vm.send()
        advanceUntilIdle()
        assertNull(vm.uiState.value!!.form)
        // Without a photo, a filled form is not sent.
        vm.startProposal("early")
        vm.setName("Oat milk")
        vm.setPrice("2")
        vm.send()
        advanceUntilIdle()
        coVerify(exactly = 0) {
          substitutions.proposeReplacement(any(), any(), any(), any(), any())
        }
      }

  @Test
  fun cancelledEncodingWhileTheFormIsOpenReportsAnUnusablePhoto() =
      runTest(main.dispatcher) {
        val vm = viewModel { throw CancellationException("encoder gave up") }
        vm.open(milk)
        advanceUntilIdle()
        vm.startProposal("early")
        vm.attachPhoto(source)
        advanceUntilIdle()
        val form = vm.uiState.value!!.form!!
        assertFalse(form.preparingPhoto)
        assertTrue(form.photoFailed)
      }

  @Test
  fun onlyAnAskMeLineWithoutAProposalOpensAForm() =
      runTest(main.dispatcher) {
        coEvery { substitutions.proposeReplacement(any(), any(), any(), any(), any()) } returns
            RepositoryResult.Success(Unit)
        val vm = viewModel()
        vm.open(milk)
        // Lines are not loaded yet.
        vm.startProposal("early")
        assertNull(vm.uiState.value!!.form)
        advanceUntilIdle()
        // "late" chose "Skip it"; "other" is not an order of this item.
        for (orderId in listOf("late", "other")) {
          vm.startProposal(orderId)
          assertNull(vm.uiState.value!!.form)
          assertFalse(vm.uiState.value!!.canPropose(orderId))
        }
        vm.startProposal("early")
        vm.attachPhoto(source)
        advanceUntilIdle()
        vm.setName("Oat milk")
        vm.setPrice("2")
        vm.send()
        advanceUntilIdle()
        // A second proposal for the same item is not offered.
        vm.startProposal("early")
        assertNull(vm.uiState.value!!.form)
      }

  @Test
  fun formCannotChangeWhileItIsBeingSent() =
      runTest(main.dispatcher) {
        coEvery { substitutions.getPreferences("late") } returns
            RepositoryResult.Success(emptyMap())
        val gate = CompletableDeferred<OrderResult<Unit>>()
        coEvery { substitutions.proposeReplacement(any(), any(), any(), any(), any()) } coAnswers
            {
              gate.await()
            }
        val vm = viewModel()
        vm.fillValidForm()
        vm.send()
        val sending = vm.uiState.value!!.form!!
        vm.cancelProposal()
        vm.startProposal("late")
        vm.setName("Rice milk")
        vm.setPrice("1")
        vm.attachPhoto(source)
        assertEquals(sending, vm.uiState.value!!.form)

        // The delayed result lands on its own line, and only then can another form open.
        gate.complete(RepositoryResult.Success(Unit))
        advanceUntilIdle()
        val (early, late) = vm.uiState.value!!.lines
        assertTrue(early.replacementSent)
        assertFalse(late.replacementSent)
        assertNull(vm.uiState.value!!.form)
        vm.startProposal("late")
        vm.setName("Rice milk")
        // Opening the same line again, while not sending, starts an empty form.
        vm.startProposal("late")
        assertEquals(ReplacementForm("late"), vm.uiState.value!!.form)
      }

  @Test
  fun confirmSkip_recordsOnlyASkipItLineOnceAndRetriesAfterAFailure() =
      runTest(main.dispatcher) {
        val gate = CompletableDeferred<OrderResult<Unit>>()
        coEvery { substitutions.skipItem("late", "coop:milk") } coAnswers { gate.await() }
        val vm = viewModel()
        vm.open(milk)
        // Before the sheet is loaded, and for an "Ask me" line, nothing is sent.
        vm.confirmSkip("late")
        advanceUntilIdle()
        vm.confirmSkip("early")
        vm.confirmSkip("unknown")
        vm.confirmSkip("late")
        vm.confirmSkip("late")
        advanceUntilIdle()
        assertTrue(vm.uiState.value!!.lines[1].skipping)
        gate.complete(RepositoryResult.Error(OrderError.NetworkError))
        advanceUntilIdle()
        val failed = vm.uiState.value!!.lines[1]
        assertFalse(failed.skipping)
        assertFalse(failed.skipped)
        assertEquals(OrderError.NetworkError, failed.skipError)
        coVerify(exactly = 1) { substitutions.skipItem(any(), any()) }

        coEvery { substitutions.skipItem("late", "coop:milk") } returns
            RepositoryResult.Success(Unit)
        vm.confirmSkip("late")
        advanceUntilIdle()
        val skipped = vm.uiState.value!!.lines[1]
        assertTrue(skipped.skipped)
        assertNull(skipped.skipError)
        assertEquals(vm.uiState.value!!.lines[0], vm.uiState.value!!.lines[0].copy(skipped = false))
        vm.confirmSkip("late")
        advanceUntilIdle()
        coVerify(exactly = 2) { substitutions.skipItem(any(), any()) }
      }

  @Test
  fun confirmSkip_keepsTheSheetOpenUntilTheSaveEnds() =
      runTest(main.dispatcher) {
        val gate = CompletableDeferred<OrderResult<Unit>>()
        coEvery { substitutions.skipItem("late", "coop:milk") } coAnswers { gate.await() }
        val vm = viewModel()
        vm.confirmSkip("late")
        vm.open(milk)
        advanceUntilIdle()
        vm.confirmSkip("late")
        assertTrue(vm.uiState.value!!.saving)
        // Closing now would reload the list before the skip is saved and hide a failure.
        assertFalse(vm.close())
        gate.complete(RepositoryResult.Error(OrderError.NetworkError))
        advanceUntilIdle()
        assertEquals(OrderError.NetworkError, vm.uiState.value!!.lines[1].skipError)
        assertTrue(vm.close())
        assertNull(vm.uiState.value)
      }
}
