package com.commando.app.ui.orders

// AI assistance: Claude Code.
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.answerDeadline
import java.time.Duration
import java.time.Instant
import java.util.Locale

private val PANEL_PADDING = 16.dp
private val PANEL_SPACING = 8.dp
private val ROW_SPACING = 12.dp
private val REPLACEMENT_PHOTO_SIZE = 72.dp

/** Language-independent selectors shared with UI tests. */
object ReplacementAnswerTestTags {
  const val PANEL = "replacement_answers"
  const val LOADING = "replacement_answers_loading"
  const val ERROR = "replacement_answers_error"
  const val RETRY = "replacement_answers_retry"
  private const val STATUS = "replacement_answer_status_"
  private const val ACCEPT = "replacement_answer_accept_"
  private const val DECLINE = "replacement_answer_decline_"

  /** Status line of the proposal for [productId]. */
  fun status(productId: String) = STATUS + productId

  /** Accept button of the proposal for [productId]. */
  fun accept(productId: String) = ACCEPT + productId

  /** Decline button of the proposal for [productId]. */
  fun decline(productId: String) = DECLINE + productId
}

/** Time left before [deadline] at [now] as "m:ss", never below "0:00". */
internal fun countdown(now: Instant, deadline: Instant): String {
  val seconds = Duration.between(now, deadline).seconds.coerceAtLeast(0)
  return String.format(
      Locale.ROOT,
      "%d:%02d",
      seconds / SECONDS_PER_MINUTE,
      seconds % SECONDS_PER_MINUTE,
  )
}

private const val SECONDS_PER_MINUTE = 60

/**
 * The Commando's replacements for the requester of an accepted order (#657): each one next to the
 * ordered item, with its photo, price, time left and Accept / Decline. Shows nothing while hidden
 * or when the Commando proposed no replacement.
 */
@Composable
fun ReplacementAnswerPanel(
    state: ReplacementAnswersState,
    onAnswer: (productId: String, accept: Boolean) -> Unit,
    onRetry: () -> Unit,
) {
  if (!state.visible || (!state.loading && state.error == null && state.answers.isEmpty())) return
  Card(Modifier.fillMaxWidth().testTag(ReplacementAnswerTestTags.PANEL)) {
    Column(
        Modifier.padding(PANEL_PADDING),
        verticalArrangement = Arrangement.spacedBy(PANEL_SPACING),
    ) {
      Text(
          stringResource(R.string.replacement_answers_title),
          style = MaterialTheme.typography.titleMedium,
      )
      when {
        state.loading ->
            Text(
                stringResource(R.string.replacement_answers_loading),
                Modifier.testTag(ReplacementAnswerTestTags.LOADING),
            )
        state.error != null -> {
          Text(
              stringResource(R.string.replacement_answers_error),
              Modifier.testTag(ReplacementAnswerTestTags.ERROR),
              color = MaterialTheme.colorScheme.error,
          )
          TextButton(onRetry, Modifier.testTag(ReplacementAnswerTestTags.RETRY)) {
            Text(stringResource(R.string.substitution_retry))
          }
        }
        else ->
            state.answers.forEachIndexed { index, answer ->
              if (index > 0) HorizontalDivider()
              ReplacementAnswerRow(answer, state.now, state.canAnswer, onAnswer)
            }
      }
    }
  }
}

@Composable
private fun ReplacementAnswerRow(
    answer: ReplacementAnswer,
    now: Instant,
    canAnswer: Boolean,
    onAnswer: (productId: String, accept: Boolean) -> Unit,
) {
  val productId = answer.item.productId
  val status = answer.statusAt(now)
  Column(verticalArrangement = Arrangement.spacedBy(PANEL_SPACING)) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(ROW_SPACING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      answer.photo?.let { PhotoThumbnail(it, REPLACEMENT_PHOTO_SIZE) }
      Column(Modifier.weight(1f)) {
        Text(answer.proposal.name, style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(R.string.replacement_answer_instead_of, answer.item.name),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            stringResource(
                R.string.replacement_answer_price,
                money(answer.proposal.unitPriceCents),
                money(answer.item.unitPriceCents),
                answer.item.quantity,
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
      }
    }
    Text(
        when (status) {
          ReplacementStatus.PENDING ->
              stringResource(
                  R.string.replacement_answer_time_left,
                  countdown(now, answer.proposal.answerDeadline),
              )
          ReplacementStatus.ACCEPTED -> stringResource(R.string.replacement_answer_accepted)
          ReplacementStatus.DECLINED -> stringResource(R.string.replacement_answer_declined)
          // Late on this device's clock only: the server may still take the answer.
          ReplacementStatus.EXPIRED ->
              stringResource(
                  if (answer.answerable) R.string.replacement_answer_time_up
                  else R.string.replacement_answer_expired
              )
        },
        Modifier.testTag(ReplacementAnswerTestTags.status(productId)).semantics {
          liveRegion = LiveRegionMode.Polite
        },
        color =
            if (status == ReplacementStatus.ACCEPTED) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (answer.error != null)
        Text(
            stringResource(R.string.replacement_answer_failed),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
        )
    if (answer.answerable && canAnswer) {
      val enabled = !answer.answering
      Row(horizontalArrangement = Arrangement.spacedBy(PANEL_SPACING)) {
        Button(
            onClick = { onAnswer(productId, true) },
            enabled = enabled,
            modifier = Modifier.weight(1f).testTag(ReplacementAnswerTestTags.accept(productId)),
        ) {
          Text(stringResource(R.string.replacement_answer_accept))
        }
        OutlinedButton(
            onClick = { onAnswer(productId, false) },
            enabled = enabled,
            modifier = Modifier.weight(1f).testTag(ReplacementAnswerTestTags.decline(productId)),
        ) {
          Text(stringResource(R.string.replacement_answer_decline))
        }
      }
    }
  }
}
