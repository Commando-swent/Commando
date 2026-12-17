package com.commando.app.ui.orders

// AI assistance: OpenAI Codex (receipt picker, cache and panel regressions).

import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import com.commando.app.FileProviderTestRule
import com.commando.app.R
import com.commando.app.model.ProfilePhotoSource
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReceiptPanelTest {
  @get:Rule val compose = createComposeRule()
  @get:Rule val providerPaths = FileProviderTestRule()
  private val resources
    get() = RuntimeEnvironment.getApplication().resources

  private var action = ""
  private val shown = MutableStateFlow(ReceiptState())
  private val pendingResults = mutableListOf<() -> Unit>()
  private var repeatResult: (() -> Unit)? = null

  private fun render(state: ReceiptState) {
    shown.value = state
    compose.setContent {
      val current by shown.collectAsState()
      ReceiptPanel(
          current,
          { action = "refresh" },
          { action = "camera" },
          { action = "gallery" },
          Modifier.testTag("receipt-root"),
      )
    }
  }

  private fun label(id: Int) = compose.onNodeWithText(resources.getString(id))

  private fun entry(
      dispatchImmediately: Boolean = true,
      pick: (Any?) -> Any? = { input ->
        if (input is android.net.Uri) true else android.net.Uri.parse("content://receipt")
      },
  ): ReceiptViewModel {
    val model = mockk<ReceiptViewModel>(relaxed = true)
    every { model.state } returns MutableStateFlow(ReceiptState(visible = true, canWrite = true))
    every { model.beginPhotoSelection() } returns "owner"
    val owner =
        object : ActivityResultRegistryOwner {
          override val activityResultRegistry =
              object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                  val result = pick(input)
                  repeatResult = { dispatchResult(requestCode, result) }
                  pendingResults += requireNotNull(repeatResult)
                  if (dispatchImmediately) repeatResult?.invoke()
                }
              }
        }
    compose.setContent {
      CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
        ReceiptEntry(model)
      }
    }
    return model
  }

  @Test
  fun cameraAndGalleryResultsKeepTheirSingleUseSelectionToken() {
    val model = entry()
    label(R.string.profile_photo_camera).performClick()
    verify(exactly = 1) {
      model.save(
          "owner",
          match<ProfilePhotoSource.Gallery> {
            it.uri.authority == "com.commando.app.receipt-files"
          },
      )
    }
    label(R.string.profile_photo_gallery).performClick()
    repeatResult?.invoke()
    verify(exactly = 1) {
      model.save("owner", ProfilePhotoSource.Gallery(android.net.Uri.parse("content://receipt")))
    }
  }

  @Test
  fun delayedCameraResultCannotBorrowTheNewerGalleryToken() {
    val model = entry(dispatchImmediately = false)
    every { model.beginPhotoSelection() } returnsMany listOf("camera-token", "gallery-token")
    label(R.string.profile_photo_camera).performClick()
    label(R.string.profile_photo_gallery).performClick()
    pendingResults[0]()
    pendingResults[1]()
    verify(exactly = 1) {
      model.save(
          "camera-token",
          match<ProfilePhotoSource.Gallery> {
            it.uri.authority == "com.commando.app.receipt-files"
          },
      )
    }
    verify(exactly = 0) {
      model.save(
          "gallery-token",
          match<ProfilePhotoSource.Gallery> {
            it.uri.authority == "com.commando.app.receipt-files"
          },
      )
    }
    verify(exactly = 1) {
      model.save(
          "gallery-token",
          ProfilePhotoSource.Gallery(android.net.Uri.parse("content://receipt")),
      )
    }
  }

  @Test
  fun cancellingEitherPickerDoesNotSaveAnImage() {
    val model = entry { if (it is android.net.Uri) false else null }
    label(R.string.profile_photo_camera).performClick()
    label(R.string.profile_photo_gallery).performClick()
    verify(exactly = 0) { model.save(any(), any()) }
    verify(exactly = 2) { model.cancelPhotoSelection("owner") }
  }

  @Test
  fun endingTheSessionBeforeThePickerOpensDoesNotSubmit() {
    val model = entry()
    every { model.beginPhotoSelection() } returns null
    label(R.string.profile_photo_camera).performClick()
    verify(exactly = 0) { model.save(any(), any()) }
  }

  @Test
  fun unavailableOrDeniedPickersReportRecoverableFailure() {
    var failure: RuntimeException = ActivityNotFoundException()
    val model = entry { throw failure }
    label(R.string.profile_photo_camera).performClick()
    verify(exactly = 1) { model.photoFailure() }
    failure = SecurityException()
    label(R.string.profile_photo_gallery).performClick()
    verify(exactly = 2) { model.photoFailure() }
  }

  @Test
  fun expiredCameraFilesAreRemovedWithoutDeletingFreshCaptures() {
    val context = RuntimeEnvironment.getApplication()
    val directory = java.io.File(context.cacheDir, "receipt-camera").apply { mkdirs() }
    val old =
        java.io.File(directory, "expired.jpg").apply {
          writeText("old")
          setLastModified(1L)
        }
    val fresh = java.io.File(directory, "fresh.jpg").apply { writeText("fresh") }
    entry()
    label(R.string.profile_photo_camera).performClick()
    assertEquals(false, old.exists())
    assertEquals(true, fresh.exists())
  }

  private fun cleanupWithFailedFirstDeletion(delete: () -> Boolean) {
    val directory = mockk<File>()
    val stuck = mockk<File>()
    val removable = mockk<File>()
    every { directory.listFiles() } returns arrayOf(stuck, removable)
    every { stuck.lastModified() } returns 1L
    every { stuck.delete() } answers { delete() }
    every { stuck.exists() } returns true
    every { removable.lastModified() } returns 1L
    every { removable.delete() } returns true
    removeExpiredReceiptCaptures(directory, 2L)
    verify(exactly = 1) { removable.delete() }
  }

  @Test
  fun failedExpiryDeletionDoesNotSkipOtherExpiredFiles() {
    cleanupWithFailedFirstDeletion { false }
  }

  @Test
  fun deniedExpiryDeletionDoesNotSkipOtherExpiredFiles() {
    cleanupWithFailedFirstDeletion { throw SecurityException() }
  }

  @Test
  fun unavailablePrivateCameraStorageReportsFailureWithoutSaving() {
    java.io
        .File(RuntimeEnvironment.getApplication().cacheDir, "receipt-camera")
        .writeText("not a directory")
    val model = entry()
    label(R.string.profile_photo_camera).performClick()
    verify(exactly = 1) { model.photoFailure() }
    verify(exactly = 0) { model.save(any(), any()) }
  }

  @Test
  fun loadingDisablesRefreshAndPhotoActions() {
    render(ReceiptState(visible = true, canWrite = true, loading = true))
    label(R.string.receipt_loading).assertExists()
    compose
        .onNodeWithContentDescription(resources.getString(R.string.receipt_refresh))
        .assertIsNotEnabled()
    label(R.string.profile_photo_camera).assertIsNotEnabled()
  }

  @Test
  fun savingPreventsDuplicateSubmission() {
    render(ReceiptState(visible = true, canWrite = true, saving = true))
    label(R.string.receipt_saving).assertExists()
    label(R.string.profile_photo_gallery).assertIsNotEnabled()
  }

  @Test
  fun failureOffersRefreshWithoutClaimingTheReceiptIsAbsent() {
    render(
        ReceiptState(
            visible = true,
            failure =
                ReceiptFailure.Load(com.commando.app.data.repository.orders.OrderError.Unknown),
        )
    )
    label(R.string.receipt_failed).assertExists()
    label(R.string.receipt_absent).assertDoesNotExist()
    compose
        .onNodeWithContentDescription(resources.getString(R.string.receipt_refresh))
        .performClick()
    assertEquals("refresh", action)
  }

  @Test
  fun saveFailureExplainsThatThePhotoMustBeSelectedAgain() {
    render(
        ReceiptState(
            visible = true,
            canWrite = true,
            failure =
                ReceiptFailure.Save(
                    com.commando.app.data.repository.orders.OrderError.PermissionDenied
                ),
        )
    )
    label(R.string.receipt_save_failed).assertExists()
    label(R.string.receipt_failed).assertDoesNotExist()
    label(R.string.receipt_absent).assertDoesNotExist()
  }

  @Test
  fun requesterHasNoUploadActions() {
    render(
        ReceiptState(
            visible = true,
            image = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap(),
        )
    )
    compose.onNodeWithContentDescription(resources.getString(R.string.receipt_image)).assertExists()
    label(R.string.profile_photo_camera).assertDoesNotExist()
    label(R.string.profile_photo_gallery).assertDoesNotExist()
    compose.runOnIdle { shown.value = ReceiptState() }
    label(R.string.receipt_title).assertDoesNotExist()
  }

  @Test
  @Config(qualifiers = "fr-rFR")
  fun frenchReceiptHasLocalizedFeedback() {
    render(
        ReceiptState(
            visible = true,
            failure =
                ReceiptFailure.Load(com.commando.app.data.repository.orders.OrderError.Unknown),
        )
    )
    label(R.string.receipt_title).assertTextEquals("Ticket de caisse")
    label(R.string.receipt_failed).assertExists()
  }
}
