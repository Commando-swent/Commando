package com.commando.app.ui.orders

// AI assistance: Claude Code.
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.model.SubstitutionPreference
import com.commando.app.model.SubstitutionPreference.ASK_ME
import com.commando.app.model.SubstitutionPreference.SKIP
import com.commando.app.model.preferenceFor
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.confirmVerified
import io.mockk.mockk
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Tests of [SubstitutionChoicesViewModel]: the choices, the sheet draft and saving after placing
 * (#490).
 */
class SubstitutionChoicesViewModelTest {
  @get:Rule val main = MainDispatcherRule()

  private val placed = MutableStateFlow<Order?>(null)
  private val order =
      Order(
          "order-1",
          "trip-1",
          "requester",
          listOf(OrderItem("milk", "Milk", 220, 2), OrderItem("eggs", "Eggs", 400, 1)),
          150,
          OrderStatus.PENDING,
          Instant.parse("2030-01-01T12:00:00Z"),
      )
  private val repository = mockk<SubstitutionRepository>()
  private val source = ProfilePhotoSource.Gallery(mockk())
  private val jpeg = byteArrayOf(1, 2, 3)

  private fun viewModel(
      lazyRepository: Lazy<SubstitutionRepository> = lazyOf(repository),
      encodePhoto: suspend (ProfilePhotoSource) -> ByteArray = { jpeg },
      drafts: SubstitutionDrafts = SubstitutionDrafts(),
      placedOrder: Flow<Order?> = placed,
      tripId: String = "trip-1",
  ) = SubstitutionChoicesViewModel(lazyRepository, placedOrder, encodePhoto, drafts, tripId)

  private fun SubstitutionChoicesViewModel.choose(id: String, preference: SubstitutionPreference) {
    openSheet(id)
    selectPreference(preference)
    savePreference()
  }

  private fun fail(error: OrderError) = RepositoryResult.Error(error)

  @Test
  fun sheetDraft_isCommittedOnlyOnSaveAndDiscardedOnDismiss() =
      runTest(main.dispatcher) {
        val vm = viewModel()
        val initial = vm.uiState.value
        assertEquals(emptyMap<String, SubstitutionPreference>(), initial.preferences)
        assertNull(initial.sheet)
        assertEquals(SubstitutionSaveStatus.IDLE, initial.saveStatus)
        assertEquals(ASK_ME, initial.preferences.preferenceFor("anything"))

        vm.openSheet("milk")
        assertEquals(SubstitutionSheetState("milk", ASK_ME), vm.uiState.value.sheet)
        vm.selectPreference(SKIP)
        assertEquals(SKIP, vm.uiState.value.sheet?.preference)
        assertEquals(emptyMap<String, SubstitutionPreference>(), vm.uiState.value.preferences)
        vm.dismissSheet()
        assertNull(vm.uiState.value.sheet)
        assertEquals(emptyMap<String, SubstitutionPreference>(), vm.uiState.value.preferences)

        vm.choose("milk", SKIP)
        assertEquals(SKIP, vm.uiState.value.preferences["milk"])
        assertNull(vm.uiState.value.sheet)
        vm.openSheet("eggs")
        assertEquals(SubstitutionSheetState("eggs", ASK_ME), vm.uiState.value.sheet)
        vm.openSheet("milk")
        assertEquals(SubstitutionSheetState("milk", SKIP), vm.uiState.value.sheet)
      }

  @Test
  fun placingWithNothingToSave_writesNothingAndNeverResolvesTheRepository() =
      runTest(main.dispatcher) {
        val lazyRepository = lazy { mockk<SubstitutionRepository>() }
        val vm = viewModel(lazyRepository)
        vm.choose("milk", ASK_ME)
        vm.choose("bread", SKIP) // Not ordered.
        placed.value = order
        advanceUntilIdle()
        assertEquals(SubstitutionSaveStatus.IDLE, vm.uiState.value.saveStatus)
        assertFalse(lazyRepository.isInitialized())
      }

  @Test
  fun placing_writesOnlyOrderedSkipsOnceStartsThemTogetherAndFreezesTheChoices() =
      runTest(main.dispatcher) {
        val started = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        coEvery { repository.setPreference(any(), any(), any()) } coAnswers
            {
              started += secondArg<String>()
              gate.await()
              RepositoryResult.Success(Unit)
            }
        val vm = viewModel()
        vm.choose("milk", SKIP)
        vm.choose("eggs", SKIP)
        vm.choose("bread", SKIP) // Not ordered.
        vm.choose("rice", ASK_ME)
        vm.openSheet("milk")

        placed.value = order
        advanceUntilIdle()
        assertEquals(setOf("milk", "eggs"), started.toSet())
        assertEquals(SubstitutionSaveStatus.SAVING, vm.uiState.value.saveStatus)
        assertNull(vm.uiState.value.sheet)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(SubstitutionSaveStatus.SAVED, vm.uiState.value.saveStatus)
        coVerify(exactly = 1) { repository.setPreference("order-1", "milk", SKIP) }
        coVerify(exactly = 1) { repository.setPreference("order-1", "eggs", SKIP) }
        confirmVerified(repository)

        placed.value = order.copy(id = "order-2")
        placed.value = null
        advanceUntilIdle()
        vm.retrySave()
        vm.choose("milk", ASK_ME)
        advanceUntilIdle()
        confirmVerified(repository)
        assertEquals(SKIP, vm.uiState.value.preferences["milk"])
        assertNull(vm.uiState.value.sheet)
      }

  @Test
  fun failedWrite_failsThenRetryWritesOnlyThePendingOne() =
      runTest(main.dispatcher) {
        coEvery { repository.setPreference("order-1", "milk", SKIP) } returns
            RepositoryResult.Success(Unit)
        coEvery { repository.setPreference("order-1", "eggs", SKIP) } returnsMany
            listOf(fail(OrderError.NetworkError), RepositoryResult.Success(Unit))
        val vm = viewModel()
        vm.choose("milk", SKIP)
        vm.choose("eggs", SKIP)
        placed.value = order
        advanceUntilIdle()
        assertEquals(SubstitutionSaveStatus.FAILED, vm.uiState.value.saveStatus)
        vm.retrySave()
        advanceUntilIdle()
        assertEquals(SubstitutionSaveStatus.SAVED, vm.uiState.value.saveStatus)
        coVerify(exactly = 1) { repository.setPreference("order-1", "milk", SKIP) }
        coVerify(exactly = 2) { repository.setPreference("order-1", "eggs", SKIP) }
      }

  @Test
  fun notAuthenticated_isAFailureThatCanBeRetried() =
      runTest(main.dispatcher) {
        coEvery { repository.setPreference(any(), any(), any()) } returnsMany
            listOf(fail(OrderError.NotAuthenticated), RepositoryResult.Success(Unit))
        val vm = viewModel()
        vm.choose("milk", SKIP)
        placed.value = order
        advanceUntilIdle()
        assertEquals(SubstitutionSaveStatus.FAILED, vm.uiState.value.saveStatus)
        vm.retrySave()
        advanceUntilIdle()
        assertEquals(SubstitutionSaveStatus.SAVED, vm.uiState.value.saveStatus)
      }

  @Test
  fun permissionDenied_locksTheStatusAndRetryDoesNothing() =
      runTest(main.dispatcher) {
        coEvery { repository.setPreference("order-1", "milk", SKIP) } returns
            fail(OrderError.PermissionDenied)
        coEvery { repository.setPreference("order-1", "eggs", SKIP) } returns
            fail(OrderError.NetworkError)
        val vm = viewModel()
        vm.choose("milk", SKIP)
        vm.choose("eggs", SKIP)
        placed.value = order
        advanceUntilIdle()
        assertEquals(SubstitutionSaveStatus.LOCKED, vm.uiState.value.saveStatus)
        vm.retrySave()
        advanceUntilIdle()
        assertEquals(SubstitutionSaveStatus.LOCKED, vm.uiState.value.saveStatus)
        coVerify(exactly = 2) { repository.setPreference(any(), any(), any()) }
      }

  @Test
  fun repositoryThatCannotBeBuilt_failsThenRetryBuildsItAgain() =
      runTest(main.dispatcher) {
        coEvery { repository.setPreference(any(), any(), any()) } returns
            RepositoryResult.Success(Unit)
        var builds = 0
        val vm =
            viewModel(
                lazy {
                  if (builds++ == 0) error("Default FirebaseApp is not initialized") else repository
                }
            )
        vm.choose("milk", SKIP)
        placed.value = order
        advanceUntilIdle()
        assertEquals(SubstitutionSaveStatus.FAILED, vm.uiState.value.saveStatus)
        vm.retrySave()
        advanceUntilIdle()
        assertEquals(SubstitutionSaveStatus.SAVED, vm.uiState.value.saveStatus)
        coVerify(exactly = 1) { repository.setPreference("order-1", "milk", SKIP) }
      }

  @Test
  fun retryIsIgnoredWhenNothingFailed() =
      runTest(main.dispatcher) {
        val vm = viewModel()
        vm.retrySave()
        advanceUntilIdle()
        assertEquals(SubstitutionSaveStatus.IDLE, vm.uiState.value.saveStatus)
      }

  @Test
  fun pickedPhoto_isCommittedWithAskMeAndShownAgainWhenTheSheetReopens() =
      runTest(main.dispatcher) {
        val vm = viewModel()
        vm.openSheet("milk")
        vm.attachPhoto(source)
        advanceUntilIdle()
        val draft = vm.uiState.value.sheet!!
        assertArrayEquals(jpeg, draft.photo?.bytes)
        assertFalse(draft.preparingPhoto)
        assertTrue(vm.uiState.value.photos.isEmpty())

        vm.savePreference()
        val photo = vm.uiState.value.photos["milk"]
        assertArrayEquals(jpeg, photo?.bytes)
        vm.openSheet("milk")
        assertSame(photo, vm.uiState.value.sheet?.photo)
        vm.openSheet("eggs")
        assertNull(vm.uiState.value.sheet?.photo)
      }

  @Test
  fun removedPhotoOrSkipIt_dropsTheItemsPhoto() =
      runTest(main.dispatcher) {
        val vm = viewModel()
        listOf("milk", "eggs").forEach {
          vm.openSheet(it)
          vm.attachPhoto(source)
          advanceUntilIdle()
          vm.savePreference()
        }
        vm.openSheet("milk")
        vm.removePhoto()
        vm.savePreference()
        vm.choose("eggs", SKIP)
        assertTrue(vm.uiState.value.photos.isEmpty())
      }

  @Test
  fun unusablePhoto_isReportedAndKeepsThePreviousOne() =
      runTest(main.dispatcher) {
        var fail = false
        val vm = viewModel(encodePhoto = { if (fail) error("Unreadable image") else jpeg })
        vm.openSheet("milk")
        vm.attachPhoto(source)
        advanceUntilIdle()
        fail = true
        vm.attachPhoto(source)
        advanceUntilIdle()
        val draft = vm.uiState.value.sheet!!
        assertTrue(draft.photoFailed)
        assertArrayEquals(jpeg, draft.photo?.bytes)
        vm.removePhoto()
        assertFalse(vm.uiState.value.sheet!!.photoFailed)
      }

  @Test
  fun cancelledEncoding_isNotReportedAsAnUnusablePhoto() =
      runTest(main.dispatcher) {
        val vm = viewModel(encodePhoto = { throw CancellationException("Screen closed") })
        vm.openSheet("milk")
        vm.attachPhoto(source)
        advanceUntilIdle()
        val draft = vm.uiState.value.sheet!!
        assertFalse(draft.photoFailed)
        assertNull(draft.photo)
      }

  @Test
  fun photoActions_withoutAnOpenSheet_changeNothing() =
      runTest(main.dispatcher) {
        val vm = viewModel()
        vm.attachPhoto(source)
        vm.removePhoto()
        advanceUntilIdle()
        assertEquals(SubstitutionChoicesUiState(), vm.uiState.value)
      }

  @Test
  fun photoStillPreparing_blocksSaveAndALateResultIsDropped() =
      runTest(main.dispatcher) {
        val encoding = CompletableDeferred<ByteArray>()
        val vm = viewModel(encodePhoto = { encoding.await() })
        vm.openSheet("milk")
        vm.attachPhoto(source)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.sheet!!.preparingPhoto)
        vm.savePreference()
        assertEquals("milk", vm.uiState.value.sheet?.productId)

        vm.dismissSheet()
        vm.openSheet("milk")
        encoding.complete(jpeg)
        advanceUntilIdle()
        assertNull(vm.uiState.value.sheet?.photo)
        assertFalse(vm.uiState.value.sheet!!.preparingPhoto)
        assertTrue(vm.uiState.value.photos.isEmpty())
      }

  @Test
  fun olderEncodingFinishingLast_cannotReplaceTheNewerPhoto() =
      runTest(main.dispatcher) {
        val newer = ProfilePhotoSource.Gallery(mockk())
        val encodings =
            mapOf<ProfilePhotoSource, CompletableDeferred<ByteArray>>(
                source to CompletableDeferred(),
                newer to CompletableDeferred(),
            )
        val vm = viewModel(encodePhoto = { encodings.getValue(it).await() })
        vm.openSheet("milk")
        vm.attachPhoto(source)
        vm.attachPhoto(newer)
        advanceUntilIdle()

        val newerJpeg = byteArrayOf(4, 5, 6)
        encodings.getValue(newer).complete(newerJpeg)
        advanceUntilIdle()
        encodings.getValue(source).complete(jpeg)
        advanceUntilIdle()
        val draft = vm.uiState.value.sheet!!
        assertArrayEquals(newerJpeg, draft.photo?.bytes)
        assertFalse(draft.preparingPhoto)
      }

  @Test
  fun photoRemovedWhileEncoding_staysRemoved() =
      runTest(main.dispatcher) {
        val encoding = CompletableDeferred<ByteArray>()
        val vm = viewModel(encodePhoto = { encoding.await() })
        vm.openSheet("milk")
        vm.attachPhoto(source)
        advanceUntilIdle()
        vm.removePhoto()

        encoding.complete(jpeg)
        advanceUntilIdle()
        val draft = vm.uiState.value.sheet!!
        assertNull(draft.photo)
        assertFalse(draft.preparingPhoto)
        vm.savePreference()
        assertTrue(vm.uiState.value.photos.isEmpty())
      }

  @Test
  fun placing_uploadsOrderedPhotosOnceAndRetryUploadsOnlyTheFailedOne() =
      runTest(main.dispatcher) {
        coEvery { repository.setPreference("order-1", "eggs", SKIP) } returns
            RepositoryResult.Success(Unit)
        coEvery { repository.saveReferencePhoto("order-1", "milk", jpeg) } returnsMany
            listOf(fail(OrderError.NetworkError), RepositoryResult.Success(Unit))
        val vm = viewModel()
        listOf("milk", "bread").forEach { // Bread is not ordered.
          vm.openSheet(it)
          vm.attachPhoto(source)
          advanceUntilIdle()
          vm.savePreference()
        }
        vm.choose("eggs", SKIP)
        placed.value = order
        advanceUntilIdle()
        assertEquals(SubstitutionSaveStatus.FAILED, vm.uiState.value.saveStatus)
        vm.retrySave()
        advanceUntilIdle()
        assertEquals(SubstitutionSaveStatus.SAVED, vm.uiState.value.saveStatus)
        coVerify(exactly = 2) { repository.saveReferencePhoto("order-1", "milk", jpeg) }
        coVerify(exactly = 1) { repository.setPreference("order-1", "eggs", SKIP) }
        confirmVerified(repository)

        vm.openSheet("eggs")
        vm.attachPhoto(source)
        advanceUntilIdle()
        assertNull(vm.uiState.value.sheet)
      }

  @Test
  fun newReviewAfterALostResponse_keepsTheChoicesAndSavesThemWhenTheRetryPlaces() =
      runTest(main.dispatcher) {
        // The first Review's submit was committed but its response was lost: it never places.
        coEvery { repository.saveReferencePhoto("order-1", "milk", jpeg) } returns
            RepositoryResult.Success(Unit)
        coEvery { repository.setPreference("order-1", "eggs", SKIP) } returns
            RepositoryResult.Success(Unit)
        val drafts = SubstitutionDrafts()
        val first = viewModel(drafts = drafts, placedOrder = MutableStateFlow(null))
        first.openSheet("milk")
        first.attachPhoto(source)
        advanceUntilIdle()
        first.savePreference()
        first.choose("eggs", SKIP)
        assertTrue(viewModel(drafts = drafts, tripId = "trip-2").uiState.value.photos.isEmpty())

        // Review is left and reopened; its retry recovers the same order.
        val reopened = viewModel(drafts = drafts)
        assertArrayEquals(jpeg, reopened.uiState.value.photos["milk"]?.bytes)
        assertEquals(SKIP, reopened.uiState.value.preferences["eggs"])
        placed.value = order
        advanceUntilIdle()

        assertEquals(SubstitutionSaveStatus.SAVED, reopened.uiState.value.saveStatus)
        coVerify(exactly = 1) { repository.saveReferencePhoto("order-1", "milk", jpeg) }
        coVerify(exactly = 1) { repository.setPreference("order-1", "eggs", SKIP) }
        assertEquals(SubstitutionDraft(), drafts["trip-1"])
      }
}
