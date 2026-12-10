package com.commando.app

// AI assistance: OpenAI Codex. Real FileProvider read/encode/cleanup regression for receipt photos.
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.commando.app.data.repository.common.PhotoEncoder
import com.commando.app.data.repository.orders.ReceiptPhotoEncoder
import com.commando.app.model.ProfilePhotoSource
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReceiptCameraEncodingAndroidTest {
  @Test
  fun fullResolutionPrivateCameraUriIsReadableBoundedAndRemovedAfterEncoding() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val authority = "${context.packageName}.receipt-files"
    val directory = File(context.cacheDir, "receipt-camera").apply { mkdirs() }
    val file = File.createTempFile("instrumented-receipt", ".png", directory)
    val source =
        Bitmap.createBitmap(800, 3200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
    try {
      file.outputStream().use { source.compress(Bitmap.CompressFormat.PNG, 100, it) }
      val uri = FileProvider.getUriForFile(context, authority, file)
      val bytes =
          ReceiptPhotoEncoder(context.contentResolver, authority)
              .encode(ProfilePhotoSource.Gallery(uri))
      val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
      try {
        assertEquals(1600, decoded.height)
        assertEquals(400, decoded.width)
        assertTrue(bytes.size in 1..PhotoEncoder.MAX_BYTES)
        val pixel = decoded.getPixel(10, 10)
        assertTrue(kotlin.math.abs(Color.red(pixel) - Color.green(pixel)) <= 2)
        assertFalse(file.exists())
      } finally {
        decoded.recycle()
      }
    } finally {
      source.recycle()
      file.delete()
    }
  }
}
