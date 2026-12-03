package com.commando.app.model

// AI assistance: Claude Code.
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for the photo and replacement bounds in model/Substitution.kt (#490). */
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

  @Test
  fun isValidReplacement_acceptsNamesUpToTheLimitAndZeroPrice() {
    assertTrue(isValidReplacement("Oat milk", 250))
    assertTrue(isValidReplacement("a".repeat(MAX_REPLACEMENT_NAME_LENGTH), 0))
  }

  @Test
  fun isValidReplacement_rejectsLongBlankNamesAndNegativePrices() {
    assertFalse(isValidReplacement("a".repeat(MAX_REPLACEMENT_NAME_LENGTH + 1), 100))
    assertFalse(isValidReplacement("   ", 100))
    assertFalse(isValidReplacement("", 100))
    assertFalse(isValidReplacement("Oat milk", -1))
    // The emoji counts as two UTF-16 units, so this name has 101.
    assertFalse(
        isValidReplacement("a".repeat(MAX_REPLACEMENT_NAME_LENGTH - 1) + "\uD83D\uDE00", 100)
    )
  }
}
