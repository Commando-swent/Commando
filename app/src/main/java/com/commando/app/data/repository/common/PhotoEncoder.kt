package com.commando.app.data.repository.common

// AI assistance: Claude Code (moved out of ProfilePhotoRepositoryFirestore for #579);
// OpenAI Codex (receipt-specific limits, greyscale encoding and bitmap ownership).
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import androidx.core.graphics.createBitmap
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
    private val maxSide: Int = MAX_SIDE,
    private val greyscale: Boolean = false,
) {
  /**
   * Scales [source] to at most [maxSide] pixels per side and compresses it to a JPEG of at most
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
              decoder.setTargetSampleSize((longest + maxSide - 1) / maxSide)
              decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
          }
        }
    val scale = minOf(1f, maxSide.toFloat() / maxOf(bitmap.width, bitmap.height))
    val resized =
        bitmap.scale(
            maxOf(1, (bitmap.width * scale).toInt()),
            maxOf(1, (bitmap.height * scale).toInt()),
            filter = true,
        )
    val encoded =
        if (greyscale)
            createBitmap(resized.width, resized.height, Bitmap.Config.ARGB_8888).also { target ->
              val matrix = ColorMatrix().apply { setSaturation(0f) }
              val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) }
              Canvas(target).drawBitmap(resized, 0f, 0f, paint)
            }
        else resized
    try {
      val output = ByteArrayOutputStream()
      val qualities = if (greyscale) listOf(90, 80, 70, 60, 50, 40) else listOf(JPEG_QUALITY)
      for (quality in qualities) {
        output.reset()
        check(encoded.compress(Bitmap.CompressFormat.JPEG, quality, output))
        if (output.size() in 1..MAX_BYTES) return output.toByteArray()
      }
      error("Image exceeds the stored photo limit")
    } finally {
      if (encoded !== resized) encoded.recycle()
      if (resized !== bitmap) resized.recycle()
      if (source is ProfilePhotoSource.Gallery) bitmap.recycle()
    }
  }

  companion object {
    /** Largest encoded photo in bytes; mirrored in firestore.rules. */
    const val MAX_BYTES = 200 * 1024
    private const val MAX_SIDE = 512
    private const val JPEG_QUALITY = 80
  }
}
