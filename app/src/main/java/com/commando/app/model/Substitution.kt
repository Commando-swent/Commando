package com.commando.app.model

// AI assistance: Claude Code.

/** Largest stored product photo in bytes, as for profile photos; mirrored in firestore.rules. */
const val MAX_PRODUCT_PHOTO_BYTES = 200 * 1024

/** What the requester wants when an ordered item is unavailable ("Ask me" / "Skip it" in #496). */
enum class SubstitutionPreference {
  ASK_ME,
  SKIP,
}

/** True when this photo is 1..[MAX_PRODUCT_PHOTO_BYTES] bytes long. */
fun ByteArray.isValidProductPhoto(): Boolean = size in 1..MAX_PRODUCT_PHOTO_BYTES
