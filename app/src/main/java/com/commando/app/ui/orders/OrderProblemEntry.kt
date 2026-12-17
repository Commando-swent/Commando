package com.commando.app.ui.orders

// AI assistance: OpenAI Codex; Claude Code made the type picker accessible after review.
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.MAX_PROBLEM_DESCRIPTION_LENGTH
import com.commando.app.model.ProblemType

private val PANEL_PADDING = 16.dp
private val PANEL_SPACING = 8.dp

private val PROBLEM_LABELS =
    mapOf(
        ProblemType.MISSING_ITEMS to R.string.problem_missing,
        ProblemType.NO_SHOW to R.string.problem_no_show,
        ProblemType.OTHER to R.string.problem_other,
    )

/**
 * Shows the order's problem reference, or the report form when [ProblemState.canReport]. Both
 * participants can inspect the reference; submission never claims an automatic refund.
 */
@Composable
fun OrderProblemPanel(
    state: ProblemState,
    onReport: (ProblemType, String) -> Unit,
    onRetry: () -> Unit,
) {
  var description by rememberSaveable { mutableStateOf("") }
  var selected by rememberSaveable { mutableStateOf(ProblemType.MISSING_ITEMS) }
  val report = state.report
  var showReference by rememberSaveable(report?.reference) { mutableStateOf(false) }
  var expanded by rememberSaveable { mutableStateOf(false) }
  OrderDetailsCard(contentPadding = PANEL_PADDING, spacing = PANEL_SPACING) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
          stringResource(R.string.problem_title),
          Modifier.weight(1f),
          style = MaterialTheme.typography.titleSmall,
      )
      if (report == null && state.canReport) {
        TextButton(
            onClick = { expanded = !expanded },
            modifier = Modifier.testTag(OrderProblemTestTags.EXPAND),
        ) {
          Text(stringResource(if (expanded) R.string.problem_hide_form else R.string.problem_send))
        }
      }
      if (report != null) {
        TextButton(
            onClick = { showReference = !showReference },
            modifier = Modifier.testTag(OrderProblemTestTags.REFERENCE),
        ) {
          Text(stringResource(R.string.problem_reference_action))
        }
      }
    }
    if (report != null) {
      Text(
          stringResource(if (report.resolved) R.string.problem_resolved else R.string.problem_open),
          style = MaterialTheme.typography.bodySmall,
      )
      Text(report.description, style = MaterialTheme.typography.bodyMedium)
      if (showReference)
          Text(
              stringResource(R.string.problem_reference, report.reference),
              style = MaterialTheme.typography.bodySmall,
          )
    } else if (state.canReport && expanded) {
      FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ProblemType.entries.forEach { type ->
          FilterChip(
              selected = selected == type,
              onClick = { selected = type },
              label = { Text(stringResource(PROBLEM_LABELS.getValue(type))) },
              modifier = Modifier.semantics { role = Role.RadioButton },
              enabled = !state.busy,
          )
        }
      }
      OutlinedTextField(
          description,
          { if (it.length <= MAX_PROBLEM_DESCRIPTION_LENGTH) description = it },
          label = { Text(stringResource(R.string.problem_description)) },
          enabled = !state.busy,
          modifier = Modifier.fillMaxWidth().testTag(OrderProblemTestTags.DESCRIPTION),
      )
      Button(
          onClick = { onReport(selected, description) },
          enabled = state.ready && !state.busy && description.isNotBlank(),
          modifier = Modifier.fillMaxWidth().testTag(OrderProblemTestTags.SUBMIT),
      ) {
        Text(stringResource(R.string.problem_send))
      }
    }
    if (state.failed) Text(stringResource(R.string.problem_error))
    // Refreshing offline does nothing: the read restarts by itself once the device reconnects.
    if (state.online && (state.failed || !state.ready))
        TextButton(onRetry) { Text(stringResource(R.string.delivery_retry)) }
  }
}

/** Test tags of the order problem panel. */
object OrderProblemTestTags {
  const val EXPAND = "order_problem_expand"
  const val REFERENCE = "order_problem_reference"
  const val DESCRIPTION = "order_problem_description"
  const val SUBMIT = "order_problem_submit"
}
