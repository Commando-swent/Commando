package com.commando.app.ui.orders

// AI assistance: OpenAI Codex (receipt rendering, full-resolution picker and eligibility tokens).

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.TakePicture
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.commando.app.R
import com.commando.app.model.ProfilePhotoSource
import java.io.File
import java.io.IOException

/**
 * Picker results carry a single-use eligibility token; camera capture preserves full resolution.
 */
@Composable
internal fun ReceiptEntry(model: ReceiptViewModel) {
  val state by model.state.collectAsState()
  val context = LocalContext.current
  var cameraUri by rememberSaveable { mutableStateOf<String?>(null) }
  var cameraToken by rememberSaveable { mutableStateOf<String?>(null) }
  var galleryToken by rememberSaveable { mutableStateOf<String?>(null) }
  fun accept(token: String?, source: ProfilePhotoSource?) {
    if (token == null) return
    if (source != null) model.save(token, source) else model.cancelPhotoSelection(token)
  }
  val camera =
      rememberLauncherForActivityResult(TakePicture()) { saved ->
        val uri = cameraUri?.toUri()
        cameraUri = null
        val token = cameraToken
        cameraToken = null
        if (saved && uri != null) accept(token, ProfilePhotoSource.Gallery(uri))
        else {
          uri?.let { context.contentResolver.delete(it, null, null) }
          accept(token, null)
        }
      }
  val gallery =
      rememberLauncherForActivityResult(PickVisualMedia()) {
        val token = galleryToken
        galleryToken = null
        accept(token, it?.let(ProfilePhotoSource::Gallery))
      }
  fun launchFailure() {
    cameraUri?.let { context.contentResolver.delete(it.toUri(), null, null) }
    cameraUri = null
    cameraToken = null
    galleryToken = null
    model.photoFailure()
  }
  fun launch(useCamera: Boolean) {
    val token = model.beginPhotoSelection() ?: return
    try {
      if (useCamera) {
        cameraToken = token
        val uri = newReceiptCameraUri(context)
        cameraUri = uri.toString()
        camera.launch(uri)
      } else {
        galleryToken = token
        gallery.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
      }
    } catch (_: ActivityNotFoundException) {
      launchFailure()
    } catch (_: SecurityException) {
      launchFailure()
    } catch (_: IOException) {
      launchFailure()
    }
  }
  ReceiptPanel(state, model::refresh, { launch(true) }, { launch(false) })
}

/** Private cache is the only camera path exposed by the non-exported FileProvider. */
private fun newReceiptCameraUri(context: Context): Uri {
  val directory =
      File(context.cacheDir, "receipt-camera").apply {
        if (!mkdirs() && !isDirectory) throw IOException("Camera cache is unavailable")
      }
  val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
  removeExpiredReceiptCaptures(directory, cutoff)
  val file = File.createTempFile("receipt-", ".jpg", directory)
  return FileProvider.getUriForFile(context, "${context.packageName}.receipt-files", file)
}

/** Expiry cleanup is best-effort; one inaccessible file must not block a new capture. */
internal fun removeExpiredReceiptCaptures(directory: File, cutoff: Long) {
  directory.listFiles()?.forEach { file ->
    try {
      if (file.lastModified() < cutoff && !file.delete() && file.exists()) {
        Log.w("ReceiptCamera", "Could not remove an expired receipt capture")
      }
    } catch (_: SecurityException) {
      Log.w("ReceiptCamera", "Access denied while removing an expired receipt capture")
    }
  }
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
  OrderDetailsCard(modifier, contentPadding = 12.dp, spacing = 4.dp) {
    val idle = !state.loading && !state.saving
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Text(
          stringResource(R.string.receipt_title),
          Modifier.weight(1f),
          style = MaterialTheme.typography.titleSmall,
      )
      IconButton(onRefresh, enabled = idle) {
        Icon(
            painterResource(R.drawable.ic_map_refresh),
            stringResource(R.string.receipt_refresh),
            Modifier.size(20.dp),
        )
      }
    }
    if (state.loading || state.saving) {
      Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(
            stringResource(if (state.saving) R.string.receipt_saving else R.string.receipt_loading)
        )
      }
    } else if (state.image == null && !state.failed && !state.canWrite)
        Text(stringResource(R.string.receipt_absent), style = MaterialTheme.typography.bodySmall)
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
            stringResource(
                if (state.failure is ReceiptFailure.Save) R.string.receipt_save_failed
                else R.string.receipt_failed
            ),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error,
        )
    if (state.canWrite) {
      val actionPadding = PaddingValues(horizontal = 12.dp)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(
            onCamera,
            enabled = idle,
            contentPadding = actionPadding,
        ) {
          Icon(
              painterResource(R.drawable.profile_camera),
              null,
              Modifier.size(16.dp),
          )
          Spacer(Modifier.width(6.dp))
          Text(
              stringResource(R.string.profile_photo_camera),
              style = MaterialTheme.typography.labelMedium,
          )
        }
        TextButton(onGallery, enabled = idle, contentPadding = actionPadding) {
          Icon(
              painterResource(R.drawable.profile_gallery),
              null,
              Modifier.size(16.dp),
          )
          Spacer(Modifier.width(6.dp))
          Text(
              stringResource(R.string.profile_photo_gallery),
              style = MaterialTheme.typography.labelMedium,
          )
        }
      }
    }
  }
}
