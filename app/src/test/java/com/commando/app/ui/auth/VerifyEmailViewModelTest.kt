package com.commando.app.ui.auth

// AI assistance: Claude Code (#529).
import com.commando.app.MainDispatcherRule
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class VerifyEmailViewModelTest {
  @get:Rule val main = MainDispatcherRule()
  private val user = AuthUser("alex", email = "alex@epfl.ch")
  private val repository = FakeAuthRepository(user)
  private val viewModel = VerifyEmailViewModel(repository)

  @Test
  fun actionsIgnoreDuplicateTapsAndReportEachOutcome() =
      runTest(main.dispatcher) {
        repository.sendEmailVerificationResult = Result.failure(AuthException.TooManyRequests())
        viewModel.resend()
        viewModel.resend()
        viewModel.checkVerified()
        assertFalse(viewModel.useDifferentEmail())
        advanceUntilIdle()
        assertEquals(1, repository.verificationEmailRequests)
        assertTrue(viewModel.uiState.value.error is AuthException.TooManyRequests)
        repository.sendEmailVerificationResult = Result.success(Unit)
        fun expect(notice: VerifyEmailNotice?, action: () -> Unit) {
          action()
          advanceUntilIdle()
          assertEquals(VerifyEmailUiState("alex@epfl.ch", notice = notice), viewModel.uiState.value)
        }
        expect(VerifyEmailNotice.SENT, viewModel::resend)
        expect(VerifyEmailNotice.NOT_VERIFIED, viewModel::checkVerified)
        repository.reloadCurrentUserResult = Result.success(user.copy(isEmailVerified = true))
        expect(null, viewModel::checkVerified)
        assertTrue(repository.currentUser!!.isEmailVerified)
      }

  @Test
  fun verifiedNonEpflAccountIsEligible() = runTest {
    val gmail = FakeAuthRepository(AuthUser("g", email = "g@gmail.com", isEmailVerified = true))
    val viewModel = VerifyEmailViewModel(gmail)
    viewModel.checkVerified()
    advanceUntilIdle()
    assertNull(viewModel.uiState.value.notice)
    assertNull(viewModel.uiState.value.error)
  }

  @Test
  fun nonEpflAccountCanSwitchAccount() {
    val gmail = FakeAuthRepository(AuthUser("g", email = "g@gmail.com"))
    val viewModel = VerifyEmailViewModel(gmail)
    gmail.signOutResult = Result.failure(AuthException.Unknown())
    assertFalse(viewModel.useDifferentEmail())
    assertTrue(viewModel.uiState.value.error is AuthException.Unknown)
    gmail.signOutResult = Result.success(Unit)
    assertTrue(viewModel.useDifferentEmail())
    assertNull(gmail.currentUser)
  }
}
