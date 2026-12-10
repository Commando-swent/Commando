package com.commando.app.ui.orders

// AI assistance: Claude Code (#490, #579).
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.REPLACEMENT_ANSWER_WINDOW_MINUTES
import com.commando.app.model.SubstitutionPreference

private val SHEET_PADDING = 24.dp
private val SHEET_SPACING = 12.dp
private val OPTION_CORNER = 16.dp
private val OPTION_PADDING = 16.dp
private val OPTION_SELECTED_BORDER = 2.dp
private val BUTTON_HEIGHT = 56.dp
private val BUTTON_CORNER = 28.dp

/**
 * "If [itemName] is unavailable" bottom sheet (frame A 02) showing [sheet], the open draft, with
 * its reference photo for "Ask me first". Saving waits until a picked photo is ready.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SubstitutionSheet(
    viewModel: SubstitutionChoicesViewModel,
    itemName: String,
    sheet: SubstitutionSheetState,
) {
  val colors = MaterialTheme.colorScheme
  ModalBottomSheet(
      onDismissRequest = viewModel::dismissSheet,
      sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
  ) {
    Column(
        Modifier.fillMaxWidth()
            .testTag(SubstitutionTestTags.SHEET)
            .verticalScroll(rememberScrollState())
            .padding(SHEET_PADDING),
        verticalArrangement = Arrangement.spacedBy(SHEET_SPACING),
    ) {
      Text(
          stringResource(R.string.substitution_sheet_title, itemName),
          style = MaterialTheme.typography.titleLarge,
      )
      Text(
          stringResource(R.string.substitution_sheet_subtitle),
          style = MaterialTheme.typography.bodyMedium,
          color = colors.onSurfaceVariant,
      )
      Column(
          Modifier.selectableGroup(),
          verticalArrangement = Arrangement.spacedBy(SHEET_SPACING),
      ) {
        listOf(
                SubstitutionPreference.ASK_ME to
                    (R.string.substitution_ask_me_first to
                        stringResource(
                            R.string.substitution_ask_me_first_description,
                            REPLACEMENT_ANSWER_WINDOW_MINUTES.toInt(),
                        )),
                SubstitutionPreference.SKIP to
                    (R.string.substitution_skip to
                        stringResource(R.string.substitution_skip_description)),
            )
            .forEach { (preference, text) ->
              val selected = preference == sheet.preference
              Row(
                  Modifier.fillMaxWidth()
                      .border(
                          if (selected) OPTION_SELECTED_BORDER else ROW_BORDER,
                          if (selected) colors.primary else colors.outlineVariant,
                          RoundedCornerShape(OPTION_CORNER),
                      )
                      .selectable(selected, role = Role.RadioButton) {
                        viewModel.selectPreference(preference)
                      }
                      .padding(OPTION_PADDING)
                      .testTag(SubstitutionTestTags.option(preference)),
                  verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(Modifier.weight(1f)) {
                  Text(stringResource(text.first), style = MaterialTheme.typography.titleSmall)
                  Text(
                      text.second,
                      style = MaterialTheme.typography.bodySmall,
                      color = colors.onSurfaceVariant,
                  )
                }
                RadioButton(selected = selected, onClick = null)
              }
            }
      }
      if (sheet.preference == SubstitutionPreference.ASK_ME)
          ReferencePhotoSection(sheet, viewModel::attachPhoto, viewModel::removePhoto)
      Button(
          onClick = viewModel::savePreference,
          enabled = !sheet.preparingPhoto,
          modifier =
              Modifier.fillMaxWidth().height(BUTTON_HEIGHT).testTag(SubstitutionTestTags.SAVE),
          shape = RoundedCornerShape(BUTTON_CORNER),
      ) {
        Text(stringResource(R.string.substitution_save_preference))
      }
    }
  }
}
