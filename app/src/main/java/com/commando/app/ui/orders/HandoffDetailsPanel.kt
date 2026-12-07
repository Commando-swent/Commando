package com.commando.app.ui.orders

// AI assistance: Claude Code (#557).
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.MAX_HANDOFF_INSTRUCTIONS_LENGTH
import com.commando.app.model.OrderStatus
import com.commando.app.model.sharesHandoffDetails
import com.commando.app.ui.components.CachedDataLabel

object HandoffDetailsTestTags {
  const val CARD = "handoffDetailsCard"
  const val LOCKED = "handoffDetailsLocked"
  const val TEXT = "handoffDetailsText"
  const val EDIT = "handoffDetailsEdit"
  const val FIELD = "handoffDetailsField"
  const val SAVE = "handoffDetailsSave"
  const val CANCEL = "handoffDetailsCancel"
  const val RETRY = "handoffDetailsRetry"
  const val SAVE_ERROR = "handoffDetailsSaveError"
}

/**
 * The private meeting point of an order (Figma #495, section C). Before acceptance it only says
 * that instructions come later; while the order is active it shows them, and the requester edits
 * them online. Ended orders show nothing.
 */
@Composable
fun HandoffDetailsPanel(
    state: HandoffDetailsState,
    status: OrderStatus,
    isRequester: Boolean,
    onStart: () -> Unit,
    onEdit: () -> Unit,
    onDraft: (String) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    onRetry: () -> Unit,
) {
  if (status == OrderStatus.PENDING) {
    OrderDetailsCard(Modifier.testTag(HandoffDetailsTestTags.LOCKED)) {
      Text(
          stringResource(R.string.handoff_details_locked),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          style = MaterialTheme.typography.bodyMedium,
      )
    }
    return
  }
  if (!status.sharesHandoffDetails) return
  LaunchedEffect(Unit) { onStart() }
  val editDescription = stringResource(R.string.handoff_details_edit_description)
  OrderDetailsCard(Modifier.testTag(HandoffDetailsTestTags.CARD)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
          stringResource(R.string.handoff_details_title),
          Modifier.weight(1f).semantics { heading() },
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
      )
      if (isRequester && state.draft == null && state.instructions != null) {
        TextButton(
            onEdit,
            Modifier.testTag(HandoffDetailsTestTags.EDIT).semantics {
              contentDescription = editDescription
            },
            enabled = state.online && state.cachedAt == null,
        ) {
          Text(stringResource(R.string.handoff_details_edit))
        }
      }
    }
    val draft = state.draft
    when {
      draft != null -> HandoffDetailsEditor(state, draft, onDraft, onCancel, onSave)
      state.instructions != null -> {
        Text(
            state.instructions.ifEmpty { stringResource(R.string.handoff_details_empty) },
            Modifier.testTag(HandoffDetailsTestTags.TEXT),
            style = MaterialTheme.typography.bodyLarge,
        )
        state.cachedAt?.let {
          CachedDataLabel(it)
          // Online, the copy is shown because a read failed: offer Retry instead of the offline
          // note.
          if (state.online) HandoffDetailsRetry(onRetry)
          else
              Text(
                  stringResource(R.string.handoff_details_offline),
                  style = MaterialTheme.typography.bodySmall,
              )
        }
      }
      state.failed -> HandoffDetailsRetry(onRetry)
      else -> LinearProgressIndicator(Modifier.fillMaxWidth())
    }
  }
}

@Composable
private fun HandoffDetailsRetry(onRetry: () -> Unit) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    Text(
        stringResource(R.string.handoff_details_load_failed),
        Modifier.weight(1f),
        color = MaterialTheme.colorScheme.error,
    )
    TextButton(onRetry, Modifier.testTag(HandoffDetailsTestTags.RETRY)) {
      Text(stringResource(R.string.handoff_details_retry))
    }
  }
}

@Composable
private fun HandoffDetailsEditor(
    state: HandoffDetailsState,
    draft: String,
    onDraft: (String) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
  OutlinedTextField(
      draft,
      onDraft,
      Modifier.fillMaxWidth().testTag(HandoffDetailsTestTags.FIELD),
      enabled = !state.saving,
      label = { Text(stringResource(R.string.handoff_details_label)) },
      supportingText = {
        Text(
            stringResource(
                R.string.handoff_details_counter,
                draft.length,
                MAX_HANDOFF_INSTRUCTIONS_LENGTH,
            )
        )
      },
  )
  if (state.saveFailed) {
    Text(
        stringResource(R.string.handoff_details_save_failed),
        Modifier.testTag(HandoffDetailsTestTags.SAVE_ERROR).semantics {
          liveRegion = LiveRegionMode.Polite
        },
        color = MaterialTheme.colorScheme.error,
    )
  }
  Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    OutlinedButton(
        onCancel,
        Modifier.weight(1f).testTag(HandoffDetailsTestTags.CANCEL),
        enabled = !state.saving,
    ) {
      Text(stringResource(R.string.handoff_details_cancel))
    }
    Button(
        onSave,
        Modifier.weight(1f).testTag(HandoffDetailsTestTags.SAVE),
        enabled = state.online && !state.saving,
    ) {
      Text(stringResource(R.string.handoff_details_save))
    }
  }
}
