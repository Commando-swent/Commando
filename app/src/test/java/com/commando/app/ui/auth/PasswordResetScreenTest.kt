package com.commando.app.ui.auth

// AI assistance: Claude Code (#397).
import androidx.compose.ui.semantics.SemanticsProperties.LiveRegion
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthRepository
import com.commando.app.model.authentication.FakeAuthRepository
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PasswordResetScreenTest {
  @get:Rule val compose = createComposeRule()
  private val fake = FakeAuthRepository()
  private val requests = mutableListOf<String>()
  private val repository =
      object : AuthRepository by fake {
        override suspend fun sendPasswordResetEmail(email: String) =
            fake.sendPasswordResetEmail(email).also { requests += email }
      }

  private fun submitShows(error: AuthException?, text: String, substring: Boolean = false) {
    fake.sendPasswordResetEmailResult = error?.let { Result.failure(it) } ?: Result.success(Unit)
    compose.onNodeWithTag(PasswordResetTestTags.SUBMIT).performClick()
    compose
        .onNode(hasText(text, substring) and SemanticsMatcher.keyIsDefined(LiveRegion))
        .assertIsDisplayed()
  }

  @Test
  fun errorsUseResetWordingAndSendAgainResendsTheSameEmail() {
    val viewModel = PasswordResetViewModel(repository, "a@b.ch")
    compose.setContent { PasswordResetScreen(viewModel, {}) }
    compose.onNodeWithText("Use the email linked to your account.").assertIsDisplayed()
    submitShows(AuthException.Network(), "Check your connection and try again.")
    compose.onNodeWithTag(PasswordResetTestTags.SUBMIT).assertTextContains("Try again", true)
    submitShows(AuthException.TooManyRequests(), "Too many attempts. Please try again later.")
    val resetError = "Couldn’t send the reset email. Please try again." // not sign-in wording
    submitShows(AuthException.InvalidCredentials(), resetError)
    submitShows(AuthException.InvalidEmail(), "Enter a valid email address.")
    submitShows(null, "Open the link to choose a new password.", substring = true)
    compose.onNodeWithText("Send again").assertIsDisplayed()
    submitShows(AuthException.Unknown(), resetError)
    compose.onNodeWithTag(PasswordResetTestTags.CONFIRMATION).assertIsDisplayed()
    assertEquals(List(6) { "a@b.ch" }, requests)
  }

  @Test
  fun loadingDisablesTheFormAndIgnoresRepeatedClicks() {
    val gate = CompletableDeferred<Unit>()
    val slow =
        object : AuthRepository by fake {
          override suspend fun sendPasswordResetEmail(email: String): Result<Unit> {
            requests += email
            gate.await()
            return Result.success(Unit)
          }
        }
    val viewModel = PasswordResetViewModel(slow, "a@b.ch")
    compose.setContent { PasswordResetScreen(viewModel, {}) }
    compose.onNodeWithTag(PasswordResetTestTags.SUBMIT).performClick()
    compose.onNodeWithText("Sending…").assertIsDisplayed()
    compose.onNodeWithTag(PasswordResetTestTags.EMAIL).assertIsNotEnabled()
    compose.onNodeWithTag(PasswordResetTestTags.SUBMIT).assertIsNotEnabled().performClick()
    gate.complete(Unit)
    compose.onNodeWithTag(PasswordResetTestTags.CONFIRMATION).assertIsDisplayed()
    assertEquals(listOf("a@b.ch"), requests)
  }
}
