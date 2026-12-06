// AI assistance: Claude Code (#546); OpenAI Codex (review fixes).
package com.commando.app.ui.profile

import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.profile.UsualDeliveryLocationRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.Location
import com.commando.app.model.TripLocations
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UsualDeliveryLocationViewModelTest {
  @get:Rule val mainDispatcherRule = MainDispatcherRule()
  private val rolex = TripLocations.handoffPoints[0]
  private val ce = TripLocations.handoffPoints[4]

  /** In-memory repository; [gate] holds get() and [setResult] is what set() reports. */
  private class Repo(var stored: Location?) : UsualDeliveryLocationRepository {
    var gate = CompletableDeferred(Unit)
    var setResult: TripResult<Unit> = RepositoryResult.Success(Unit)

    override suspend fun get(): TripResult<Location?> {
      gate.await()
      return RepositoryResult.Success(stored)
    }

    override suspend fun set(location: Location?): TripResult<Unit> {
      if (setResult is RepositoryResult.Success) stored = location
      return setResult
    }
  }

  @Test
  fun loadsTheStoredPoint() = runTest {
    val vm = UsualDeliveryLocationViewModel(Repo(ce))
    advanceUntilIdle()
    assertEquals(UsualDeliveryLocationUiState(ce), vm.uiState.value)
  }

  @Test
  fun selectShowsAndSavesThePoint() = runTest {
    val repo = Repo(null)
    val vm = UsualDeliveryLocationViewModel(repo)
    advanceUntilIdle()
    vm.select(ce)
    assertEquals(UsualDeliveryLocationUiState(ce), vm.uiState.value)
    advanceUntilIdle()
    assertEquals(UsualDeliveryLocationUiState(ce), vm.uiState.value)
    assertEquals(ce, repo.stored)
  }

  @Test
  fun failedSaveRevertsAndFlagsTheError() = runTest {
    val repo = Repo(rolex).apply { setResult = RepositoryResult.Error(TripError.Unknown) }
    val vm = UsualDeliveryLocationViewModel(repo)
    advanceUntilIdle()
    vm.select(ce)
    advanceUntilIdle()
    assertEquals(UsualDeliveryLocationUiState(rolex, saveFailed = true), vm.uiState.value)
    assertEquals(rolex, repo.stored)
  }

  @Test
  fun clearRemovesThePointAndAnEarlierError() = runTest {
    val repo = Repo(rolex).apply { setResult = RepositoryResult.Error(TripError.Unknown) }
    val vm = UsualDeliveryLocationViewModel(repo)
    advanceUntilIdle()
    vm.select(ce)
    advanceUntilIdle()
    repo.setResult = RepositoryResult.Success(Unit)
    vm.select(null)
    advanceUntilIdle()
    assertEquals(UsualDeliveryLocationUiState(), vm.uiState.value)
    assertNull(repo.stored)
  }

  @Test
  fun aLateFailureNeverUndoesANewerChoice() = runTest {
    val firstSave = CompletableDeferred<Unit>()
    var saves = 0
    val repo =
        object : UsualDeliveryLocationRepository {
          override suspend fun get(): TripResult<Location?> = RepositoryResult.Success(null)

          override suspend fun set(location: Location?): TripResult<Unit> {
            if (saves++ > 0) return RepositoryResult.Success(Unit)
            withContext(NonCancellable) { firstSave.await() }
            return RepositoryResult.Error(TripError.Unknown)
          }
        }
    val vm = UsualDeliveryLocationViewModel(repo)
    advanceUntilIdle()
    vm.select(rolex)
    advanceUntilIdle()
    vm.select(ce)
    advanceUntilIdle()
    firstSave.complete(Unit)
    advanceUntilIdle()
    assertEquals(UsualDeliveryLocationUiState(ce), vm.uiState.value)
  }

  @Test
  fun choiceMadeWhileLoadingWinsOverTheStoredPoint() = runTest {
    val repo = Repo(rolex).apply { gate = CompletableDeferred() }
    val vm = UsualDeliveryLocationViewModel(repo)
    advanceUntilIdle()
    vm.select(ce)
    advanceUntilIdle()
    repo.gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(UsualDeliveryLocationUiState(ce), vm.uiState.value)
  }

  @Test
  fun cancelledIntermediateChoiceAndFailedLatestSaveRestoreThePersistedPoint() = runTest {
    val pending = CompletableDeferred<Unit>()
    val repo =
        object : UsualDeliveryLocationRepository {
          override suspend fun get(): TripResult<Location?> = RepositoryResult.Success(rolex)

          override suspend fun set(location: Location?): TripResult<Unit> {
            if (location == ce) pending.await()
            return RepositoryResult.Error(TripError.Unknown)
          }
        }
    val vm = UsualDeliveryLocationViewModel(repo)
    advanceUntilIdle()
    vm.select(ce)
    advanceUntilIdle()
    vm.select(TripLocations.handoffPoints[1])
    advanceUntilIdle()
    assertEquals(UsualDeliveryLocationUiState(rolex, saveFailed = true), vm.uiState.value)
  }

  @Test
  fun failedChoiceRestoresTheLastSuccessfulSave() = runTest {
    val repo = Repo(rolex)
    val vm = UsualDeliveryLocationViewModel(repo)
    advanceUntilIdle()
    vm.select(ce)
    advanceUntilIdle()
    repo.setResult = RepositoryResult.Error(TripError.Unknown)
    vm.select(null)
    advanceUntilIdle()
    assertEquals(UsualDeliveryLocationUiState(ce, saveFailed = true), vm.uiState.value)
  }

  @Test
  fun delayedLoadProvidesRollbackAfterAFailedChoice() = runTest {
    val repo =
        Repo(rolex).apply {
          gate = CompletableDeferred()
          setResult = RepositoryResult.Error(TripError.Unknown)
        }
    val vm = UsualDeliveryLocationViewModel(repo)
    vm.select(ce)
    advanceUntilIdle()
    repo.gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(UsualDeliveryLocationUiState(rolex, saveFailed = true), vm.uiState.value)
  }
}
