package com.commando.app.ui.profile

// AI assistance: OpenAI Codex (#484); step tracker and hero restyle: Claude Code.
import androidx.annotation.StringRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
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
      SandboxNote()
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
            if (state.unavailable || state.status == PayoutSetupStatus.VerificationPending) {
              onRefresh()
            } else {
              onContinue()
            }
          },
          enabled = !state.busy,
          modifier = Modifier.fillMaxWidth().padding(top = 28.dp).heightIn(min = 52.dp),
      ) {
        Text(stringResource(action))
      }
    }
  }
}

private val PAYOUT_STEPS =
    listOf(
        R.string.payouts_step_details,
        R.string.payouts_step_review,
        R.string.payouts_step_active,
    )
private const val HERO_ALPHA = 0.16f

/** Selector for the step tracker, used to check its drawn segments. */
internal const val PAYOUT_TRACKER_TAG = "payout_tracker"

@Composable
private fun PayoutStatusCard(content: PayoutStatusContent, modifier: Modifier = Modifier) {
  Surface(
      modifier.fillMaxWidth().padding(top = 20.dp),
      shape = RoundedCornerShape(20.dp),
      color = MaterialTheme.colorScheme.surfaceContainer,
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Box(
          Modifier.size(52.dp)
              .background(MaterialTheme.colorScheme.primary.copy(alpha = HERO_ALPHA), CircleShape),
          contentAlignment = Alignment.Center,
      ) {
        Icon(
            painterResource(R.drawable.ic_notification_money),
            contentDescription = null,
            Modifier.size(26.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
      }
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
      if (content.description != null) {
        Text(
            stringResource(content.description),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
      }
      PayoutTracker(content.currentStep)
    }
  }
}

/**
 * Segmented tracker matching the Order Details journey bar: done steps are filled and the current
 * one breathes. The bars are hidden from accessibility; the label below is read.
 */
@Composable
private fun PayoutTracker(current: Int) {
  val total = PAYOUT_STEPS.size
  val label =
      if (current >= total) stringResource(R.string.payouts_all_done)
      else
          stringResource(
              R.string.payouts_step,
              current + 1,
              total,
              stringResource(PAYOUT_STEPS[current]),
          )
  val pulse by
      rememberInfiniteTransition(label = "payoutStep")
          .animateFloat(
              initialValue = .25f,
              targetValue = 1f,
              animationSpec =
                  infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Reverse),
              label = "payoutStepPulse",
          )
  val content = MaterialTheme.colorScheme.onSurface
  Column(
      Modifier.padding(top = 4.dp).testTag(PAYOUT_TRACKER_TAG),
      verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Canvas(Modifier.fillMaxWidth().height(6.dp).clearAndSetSemantics {}) {
      val gap = 6.dp.toPx()
      val radius = CornerRadius(size.height / 2)
      val width = (size.width - gap * (total - 1)) / total
      for (index in 0 until total) {
        val origin = Offset(index * (width + gap), 0f)
        drawRoundRect(content.copy(alpha = HERO_ALPHA), origin, Size(width, size.height), radius)
        val fill =
            when {
              index < current -> 1f
              index == current -> pulse
              else -> 0f
            }
        if (fill > 0f) drawRoundRect(content, origin, Size(width * fill, size.height), radius)
      }
    }
    Text(
        label,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelMedium,
    )
  }
}

@Composable
private fun SandboxNote() {
  Row(
      Modifier.fillMaxWidth()
          .padding(top = 12.dp)
          .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(12.dp))
          .padding(horizontal = 12.dp, vertical = 10.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
        painterResource(R.drawable.ic_trip_alert_circle),
        contentDescription = null,
        Modifier.size(16.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        stringResource(R.string.payment_sandbox_note),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
  }
}

private data class PayoutStatusContent(
    @param:StringRes val label: Int,
    @param:StringRes val title: Int,
    @param:StringRes val description: Int?,
    @param:StringRes val action: Int?,
    val currentStep: Int,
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
                  0,
              )
          PayoutSetupStatus.Incomplete ->
              PayoutStatusContent(
                  R.string.payouts_incomplete,
                  R.string.payouts_finish,
                  R.string.payouts_incomplete_body,
                  R.string.payouts_resume,
                  0,
              )
          PayoutSetupStatus.VerificationPending ->
              PayoutStatusContent(
                  R.string.payouts_pending,
                  R.string.payouts_verification,
                  R.string.payouts_pending_body,
                  R.string.payouts_check_status,
                  1,
              )
          PayoutSetupStatus.Ready ->
              PayoutStatusContent(
                  R.string.payouts_ready,
                  R.string.payouts_active,
                  null,
                  null,
                  PAYOUT_STEPS.size,
              )
        }
  }
}
