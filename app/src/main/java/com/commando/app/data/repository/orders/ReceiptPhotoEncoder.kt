package com.commando.app.data.repository.orders

// AI assistance: OpenAI Codex (receipt-specific image limits and temporary camera cleanup).
import android.content.ContentResolver
import com.commando.app.data.repository.common.PhotoEncoder
import com.commando.app.model.ProfilePhotoSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Keeps receipt text at up to 1600 pixels, in greyscale, within the existing 200 KiB rule limit.
 */
class ReceiptPhotoEncoder(
    private val resolver: ContentResolver,
    private val cameraAuthority: String? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  private val encoder = PhotoEncoder(resolver, ioDispatcher, maxSide = 1600, greyscale = true)

  suspend fun encode(source: ProfilePhotoSource): ByteArray =
      try {
        encoder.encode(source)
      } finally {
        if (
            source is ProfilePhotoSource.Gallery &&
                cameraAuthority != null &&
                source.uri.authority == cameraAuthority
        )
            withContext(NonCancellable + ioDispatcher) { resolver.delete(source.uri, null, null) }
      }
}
