package com.commando.app.emulator.auth

// AI assistance: Claude Code (#397).
import com.commando.app.emulator.auth.FirebaseAuthEmulator.runTest
import com.commando.app.model.authentication.AuthRepositoryFirebase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Real SDK reset requests against demo-commando only; they never change the session. */
@RunWith(RobolectricTestRunner::class)
class PasswordResetEmulatorTest {
  private val auth = FirebaseAuthEmulator.connect()
  private val repository = AuthRepositoryFirebase(auth)

  @Test
  fun existingAndUnknownAccountsBothSucceedWithoutSigningIn() = runTest {
    FirebaseAuthEmulator.clearAccounts()
    val user = repository.signUpWithEmail("alice@example.test", "example-password-1").getOrThrow()
    repository.signOut().getOrThrow()
    assertTrue(repository.sendPasswordResetEmail(" alice@example.test ").isSuccess)
    assertTrue(repository.sendPasswordResetEmail("nobody@example.test").isSuccess)
    assertNull(repository.currentUser)
    repository.signInWithEmail("alice@example.test", "example-password-1").getOrThrow()
    assertTrue(repository.sendPasswordResetEmail("nobody@example.test").isSuccess)
    assertEquals(user.uid, repository.currentUser?.uid)
  }
}
