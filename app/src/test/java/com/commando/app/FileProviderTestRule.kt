package com.commando.app

// AI assistance: OpenAI Codex (Robolectric FileProvider sandbox isolation).

import androidx.core.content.FileProvider
import org.junit.rules.ExternalResource

/**
 * AndroidX caches paths globally; each Robolectric test gets a different private cache directory.
 */
class FileProviderTestRule : ExternalResource() {
  override fun before() {
    val field = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
    val paths = field.get(null) as MutableMap<*, *>
    synchronized(paths) { paths.clear() }
  }
}
