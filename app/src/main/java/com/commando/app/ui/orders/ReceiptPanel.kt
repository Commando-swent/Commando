package com.commando.app.ui.orders

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.ProfilePhotoSource

/** Activity results carry the picker owner's identity to reject photos from an ended session. */
@Composable
internal fun ReceiptEntry(model: ReceiptViewModel) {
  val state by model.state.collectAsState()
  var selectedBy by rememberSaveable { mutableStateOf<String?>(null) }
  fun accept(source: ProfilePhotoSource?) {
    val owner = selectedBy
    selectedBy = null
    if (owner != null && source != null) model.save(owner, source)
  }
  val camera =
      rememberLauncherForActivityResult(TakePicturePreview()) {
        accept(it?.let(ProfilePhotoSource::Camera))
      }
  val gallery =
      rememberLauncherForActivityResult(PickVisualMedia()) {
        accept(it?.let(ProfilePhotoSource::Gallery))
      }
  fun launch(useCamera: Boolean) {
    selectedBy = model.photoOwner() ?: return
    try {
      if (useCamera) camera.launch(null)
      else gallery.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
    } catch (_: ActivityNotFoundException) {
      selectedBy = null
      model.photoFailure()
    } catch (_: SecurityException) {
      selectedBy = null
      model.photoFailure()
    }
  }
  ReceiptPanel(state, model::refresh, { launch(true) }, { launch(false) })
}

/**
 * [onRefresh] reads persisted evidence; [onCamera] and [onGallery] request a new receipt. The
 * caller applies [modifier] to the whole panel. Participants without write access only view it.
 */
@Composable
fun ReceiptPanel(
    state: ReceiptState,
    onRefresh: () -> Unit,
    onCamera: () -> Unit,
    onGallery: () -> Unit,
    modifier: Modifier = Modifier,
) {
  if (!state.visible) return
  Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(stringResource(R.string.receipt_title), style = MaterialTheme.typography.titleMedium)
    if (state.loading || state.saving) {
      CircularProgressIndicator()
      Text(stringResource(if (state.saving) R.string.receipt_saving else R.string.receipt_loading))
    } else if (state.image == null && !state.failed) Text(stringResource(R.string.receipt_absent))
    state.image?.let {
      Image(
          it,
          stringResource(R.string.receipt_image),
          Modifier.fillMaxWidth().heightIn(max = 480.dp),
          contentScale = ContentScale.Fit,
      )
    }
    if (state.failed)
        Text(
            stringResource(R.string.receipt_failed),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error,
        )
    val idle = !state.loading && !state.saving
    TextButton(onRefresh, enabled = idle) { Text(stringResource(R.string.receipt_refresh)) }
    if (state.canWrite) {
      OutlinedButton(onCamera, enabled = idle) {
        Text(stringResource(R.string.profile_photo_camera))
      }
      OutlinedButton(onGallery, enabled = idle) {
        Text(stringResource(R.string.profile_photo_gallery))
      }
    }
  }
}
