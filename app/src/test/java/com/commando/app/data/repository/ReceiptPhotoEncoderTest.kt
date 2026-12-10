package com.commando.app.data.repository

// AI assistance: OpenAI Codex (receipt legibility and bounded encoding regressions).
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.core.content.FileProvider
import com.commando.app.FileProviderTestRule
import com.commando.app.data.repository.common.PhotoEncoder
import com.commando.app.data.repository.orders.ReceiptPhotoEncoder
import com.commando.app.data.repository.ratings.context
import com.commando.app.model.ProfilePhotoSource
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReceiptPhotoEncoderTest {
  @get:Rule val providerPaths = FileProviderTestRule()
  private val context = RuntimeEnvironment.getApplication()
  private val authority = "${context.packageName}.receipt-files"
  private val encoder =
      ReceiptPhotoEncoder(context.contentResolver, authority, Dispatchers.Unconfined)

  private fun receipt(): Bitmap =
      Bitmap.createBitmap(800, 3200, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.WHITE)
        val paint =
            Paint().apply {
              color = Color.RED
              textSize = 32f
            }
        val canvas = Canvas(this)
        canvas.drawRect(0f, 0f, 60f, 60f, paint)
        repeat(75) { canvas.drawText("Item $it             CHF 1.20", 20f, 40f + it * 40, paint) }
      }

  private fun verifyReceipt(source: ProfilePhotoSource) = runBlocking {
    val bytes = encoder.encode(source)
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    assertEquals(1600, decoded.height)
    assertEquals(400, decoded.width)
    assertTrue(bytes.size in 1..PhotoEncoder.MAX_BYTES)
    val pixel = decoded.getPixel(10, 10)
    assertTrue(kotlin.math.abs(Color.red(pixel) - Color.green(pixel)) <= 2)
    assertTrue(kotlin.math.abs(Color.green(pixel) - Color.blue(pixel)) <= 2)
  }

  @Test
  fun tallCameraReceiptKeepsTextResolutionWithinTheStoredSizeLimit() {
    verifyReceipt(ProfilePhotoSource.Camera(receipt()))
  }

  @Test
  fun galleryReceiptKeepsTextResolutionAndDoesNotDeleteTheOriginal() {
    val file = File.createTempFile("receipt-source", ".png", context.cacheDir)
    file.outputStream().use { receipt().compress(Bitmap.CompressFormat.PNG, 100, it) }
    verifyReceipt(ProfilePhotoSource.Gallery(Uri.fromFile(file)))
    assertTrue(file.exists())
    file.delete()
  }

  @Test
  fun appOwnedFullResolutionCameraFileIsDeletedAfterEncoding() {
    val directory = File(context.cacheDir, "receipt-camera").apply { mkdirs() }
    val file = File.createTempFile("receipt-source", ".png", directory)
    file.outputStream().use { receipt().compress(Bitmap.CompressFormat.PNG, 100, it) }
    val uri = FileProvider.getUriForFile(context, authority, file)
    verifyReceipt(ProfilePhotoSource.Gallery(uri))
    assertFalse(file.exists())
  }

  @Test(expected = IllegalStateException::class)
  fun excessivelyDetailedImageNeverEscapesThe200KiBLimit() = runBlocking {
    val random = java.util.Random(7)
    val pixels =
        IntArray(1600 * 1600) {
          val grey = random.nextInt(256)
          Color.rgb(grey, grey, grey)
        }
    val image = Bitmap.createBitmap(pixels, 1600, 1600, Bitmap.Config.ARGB_8888)
    encoder.encode(ProfilePhotoSource.Camera(image))
    Unit
  }
}
