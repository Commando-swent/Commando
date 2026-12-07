package com.commando.app.data.repository

// AI assistance: Claude Code (moved out of ProfilePhotoRepositoryFirestore for #579).
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.core.graphics.scale
import com.commando.app.model.ProfilePhotoSource
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Turns a camera or gallery photo into the small JPEG stored in Firestore, shared by profile photos
 * and product reference photos (#579). [resolver] reads gallery images; the encoding runs on
 * [ioDispatcher], off the main thread.
 */
class PhotoEncoder(
    private val resolver: ContentResolver,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  /**
   * Scales [source] to at most [MAX_SIDE] pixels per side and compresses it to a JPEG of at most
   * [MAX_BYTES] bytes on [ioDispatcher]. Throws when the image cannot be read.
   */
  suspend fun encode(source: ProfilePhotoSource): ByteArray =
      withContext(ioDispatcher) { encodeBlocking(source) }

  private fun encodeBlocking(source: ProfilePhotoSource): ByteArray {
    val bitmap =
        when (source) {
          is ProfilePhotoSource.Camera -> source.bitmap
          is ProfilePhotoSource.Gallery -> {
            val input = ImageDecoder.createSource(resolver, source.uri)
            ImageDecoder.decodeBitmap(input) { decoder, info, _ ->
              val longest = maxOf(info.size.width, info.size.height)
              decoder.setTargetSampleSize((longest + MAX_SIDE - 1) / MAX_SIDE)
              decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
          }
        }
    val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height))
    val resized =
        bitmap.scale(
            maxOf(1, (bitmap.width * scale).toInt()),
            maxOf(1, (bitmap.height * scale).toInt()),
            filter = true,
        )
    val output = ByteArrayOutputStream()
    check(resized.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output))
    return output.toByteArray().also { require(it.size in 1..MAX_BYTES) }
  }

  companion object {
    /** Largest encoded photo in bytes; mirrored in firestore.rules. */
    const val MAX_BYTES = 200 * 1024
    private const val MAX_SIDE = 512
    private const val JPEG_QUALITY = 80
  }
}
