package com.commando.app.ui.auth

// AI assistance: Claude Code (#397).
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsProperties.LiveRegion
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.commando.app.R
import com.commando.app.model.authentication.AuthException
import com.commando.app.model.authentication.AuthRepository
import com.commando.app.model.authentication.FakeAuthRepository
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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

  private fun text(@StringRes id: Int) = RuntimeEnvironment.getApplication().getString(id)

  @Before
  fun showScreen() {
    val viewModel = PasswordResetViewModel(repository, "a@b.ch")
    compose.setContent { PasswordResetScreen(viewModel, {}) }
  }

  private fun submit(error: AuthException? = null) {
    fake.sendPasswordResetEmailResult = error?.let { Result.failure(it) } ?: Result.success(Unit)
    compose.onNodeWithTag(PasswordResetTestTags.SUBMIT).performClick()
  }

  /** Errors and the confirmation are announced through a polite live region. */
  private fun assertAnnounced(@StringRes id: Int) {
    compose
        .onNode(hasText(text(id)) and SemanticsMatcher.keyIsDefined(LiveRegion))
        .assertIsDisplayed()
  }

  @Test
  fun formShowsTheHelperText() {
    compose.onNodeWithText(text(R.string.auth_reset_help)).assertIsDisplayed()
  }

  @Test
  fun networkErrorIsAnnouncedAndTheButtonOffersARetry() {
    submit(AuthException.Network())
    assertAnnounced(R.string.auth_network_error)
    compose
        .onNodeWithTag(PasswordResetTestTags.SUBMIT)
        .assertTextEquals(text(R.string.auth_reset_retry))
  }

  @Test
  fun tooManyRequestsIsAnnounced() {
    submit(AuthException.TooManyRequests())
    assertAnnounced(R.string.auth_too_many_requests)
  }

  @Test
  fun invalidEmailFromTheServerIsAnnounced() {
    submit(AuthException.InvalidEmail())
    assertAnnounced(R.string.auth_invalid_email)
  }

  @Test
  fun signInErrorsUseTheResetWording() {
    submit(AuthException.InvalidCredentials())
    assertAnnounced(R.string.auth_reset_error)
  }

  @Test
  fun successShowsTheConfirmationAndOffersToSendAgain() {
    submit()
    assertAnnounced(R.string.auth_reset_sent_body)
    compose.onNodeWithText(text(R.string.auth_reset_send_again)).assertIsDisplayed()
  }

  @Test
  fun sendAgainResendsTheSameEmailAndAFailureKeepsTheConfirmation() {
    submit()
    submit(AuthException.Unknown())
    assertAnnounced(R.string.auth_reset_error)
    compose.onNodeWithTag(PasswordResetTestTags.CONFIRMATION).assertIsDisplayed()
    assertEquals(listOf("a@b.ch", "a@b.ch"), requests)
  }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PasswordResetScreenLoadingTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun loadingDisablesTheFormAndIgnoresRepeatedClicks() {
    val requests = mutableListOf<String>()
    val gate = CompletableDeferred<Unit>()
    val slow =
        object : AuthRepository by FakeAuthRepository() {
          override suspend fun sendPasswordResetEmail(email: String): Result<Unit> {
            requests += email
            gate.await()
            return Result.success(Unit)
          }
        }
    val viewModel = PasswordResetViewModel(slow, "a@b.ch")
    compose.setContent { PasswordResetScreen(viewModel, {}) }
    compose.onNodeWithTag(PasswordResetTestTags.SUBMIT).performClick()
    val sending = RuntimeEnvironment.getApplication().getString(R.string.auth_reset_sending)
    compose.onNodeWithText(sending).assertIsDisplayed()
    compose.onNodeWithTag(PasswordResetTestTags.EMAIL).assertIsNotEnabled()
    compose.onNodeWithTag(PasswordResetTestTags.SUBMIT).assertIsNotEnabled().performClick()
    gate.complete(Unit)
    compose.onNodeWithTag(PasswordResetTestTags.CONFIRMATION).assertIsDisplayed()
    assertEquals(listOf("a@b.ch"), requests)
  }
}
