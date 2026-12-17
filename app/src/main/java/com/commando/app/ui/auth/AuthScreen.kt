package com.commando.app.ui.auth

// AI assistance: Claude Code for the forgot-password entry (#397) and the accessibility and
// EPFL-email fixes (#680).
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.Credential
import com.commando.app.R
import com.commando.app.model.authentication.AuthUser
import com.commando.app.ui.components.isCompactHeight
import com.commando.app.ui.theme.CommandoTheme
import kotlinx.coroutines.flow.first

// Minimum sizes: controls grow with the system font scale instead of cutting off wrapped labels.
private val TAB_MIN_HEIGHT: Dp = 48.dp
private val TAB_LABEL_PADDING: Dp = 8.dp
internal val AUTH_ACTION_MIN_HEIGHT: Dp = 56.dp

/** Stable selectors for the authentication form. */
object AuthTestTags {
  const val BACK = "auth_back"
  const val TAB_LOGIN = "auth_tab_login"
  const val TAB_SIGNUP = "auth_tab_signup"
  const val FULL_NAME = "auth_full_name"
  const val EMAIL = "auth_email"
  const val PASSWORD = "auth_password"
  const val CONFIRMATION = "auth_confirmation"
  const val SUBMIT = "auth_submit"
  const val GOOGLE = "auth_google"
  const val SWITCH = "auth_switch"
  const val FORGOT_PASSWORD = "auth_forgot_password"
}

/** The navigation owner supplies the ViewModel, Google account picker and destination callbacks. */
@Composable
fun AuthRoute(
    viewModel: AuthViewModel,
    requestGoogleCredential: suspend () -> Credential?,
    onAuthenticated: (AuthUser) -> Unit,
    onBack: () -> Unit,
    onForgotPassword: () -> Unit,
) {
  val state by viewModel.uiState.collectAsState()
  val currentOnAuthenticated by rememberUpdatedState(onAuthenticated)
  LaunchedEffect(state.user) { state.user?.let { currentOnAuthenticated(it) } }
  BackHandler { if (!state.isLoading && state.user == null) onBack() }
  AuthScreen(
      state,
      AuthScreenActions(
          viewModel::updateFullName,
          viewModel::updateEmail,
          viewModel::updatePassword,
          viewModel::updateConfirmation,
          viewModel::switchMode,
          viewModel::submitEmail,
          { viewModel.signInWithGoogle(requestGoogleCredential) },
          onBack,
          onForgotPassword,
      ),
  )
}

internal data class AuthScreenActions(
    val onFullNameChange: (String) -> Unit,
    val onEmailChange: (String) -> Unit,
    val onPasswordChange: (String) -> Unit,
    val onConfirmationChange: (String) -> Unit,
    val onModeChange: (AuthMode) -> Unit,
    val onSubmit: () -> Unit,
    val onGoogle: () -> Unit,
    val onBack: () -> Unit,
    val onForgotPassword: () -> Unit,
)

@Composable
internal fun AuthScreen(state: AuthUiState, actions: AuthScreenActions) {
  val signup = state.mode == AuthMode.SIGN_UP
  val enabled = !state.isLoading && state.user == null
  val colors = MaterialTheme.colorScheme
  val focus = LocalFocusManager.current
  // Phones shorter than the 915dp Figma canvas drop the brand row and tighten the gaps so the
  // whole sign-up form, Google included, fits without scrolling. Taller windows do the same once
  // the content overflows (French sign-up), and stay compact so the layout cannot flip back.
  // An open keyboard is ignored: it would otherwise drop the brand row while typing.
  val scroll = rememberScrollState()
  val ime = WindowInsets.ime
  val density = LocalDensity.current
  var overflowed by remember { mutableStateOf(false) }
  LaunchedEffect(scroll) {
    snapshotFlow { scroll.maxValue > 0 && ime.getBottom(density) == 0 }.first { it }
    overflowed = true
  }
  val compact = isCompactHeight() || overflowed
  val gap = if (compact) 6.dp else 10.dp
  val submit = {
    focus.clearFocus()
    actions.onSubmit()
  }
  Box(
      Modifier.fillMaxSize().background(colors.background).safeDrawingPadding().imePadding(),
      contentAlignment = Alignment.TopCenter,
  ) {
    Column(
        Modifier.widthIn(max = 460.dp)
            .fillMaxWidth()
            .verticalScroll(scroll)
            .padding(horizontal = 24.dp, vertical = if (compact) 12.dp else 24.dp),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
      AuthHeader(
          stringResource(if (signup) R.string.auth_signup_title else R.string.auth_login_title),
          stringResource(
              if (signup) R.string.auth_signup_subtitle else R.string.auth_login_subtitle
          ),
          enabled,
          actions.onBack,
          compact = compact,
      )
      AuthModeTabs(state.mode, enabled, actions.onModeChange)
      AuthForm(state, actions, enabled, submit, if (compact) 8.dp else 12.dp)
      AuthAlternativeActions(signup, enabled, actions)
    }
  }
}

/**
 * Brand row, back button and title, shared by the auth and password reset screens. [compact] drops
 * the brand row and shrinks the title so a long one (French sign-up) stays on one line.
 */
@Composable
internal fun AuthHeader(
    title: String,
    subtitle: String,
    enabled: Boolean,
    onBack: () -> Unit,
    compact: Boolean = false,
) {
  val colors = MaterialTheme.colorScheme
  if (!compact)
      Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Image(painterResource(R.drawable.home_logo), null, Modifier.size(32.dp))
        Text(stringResource(R.string.auth_brand), style = MaterialTheme.typography.titleMedium)
      }
  TextButton(
      onClick = onBack,
      enabled = enabled,
      modifier = Modifier.testTag(AuthTestTags.BACK),
      contentPadding = PaddingValues(0.dp),
  ) {
    BackLabel(
        stringResource(R.string.auth_back),
        colors.onSurfaceVariant,
        MaterialTheme.typography.labelMedium,
    )
  }
  Text(
      title,
      Modifier.semantics { heading() },
      style =
          MaterialTheme.typography.headlineLarge.let {
            if (compact) it.copy(fontSize = 28.sp, lineHeight = 36.sp) else it
          },
  )
  Text(subtitle, color = colors.onSurfaceVariant)
}

@Composable
private fun AuthModeTabs(mode: AuthMode, enabled: Boolean, onModeChange: (AuthMode) -> Unit) {
  val colors = MaterialTheme.colorScheme
  Row(
      Modifier.fillMaxWidth()
          .heightIn(min = TAB_MIN_HEIGHT)
          .height(IntrinsicSize.Min)
          .background(colors.surface, RoundedCornerShape(100.dp))
          .padding(4.dp)
          .selectableGroup(),
      horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    AuthMode.entries.forEach { option ->
      val selected = mode == option
      Box(
          Modifier.weight(1f)
              .fillMaxHeight()
              .background(
                  if (selected) colors.secondaryContainer else colors.surface,
                  RoundedCornerShape(100.dp),
              )
              .selectable(
                  selected,
                  enabled = enabled,
                  role = Role.Tab,
                  onClick = { onModeChange(option) },
              )
              .testTag(
                  if (option == AuthMode.LOGIN) AuthTestTags.TAB_LOGIN else AuthTestTags.TAB_SIGNUP
              ),
          contentAlignment = Alignment.Center,
      ) {
        Text(
            stringResource(
                if (option == AuthMode.LOGIN) R.string.auth_login else R.string.auth_signup
            ),
            Modifier.padding(vertical = TAB_LABEL_PADDING),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelMedium,
        )
      }
    }
  }
}

@Composable
private fun AuthForm(
    state: AuthUiState,
    actions: AuthScreenActions,
    enabled: Boolean,
    submit: () -> Unit,
    gap: Dp,
) {
  val signup = state.mode == AuthMode.SIGN_UP
  Column(verticalArrangement = Arrangement.spacedBy(gap)) {
    if (signup)
        AuthField(
            state.fullName,
            actions.onFullNameChange,
            R.string.auth_full_name,
            R.string.auth_full_name_hint,
            AuthTestTags.FULL_NAME,
            state.fullNameError,
            enabled,
            password = false,
            done = false,
            keyboard =
                KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    keyboardType = KeyboardType.Text,
                ),
            onSubmit = submit,
        )
    AuthField(
        state.email,
        actions.onEmailChange,
        R.string.auth_email,
        R.string.auth_email_hint,
        AuthTestTags.EMAIL,
        state.emailError,
        enabled,
        password = false,
        done = false,
        onSubmit = submit,
        supportingText = if (signup) R.string.auth_campus_email_required else null,
    )
    AuthField(
        state.password,
        actions.onPasswordChange,
        R.string.auth_password,
        R.string.auth_password_hint,
        AuthTestTags.PASSWORD,
        state.passwordError,
        enabled,
        password = true,
        done = !signup,
        onSubmit = submit,
    )
    if (!signup)
        TextButton(
            onClick = actions.onForgotPassword,
            enabled = enabled,
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.testTag(AuthTestTags.FORGOT_PASSWORD),
        ) {
          Text(
              stringResource(R.string.auth_forgot_password),
              color = MaterialTheme.colorScheme.primary,
              style = MaterialTheme.typography.bodySmall,
          )
        }
    if (signup)
        AuthField(
            state.confirmation,
            actions.onConfirmationChange,
            R.string.auth_confirmation,
            R.string.auth_confirmation_hint,
            AuthTestTags.CONFIRMATION,
            state.confirmationError,
            enabled,
            password = true,
            done = true,
            onSubmit = submit,
        )
    state.authError?.let { AuthError(stringResource(it.messageResource())) }
    Button(
        onClick = submit,
        enabled = enabled,
        modifier =
            Modifier.fillMaxWidth()
                .heightIn(min = AUTH_ACTION_MIN_HEIGHT)
                .testTag(AuthTestTags.SUBMIT),
    ) {
      when {
        state.isLoading -> {
          CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
          Spacer(Modifier.width(12.dp))
          Text(stringResource(if (signup) R.string.auth_creating else R.string.auth_loading))
        }
        else ->
            ForwardLabel(
                stringResource(if (signup) R.string.auth_create else R.string.auth_login_action)
            )
      }
    }
  }
}

@Composable
private fun AuthAlternativeActions(signup: Boolean, enabled: Boolean, actions: AuthScreenActions) {
  val colors = MaterialTheme.colorScheme
  Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    HorizontalDivider(Modifier.weight(1f), color = colors.outlineVariant)
    Text(
        stringResource(R.string.auth_or),
        color = colors.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
    HorizontalDivider(Modifier.weight(1f), color = colors.outlineVariant)
  }
  OutlinedButton(
      onClick = actions.onGoogle,
      enabled = enabled,
      modifier =
          Modifier.fillMaxWidth()
              .heightIn(min = AUTH_ACTION_MIN_HEIGHT)
              .testTag(AuthTestTags.GOOGLE),
      colors =
          ButtonDefaults.outlinedButtonColors(
              containerColor = colors.surface,
              contentColor = colors.onSurface,
          ),
      border = androidx.compose.foundation.BorderStroke(1.dp, colors.outline),
  ) {
    // The letter mark is decorative: TalkBack reads only "Continue with Google".
    Text("G", Modifier.clearAndSetSemantics {})
    Spacer(Modifier.width(12.dp))
    Text(stringResource(R.string.auth_google))
  }
  TextButton(
      onClick = { actions.onModeChange(if (signup) AuthMode.LOGIN else AuthMode.SIGN_UP) },
      enabled = enabled,
      contentPadding = PaddingValues(0.dp),
      // Without side padding, the default pill shape clips the first letters of a wrapped label.
      shape = RectangleShape,
      modifier = Modifier.testTag(AuthTestTags.SWITCH),
  ) {
    Text(
        stringResource(if (signup) R.string.auth_login_footer else R.string.auth_signup_footer),
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
    )
  }
}

@Preview(name = "Log in", widthDp = 412, heightDp = 915)
@Composable
private fun LoginPreview() = AuthPreview(AuthMode.LOGIN)

@Preview(name = "Sign up", widthDp = 412, heightDp = 915)
@Composable
private fun SignupPreview() = AuthPreview(AuthMode.SIGN_UP)

@Composable
private fun AuthPreview(mode: AuthMode) {
  var state by remember { mutableStateOf(AuthUiState(mode = mode)) }
  CommandoTheme {
    AuthScreen(
        state,
        AuthScreenActions(
            { state = state.copy(fullName = it) },
            { state = state.copy(email = it) },
            { state = state.copy(password = it) },
            { state = state.copy(confirmation = it) },
            { state = AuthUiState(mode = it) },
            {},
            {},
            {},
            {},
        ),
    )
  }
}
