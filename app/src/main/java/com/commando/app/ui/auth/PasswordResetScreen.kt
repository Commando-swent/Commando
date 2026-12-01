package com.commando.app.ui.auth

// AI assistance: Claude Code (#397).
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.authentication.AuthException

object PasswordResetTestTags {
  const val SCREEN = "password_reset_screen"
  const val EMAIL = "password_reset_email"
  const val SUBMIT = "password_reset_submit"
  const val CONFIRMATION = "password_reset_confirmation"
  const val BACK_TO_LOGIN = "password_reset_back_to_login"
}

/** [onBack] returns to the login form, which keeps its own state below this destination. */
@Composable
fun PasswordResetScreen(viewModel: PasswordResetViewModel, onBack: () -> Unit) {
  val state by viewModel.uiState.collectAsState()
  val sentTo = state.sentTo
  val colors = MaterialTheme.colorScheme
  val submit = viewModel::submit
  Box(
      Modifier.fillMaxSize()
          .background(colors.background)
          .safeDrawingPadding()
          .imePadding()
          .testTag(PasswordResetTestTags.SCREEN),
      contentAlignment = Alignment.TopCenter,
  ) {
    Column(
        Modifier.widthIn(max = 460.dp)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      AuthHeader(
          stringResource(
              if (sentTo == null) R.string.auth_reset_title else R.string.auth_reset_sent_title
          ),
          if (sentTo == null) stringResource(R.string.auth_reset_subtitle)
          else stringResource(R.string.auth_reset_sent_subtitle, sentTo),
          enabled = true,
          onBack = onBack,
      )
      Image(
          painterResource(R.drawable.welcome_groceries),
          null,
          Modifier.fillMaxWidth().height(160.dp),
      )
      if (sentTo == null) {
        AuthField(
            state.email,
            viewModel::updateEmail,
            R.string.auth_email,
            R.string.auth_email_hint,
            PasswordResetTestTags.EMAIL,
            state.emailError,
            !state.isLoading,
            password = false,
            done = true,
            onSubmit = submit,
        )
      } else {
        Text(
            stringResource(R.string.auth_reset_sent_body),
            color = colors.onSurfaceVariant,
            modifier =
                Modifier.testTag(PasswordResetTestTags.CONFIRMATION).semantics {
                  liveRegion = LiveRegionMode.Polite
                },
        )
        Button(
            onBack,
            Modifier.fillMaxWidth().height(56.dp).testTag(PasswordResetTestTags.BACK_TO_LOGIN),
        ) {
          Text(stringResource(R.string.auth_reset_back_to_login))
        }
      }
      state.error?.let { AuthError(stringResource(it.resetMessageResource())) }
      val content: @Composable RowScope.() -> Unit = {
        if (state.isLoading)
            CircularProgressIndicator(Modifier.size(20.dp).padding(end = 4.dp), strokeWidth = 2.dp)
        Text(
            stringResource(
                when {
                  state.isLoading -> R.string.auth_reset_sending
                  sentTo != null -> R.string.auth_reset_send_again
                  state.error != null -> R.string.auth_reset_retry
                  else -> R.string.auth_reset_send
                }
            )
        )
      }
      val modifier = Modifier.fillMaxWidth().height(56.dp).testTag(PasswordResetTestTags.SUBMIT)
      if (sentTo == null) {
        Button(submit, modifier, !state.isLoading, content = content)
        Text(
            stringResource(R.string.auth_reset_help),
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
      } else OutlinedButton(submit, modifier, !state.isLoading, content = content)
    }
  }
}

/** Sign-in wording does not fit a reset request, so only reset-neutral messages are reused. */
private fun AuthException.resetMessageResource() =
    when (this) {
      is AuthException.InvalidEmail,
      is AuthException.Network,
      is AuthException.TooManyRequests -> messageResource()
      else -> R.string.auth_reset_error
    }
