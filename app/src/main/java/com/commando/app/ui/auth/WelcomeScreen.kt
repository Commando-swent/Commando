package com.commando.app.ui.auth

// AI assistance: OpenAI Codex. Assets and layout from Figma Auth · 01 · Welcome.
// AI assistance: Claude Code for the decorative login arrow (#680).
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.commando.app.R
import com.commando.app.ui.theme.CommandoTheme

/** Stable selectors for the welcome destination and its authentication entry points. */
object WelcomeTestTags {
  const val SCREEN = "welcome_screen"
  const val LOGIN = "welcome_login"
  const val CREATE_ACCOUNT = "welcome_create_account"
}

/**
 * Public entry screen from Figma. The navigation owner opens the chosen authentication form.
 * Decorative artwork is excluded from accessibility; text and actions scroll with large fonts.
 *
 * @param onLogIn Opens the existing login form.
 * @param onCreateAccount Opens the existing sign-up form.
 * @param modifier Modifier applied to the screen root.
 */
@Composable
fun WelcomeScreen(onLogIn: () -> Unit, onCreateAccount: () -> Unit, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  BoxWithConstraints(
      modifier
          .fillMaxSize()
          .background(colors.background)
          .safeDrawingPadding()
          .testTag(WelcomeTestTags.SCREEN),
      contentAlignment = Alignment.TopCenter,
  ) {
    // Match the 915dp Figma canvas while keeping the actions visible on shorter displays.
    val topSpacing = (maxHeight - 855.dp).coerceIn(24.dp, 60.dp)
    // Below the Figma height, shrink the headline gap, then the bottom gap; the artwork absorbs
    // the rest so both actions stay on a typical phone screen without scrolling.
    val shortfall = (879.dp - maxHeight).coerceAtLeast(0.dp)
    val headlineGap = (56.dp - shortfall).coerceAtLeast(16.dp)
    val bottomGap = (48.dp - (shortfall - 40.dp).coerceAtLeast(0.dp)).coerceAtLeast(24.dp)
    val screenHeight = maxHeight
    Box(Modifier.widthIn(max = 460.dp).fillMaxWidth().clipToBounds()) {
      Image(
          painterResource(R.drawable.welcome_ellipse),
          null,
          // Export contains the 250 × 270 portion visible inside the Figma screen.
          Modifier.offset(x = 162.dp).size(width = 250.dp, height = 270.dp),
      )
      // The minimum height lets the artwork's weight fill the free space inside the scroll.
      Column(
          Modifier.fillMaxWidth().heightIn(min = screenHeight).verticalScroll(rememberScrollState())
      ) {
        Row(
            Modifier.padding(start = 24.dp, end = 24.dp, top = topSpacing),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Image(painterResource(R.drawable.welcome_logo), null, Modifier.size(38.dp))
          Text(
              stringResource(R.string.auth_brand),
              style =
                  MaterialTheme.typography.titleMedium.copy(
                      fontSize = 25.sp,
                      lineHeight = 32.sp,
                      letterSpacing = (-0.4).sp,
                  ),
          )
        }
        Spacer(Modifier.height(headlineGap))
        Column(
            Modifier.padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
          Text(
              buildAnnotatedString {
                append(stringResource(R.string.welcome_headline))
                append('\n')
                withStyle(SpanStyle(color = colors.primary)) {
                  append(stringResource(R.string.welcome_headline_accent))
                }
              },
              style =
                  MaterialTheme.typography.headlineLarge.copy(
                      fontSize = 48.sp,
                      lineHeight = 52.sp,
                      letterSpacing = (-1.4).sp,
                      fontWeight = FontWeight.ExtraBold,
                  ),
          )
          Text(
              stringResource(R.string.welcome_subtitle),
              color = colors.onSurfaceVariant,
              style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 26.sp),
          )
        }
        // The artwork takes the free height, anchored to the bottom: its transparent top goes
        // first on shorter screens, then the sky above the bag.
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).clipToBounds().zIndex(-1f)) {
          Image(
              painterResource(R.drawable.welcome_groceries),
              null,
              Modifier.fillMaxSize()
                  .wrapContentSize(Alignment.BottomCenter, unbounded = true)
                  .requiredSize(width = maxWidth, height = maxWidth * (380f / 412f)),
          )
        }
        Column(
            Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = bottomGap),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Button(
              onClick = onLogIn,
              shape = CircleShape,
              modifier =
                  Modifier.fillMaxWidth().heightIn(min = 60.dp).testTag(WelcomeTestTags.LOGIN),
          ) {
            ForwardLabel(stringResource(R.string.auth_login_action))
          }
          OutlinedButton(
              onClick = onCreateAccount,
              shape = CircleShape,
              border = BorderStroke(1.dp, colors.onSurface),
              colors =
                  ButtonDefaults.outlinedButtonColors(
                      containerColor = colors.surface,
                      contentColor = colors.onSurface,
                  ),
              modifier =
                  Modifier.fillMaxWidth()
                      .heightIn(min = 60.dp)
                      .testTag(WelcomeTestTags.CREATE_ACCOUNT),
          ) {
            Text(stringResource(R.string.welcome_create_account))
          }
        }
      }
    }
  }
}

/** Preview with the original Figma viewport. */
@Preview(name = "Auth · Welcome", widthDp = 412, heightDp = 915)
@Composable
private fun WelcomePreview() {
  CommandoTheme { WelcomeScreen({}, {}) }
}
