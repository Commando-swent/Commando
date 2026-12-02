package com.commando.app.model.authentication

// AI assistance: Claude Code (#529).
import org.junit.Assert.assertEquals
import org.junit.Test

class CampusEligibilityTest {
  @Test
  fun onlyVerifiedExactEpflAddressesAreEligible() {
    val campus = listOf("alex@epfl.ch", "Alex.Martin@EPFL.CH")
    val others =
        "alex@student.epfl.ch alex@epfl.ch.example.com alex@notepfl.ch alex@epfl.com @epfl.ch x@gmail.com"
    (campus + others.split(" ") + listOf(" alex@epfl.ch", null)).forEach { email ->
      val verified = AuthUser("alex", email = email, isEmailVerified = true)
      assertEquals(email, email in campus, CampusEligibility.isEligible(verified))
      assertEquals(
          email,
          false,
          CampusEligibility.isEligible(verified.copy(isEmailVerified = false)),
      )
    }
  }
}
