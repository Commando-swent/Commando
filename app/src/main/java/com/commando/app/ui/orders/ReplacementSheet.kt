package com.commando.app.ui.orders

// AI assistance: Claude Code; confirmed skips (#655).
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.model.SubstitutionPreference

/** Test tags of the replacement sheet; per-order tags end with the order's position. */
object ReplacementTestTags {
  const val SHEET = "replacement_sheet"
  const val LOADING = "replacement_loading"
  const val ERROR = "replacement_error"
  const val RETRY = "replacement_retry"
  const val REFERENCE_PHOTO = "replacement_reference_photo_"
  const val PROPOSE = "replacement_propose_"
  const val PROPOSAL = "replacement_proposal_"
  const val CAMERA = "replacement_camera"
  const val GALLERY = "replacement_gallery"
  const val PHOTO_PREVIEW = "replacement_photo_preview"
  const val PHOTO_ERROR = "replacement_photo_error"
  const val NAME = "replacement_name"
  const val PRICE = "replacement_price"
  const val SEND = "replacement_send"
  const val CANCEL = "replacement_cancel"
  const val SEND_ERROR = "replacement_send_error"
  const val SKIP = "replacement_skip_"
  const val SKIPPED = "replacement_skipped_"
  const val SKIP_ERROR = "replacement_skip_error_"
}

private val SHEET_PADDING = 24.dp
private val SHEET_SPACING = 12.dp
private val LINE_SPACING = 8.dp
private val PHOTO_SIZE = 72.dp

/** The "unavailable" sheet of [viewModel], shown while one is open; [onClosed] runs on close. */
@Composable
fun ReplacementSheet(viewModel: ReplacementProposalViewModel, onClosed: () -> Unit = {}) {
  val sheet by viewModel.uiState.collectAsState()
  val closed by rememberUpdatedState(onClosed)
  // One set of callbacks per ViewModel, so recompositions do not rebuild them.
  val actions =
      remember(viewModel) {
        ReplacementSheetActions(
            onDismiss = { if (viewModel.close()) closed() },
            onRefresh = viewModel::refresh,
            onPropose = viewModel::startProposal,
            onCancel = viewModel::cancelProposal,
            onName = viewModel::setName,
            onPrice = viewModel::setPrice,
            onPhoto = viewModel::attachPhoto,
            onSend = viewModel::send,
            onSkip = viewModel::confirmSkip,
        )
      }
  sheet?.let { ReplacementSheet(it, actions) }
}

/**
 * Callbacks of the replacement sheet: [onPropose] opens the form of an order ID, [onPhoto] receives
 * a picked photo, [onSkip] confirms an order ID's "Skip it" line as not bought, and the others map
 * to the [ReplacementProposalViewModel] function of the same name.
 */
data class ReplacementSheetActions(
    val onDismiss: () -> Unit,
    val onRefresh: () -> Unit,
    val onPropose: (String) -> Unit,
    val onCancel: () -> Unit,
    val onName: (String) -> Unit,
    val onPrice: (String) -> Unit,
    val onPhoto: (ProfilePhotoSource) -> Unit,
    val onSend: () -> Unit,
    val onSkip: (String) -> Unit,
)

/**
 * Stateless sheet listing each accepted order containing [sheet]'s item: the requester's choice and
 * reference photo, then the proposal sent, or a form to propose one when the requester asked to be
 * asked first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReplacementSheet(sheet: ReplacementSheetState, actions: ReplacementSheetActions) {
  // While a save is in flight, swiping, tapping outside and Back keep the sheet open.
  val saving by rememberUpdatedState(sheet.saving)
  ModalBottomSheet(
      onDismissRequest = actions.onDismiss,
      sheetState =
          rememberModalBottomSheetState(
              skipPartiallyExpanded = true,
              confirmValueChange = { it != SheetValue.Hidden || !saving },
          ),
  ) {
    Column(
        Modifier.fillMaxWidth()
            .testTag(ReplacementTestTags.SHEET)
            .verticalScroll(rememberScrollState())
            .padding(SHEET_PADDING),
        verticalArrangement = Arrangement.spacedBy(SHEET_SPACING),
    ) {
      Text(
          stringResource(R.string.replacement_sheet_title, sheet.item.name),
          style = MaterialTheme.typography.titleLarge,
      )
      Text(
          stringResource(R.string.replacement_sheet_subtitle),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      when {
        sheet.loading ->
            Row(
                Modifier.semantics(mergeDescendants = true) {}.testTag(ReplacementTestTags.LOADING),
                horizontalArrangement = Arrangement.spacedBy(LINE_SPACING),
                verticalAlignment = Alignment.CenterVertically,
            ) {
              CircularProgressIndicator()
              Text(stringResource(R.string.replacement_loading))
            }
        // Not StateCard: it scrolls itself, and this sheet already scrolls.
        sheet.error != null ->
            Column(Modifier.testTag(ReplacementTestTags.ERROR)) {
              ErrorText(R.string.replacement_error)
              TextButton(actions.onRefresh, Modifier.testTag(ReplacementTestTags.RETRY)) {
                Text(stringResource(R.string.substitution_retry))
              }
            }
        else -> {
          sheet.lines.forEachIndexed { index, line ->
            HorizontalDivider()
            ReplacementLineSection(
                index,
                line,
                sheet.item.unitPriceCents,
                sheet.form?.takeIf { it.orderId == line.orderId },
                actions,
            )
          }
        }
      }
    }
  }
}

/**
 * One order (the [index]th): its choice and photo, then its proposal, its [form] or a button.
 * [paidUnitPriceCents] caps the replacement's price.
 */
@Composable
private fun ReplacementLineSection(
    index: Int,
    line: ReplacementLine,
    paidUnitPriceCents: Int,
    form: ReplacementForm?,
    actions: ReplacementSheetActions,
) {
  val colors = MaterialTheme.colorScheme
  Column(verticalArrangement = Arrangement.spacedBy(LINE_SPACING)) {
    Text(
        stringResource(R.string.replacement_order, index + 1, line.quantity),
        style = MaterialTheme.typography.titleMedium,
    )
    val askMe = line.preference == SubstitutionPreference.ASK_ME
    Text(
        stringResource(
            R.string.replacement_choice,
            stringResource(
                if (askMe) R.string.substitution_ask_me_first else R.string.substitution_skip
            ),
        )
    )
    line.referencePhoto?.let {
      Row(
          Modifier.testTag(ReplacementTestTags.REFERENCE_PHOTO + index),
          horizontalArrangement = Arrangement.spacedBy(LINE_SPACING),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        PhotoThumbnail(it, PHOTO_SIZE)
        Text(stringResource(R.string.replacement_reference_photo), color = colors.onSurfaceVariant)
      }
    }
    when {
      line.replacementSent ->
          Column(Modifier.testTag(ReplacementTestTags.PROPOSAL + index)) {
            val name = line.proposedName
            if (name != null) {
              Text(
                  stringResource(
                      R.string.replacement_proposed,
                      name,
                      money(line.proposedPriceCents),
                  ),
                  style = MaterialTheme.typography.titleSmall,
              )
              Text(stringResource(R.string.replacement_sent_hint), color = colors.onSurfaceVariant)
            } else {
              Text(
                  stringResource(R.string.replacement_already_sent),
                  color = colors.onSurfaceVariant,
              )
            }
          }
      !askMe -> SkipSection(index, line, actions)
      form != null -> ReplacementFormSection(paidUnitPriceCents, form, actions)
      else ->
          OutlinedButton(
              { actions.onPropose(line.orderId) },
              Modifier.fillMaxWidth().testTag(ReplacementTestTags.PROPOSE + index),
          ) {
            Text(stringResource(R.string.replacement_propose))
          }
    }
  }
}

/**
 * A "Skip it" line: the Commando confirms not buying it, so its requester is not charged for it.
 */
@Composable
private fun SkipSection(index: Int, line: ReplacementLine, actions: ReplacementSheetActions) {
  val colors = MaterialTheme.colorScheme
  if (line.skipped) {
    Text(
        stringResource(R.string.replacement_skipped),
        Modifier.testTag(ReplacementTestTags.SKIPPED + index),
        style = MaterialTheme.typography.titleSmall,
    )
    return
  }
  Text(stringResource(R.string.replacement_skip_hint), color = colors.onSurfaceVariant)
  line.skipError?.let {
    Text(
        stringResource(R.string.replacement_skip_failed),
        Modifier.testTag(ReplacementTestTags.SKIP_ERROR + index),
        color = colors.error,
    )
  }
  OutlinedButton(
      { actions.onSkip(line.orderId) },
      Modifier.fillMaxWidth().testTag(ReplacementTestTags.SKIP + index),
      enabled = !line.skipping,
  ) {
    Text(stringResource(R.string.replacement_skip_confirm))
  }
}

/** Photo, name and price of the replacement, up to [paidUnitPriceCents], with Send and Cancel. */
@Composable
private fun ReplacementFormSection(
    paidUnitPriceCents: Int,
    form: ReplacementForm,
    actions: ReplacementSheetActions,
) {
  val colors = MaterialTheme.colorScheme
  // True when the camera could not start, false for the gallery, null when both did.
  var unavailable by rememberSaveable { mutableStateOf<Boolean?>(null) }
  val pick = rememberPhotoPicker(actions.onPhoto) { camera -> unavailable = camera }
  Text(
      stringResource(R.string.replacement_photo_label),
      style = MaterialTheme.typography.labelMedium,
  )
  Row(
      horizontalArrangement = Arrangement.spacedBy(LINE_SPACING),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    when {
      form.preparingPhoto -> CircularProgressIndicator()
      form.photo != null ->
          Row(Modifier.testTag(ReplacementTestTags.PHOTO_PREVIEW)) {
            PhotoThumbnail(form.photo, PHOTO_SIZE)
          }
    }
    listOf(
            Triple(true, R.string.profile_photo_camera, ReplacementTestTags.CAMERA),
            Triple(false, R.string.profile_photo_gallery, ReplacementTestTags.GALLERY),
        )
        .forEach { (camera, label, tag) ->
          OutlinedButton(
              {
                unavailable = null
                pick(camera)
              },
              Modifier.testTag(tag),
          ) {
            Text(stringResource(label))
          }
        }
  }
  val photoError =
      when {
        form.photoFailed -> R.string.substitution_photo_failed
        unavailable == true -> R.string.substitution_photo_camera_unavailable
        unavailable == false -> R.string.substitution_photo_gallery_unavailable
        else -> null
      }
  photoError?.let { ErrorText(it, ReplacementTestTags.PHOTO_ERROR) }
  OutlinedTextField(
      form.name,
      actions.onName,
      Modifier.fillMaxWidth().testTag(ReplacementTestTags.NAME),
      label = { Text(stringResource(R.string.replacement_name)) },
      singleLine = true,
  )
  OutlinedTextField(
      form.price,
      actions.onPrice,
      Modifier.fillMaxWidth().testTag(ReplacementTestTags.PRICE),
      label = { Text(stringResource(R.string.replacement_price)) },
      supportingText = {
        Text(stringResource(R.string.replacement_price_limit, money(paidUnitPriceCents)))
      },
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
      singleLine = true,
  )
  if (form.error != null)
      ErrorText(R.string.replacement_send_failed, ReplacementTestTags.SEND_ERROR)
  Row(horizontalArrangement = Arrangement.spacedBy(LINE_SPACING)) {
    TextButton(actions.onCancel, Modifier.testTag(ReplacementTestTags.CANCEL)) {
      Text(stringResource(R.string.replacement_cancel), color = colors.onSurfaceVariant)
    }
    Button(
        actions.onSend,
        Modifier.weight(1f).testTag(ReplacementTestTags.SEND),
        enabled = form.sendablePriceCents(paidUnitPriceCents) != null,
    ) {
      if (form.sending) CircularProgressIndicator(color = colors.onPrimary)
      else Text(stringResource(R.string.replacement_send))
    }
  }
}

@Composable
private fun ErrorText(message: Int, tag: String? = null) =
    Text(
        stringResource(message),
        (tag?.let { Modifier.testTag(it) } ?: Modifier).semantics {
          liveRegion = LiveRegionMode.Polite
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
