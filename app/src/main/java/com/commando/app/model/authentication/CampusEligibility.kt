package com.commando.app.model.authentication

// AI assistance: Claude Code (#529).

/** The app's campus rule, mirrored by `isCampusVerified` in `firestore.rules`: exact @epfl.ch. */
object CampusEligibility {
  private val campusEmail = Regex("[^@\\s]+@epfl\\.ch", RegexOption.IGNORE_CASE)

  /**
   * Matches an exact @epfl.ch address ignoring case, without trimming. Null, blank addresses, ASCII
   * regex whitespace (`\s`) anywhere, subdomains and suffixes are rejected. This does not prove
   * verification.
   */
  fun isCampusEmail(email: String?): Boolean = email != null && campusEmail.matches(email)

  /**
   * Requires both Firebase email verification and [isCampusEmail]; a campus address alone is
   * insufficient. The email follows the same case, null and whitespace rules.
   */
  fun isEligible(user: AuthUser): Boolean = user.isEmailVerified && isCampusEmail(user.email)
}
