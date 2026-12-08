package com.commando.app.ui.orders

import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.*
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import com.commando.app.R
import com.commando.app.model.ProfilePhotoSource
import io.mockk.*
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
  private val resources
    get() = RuntimeEnvironment.getApplication().resources

  private var action = ""
  private val shown = MutableStateFlow(ReceiptState())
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
      pick: (Any?) -> Any? = { input ->
        if (input == null) Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        else android.net.Uri.parse("content://receipt")
      }
  ): ReceiptViewModel {
    val model = mockk<ReceiptViewModel>(relaxed = true)
    every { model.state } returns MutableStateFlow(ReceiptState(visible = true, canWrite = true))
    every { model.photoOwner() } returns "owner"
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
                  dispatchResult(requestCode, result)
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
  fun cameraAndGalleryResultsKeepThePickerOwnersIdentity() {
    val model = entry()
    label(R.string.profile_photo_camera).performClick()
    verify(exactly = 1) { model.save("owner", any<ProfilePhotoSource.Camera>()) }
    label(R.string.profile_photo_gallery).performClick()
    repeatResult?.invoke()
    verify(exactly = 1) { model.save("owner", any<ProfilePhotoSource.Gallery>()) }
  }

  @Test
  fun cancellingEitherPickerDoesNotSaveAnImage() {
    val model = entry { null }
    label(R.string.profile_photo_camera).performClick()
    label(R.string.profile_photo_gallery).performClick()
    verify(exactly = 0) { model.save(any(), any()) }
  }

  @Test
  fun endingTheSessionBeforeThePickerOpensDoesNotSubmit() {
    val model = entry()
    every { model.photoOwner() } returns null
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
  fun loadingDisablesRefreshAndPhotoActions() {
    render(ReceiptState(visible = true, canWrite = true, loading = true))
    label(R.string.receipt_loading).assertExists()
    label(R.string.receipt_refresh).assertIsNotEnabled()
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
    render(ReceiptState(visible = true, failed = true))
    label(R.string.receipt_failed).assertExists()
    label(R.string.receipt_absent).assertDoesNotExist()
    label(R.string.receipt_refresh).performClick()
    assertEquals("refresh", action)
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
    render(ReceiptState(visible = true, failed = true))
    label(R.string.receipt_title).assertTextEquals("Ticket de caisse")
    label(R.string.receipt_failed).assertExists()
  }
}
