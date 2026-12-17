package com.commando.app.ui.auth

// AI assistance: Claude Code.
import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.theme.CommandoTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** French sign-up is the longest auth page; its last link must fit on both sides of 880 dp. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AuthScreenFitTest {
  @get:Rule val compose = createComposeRule()

  @Test
  @Config(qualifiers = "fr-rFR-w393dp-h851dp-mdpi")
  fun frenchSignUp_fitsOnAStandardPhone() = assertSignUpFits()

  @Test
  @Config(qualifiers = "fr-rFR-w393dp-h881dp-mdpi")
  fun frenchSignUp_fitsJustAboveTheCompactBreakpoint() = assertSignUpFits()

  @Test
  @Config(qualifiers = "fr-rFR-w412dp-h915dp-mdpi")
  fun frenchSignUp_fitsOnTheFigmaHeight() = assertSignUpFits()

  private fun assertSignUpFits() {
    lateinit var view: View
    val viewModel = AuthViewModel(FakeAuthRepository())
    compose.setContent {
      view = LocalView.current
      CommandoTheme { AuthRoute(viewModel, { null }, {}, {}, {}) }
    }
    // A 48 dp status bar and a 24 dp navigation bar, as on a gesture-navigation phone.
    compose.runOnUiThread {
      val px = { dp: Int -> (dp * view.resources.displayMetrics.density).toInt() }
      ViewCompat.dispatchApplyWindowInsets(
          view,
          WindowInsetsCompat.Builder()
              .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, px(48), 0, 0))
              .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, px(24)))
              .build(),
      )
    }
    compose.onNodeWithTag("auth_tab_signup").performClick()
    compose.waitForIdle()

    val visibleBottom = compose.onRoot().getUnclippedBoundsInRoot().bottom - 24.dp
    val link = compose.onNodeWithTag("auth_switch").getUnclippedBoundsInRoot()
    assertTrue("${link.bottom} > $visibleBottom", link.bottom <= visibleBottom)
  }
}
