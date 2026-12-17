package com.commando.app.ui.components

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.commando.app.R

/** Full-width disclosure row with the same text and chevron alignment on both screens. */
@Composable
internal fun ExpandableRow(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    enabled: Boolean = true,
) {
  val state =
      stringResource(if (expanded) R.string.disclosure_expanded else R.string.disclosure_collapsed)
  Row(
      modifier
          .fillMaxWidth()
          .clickable(enabled = enabled, role = Role.Button, onClick = onToggle)
          .semantics { stateDescription = state }
          .heightIn(min = 48.dp)
          .padding(vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Column(Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.titleSmall)
      supportingText?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
      }
    }
    Icon(
        painterResource(R.drawable.substitution_chevron),
        null,
        Modifier.size(16.dp).rotate(if (expanded) -90f else 90f),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}
