package com.commando.app.model.authentication

// AI assistance: Claude Code (#529).

/** The app's campus rule, mirrored by `isCampusVerified` in `firestore.rules`: exact @epfl.ch. */
object CampusEligibility {
  private val campusEmail = Regex("[^@\\s]+@epfl\\.ch", RegexOption.IGNORE_CASE)

  fun isCampusEmail(email: String?): Boolean = email != null && campusEmail.matches(email)

  fun isEligible(user: AuthUser): Boolean = user.isEmailVerified && isCampusEmail(user.email)
}
