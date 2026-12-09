package com.commando.app.ui.profile

// AI assistance: Claude Code (#546).
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.Location
import com.commando.app.model.TripLocations
import com.commando.app.ui.trips.localizedPlaceName

/** Test tags of [UsualDeliveryLocationScreen] and the Profile row that opens it. */
object UsualDeliveryLocationTestTags {
  const val ROW = "usual_location_row"
  const val SCREEN = "usual_location_screen"
  const val OPTION_PREFIX = "usual_location_option_"
  const val CLEAR = "usual_location_clear"
  const val ERROR = "usual_location_error"
}

/** Picks the usual delivery location among the EPFL handoff points (Figma #495, section B). */
@Composable
fun UsualDeliveryLocationScreen(
    state: UsualDeliveryLocationUiState,
    onSelect: (Location?) -> Unit,
    onBack: () -> Unit,
) {
  ProfileSettingsPage(
      R.string.usual_location_title,
      onBack,
      Modifier.testTag(UsualDeliveryLocationTestTags.SCREEN),
  ) {
    ProfileMenuSection(R.string.usual_location_places) {
      Column(Modifier.selectableGroup()) {
        TripLocations.handoffPoints.forEachIndexed { index, point ->
          if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
          val selected = state.location == point
          Row(
              Modifier.fillMaxWidth()
                  .testTag(UsualDeliveryLocationTestTags.OPTION_PREFIX + index)
                  .selectable(selected, role = Role.RadioButton, onClick = { onSelect(point) })
                  .heightIn(min = 56.dp)
                  .padding(horizontal = 14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
                localizedPlaceName(point),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (selected)
                Text(
                    stringResource(R.string.usual_location_current),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelSmall,
                )
            RadioButton(selected = selected, onClick = null)
          }
        }
      }
    }
    TextButton(
        { onSelect(null) },
        Modifier.testTag(UsualDeliveryLocationTestTags.CLEAR),
        enabled = state.location != null,
    ) {
      Text(stringResource(R.string.usual_location_clear))
    }
    if (state.saveFailed)
        Text(
            stringResource(R.string.usual_location_save_failed),
            Modifier.testTag(UsualDeliveryLocationTestTags.ERROR).semantics {
              liveRegion = LiveRegionMode.Polite
            },
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    Text(
        stringResource(R.string.usual_location_help),
        Modifier.padding(start = 4.dp, top = 4.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
  }
}
