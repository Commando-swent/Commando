package com.commando.app.ui.profile

// AI assistance: OpenAI Codex (#484).
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.data.repository.payments.PayoutSetupStatus

/** Shows provider-confirmed payout progress and delegates browser/navigation actions. */
@Composable
internal fun PayoutOnboardingScreen(
    state: PayoutOnboardingState,
    onBack: () -> Unit,
    onContinue: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
  ProfileSettingsPage(R.string.payouts_title, onBack, modifier) {
    val content = state.status?.let(PayoutStatusContent::forStatus)
    if (content != null) {
      PayoutStatusCard(content)
    }
    if (state.unavailable) {
      Text(
          stringResource(R.string.payouts_unavailable),
          Modifier.padding(top = 16.dp),
          color = MaterialTheme.colorScheme.error,
      )
    }
    if (state.busy) {
      LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp))
    }
    val action = if (state.unavailable) R.string.payouts_retry else content?.action
    if (action != null) {
      Button(
          onClick = {
            when {
              state.unavailable || state.status == PayoutSetupStatus.VerificationPending ->
                  onRefresh()
              state.status == PayoutSetupStatus.Ready -> onBack()
              else -> onContinue()
            }
          },
          enabled = !state.busy,
          modifier = Modifier.fillMaxWidth().padding(top = 28.dp).heightIn(min = 52.dp),
      ) {
        Text(stringResource(action))
      }
    }
    if (state.status != PayoutSetupStatus.Ready || state.unavailable) {
      TextButton(onClick = onBack, modifier = Modifier.padding(top = 4.dp)) {
        Text(stringResource(R.string.payouts_back_to_profile))
      }
    }
  }
}

@Composable
private fun PayoutStatusCard(content: PayoutStatusContent, modifier: Modifier = Modifier) {
  Surface(
      modifier.fillMaxWidth().padding(top = 20.dp).heightIn(min = 200.dp),
      shape = RoundedCornerShape(20.dp),
      color = MaterialTheme.colorScheme.surfaceContainer,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Surface(
          shape = RoundedCornerShape(50),
          color = MaterialTheme.colorScheme.primaryContainer,
          contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
      ) {
        Text(
            stringResource(content.label),
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium,
        )
      }
      Text(stringResource(content.title), style = MaterialTheme.typography.headlineSmall)
      Text(
          stringResource(content.description),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          style = MaterialTheme.typography.bodyMedium,
      )
    }
  }
}

private data class PayoutStatusContent(
    @param:StringRes val label: Int,
    @param:StringRes val title: Int,
    @param:StringRes val description: Int,
    @param:StringRes val action: Int,
) {
  companion object {
    fun forStatus(status: PayoutSetupStatus): PayoutStatusContent =
        when (status) {
          PayoutSetupStatus.Required ->
              PayoutStatusContent(
                  R.string.payouts_required,
                  R.string.payouts_activate,
                  R.string.payouts_required_body,
                  R.string.payouts_continue,
              )
          PayoutSetupStatus.Incomplete ->
              PayoutStatusContent(
                  R.string.payouts_incomplete,
                  R.string.payouts_finish,
                  R.string.payouts_incomplete_body,
                  R.string.payouts_resume,
              )
          PayoutSetupStatus.VerificationPending ->
              PayoutStatusContent(
                  R.string.payouts_pending,
                  R.string.payouts_verification,
                  R.string.payouts_pending_body,
                  R.string.payouts_check_status,
              )
          PayoutSetupStatus.Ready ->
              PayoutStatusContent(
                  R.string.payouts_ready,
                  R.string.payouts_active,
                  R.string.payouts_ready_body,
                  R.string.payouts_back_to_profile,
              )
        }
  }
}
