package com.commando.app.ui.auth

// AI assistance: Claude Code (#680).
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.commando.app.model.authentication.AuthRepository
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.theme.CommandoTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Registration regressions for the EPFL hint, enlarged fonts, small screens and TalkBack. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h915dp-mdpi")
class AuthAccessibilityTest {
  @get:Rule val compose = createComposeRule()
  private val fake = FakeAuthRepository()
  private val user = AuthUser("campus-user", email = "alex@epfl.ch")

  private fun show(repository: AuthRepository = fake, fontScale: Float = 1f) {
    val viewModel = AuthViewModel(repository, AuthMode.SIGN_UP)
    compose.setContent {
      CompositionLocalProvider(
          LocalDensity provides Density(LocalDensity.current.density, fontScale)
      ) {
        CommandoTheme { AuthRoute(viewModel, { null }, {}, {}, {}) }
      }
    }
  }

  private fun node(tag: String) = compose.onNodeWithTag(tag)

  private fun fillSignup() {
    node(AuthTestTags.FULL_NAME).performTextInput("Alex Martin")
    node(AuthTestTags.EMAIL).performTextInput("alex@epfl.ch")
    node(AuthTestTags.PASSWORD).performTextInput("secret123")
    node(AuthTestTags.CONFIRMATION).performTextInput("secret123")
  }

  @Test
  fun signupStatesTheEpflRequirementBeforeAnySubmission() {
    show()
    node(AuthTestTags.EMAIL).assertTextEquals("", "Your EPFL email")
    compose.onNodeWithText("Use your EPFL email (@epfl.ch)").assertIsDisplayed()
    node(AuthTestTags.TAB_LOGIN).performClick()
    compose.onNodeWithText("Use your EPFL email (@epfl.ch)").assertDoesNotExist()
  }

  @Test
  fun campusErrorReplacesTheHintInsteadOfRepeatingIt() {
    show()
    node(AuthTestTags.FULL_NAME).performTextInput("Alex Martin")
    node(AuthTestTags.EMAIL).performTextInput("alex@gmail.com")
    node(AuthTestTags.SUBMIT).performScrollTo().performClick()
    compose.onAllNodesWithText("Use your EPFL email (@epfl.ch)").assertCountEquals(1)
    node(AuthTestTags.EMAIL)
        .assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.Error,
                "Use your EPFL email (@epfl.ch)",
            )
        )
  }

  @Test
  // Native graphics measures real glyph widths, so enlarged labels wrap as they do on a phone.
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Config(qualifiers = "fr-rFR-w320dp-h480dp-mdpi")
  fun frenchCreateAccountStaysReachableAndUnclippedOnSmallScreenWithLargeFont() {
    fake.signUpWithEmailResult = Result.success(user)
    show(fontScale = 2f)
    fillSignup()
    listOf(
            AuthTestTags.TAB_LOGIN,
            AuthTestTags.TAB_SIGNUP,
            AuthTestTags.GOOGLE,
            AuthTestTags.SWITCH,
        )
        .forEach { assertLabelFits(it) }
    val submit = node(AuthTestTags.SUBMIT).performScrollTo().assertIsDisplayed()
    submit.assertTextEquals("Créer un compte")
    assertLabelFits(AuthTestTags.SUBMIT)
    submit.performClick()
    compose.runOnIdle { assertEquals(user, fake.currentUser) }
  }

  /** Every enlarged label inside [tag] must be laid out fully instead of being cut off. */
  private fun assertLabelFits(tag: String) {
    node(tag).performScrollTo()
    compose
        .onAllNodes(hasAnyAncestor(hasTestTag(tag)) and hasText("", substring = true), true)
        .fetchSemanticsNodes()
        .forEach { label ->
          val layouts = mutableListOf<TextLayoutResult>()
          label.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
          val l = layouts.single()
          assertFalse("$tag label is clipped", l.didOverflowHeight)
        }
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun wrappedButtonLabelLeavesRoomForTheArrow() {
    val label = "Créer un compte pour le campus"
    compose.setContent {
      CommandoTheme { Button({}, Modifier.width(160.dp).testTag("button")) { ForwardLabel(label) } }
    }
    val button = node("button").fetchSemanticsNode().boundsInRoot
    val text = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
    // The button's end padding and the gap before the arrow come after the label.
    val reserved = with(compose.density) { (24.dp + 8.dp).toPx() }
    assertTrue("no room left for the arrow", button.right - text.boundsInRoot.right > reserved)
  }

  @Test
  fun talkBackReadsLabelsOnceAndSkipsDecorativeGlyphs() {
    show()
    compose.onNode(hasText("Join your campus.") and isHeading()).assertExists()
    node(AuthTestTags.TAB_SIGNUP)
        .onParent()
        .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
    // Each field is announced by its own label; the visible caption is not a second stop.
    compose.onAllNodesWithText("Email").assertCountEquals(0)
    node(AuthTestTags.EMAIL).assertContentDescriptionEquals("Email")
    node(AuthTestTags.SUBMIT).assertTextEquals("Create account")
    node(AuthTestTags.GOOGLE).assertTextEquals("Continue with Google")
    node(AuthTestTags.BACK).assertTextEquals("Back")
    compose.onAllNodesWithText("→", substring = true).assertCountEquals(0)
    compose.onAllNodesWithText("←", substring = true).assertCountEquals(0)
  }

  @Test
  fun signupLoadingSaysTheAccountIsBeingCreated() {
    val gate = CompletableDeferred<Unit>()
    val delayed =
        object : AuthRepository by fake {
          override suspend fun signUpWithEmail(
              email: String,
              password: String,
              fullName: String?,
          ): Result<AuthUser> {
            gate.await()
            return Result.success(user)
          }
        }
    show(delayed)
    fillSignup()
    node(AuthTestTags.SUBMIT).performScrollTo().performClick()
    node(AuthTestTags.SUBMIT).assertTextEquals("Creating account…")
    compose.runOnIdle { gate.complete(Unit) }
  }
}
