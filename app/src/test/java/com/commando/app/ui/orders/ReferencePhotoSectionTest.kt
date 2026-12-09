package com.commando.app.ui.orders

// AI assistance: Claude Code.
import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts.TakePicturePreview
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.model.SubstitutionPreference.ASK_ME
import com.commando.app.ui.theme.SampleAppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Tests of [ReferencePhotoSection] with a fake activity result registry: what the camera and
 * gallery pickers return, the message shown when a picker cannot start, and the preview of a photo
 * that cannot be decoded (#579). Native graphics, so undecodable bytes really fail to decode.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ReferencePhotoSectionTest {
  @get:Rule val compose = createComposeRule()
  private val sources = mutableListOf<ProfilePhotoSource>()

  /** Answers each launch with [answer], told whether the camera or the gallery was launched. */
  private class FakeRegistry(
      private val answer: FakeRegistry.(requestCode: Int, camera: Boolean) -> Unit
  ) : ActivityResultRegistry() {
    override fun <I, O> onLaunch(
        requestCode: Int,
        contract: ActivityResultContract<I, O>,
        input: I,
        options: ActivityOptionsCompat?,
    ) = answer(requestCode, contract is TakePicturePreview)
  }

  private fun show(
      sheet: SubstitutionSheetState = SubstitutionSheetState("milk", ASK_ME),
      answer: FakeRegistry.(requestCode: Int, camera: Boolean) -> Unit = { _, _ -> },
  ) {
    val owner =
        object : ActivityResultRegistryOwner {
          override val activityResultRegistry: ActivityResultRegistry = FakeRegistry(answer)
        }
    compose.setContent {
      SampleAppTheme {
        CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
          ReferencePhotoSection(sheet, { sources += it }, {})
        }
      }
    }
  }

  private fun pick(camera: Boolean) {
    compose.onNodeWithTag(SubstitutionTestTags.PHOTO_ADD).performClick()
    compose.onNodeWithTag(SubstitutionTestTags.photoSource(camera)).performClick()
    compose.waitForIdle()
  }

  @Test
  fun cameraAndGalleryResults_reachTheDraftAndACancelledPickerChangesNothing() {
    val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
    val uri = Uri.parse("content://media/picked/1")
    var cancel = false
    show { code, camera -> dispatchResult(code, if (cancel) null else if (camera) bitmap else uri) }

    pick(camera = true)
    pick(camera = false)
    cancel = true
    pick(camera = true)
    pick(camera = false)

    assertEquals(2, sources.size)
    assertSame(bitmap, (sources[0] as ProfilePhotoSource.Camera).bitmap)
    assertEquals(uri, (sources[1] as ProfilePhotoSource.Gallery).uri)
    compose.onNodeWithTag(SubstitutionTestTags.PHOTO_SOURCE_UNAVAILABLE).assertDoesNotExist()
  }

  @Test
  fun pickerThatCannotStart_suggestsTheOtherSourceAndLeavesTheDraftUnchanged() {
    var galleryWorks = false
    show { code, camera ->
      when {
        camera -> throw ActivityNotFoundException("No camera app")
        galleryWorks -> dispatchResult(code, null)
        else -> throw SecurityException("Picker not allowed")
      }
    }

    pick(camera = true)
    compose
        .onNodeWithText("The camera could not open. Choose a photo from the gallery.")
        .assertExists()
    pick(camera = false)
    compose.onNodeWithText("The gallery could not open. Take a photo instead.").assertExists()
    galleryWorks = true
    pick(camera = false)

    assertTrue(sources.isEmpty())
    compose.onNodeWithTag(SubstitutionTestTags.PHOTO_SOURCE_UNAVAILABLE).assertDoesNotExist()
    compose.onNodeWithTag(SubstitutionTestTags.PHOTO_ADD).assertExists()
  }

  @Test
  fun undecodablePhoto_stillShowsThePhotoActions() {
    show(SubstitutionSheetState("milk", ASK_ME, ReferencePhoto(byteArrayOf(1, 2, 3))))

    compose.onNodeWithText("Photo added").assertExists()
    compose.onNodeWithTag(SubstitutionTestTags.PHOTO_REPLACE).assertExists()
  }
}
