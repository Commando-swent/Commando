package com.commando.app.ui.orders

// AI assistance: OpenAI Codex; Claude Code made the type picker accessible after review.
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
  Card(Modifier.fillMaxWidth()) {
    Column(
        Modifier.padding(PANEL_PADDING),
        verticalArrangement = Arrangement.spacedBy(PANEL_SPACING),
    ) {
      Text(stringResource(R.string.problem_title), style = MaterialTheme.typography.titleMedium)
      val report = state.report
      if (report != null) {
        Text(stringResource(R.string.problem_reference, report.reference))
        Text(report.description)
        Text(
            stringResource(
                if (report.resolved) R.string.problem_resolved else R.string.problem_open
            )
        )
      } else if (state.canReport) {
        Column(Modifier.selectableGroup()) {
          ProblemType.entries.forEach { type ->
            Row(
                Modifier.fillMaxWidth()
                    .selectable(
                        selected = selected == type,
                        enabled = !state.busy,
                        role = Role.RadioButton,
                        onClick = { selected = type },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
              RadioButton(selected = selected == type, onClick = null, enabled = !state.busy)
              Text(stringResource(PROBLEM_LABELS.getValue(type)))
            }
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
            modifier = Modifier.testTag(OrderProblemTestTags.SUBMIT),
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
}

/** Test tags of the order problem panel. */
object OrderProblemTestTags {
  const val DESCRIPTION = "order_problem_description"
  const val SUBMIT = "order_problem_submit"
}
