package com.commando.app.data.repository

// AI assistance: Claude Code.
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.commando.app.data.repository.common.PhotoEncoder
import com.commando.app.model.ProfilePhotoSource
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/** Tests of [PhotoEncoder], shared by profile and product reference photos (#579). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoEncoderTest {
  private val encoder =
      PhotoEncoder(RuntimeEnvironment.getApplication().contentResolver, Dispatchers.Unconfined)

  private fun encode(source: ProfilePhotoSource) = runBlocking { encoder.encode(source) }

  private fun encodeCamera(width: Int, height: Int): Bitmap {
    val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val bytes = encode(ProfilePhotoSource.Camera(source))
    assertTrue(bytes.size in 1..PhotoEncoder.MAX_BYTES)
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
  }

  @Test
  fun largePhoto_isScaledDownToTheLongestSideKeepingItsRatio() {
    val decoded = encodeCamera(2048, 1024)
    assertEquals(512, decoded.width)
    assertEquals(256, decoded.height)
  }

  @Test
  fun smallPhoto_isNotEnlarged() {
    val decoded = encodeCamera(40, 20)
    assertEquals(40, decoded.width)
    assertEquals(20, decoded.height)
  }

  @Test
  fun galleryPhoto_isDecodedAndScaledDown() {
    val file = File.createTempFile("gallery", ".png").apply { deleteOnExit() }
    file.outputStream().use {
      Bitmap.createBitmap(1600, 800, Bitmap.Config.ARGB_8888)
          .compress(Bitmap.CompressFormat.PNG, 100, it)
    }
    val bytes = encode(ProfilePhotoSource.Gallery(Uri.fromFile(file)))
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    assertTrue(maxOf(decoded.width, decoded.height) <= 512)
    assertEquals(2 * decoded.height, decoded.width)
  }

  @Test(expected = Exception::class)
  fun unreadableGalleryPhoto_throws() {
    encode(ProfilePhotoSource.Gallery(Uri.parse("content://missing/photo.jpg")))
  }
}
