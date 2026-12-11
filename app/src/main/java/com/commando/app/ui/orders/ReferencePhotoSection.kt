package com.commando.app.ui.orders

// AI assistance: Claude Code.
import android.content.ActivityNotFoundException
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.TakePicturePreview
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.ProfilePhotoSource

private val SECTION_SPACING = 8.dp
private val ADD_BUTTON_HEIGHT = 48.dp
private val PREVIEW_SIZE = 64.dp
private val PREVIEW_CORNER = 8.dp
private val PREVIEW_ICON_SIZE = 24.dp
private val PROGRESS_SIZE = 20.dp

/**
 * "Reference photo · optional" part of the "If unavailable" sheet (frame A 02, #579): adds,
 * replaces or removes the draft's photo. A picked photo goes to [onSource]; [onRemove] clears it. A
 * cancelled picker leaves the draft unchanged silently; a picker that cannot start leaves it
 * unchanged and suggests the other source.
 */
@Composable
internal fun ReferencePhotoSection(
    sheet: SubstitutionSheetState,
    onSource: (ProfilePhotoSource) -> Unit,
    onRemove: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  // True when the camera could not start, false for the gallery, null when both did.
  var unavailable by rememberSaveable { mutableStateOf<Boolean?>(null) }
  val pick = rememberPhotoPicker(onSource) { camera -> unavailable = camera }
  var menuOpen by remember { mutableStateOf(false) }
  Column(verticalArrangement = Arrangement.spacedBy(SECTION_SPACING)) {
    Text(
        stringResource(R.string.substitution_photo_label),
        style = MaterialTheme.typography.labelMedium,
        color = colors.onSurfaceVariant,
    )
    Box {
      val photo = sheet.photo
      when {
        sheet.preparingPhoto ->
            Row(
                // One announcement for the spinner and its text.
                Modifier.heightIn(min = ADD_BUTTON_HEIGHT)
                    .semantics(mergeDescendants = true) {}
                    .testTag(SubstitutionTestTags.PHOTO_PREPARING),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SECTION_SPACING),
            ) {
              CircularProgressIndicator(Modifier.size(PROGRESS_SIZE))
              Text(stringResource(R.string.substitution_photo_preparing))
            }
        photo != null ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SECTION_SPACING),
            ) {
              PhotoThumbnail(photo, PREVIEW_SIZE)
              Column {
                Text(
                    stringResource(R.string.substitution_photo_added),
                    style = MaterialTheme.typography.titleSmall,
                )
                Row {
                  TextButton(
                      onClick = { menuOpen = true },
                      Modifier.testTag(SubstitutionTestTags.PHOTO_REPLACE),
                  ) {
                    Text(stringResource(R.string.substitution_photo_replace))
                  }
                  TextButton(
                      onClick = onRemove,
                      Modifier.testTag(SubstitutionTestTags.PHOTO_REMOVE),
                  ) {
                    Text(stringResource(R.string.profile_photo_remove), color = colors.error)
                  }
                }
              }
            }
        else ->
            OutlinedButton(
                onClick = { menuOpen = true },
                Modifier.fillMaxWidth()
                    .heightIn(min = ADD_BUTTON_HEIGHT)
                    .testTag(SubstitutionTestTags.PHOTO_ADD),
            ) {
              Icon(painterResource(R.drawable.profile_camera), contentDescription = null)
              Text(
                  stringResource(R.string.substitution_photo_add),
                  Modifier.padding(start = SECTION_SPACING),
              )
            }
      }
      DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
        listOf(
                true to R.string.profile_photo_camera,
                false to R.string.profile_photo_gallery,
            )
            .forEach { (camera, label) ->
              DropdownMenuItem(
                  text = { Text(stringResource(label)) },
                  onClick = {
                    menuOpen = false
                    unavailable = null
                    pick(camera)
                  },
                  modifier = Modifier.testTag(SubstitutionTestTags.photoSource(camera)),
              )
            }
      }
    }
    if (sheet.photoFailed)
        Text(
            stringResource(R.string.substitution_photo_failed),
            Modifier.testTag(SubstitutionTestTags.PHOTO_ERROR).semantics {
              liveRegion = LiveRegionMode.Polite
            },
            style = MaterialTheme.typography.bodySmall,
            color = colors.error,
        )
    unavailable?.let { camera ->
      Text(
          stringResource(
              if (camera) R.string.substitution_photo_camera_unavailable
              else R.string.substitution_photo_gallery_unavailable
          ),
          Modifier.testTag(SubstitutionTestTags.PHOTO_SOURCE_UNAVAILABLE).semantics {
            liveRegion = LiveRegionMode.Polite
          },
          style = MaterialTheme.typography.bodySmall,
          color = colors.error,
      )
    }
    Text(
        stringResource(R.string.substitution_photo_privacy),
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
    )
  }
}

/**
 * Camera and gallery pickers; the returned function starts the camera when its argument is true.
 * [onUnavailable] receives that argument when no app can serve the request.
 */
@Composable
internal fun rememberPhotoPicker(
    onSource: (ProfilePhotoSource) -> Unit,
    onUnavailable: (camera: Boolean) -> Unit,
): (Boolean) -> Unit {
  val gallery =
      rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        uri?.let { onSource(ProfilePhotoSource.Gallery(it)) }
      }
  val camera =
      rememberLauncherForActivityResult(TakePicturePreview()) { bitmap ->
        bitmap?.let { onSource(ProfilePhotoSource.Camera(it)) }
      }
  return { useCamera ->
    // Same guard as the profile photo: no camera or picker app leaves the draft unchanged.
    try {
      if (useCamera) camera.launch(null)
      else gallery.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
    } catch (_: ActivityNotFoundException) {
      onUnavailable(useCamera)
    } catch (_: SecurityException) {
      onUnavailable(useCamera)
    }
  }
}

/**
 * Decorative [size] preview of a reference [photo]; the text next to it carries the meaning. Shows
 * a camera icon when the bytes cannot be decoded.
 */
@Composable
internal fun PhotoThumbnail(photo: ReferencePhoto, size: Dp) {
  val image =
      remember(photo) {
        BitmapFactory.decodeByteArray(photo.bytes, 0, photo.bytes.size)?.asImageBitmap()
      }
  val shape = RoundedCornerShape(PREVIEW_CORNER)
  val modifier =
      Modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
  if (image != null)
      Image(image, contentDescription = null, modifier, contentScale = ContentScale.Crop)
  else
      Box(modifier, contentAlignment = Alignment.Center) {
        Icon(
            painterResource(R.drawable.profile_camera),
            contentDescription = null,
            Modifier.size(minOf(size, PREVIEW_ICON_SIZE)),
        )
      }
}
