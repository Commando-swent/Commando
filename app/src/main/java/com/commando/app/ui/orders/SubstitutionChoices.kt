package com.commando.app.ui.orders

// AI assistance: Claude Code (#490, #579).
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.OrderItem
import com.commando.app.model.SubstitutionPreference
import com.commando.app.model.preferenceFor

/** Minimum touch target of the row (Material accessibility guideline). */
private val ROW_MIN_HEIGHT = 48.dp
private val ROW_CORNER = 12.dp
private val ROW_PADDING = 12.dp
private val ROW_SPACING = 6.dp
private val ICON_SIZE = 16.dp
private val CHIP_HEIGHT = 32.dp
private val STATUS_SPACING = 8.dp
private val ROW_THUMBNAIL_SIZE = 24.dp

/** Border width shared by the row and the unselected sheet options. */
internal val ROW_BORDER = 1.dp

/** Test tags of the substitution row, sheet, reference photo and save status (#490, #579). */
object SubstitutionTestTags {
  const val ROW_PREFIX = "substitution_row_"
  const val SHEET = "substitution_sheet"
  const val OPTION_PREFIX = "substitution_option_"
  const val SAVE = "substitution_save"
  const val STATUS = "substitution_status"
  const val RETRY = "substitution_retry"
  const val PHOTO_ADD = "substitution_photo_add"
  const val PHOTO_REPLACE = "substitution_photo_replace"
  const val PHOTO_REMOVE = "substitution_photo_remove"
  const val PHOTO_PREPARING = "substitution_photo_preparing"
  const val PHOTO_ERROR = "substitution_photo_error"
  const val PHOTO_SOURCE_UNAVAILABLE = "substitution_photo_source_unavailable"
  const val PHOTO_SOURCE_PREFIX = "substitution_photo_source_"
  const val ROW_PHOTO_PREFIX = "substitution_row_photo_"

  /** Clickable "If unavailable: <choice> >" row of [productId]. */
  fun row(productId: String) = ROW_PREFIX + productId

  /** Sheet option for [preference], e.g. `substitution_option_SKIP`. */
  fun option(preference: SubstitutionPreference) = OPTION_PREFIX + preference.name

  /** Menu item starting the camera ([camera] true) or the gallery picker. */
  fun photoSource(camera: Boolean) = PHOTO_SOURCE_PREFIX + if (camera) "camera" else "gallery"

  /** Photo state at the end of the row of [productId]. */
  fun rowPhoto(productId: String) = ROW_PHOTO_PREFIX + productId
}

/**
 * "If unavailable" row under [item] on Review order: the current choice and its reference photo
 * state, opening the item's sheet, which this row hosts while it is open. Disabled when [enabled]
 * is false.
 */
@Composable
fun SubstitutionChoiceRow(
    viewModel: SubstitutionChoicesViewModel,
    item: OrderItem,
    enabled: Boolean,
) {
  val state by viewModel.uiState.collectAsState()
  val colors = MaterialTheme.colorScheme
  val shape = RoundedCornerShape(ROW_CORNER)
  val skip = state.preferences.preferenceFor(item.productId) == SubstitutionPreference.SKIP
  val photo = state.photos[item.productId]
  val value = stringResource(if (skip) R.string.substitution_skip else R.string.substitution_ask_me)
  val photoState =
      stringResource(
          when {
            skip -> R.string.substitution_photo_not_needed
            photo != null -> R.string.substitution_photo_added
            else -> R.string.substitution_photo_none
          }
      )
  val description =
      stringResource(R.string.substitution_row_description, item.name, value, photoState)
  Row(
      Modifier.fillMaxWidth()
          .heightIn(min = ROW_MIN_HEIGHT)
          .background(colors.surfaceContainerLow, shape)
          .border(ROW_BORDER, colors.outlineVariant, shape)
          .clickable(enabled = enabled, role = Role.Button) { viewModel.openSheet(item.productId) }
          .semantics(mergeDescendants = true) { contentDescription = description }
          .testTag(SubstitutionTestTags.row(item.productId))
          .padding(horizontal = ROW_PADDING),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(ROW_SPACING),
  ) {
    RowIcon(R.drawable.substitution_tune)
    Text(
        stringResource(R.string.substitution_if_unavailable),
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
    )
    Text(
        value,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.Bold,
        color = colors.primary,
    )
    RowIcon(R.drawable.substitution_chevron)
    Spacer(Modifier.weight(1f))
    Row(
        Modifier.testTag(SubstitutionTestTags.rowPhoto(item.productId)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ROW_SPACING),
    ) {
      if (photo != null) PhotoThumbnail(photo, ROW_THUMBNAIL_SIZE)
      else if (!skip) RowIcon(R.drawable.profile_camera)
      Text(
          if (skip || photo != null) photoState
          else stringResource(R.string.substitution_photo_row_add),
          style = MaterialTheme.typography.bodySmall,
          color = colors.onSurfaceVariant,
      )
    }
  }
  state.sheet
      ?.takeIf { it.productId == item.productId }
      ?.let { SubstitutionSheet(viewModel, item.name, it) }
}

/** Decorative icon of the row: the text next to it carries the meaning. */
@Composable
private fun RowIcon(@DrawableRes drawable: Int) {
  Icon(
      painterResource(drawable),
      contentDescription = null,
      modifier = Modifier.size(ICON_SIZE),
      tint = MaterialTheme.colorScheme.onSurfaceVariant,
  )
}

/**
 * Save progress of the choices in the "order sent" panel, with Retry after a failure; nothing while
 * IDLE.
 */
@Composable
fun SubstitutionSaveStatusPanel(viewModel: SubstitutionChoicesViewModel) {
  val state by viewModel.uiState.collectAsState()
  val colors = MaterialTheme.colorScheme
  val (text, color) =
      when (state.saveStatus) {
        SubstitutionSaveStatus.IDLE -> return
        SubstitutionSaveStatus.SAVING -> R.string.substitution_saving to colors.onSurfaceVariant
        SubstitutionSaveStatus.SAVED -> R.string.substitution_saved to colors.onSurfaceVariant
        SubstitutionSaveStatus.FAILED -> R.string.substitution_save_failed to colors.error
        SubstitutionSaveStatus.LOCKED -> R.string.substitution_locked to colors.error
      }
  Column(
      Modifier.fillMaxWidth(),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(STATUS_SPACING),
  ) {
    if (state.saveStatus == SubstitutionSaveStatus.FAILED)
        OutlinedButton(
            onClick = viewModel::retrySave,
            Modifier.height(CHIP_HEIGHT).testTag(SubstitutionTestTags.RETRY),
            contentPadding = PaddingValues(horizontal = ROW_PADDING),
            colors =
                ButtonDefaults.outlinedButtonColors(
                    containerColor = colors.errorContainer,
                    contentColor = colors.onErrorContainer,
                ),
        ) {
          Icon(
              painterResource(R.drawable.ic_trip_alert_circle_small),
              contentDescription = null,
              modifier = Modifier.size(ICON_SIZE),
          )
          Text(
              stringResource(R.string.substitution_retry),
              Modifier.padding(start = ROW_SPACING),
              style = MaterialTheme.typography.labelMedium,
          )
        }
    Text(
        stringResource(text),
        Modifier.testTag(SubstitutionTestTags.STATUS).semantics {
          liveRegion = LiveRegionMode.Polite
        },
        style = MaterialTheme.typography.bodySmall,
        color = color,
        textAlign = TextAlign.Center,
    )
  }
}
