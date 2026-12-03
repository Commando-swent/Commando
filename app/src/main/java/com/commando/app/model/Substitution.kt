package com.commando.app.model

// AI assistance: Claude Code.
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Largest stored product photo in bytes, as for profile photos; mirrored in firestore.rules. */
const val MAX_PRODUCT_PHOTO_BYTES = 200 * 1024

/** Longest replacement product name in UTF-16 code units; mirrored in firestore.rules. */
const val MAX_REPLACEMENT_NAME_LENGTH = 100

/**
 * Minutes the requester has to answer a replacement proposal (team decision on #490); without an
 * answer the item is skipped. Mirrored by `replacementAnswerDeadline` in firestore.rules (change
 * both together).
 */
const val REPLACEMENT_ANSWER_WINDOW_MINUTES = 5L

/** What the requester wants when an ordered item is unavailable ("Ask me" / "Skip it" in #496). */
enum class SubstitutionPreference {
  ASK_ME,
  SKIP,
}

/**
 * Preference of an item without a saved one. The rules' `acceptsReplacement` assumes the same
 * (change both together).
 */
val DEFAULT_SUBSTITUTION_PREFERENCE = SubstitutionPreference.ASK_ME

/**
 * The preference saved for [productId], or [DEFAULT_SUBSTITUTION_PREFERENCE] when there is none.
 */
fun Map<String, SubstitutionPreference>.preferenceFor(productId: String): SubstitutionPreference =
    this[productId] ?: DEFAULT_SUBSTITUTION_PREFERENCE

/** True when this photo is 1..[MAX_PRODUCT_PHOTO_BYTES] bytes long. */
fun ByteArray.isValidProductPhoto(): Boolean = size in 1..MAX_PRODUCT_PHOTO_BYTES

/**
 * True for a non-blank [name] of at most [MAX_REPLACEMENT_NAME_LENGTH] and a non-negative
 * [unitPriceCents].
 */
fun isValidReplacement(name: String, unitPriceCents: Int): Boolean =
    name.isNotBlank() && name.length <= MAX_REPLACEMENT_NAME_LENGTH && unitPriceCents >= 0

/** Answer stored on a proposal; only the requester moves it from PENDING, once. */
enum class ReplacementResponse {
  PENDING,
  ACCEPTED,
  DECLINED,
}

/**
 * Status shown to both participants. EXPIRED (no answer in time, so the item is skipped) is derived
 * from the answer window, never stored.
 */
enum class ReplacementStatus {
  PENDING,
  ACCEPTED,
  DECLINED,
  EXPIRED,
}

/**
 * The Commando's replacement for the unavailable ordered product [productId]: [name] and
 * [unitPriceCents] (CHF cents) describe the replacement; its photo is stored separately.
 * [respondedAt] is set exactly when [response] is not PENDING.
 */
data class ReplacementProposal(
    val productId: String,
    val name: String,
    val unitPriceCents: Int,
    val response: ReplacementResponse,
    val proposedAt: Instant,
    val respondedAt: Instant? = null,
)

/** First instant at which the proposal can no longer be answered. */
val ReplacementProposal.answerDeadline: Instant
  get() = proposedAt.plus(REPLACEMENT_ANSWER_WINDOW_MINUTES, ChronoUnit.MINUTES)

/** Status at [now]: a PENDING answer becomes EXPIRED from [answerDeadline] on (inclusive). */
fun ReplacementProposal.statusAt(now: Instant): ReplacementStatus =
    when (response) {
      ReplacementResponse.ACCEPTED -> ReplacementStatus.ACCEPTED
      ReplacementResponse.DECLINED -> ReplacementStatus.DECLINED
      ReplacementResponse.PENDING ->
          if (now.isBefore(answerDeadline)) ReplacementStatus.PENDING else ReplacementStatus.EXPIRED
    }
