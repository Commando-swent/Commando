package com.commando.app.ui.session

// AI assistance: OpenAI Codex.
import androidx.lifecycle.ViewModelStore
import com.commando.app.MainDispatcherRule
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthRepository
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionViewModelTest {
  private val alice = AuthUser("alice", email = "alice@epfl.ch")
  private val bob = AuthUser("bob", email = "bob@epfl.ch")
  private val store = ViewModelStore()

  @get:Rule val mainDispatcherRule = MainDispatcherRule()

  @After
  fun tearDown() {
    store.clear()
  }

  private fun createViewModel(repository: AuthRepository): SessionViewModel {
    return SessionViewModel(repository).also { store.put("session", it) }
  }

  @Test
  fun sessionChangeClearsThePreviousRefreshFailure() = runTest {
    val fake = FakeAuthRepository(FakeAuthRepository.campusUser("alice"))
    fake.reloadCurrentUserResult = Result.failure(AuthException.Network())
    val vm = createViewModel(fake)
    advanceUntilIdle()
    assertNotNull(vm.uiState.value.tokenRefreshError)
    fake.signOut()
    runCurrent()
    assertEquals(SessionUiState(), vm.uiState.value)
    fake.reloadCurrentUserResult = null
    fake.signInWithEmailResult = Result.success(FakeAuthRepository.campusUser("bob"))
    fake.signInWithEmail("", "")
    runCurrent()
    assertNull(vm.uiState.value.tokenRefreshError)
    assertFalse(vm.uiState.value.isRefreshingToken)
  }

  @Test
  fun retryDoesNotReloadASignedOutSession() = runTest {
    val fake = FakeAuthRepository()
    var calls = 0
    val repository =
        object : AuthRepository by fake {
          override suspend fun reloadCurrentUser() = fake.reloadCurrentUser().also { calls++ }
        }
    val vm = createViewModel(repository)
    runCurrent()
    vm.retryTokenRefresh()
    runCurrent()
    assertEquals(0, calls)
  }

  @Test
  fun retryDoesNotReloadAnIneligibleAccount() = runTest {
    val fake = FakeAuthRepository(alice)
    var calls = 0
    val repository =
        object : AuthRepository by fake {
          override suspend fun reloadCurrentUser() = fake.reloadCurrentUser().also { calls++ }
        }
    val vm = createViewModel(repository)
    runCurrent()
    vm.retryTokenRefresh()
    runCurrent()
    assertEquals(0, calls)
  }

  @Test
  fun failedRefreshRetriesSuccessfullyWithoutAnotherAuthEmission() = runTest {
    val fake = FakeAuthRepository(FakeAuthRepository.campusUser("alice"))
    var calls = 0
    val repository =
        object : AuthRepository by fake {
          override suspend fun reloadCurrentUser(): Result<AuthUser?> {
            calls++
            return if (calls == 1) Result.failure(AuthException.Network())
            else Result.success(fake.currentUser)
          }
        }
    val vm = createViewModel(repository)
    runCurrent()
    assertEquals(1, calls)
    advanceTimeBy(1_000)
    runCurrent()
    assertEquals(2, calls)
    vm.retryTokenRefresh()
    runCurrent()
    assertEquals(2, calls)
  }

  @Test
  fun persistentFailureStopsAfterThreeAttemptsAndAllowsExplicitRetry() = runTest {
    val fake = FakeAuthRepository(FakeAuthRepository.campusUser("alice"))
    var calls = 0
    var fail = true
    val repository =
        object : AuthRepository by fake {
          override suspend fun reloadCurrentUser(): Result<AuthUser?> {
            calls++
            fake.signInWithEmailResult =
                Result.success(FakeAuthRepository.campusUser("alice", "Reload $calls"))
            fake.signInWithEmail("", "")
            return if (fail) Result.failure(AuthException.Network())
            else Result.success(fake.currentUser)
          }
        }
    val vm = createViewModel(repository)
    advanceUntilIdle()
    assertEquals(3, calls)
    assertTrue(vm.uiState.value.tokenRefreshError is AuthException.Network)
    assertFalse(vm.uiState.value.isRefreshingToken)
    fail = false
    vm.retryTokenRefresh()
    assertTrue(vm.uiState.value.isRefreshingToken)
    runCurrent()
    assertEquals(4, calls)
    assertNull(vm.uiState.value.tokenRefreshError)
    assertFalse(vm.uiState.value.isRefreshingToken)
  }

  @Test
  fun signingOutAndBackIntoSameUidRefreshesAgain() = runTest {
    val user = FakeAuthRepository.campusUser("alice")
    val fake = FakeAuthRepository(user)
    var calls = 0
    val repository =
        object : AuthRepository by fake {
          override suspend fun reloadCurrentUser() = fake.reloadCurrentUser().also { calls++ }
        }
    val vm = createViewModel(repository)
    runCurrent()
    assertTrue(vm.signOut())
    runCurrent()
    fake.signInWithEmailResult = Result.success(user)
    fake.signInWithEmail("", "")
    runCurrent()
    assertEquals(2, calls)
  }

  @Test
  fun authReemissionAndManualRetryDoNotDuplicateAnActiveRefresh() = runTest {
    val user = FakeAuthRepository.campusUser("alice")
    val fake = FakeAuthRepository(user)
    val gate = CompletableDeferred<Unit>()
    var calls = 0
    val repository =
        object : AuthRepository by fake {
          override suspend fun reloadCurrentUser(): Result<AuthUser?> {
            calls++
            fake.signInWithEmailResult = Result.success(user.copy(displayName = "Updated"))
            fake.signInWithEmail("", "")
            gate.await()
            return Result.success(fake.currentUser)
          }
        }
    val vm = createViewModel(repository)
    runCurrent()
    vm.retryTokenRefresh()
    runCurrent()
    assertEquals(1, calls)
    gate.complete(Unit)
    runCurrent()
    vm.retryTokenRefresh()
    runCurrent()
    assertEquals(1, calls)
  }

  @Test fun oldRefreshCannotCompleteTheNewAccountsRefresh() = staleRefresh("bob")

  @Test fun oldRefreshCannotCompleteANewSessionWithTheSameUid() = staleRefresh("alice")

  private fun staleRefresh(nextUid: String) = runTest {
    val fake = FakeAuthRepository(FakeAuthRepository.campusUser("alice"))
    val oldGate = CompletableDeferred<Unit>()
    var calls = 0
    val repository =
        object : AuthRepository by fake {
          override suspend fun reloadCurrentUser(): Result<AuthUser?> {
            calls++
            if (calls == 1) {
              withContext(NonCancellable) { oldGate.await() }
              return Result.success(FakeAuthRepository.campusUser("alice"))
            }
            return Result.failure(AuthException.Network())
          }
        }
    val vm = createViewModel(repository)
    runCurrent()
    fake.signOut()
    runCurrent()
    fake.signInWithEmailResult = Result.success(FakeAuthRepository.campusUser(nextUid))
    fake.signInWithEmail("", "")
    runCurrent()
    oldGate.complete(Unit)
    advanceUntilIdle()
    assertEquals(nextUid, vm.uiState.value.user?.uid)
    assertEquals(4, calls)
    assertTrue(vm.uiState.value.tokenRefreshError is AuthException.Network)
    vm.retryTokenRefresh()
    runCurrent()
    assertEquals(5, calls)
    store.clear()
  }

  @Test
  fun refreshCancellationIsNotRetried() = runTest {
    val fake = FakeAuthRepository(FakeAuthRepository.campusUser("alice"))
    var calls = 0
    val repository =
        object : AuthRepository by fake {
          override suspend fun reloadCurrentUser(): Result<AuthUser?> {
            calls++
            throw CancellationException("cancelled")
          }
        }
    createViewModel(repository)
    advanceUntilIdle()
    assertEquals(1, calls)
  }

  @Test
  fun signedOutSessionIsAvailableImmediately() = runTest {
    val viewModel = createViewModel(FakeAuthRepository())
    assertEquals(SessionUiState(), viewModel.uiState.value)
    runCurrent()
    assertEquals(SessionUiState(), viewModel.uiState.value)
  }

  @Test
  fun eligibleAccountsRefreshTheirTokenOncePerSession() = runTest {
    val fake = FakeAuthRepository(alice)
    var reloads = 0
    val repository =
        object : AuthRepository by fake {
          override suspend fun reloadCurrentUser() = fake.reloadCurrentUser().also { reloads++ }
        }
    createViewModel(repository)
    runCurrent()
    assertEquals(0, reloads) // alice is not verified
    fake.reloadCurrentUserResult = Result.success(FakeAuthRepository.campusUser("bob", "Bob"))
    fake.signInWithEmailResult = Result.success(FakeAuthRepository.campusUser("bob"))
    fake.signInWithEmail("", "")
    runCurrent()
    assertEquals(1, reloads)
    assertEquals("Bob", fake.currentUser?.displayName)
  }

  @Test
  fun existingSessionIsAvailableBeforeCollectionStarts() = runTest {
    val viewModel = createViewModel(FakeAuthRepository(alice))
    assertEquals(alice, viewModel.uiState.value.user)
    runCurrent()
    assertEquals(alice, viewModel.uiState.value.user)
  }

  @Test
  fun observesSignInAccountChangesAndExternalSignOut() = runTest {
    val repository = FakeAuthRepository()
    val viewModel = createViewModel(repository)
    runCurrent()

    repository.signInWithEmailResult = Result.success(alice)
    repository.signInWithEmail("", "")
    runCurrent()
    assertEquals(alice, viewModel.uiState.value.user)

    repository.signInWithEmailResult = Result.success(bob)
    repository.signInWithEmail("", "")
    runCurrent()
    assertEquals(bob, viewModel.uiState.value.user)

    repository.signOut()
    runCurrent()
    assertEquals(SessionUiState(), viewModel.uiState.value)
  }

  @Test
  fun successfulSignOutClearsTheRepositoryAndObservedSession() = runTest {
    val repository = FakeAuthRepository(alice)
    val viewModel = createViewModel(repository)
    runCurrent()
    assertTrue(viewModel.signOut())
    runCurrent()
    assertNull(repository.currentUser)
    assertEquals(SessionUiState(), viewModel.uiState.value)
  }

  @Test
  fun failedSignOutPreservesSessionAndRetryCanSucceed() = runTest {
    val repository = FakeAuthRepository(alice)
    val viewModel = createViewModel(repository)
    val error = AuthException.Network()
    repository.signOutResult = Result.failure(error)
    assertFalse(viewModel.signOut())
    runCurrent()
    assertEquals(alice, repository.currentUser)
    assertEquals(alice, viewModel.uiState.value.user)
    assertSame(error, viewModel.uiState.value.signOutError)

    repository.signOutResult = Result.success(Unit)
    assertTrue(viewModel.signOut())
    runCurrent()
    assertEquals(SessionUiState(), viewModel.uiState.value)
  }

  @Test
  fun errorCanBeDismissedAndDoesNotCarryIntoAnotherAccount() = runTest {
    val repository = FakeAuthRepository(alice)
    val viewModel = createViewModel(repository)
    runCurrent()
    repository.signOutResult = Result.failure(AuthException.Network())
    viewModel.signOut()
    viewModel.clearSignOutError()
    assertEquals(SessionUiState(user = alice), viewModel.uiState.value)

    viewModel.signOut()
    repository.signInWithEmailResult = Result.success(bob)
    repository.signInWithEmail("", "")
    runCurrent()
    assertEquals(SessionUiState(user = bob), viewModel.uiState.value)
  }

  @Test
  fun thrownSignOutFailureIsReported() = runTest {
    val fake = FakeAuthRepository(alice)
    val failure = IllegalStateException("Provider failure")
    val repository =
        object : AuthRepository by fake {
          override fun signOut(): Result<Unit> = throw failure
        }
    val viewModel = createViewModel(repository)
    assertFalse(viewModel.signOut())
    assertEquals(alice, viewModel.uiState.value.user)
    assertSame(failure, viewModel.uiState.value.signOutError?.cause)
  }

  @Test
  fun signOutCancellationIsRethrown() = runTest {
    val fake = FakeAuthRepository(alice)
    val cancelledRepository =
        object : AuthRepository by fake {
          override fun signOut(): Result<Unit> = throw CancellationException()
        }
    val cancelledViewModel = createViewModel(cancelledRepository)
    assertThrows(CancellationException::class.java) { cancelledViewModel.signOut() }
    assertNull(cancelledViewModel.uiState.value.signOutError)
  }

  @Test
  fun clearingViewModelStopsSessionObservation() = runTest {
    val repository = FakeAuthRepository(alice)
    val viewModel = createViewModel(repository)
    runCurrent()
    store.clear()
    repository.signOut()
    runCurrent()
    assertEquals(alice, viewModel.uiState.value.user)
  }
}
