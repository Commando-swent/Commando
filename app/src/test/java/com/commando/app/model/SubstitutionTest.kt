package com.commando.app.model

// AI assistance: Claude Code.
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for the product photo size bound in model/Substitution.kt (#490). */
class SubstitutionTest {
  @Test
  fun isValidProductPhoto_acceptsOneByteUpToTheLimit() {
    assertTrue(ByteArray(1).isValidProductPhoto())
    assertTrue(ByteArray(MAX_PRODUCT_PHOTO_BYTES).isValidProductPhoto())
  }

  @Test
  fun isValidProductPhoto_rejectsEmptyAndOversizedPhotos() {
    assertFalse(ByteArray(0).isValidProductPhoto())
    assertFalse(ByteArray(MAX_PRODUCT_PHOTO_BYTES + 1).isValidProductPhoto())
  }
}
