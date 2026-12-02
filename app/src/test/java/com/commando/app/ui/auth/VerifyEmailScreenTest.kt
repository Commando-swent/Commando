package com.commando.app.ui.auth

// AI assistance: Claude Code (#529).
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthRepository
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w320dp-h640dp-mdpi")
class VerifyEmailScreenTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun unverifiedCheckDisplaysAccessibleFeedbackWithoutLeavingTheScreen() {
    val repository = FakeAuthRepository(AuthUser("alex", email = "alex@epfl.ch"))
    val viewModel = VerifyEmailViewModel(repository)
    compose.setContent { VerifyEmailScreen(viewModel) {} }
    compose.onNodeWithTag(VerifyEmailTestTags.CHECK).performScrollTo().performClick()
    compose
        .onNodeWithText("We couldn’t confirm alex@epfl.ch yet.", substring = true)
        .assertExists()
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    compose.onNodeWithTag(VerifyEmailTestTags.SCREEN).assertExists()
    compose.onNodeWithText("Verification email sent.").assertDoesNotExist()
  }

  @Test
  fun pendingResendIsLabelledAndDoesNotConfirmSendingBeforeSuccess() {
    val fake = FakeAuthRepository(AuthUser("alex", email = "alex@epfl.ch"))
    val gate = CompletableDeferred<Unit>()
    val repository =
        object : AuthRepository by fake {
          override suspend fun sendEmailVerification(): Result<Unit> {
            gate.await()
            return fake.sendEmailVerification()
          }
        }
    val viewModel = VerifyEmailViewModel(repository)
    compose.setContent { VerifyEmailScreen(viewModel) {} }
    compose.onNodeWithTag(VerifyEmailTestTags.RESEND).performScrollTo().performClick()
    compose.onNodeWithText("Sending…").assertExists()
    compose.onNodeWithTag(VerifyEmailTestTags.RESEND).assertIsNotEnabled()
    compose.onNodeWithTag(VerifyEmailTestTags.CHECK).assertIsNotEnabled()
    compose.onNodeWithText("Verification email sent.").assertDoesNotExist()
    gate.complete(Unit)
    compose.onNodeWithText("Verification email sent.").assertExists()
    compose.onNodeWithTag(VerifyEmailTestTags.RESEND).assertIsEnabled()
  }

  @Test
  fun resendOutcomesAreAnnouncedPolitely() {
    val repository = FakeAuthRepository(AuthUser("alex", email = "alex@epfl.ch"))
    val viewModel = VerifyEmailViewModel(repository)
    compose.setContent { VerifyEmailScreen(viewModel) {} }
    compose.onNodeWithText("Verification email sent.").assertDoesNotExist()
    val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
    compose.onNodeWithTag(VerifyEmailTestTags.RESEND).performScrollTo().performClick()
    compose.onNodeWithText("Verification email sent.").assert(polite)
    repository.sendEmailVerificationResult = Result.failure(AuthException.TooManyRequests())
    compose.onNodeWithTag(VerifyEmailTestTags.RESEND).performScrollTo().performClick()
    compose.onNodeWithText("Too many attempts. Please try again later.").assert(polite)
    compose.onNodeWithText("Verification email sent.").assertDoesNotExist()
  }

  @Test
  fun nonCampusSignOutFailureShowsErrorAndDoesNotNavigate() {
    val repository =
        FakeAuthRepository(AuthUser("alex", email = "alex@gmail.com", isEmailVerified = true))
    repository.signOutResult = Result.failure(AuthException.Network())
    var navigated = false
    val viewModel = VerifyEmailViewModel(repository)
    compose.setContent { VerifyEmailScreen(viewModel) { navigated = true } }
    compose.onNodeWithTag(VerifyEmailTestTags.OTHER_EMAIL).performScrollTo().performClick()
    compose.onNodeWithText("Check your connection and try again.").assertExists()
    compose.onNodeWithTag(VerifyEmailTestTags.SCREEN).assertExists()
    compose.runOnIdle { assertFalse(navigated) }
  }

  @Test
  fun pendingCheckIsLabelledAndFailuresKeepTheScreenUsable() {
    val fake = FakeAuthRepository(AuthUser("alex", email = "alex@epfl.ch"))
    val gate = CompletableDeferred<Unit>()
    val repository =
        object : AuthRepository by fake {
          override suspend fun reloadCurrentUser() = gate.await().let { fake.reloadCurrentUser() }
        }
    var signedOut = false
    val viewModel = VerifyEmailViewModel(repository)
    compose.setContent { VerifyEmailScreen(viewModel) { signedOut = true } }
    compose.onNodeWithTag(VerifyEmailTestTags.CHECK).performScrollTo().performClick()
    compose.onNodeWithText("Checking…").assertExists()
    compose.onNodeWithTag(VerifyEmailTestTags.RESEND).assertIsNotEnabled()
    fake.reloadCurrentUserResult = Result.failure(AuthException.Network())
    gate.complete(Unit)
    compose.onNodeWithText("Check your connection and try again.").assertExists()
    fake.signOutResult = Result.failure(AuthException.Unknown())
    compose.onNodeWithTag(VerifyEmailTestTags.OTHER_EMAIL).performScrollTo().performClick()
    compose.onNodeWithText("Unable to sign in. Please try again.").assertExists()
    compose.runOnIdle { assertFalse(signedOut) }
  }
}
