package com.commando.app.ui.auth

// AI assistance: OpenAI Codex (#529).
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.session.SessionRefreshDialog
import com.commando.app.ui.session.SessionRefreshTestTags
import com.commando.app.ui.theme.SampleAppTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Captures production verification/recovery UI with fake accounts; never sends real emails. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h830dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CampusVerificationScreenshotsTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test fun verificationEnglish() = verification("verify-email-en")

  @Test
  @Config(qualifiers = "fr-rFR-w412dp-h830dp-mdpi")
  fun verificationFrench() = verification("verify-email-fr")

  @Test fun recoveryEnglish() = recovery("session-recovery-en")

  @Test
  @Config(qualifiers = "fr-rFR-w412dp-h830dp-mdpi")
  fun recoveryFrench() = recovery("session-recovery-fr")

  private fun verification(name: String) {
    val vm = VerifyEmailViewModel(FakeAuthRepository(AuthUser("alex", email = "alex@epfl.ch")))
    compose.setContent { SampleAppTheme { VerifyEmailScreen(vm) {} } }
    compose
        .onNodeWithText(compose.activity.getString(R.string.verify_email_body))
        .assertIsDisplayed()
    compose
        .onNodeWithText(compose.activity.getString(R.string.verify_email_sent))
        .assertDoesNotExist()
    capture(name, compose.onNodeWithTag(VerifyEmailTestTags.SCREEN))
    compose.onNodeWithTag(VerifyEmailTestTags.CHECK).performClick()
    compose
        .onNodeWithText(
            compose.activity.getString(R.string.verify_email_not_verified, "alex@epfl.ch")
        )
        .assertExists()
    capture("$name-not-verified", compose.onNodeWithTag(VerifyEmailTestTags.SCREEN))
  }

  private fun recovery(name: String) {
    val pending = mutableStateOf(false)
    compose.setContent {
      SampleAppTheme { SessionRefreshDialog(pending.value) { pending.value = true } }
    }
    compose
        .onNodeWithText(compose.activity.getString(R.string.session_refresh_body))
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    compose
        .onNodeWithTag(SessionRefreshTestTags.RETRY)
        .assertIsEnabled()
        .assertHeightIsAtLeast(48.dp)
    capture(name, compose.onNodeWithTag(SessionRefreshTestTags.DIALOG))
    compose.onNodeWithTag(SessionRefreshTestTags.RETRY).performClick()
    compose.onNodeWithTag(SessionRefreshTestTags.RETRY).assertIsNotEnabled()
    compose
        .onNodeWithText(compose.activity.getString(R.string.session_refresh_retrying))
        .assertIsDisplayed()
    capture("$name-pending", compose.onNodeWithTag(SessionRefreshTestTags.DIALOG))
  }

  private fun capture(name: String, node: SemanticsNodeInteraction) {
    val file = File("build/reports/campus-verification/$name.png").apply { parentFile!!.mkdirs() }
    file.outputStream().use {
      node.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
    }
  }
}
