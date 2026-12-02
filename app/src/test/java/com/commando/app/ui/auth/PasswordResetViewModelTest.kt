package com.commando.app.ui.auth

// AI assistance: Claude Code (#397).
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthRepository
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PasswordResetViewModelTest {
  private val user = AuthUser("alex", email = "alex@epfl.ch")
  private val fake = FakeAuthRepository(user)
  private val requests = mutableListOf<String>()
  private var pending = CompletableDeferred(Unit)
  private val repository =
      object : AuthRepository by fake {
        override suspend fun sendPasswordResetEmail(email: String): Result<Unit> {
          requests += email
          pending.await()
          return fake.sendPasswordResetEmail(email)
        }
      }
  private val viewModel = PasswordResetViewModel(repository, initialEmail = " alex@epfl.ch ")

  @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

  @After fun tearDown() = Dispatchers.resetMain()

  private fun TestScope.submit(): PasswordResetUiState {
    viewModel.submit()
    advanceUntilIdle()
    return viewModel.uiState.value
  }

  @Test
  fun emptyEmailIsRequiredAndSendsNothing() = runTest {
    viewModel.updateEmail(" ")
    assertEquals(FieldError.REQUIRED, submit().emailError)
    assertTrue(requests.isEmpty())
  }

  @Test
  fun malformedEmailIsRejectedAndSendsNothing() = runTest {
    viewModel.updateEmail("alex@")
    assertEquals(FieldError.INVALID_EMAIL, submit().emailError)
    assertTrue(requests.isEmpty())
  }

  @Test
  fun anyAcceptedEmailGetsTheSameNeutralConfirmationAndKeepsTheSession() = runTest {
    // Firebase reports unknown accounts as success too, so the state cannot reveal them.
    assertEquals("alex@epfl.ch", submit().sentTo)
    viewModel.updateEmail("nobody@epfl.ch")
    assertEquals(PasswordResetUiState("nobody@epfl.ch", sentTo = "nobody@epfl.ch"), submit())
    assertEquals(listOf("alex@epfl.ch", "nobody@epfl.ch"), requests)
    assertEquals(user, fake.currentUser)
  }

  private fun TestScope.assertFailureShown(error: AuthException) {
    fake.sendPasswordResetEmailResult = Result.failure(error)
    with(submit()) {
      assertSame(error, this.error)
      assertNull(sentTo)
      assertFalse(isLoading)
    }
  }

  @Test fun networkFailureIsShown() = runTest { assertFailureShown(AuthException.Network()) }

  @Test
  fun tooManyRequestsFailureIsShown() = runTest {
    assertFailureShown(AuthException.TooManyRequests())
  }

  @Test fun unknownFailureIsShown() = runTest { assertFailureShown(AuthException.Unknown()) }

  @Test
  fun aFailedRequestCanBeRetried() = runTest {
    assertFailureShown(AuthException.Network())
    fake.sendPasswordResetEmailResult = Result.success(Unit)
    with(submit()) {
      assertNull(error)
      assertEquals("alex@epfl.ch", sentTo)
    }
  }

  @Test
  fun duplicateSubmissionsAndEditsAreIgnoredWhileLoading() = runTest {
    pending = CompletableDeferred()
    assertTrue(submit().isLoading)
    viewModel.updateEmail("other@epfl.ch")
    submit()
    assertEquals(listOf("alex@epfl.ch"), requests)
    pending.complete(Unit)
    advanceUntilIdle()
    assertEquals(" alex@epfl.ch ", viewModel.uiState.value.email)
    assertFalse(viewModel.uiState.value.isLoading)
  }

  @Test
  fun nonAuthFailuresBecomeUnknown() = runTest {
    val failing =
        object : AuthRepository by fake {
          override suspend fun sendPasswordResetEmail(email: String) =
              Result.failure<Unit>(IllegalStateException())
        }
    val viewModel = PasswordResetViewModel(failing, "alex@epfl.ch")
    viewModel.submit()
    advanceUntilIdle()
    assertTrue(viewModel.uiState.value.error is AuthException.Unknown)
  }
}
