package com.commando.app.ui.session

// AI assistance: OpenAI Codex (#529).
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.commando.app.R

object SessionRefreshTestTags {
  const val DIALOG = "session_refresh_error"
  const val RETRY = "session_refresh_retry"
}

/**
 * Keeps recovery visible until refresh succeeds; retries cannot be submitted while one is active.
 */
@Composable
fun SessionRefreshDialog(isRefreshing: Boolean, onRetry: () -> Unit) {
  AlertDialog(
      modifier = Modifier.testTag(SessionRefreshTestTags.DIALOG),
      onDismissRequest = {},
      title = { Text(stringResource(R.string.session_refresh_title)) },
      text = {
        Text(
            stringResource(R.string.session_refresh_body),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
      },
      confirmButton = {
        TextButton(
            onClick = onRetry,
            enabled = !isRefreshing,
            modifier = Modifier.heightIn(min = 48.dp).testTag(SessionRefreshTestTags.RETRY),
        ) {
          Text(
              stringResource(
                  if (isRefreshing) R.string.session_refresh_retrying
                  else R.string.session_refresh_retry
              )
          )
        }
      },
  )
}
