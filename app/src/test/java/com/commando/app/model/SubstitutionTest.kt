package com.commando.app.model

// AI assistance: Claude Code.
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for the photo, replacement and answer rules in model/Substitution.kt (#490). */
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

  private val proposedAt = Instant.parse("2026-12-03T10:00:00Z")

  private fun proposal(response: ReplacementResponse) =
      ReplacementProposal("milk", "Oat milk", 250, response, proposedAt)

  @Test
  fun answerDeadline_isTheWindowAfterTheProposal() {
    assertEquals(
        proposedAt.plus(Duration.ofMinutes(REPLACEMENT_ANSWER_WINDOW_MINUTES)),
        proposal(ReplacementResponse.PENDING).answerDeadline,
    )
  }

  @Test
  fun statusAt_isPendingUntilTheDeadlineThenExpired() {
    val pending = proposal(ReplacementResponse.PENDING)
    val deadline = pending.answerDeadline
    assertEquals(ReplacementStatus.PENDING, pending.statusAt(proposedAt))
    assertEquals(ReplacementStatus.PENDING, pending.statusAt(deadline.minusNanos(1)))
    assertEquals(ReplacementStatus.EXPIRED, pending.statusAt(deadline))
    assertEquals(ReplacementStatus.EXPIRED, pending.statusAt(deadline.plusSeconds(3600)))
  }

  @Test
  fun statusAt_keepsStoredAnswersAfterTheDeadline() {
    val accepted = proposal(ReplacementResponse.ACCEPTED)
    val declined = proposal(ReplacementResponse.DECLINED)
    for (now in listOf(proposedAt, accepted.answerDeadline.plusSeconds(3600))) {
      assertEquals(ReplacementStatus.ACCEPTED, accepted.statusAt(now))
      assertEquals(ReplacementStatus.DECLINED, declined.statusAt(now))
    }
  }

  @Test
  fun preferenceFor_returnsTheSavedOneElseTheDefault() {
    val saved = mapOf("milk" to SubstitutionPreference.SKIP)
    assertEquals(SubstitutionPreference.SKIP, saved.preferenceFor("milk"))
    assertEquals(SubstitutionPreference.ASK_ME, saved.preferenceFor("bread"))
  }
}
