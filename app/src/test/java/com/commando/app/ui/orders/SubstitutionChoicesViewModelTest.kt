package com.commando.app.ui.orders

// AI assistance: Claude Code.
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.SubstitutionPreference
import com.commando.app.model.SubstitutionPreference.ASK_ME
import com.commando.app.model.SubstitutionPreference.SKIP
import com.commando.app.model.preferenceFor
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.confirmVerified
import io.mockk.mockk
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

  private fun viewModel(lazyRepository: Lazy<SubstitutionRepository> = lazyOf(repository)) =
      SubstitutionChoicesViewModel(lazyRepository, placed)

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
}
