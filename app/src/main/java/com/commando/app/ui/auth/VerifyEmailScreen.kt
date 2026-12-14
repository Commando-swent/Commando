package com.commando.app.ui.auth

// AI assistance: Claude Code (#529, #680).
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.commando.app.R

object VerifyEmailTestTags {
  const val SCREEN = "verify_email_screen"
  const val CHECK = "verify_email_check"
  const val RESEND = "verify_email_resend"
  const val OTHER_EMAIL = "verify_email_other"
}

/** [onSignedOut] runs after "Use a different email" signed the account out. */
@Composable
fun VerifyEmailScreen(viewModel: VerifyEmailViewModel, onSignedOut: () -> Unit) {
  val state by viewModel.uiState.collectAsState()
  val colors = MaterialTheme.colorScheme
  val enabled = !state.isLoading
  val wide = Modifier.fillMaxWidth().heightIn(min = AUTH_ACTION_MIN_HEIGHT)
  Column(
      Modifier.fillMaxSize()
          .background(colors.background)
          .safeDrawingPadding()
          .verticalScroll(rememberScrollState())
          .padding(24.dp)
          .testTag(VerifyEmailTestTags.SCREEN),
      verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Text(
        stringResource(R.string.verify_email_title),
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineLarge,
    )
    Text(stringResource(R.string.verify_email_subtitle), color = colors.onSurfaceVariant)
    Text(state.email.orEmpty(), color = colors.primary, style = MaterialTheme.typography.labelLarge)
    if (state.isCampusEmail) {
      Text(stringResource(R.string.verify_email_body))
      when (state.notice) {
        VerifyEmailNotice.SENT ->
            Text(
                stringResource(R.string.verify_email_sent),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                colors.primary,
            )
        VerifyEmailNotice.NOT_VERIFIED ->
            AuthError(stringResource(R.string.verify_email_not_verified, state.email.orEmpty()))
        null -> Unit
      }
      Button(viewModel::checkVerified, wide.testTag(VerifyEmailTestTags.CHECK), enabled) {
        val checking = state.pending == VerifyEmailAction.CHECK
        Text(
            stringResource(
                if (checking) R.string.verify_email_checking else R.string.verify_email_check
            )
        )
      }
      OutlinedButton(viewModel::resend, wide.testTag(VerifyEmailTestTags.RESEND), enabled) {
        val sending = state.pending == VerifyEmailAction.RESEND
        Text(
            stringResource(
                if (sending) R.string.verify_email_sending else R.string.verify_email_resend
            )
        )
      }
    } else {
      AuthError(stringResource(R.string.verify_email_not_campus))
    }
    state.error?.let { AuthError(stringResource(it.messageResource())) }
    TextButton(
        { if (viewModel.useDifferentEmail()) onSignedOut() },
        Modifier.testTag(VerifyEmailTestTags.OTHER_EMAIL),
        enabled,
    ) {
      Text(stringResource(R.string.verify_email_other))
    }
  }
}
