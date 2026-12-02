package com.commando.app.model.authentication

// AI assistance: Claude (Anthropic).
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import androidx.credentials.Credential
import androidx.credentials.CustomCredential
import androidx.credentials.PasswordCredential
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.FirebaseException
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.AuthResult
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthCredential
import com.google.firebase.auth.UserProfileChangeRequest
import io.mockk.CapturingSlot
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Unit tests for [AuthRepositoryFirebase] with a mocked [FirebaseAuth] and a fake helper. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AuthRepositoryFirebaseTest {
  private val alice =
      AuthUser("alice", "Alice Example", "alice@example.test", "https://example.test/alice.png")
  private val bob =
      AuthUser("bob", "Bob Example", "bob@example.test", "https://example.test/bob.png")

  private val auth = mockk<FirebaseAuth>()
  private val helper = FakeGoogleSignInHelper()
  private val repository = AuthRepositoryFirebase(auth, helper)

  /** Records calls and returns canned values; never inspects real tokens. */
  private class FakeGoogleSignInHelper : GoogleSignInHelper {
    val idToken = "id-token.example.test"
    val firebaseCredential = mockk<AuthCredential>()
    var extractError: Exception? = null
    val extractedBundles = mutableListOf<Bundle>()
    val convertedTokens = mutableListOf<String>()

    override fun extractIdTokenCredential(bundle: Bundle): GoogleIdTokenCredential {
      extractedBundles.add(bundle)
      extractError?.let { throw it }
      val credential = mockk<GoogleIdTokenCredential>()
      every { credential.idToken } returns idToken
      return credential
    }

    override fun toFirebaseCredential(idToken: String): AuthCredential {
      convertedTokens.add(idToken)
      return firebaseCredential
    }
  }

  private enum class Operation {
    SIGN_UP,
    EMAIL,
    GOOGLE;

    fun stub(auth: FirebaseAuth, task: Task<AuthResult>) {
      when (this) {
        SIGN_UP -> every { auth.createUserWithEmailAndPassword(any(), any()) } returns task
        EMAIL -> every { auth.signInWithEmailAndPassword(any(), any()) } returns task
        GOOGLE -> every { auth.signInWithCredential(any()) } returns task
      }
    }

    suspend fun invoke(repository: AuthRepository): Result<AuthUser> =
        when (this) {
          SIGN_UP -> repository.signUpWithEmail("alice@example.test", "example-password")
          EMAIL -> repository.signInWithEmail("alice@example.test", "example-password")
          GOOGLE -> repository.signInWithGoogle(googleCredential())
        }
  }

  private fun firebaseUser(user: AuthUser): FirebaseUser {
    val firebaseUser = mockk<FirebaseUser>()
    every { firebaseUser.uid } returns user.uid
    every { firebaseUser.displayName } returns user.displayName
    every { firebaseUser.email } returns user.email
    every { firebaseUser.photoUrl } returns user.photoUrl?.let { Uri.parse(it) }
    every { firebaseUser.isEmailVerified } returns user.isEmailVerified
    every { firebaseUser.sendEmailVerification() } returns Tasks.forResult(null)
    return firebaseUser
  }

  private fun authResult(user: FirebaseUser?): Task<AuthResult> {
    val result = mockk<AuthResult>()
    every { result.user } returns user
    return Tasks.forResult(result)
  }

  private fun assertFailure(
      operation: Operation,
      error: Exception,
      expected: KClass<out AuthException>,
  ) = runTest {
    operation.stub(auth, Tasks.forException(error))

    val returned = operation.invoke(repository).exceptionOrNull()

    assertTrue(
        "$operation with $error must map to ${expected.simpleName} but was $returned",
        expected.isInstance(returned),
    )
    assertSame(error, returned?.cause)
  }

  private fun assertFailureForAll(error: Exception, expected: KClass<out AuthException>) =
      Operation.entries.forEach { assertFailure(it, error, expected) }

  // ---------- success ----------

  @Test
  fun eachOperationReturnsConvertedUser() = runTest {
    for (operation in Operation.entries) {
      operation.stub(auth, authResult(firebaseUser(alice)))
      assertEquals(Result.success(alice), operation.invoke(repository))
    }
  }

  @Test
  fun eachOperationKeepsNullProfileFields() = runTest {
    val minimal = AuthUser("minimal")
    for (operation in Operation.entries) {
      operation.stub(auth, authResult(firebaseUser(minimal)))
      val user = operation.invoke(repository).getOrThrow()
      assertEquals("minimal", user.uid)
      assertNull(user.displayName)
      assertNull(user.email)
      assertNull(user.photoUrl)
    }
  }

  @Test
  fun signUpTrimsEmailAndKeepsPassword() = runTest {
    Operation.SIGN_UP.stub(auth, authResult(firebaseUser(alice)))

    repository.signUpWithEmail("  alice@example.test ", " pass word ")

    verify(exactly = 1) { auth.createUserWithEmailAndPassword("alice@example.test", " pass word ") }
  }

  @Test
  fun signInTrimsEmailAndKeepsPassword() = runTest {
    Operation.EMAIL.stub(auth, authResult(firebaseUser(alice)))

    repository.signInWithEmail("  alice@example.test ", " pass word ")

    verify(exactly = 1) { auth.signInWithEmailAndPassword("alice@example.test", " pass word ") }
  }

  @Test
  fun googleSignInPassesBundleAndTokenThroughHelper() = runTest {
    Operation.GOOGLE.stub(auth, authResult(firebaseUser(alice)))
    val credential = googleCredential()

    assertEquals(Result.success(alice), repository.signInWithGoogle(credential))

    assertSame(credential.data, helper.extractedBundles.single())
    assertEquals(listOf(helper.idToken), helper.convertedTokens)
    verify(exactly = 1) { auth.signInWithCredential(helper.firebaseCredential) }
  }

  // ---------- null user ----------

  @Test
  fun nullUserIsUnknownForEachOperation() = runTest {
    for (operation in Operation.entries) {
      operation.stub(auth, authResult(null))
      val returned = operation.invoke(repository).exceptionOrNull()
      assertTrue("$operation returned $returned", returned is AuthException.Unknown)
    }
  }

  // ---------- error mapping ----------

  @Test
  fun googleIdTokenParsingExceptionMapsToInvalidGoogleCredential() =
      assertFailureForAll(
          GoogleIdTokenParsingException(IllegalArgumentException("malformed")),
          AuthException.InvalidGoogleCredential::class,
      )

  @Test
  fun networkExceptionMapsToNetwork() =
      assertFailureForAll(FirebaseNetworkException("offline"), AuthException.Network::class)

  @Test
  fun tooManyRequestsMapsToTooManyRequests() =
      assertFailureForAll(
          FirebaseTooManyRequestsException("slow down"),
          AuthException.TooManyRequests::class,
      )

  @Test
  fun weakPasswordMapsToUnknownNotInvalidCredentials() =
      assertFailureForAll(
          FirebaseAuthWeakPasswordException("ERROR_WEAK_PASSWORD", "weak", "too short"),
          AuthException.Unknown::class,
      )

  @Test
  fun emailAlreadyInUseDependsOnOperation() {
    fun error() = FirebaseAuthUserCollisionException("ERROR_EMAIL_ALREADY_IN_USE", "in use")
    assertFailure(Operation.SIGN_UP, error(), AuthException.EmailAlreadyInUse::class)
    assertFailure(Operation.GOOGLE, error(), AuthException.AccountConflict::class)
    assertFailure(Operation.EMAIL, error(), AuthException.AccountConflict::class)
  }

  @Test
  fun otherCollisionsMapToAccountConflict() {
    for (code in
        listOf(
            "ERROR_ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL",
            "ERROR_CREDENTIAL_ALREADY_IN_USE",
            "ERROR_SOMETHING_ELSE",
        )) {
      assertFailureForAll(
          FirebaseAuthUserCollisionException(code, "collision"),
          AuthException.AccountConflict::class,
      )
    }
  }

  @Test
  fun invalidEmailMapsToInvalidEmailForEveryOperation() =
      assertFailureForAll(
          FirebaseAuthInvalidCredentialsException("ERROR_INVALID_EMAIL", "bad email"),
          AuthException.InvalidEmail::class,
      )

  @Test
  fun otherInvalidCredentialsDependOnOperation() {
    for (code in listOf("ERROR_WRONG_PASSWORD", "ERROR_INVALID_CREDENTIAL")) {
      fun error() = FirebaseAuthInvalidCredentialsException(code, "invalid")
      assertFailure(Operation.SIGN_UP, error(), AuthException.InvalidCredentials::class)
      assertFailure(Operation.EMAIL, error(), AuthException.InvalidCredentials::class)
      assertFailure(Operation.GOOGLE, error(), AuthException.InvalidGoogleCredential::class)
    }
  }

  @Test
  fun invalidUserMapsToInvalidCredentials() {
    for (code in
        listOf("ERROR_USER_NOT_FOUND", "ERROR_USER_DISABLED", "ERROR_USER_TOKEN_EXPIRED")) {
      assertFailureForAll(
          FirebaseAuthInvalidUserException(code, "invalid user"),
          AuthException.InvalidCredentials::class,
      )
    }
  }

  @Test
  fun genericFirebaseErrorsMapToUnknown() {
    assertFailureForAll(
        FirebaseAuthException("ERROR_INTERNAL_ERROR", "internal"),
        AuthException.Unknown::class,
    )
    assertFailureForAll(FirebaseException("firebase"), AuthException.Unknown::class)
  }

  @Test
  fun emptyEmailRejectedSynchronouslyBySdkMapsToUnknown() = runTest {
    // The Firebase SDK rejects empty arguments by throwing before returning a Task.
    val error = IllegalArgumentException("Given String is empty or null")
    every { auth.signInWithEmailAndPassword(any(), any()) } throws error

    val returned = repository.signInWithEmail("   ", "example-password").exceptionOrNull()

    assertTrue("returned $returned", returned is AuthException.Unknown)
    assertSame(error, returned?.cause)
    verify(exactly = 1) { auth.signInWithEmailAndPassword("", "example-password") }
  }

  @Test
  fun unexpectedExceptionMapsToUnknown() =
      assertFailureForAll(IllegalStateException("unexpected"), AuthException.Unknown::class)

  // ---------- Google credential handling ----------

  @Test
  fun nonGoogleCredentialsAreRejectedWithoutCallingAuthOrHelper() = runTest {
    val credentials: List<Credential> =
        listOf(
            PasswordCredential("alice@example.test", "example-password"),
            CustomCredential("com.example.test.OTHER", Bundle()),
            CustomCredential(
                GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_SIWG_CREDENTIAL,
                Bundle(),
            ),
        )
    for (credential in credentials) {
      val returned = repository.signInWithGoogle(credential).exceptionOrNull()
      assertTrue(
          "$credential returned $returned",
          returned is AuthException.InvalidGoogleCredential,
      )
    }
    verify(exactly = 0) { auth.signInWithCredential(any()) }
    assertTrue(helper.extractedBundles.isEmpty())
    assertTrue(helper.convertedTokens.isEmpty())
  }

  @Test
  fun helperParsingFailureMapsToInvalidGoogleCredentialWithCause() = runTest {
    val error = GoogleIdTokenParsingException(IllegalArgumentException("malformed"))
    helper.extractError = error

    val returned = repository.signInWithGoogle(googleCredential()).exceptionOrNull()

    assertTrue("returned $returned", returned is AuthException.InvalidGoogleCredential)
    assertSame(error, returned?.cause)
    verify(exactly = 0) { auth.signInWithCredential(any()) }
  }

  @Test
  fun helperUnexpectedFailureMapsToUnknownWithCause() = runTest {
    val error = IllegalStateException("unexpected")
    helper.extractError = error

    val returned = repository.signInWithGoogle(googleCredential()).exceptionOrNull()

    assertTrue("returned $returned", returned is AuthException.Unknown)
    assertSame(error, returned?.cause)
  }

  // ---------- cancellation ----------

  @Test
  fun taskCancelledByFirebaseIsUnknownWhileCallerIsActive() = runTest {
    for (operation in Operation.entries) {
      val cancellation = CancellationException("cancelled by Firebase")
      operation.stub(auth, Tasks.forException(cancellation))
      val returned = operation.invoke(repository).exceptionOrNull()
      assertTrue("$operation returned $returned", returned is AuthException.Unknown)
      assertSame(cancellation, returned?.cause)

      operation.stub(auth, Tasks.forCanceled())
      val canceled = operation.invoke(repository).exceptionOrNull()
      assertTrue("$operation returned $canceled", canceled is AuthException.Unknown)
      assertTrue(canceled?.cause is CancellationException)
    }
  }

  @Test
  fun cancellationOfCallerIsRethrownForEachOperation() = runTest {
    for (operation in Operation.entries) {
      operation.stub(auth, TaskCompletionSource<AuthResult>().task)
      var result: Result<AuthUser>? = null
      val job =
          launch(UnconfinedTestDispatcher(testScheduler)) { result = operation.invoke(repository) }
      assertTrue("$operation must be suspended on the pending task", job.isActive)

      job.cancel()
      advanceUntilIdle()

      assertTrue("$operation job must end cancelled", job.isCancelled)
      assertNull("$operation must not produce a Result", result)
    }
  }

  @Test
  fun helperCancellationIsUnknownWhileCallerIsActive() = runTest {
    val cancellation = CancellationException("cancelled")
    helper.extractError = cancellation

    val returned = repository.signInWithGoogle(googleCredential()).exceptionOrNull()

    assertTrue("returned $returned", returned is AuthException.Unknown)
    assertSame(cancellation, returned?.cause)
    verify(exactly = 0) { auth.signInWithCredential(any()) }
  }

  // ---------- sign out ----------

  // ---------- password reset (#397, AI assistance: Claude Code) ----------

  private suspend fun resetFails(error: Exception): Result<Unit> {
    every { auth.sendPasswordResetEmail(any()) } returns Tasks.forException(error)
    return repository.sendPasswordResetEmail("alex@epfl.ch")
  }

  @Test
  fun sendsTrimmedEmail() = runTest {
    every { auth.sendPasswordResetEmail("alex@epfl.ch") } returns Tasks.forResult(null)
    assertTrue(repository.sendPasswordResetEmail("  alex@epfl.ch ").isSuccess)
    verify(exactly = 1) { auth.sendPasswordResetEmail("alex@epfl.ch") }
  }

  @Test
  fun unknownOrDisabledAccountGetsTheSameNeutralSuccess() = runTest {
    for (code in listOf("ERROR_USER_NOT_FOUND", "ERROR_USER_DISABLED")) {
      assertTrue(resetFails(FirebaseAuthInvalidUserException(code, "no user")).isSuccess)
    }
  }

  @Test
  fun firebaseErrorsMapToAuthExceptions() = runTest {
    val cases =
        mapOf(
            FirebaseNetworkException("offline") to AuthException.Network::class,
            FirebaseTooManyRequestsException("slow down") to AuthException.TooManyRequests::class,
            FirebaseAuthInvalidCredentialsException("ERROR_INVALID_EMAIL", "bad") to
                AuthException.InvalidEmail::class,
            IllegalStateException("boom") to AuthException.Unknown::class,
        )
    for ((error, expected) in cases) {
      val failure = resetFails(error).exceptionOrNull()
      assertEquals(expected, failure!!::class)
      assertEquals(error, failure.cause)
    }
  }

  @Test
  fun resetCancellationIsUnknownOrRethrownToTheCaller() = runTest {
    every { auth.sendPasswordResetEmail(any()) } returns Tasks.forCanceled()
    assertTrue(
        repository.sendPasswordResetEmail("a@b.ch").exceptionOrNull() is AuthException.Unknown
    )
    every { auth.sendPasswordResetEmail(any()) } returns TaskCompletionSource<Void>().task
    var result: Result<Unit>? = null
    val job =
        launch(UnconfinedTestDispatcher(testScheduler)) {
          result = repository.sendPasswordResetEmail("a@b.ch")
        }
    job.cancel()
    advanceUntilIdle()
    assertTrue(job.isCancelled)
    assertNull(result)
  }

  @Test
  fun signOutCallsFirebase() {
    every { auth.signOut() } just Runs

    assertEquals(Result.success(Unit), repository.signOut())

    verify(exactly = 1) { auth.signOut() }
  }

  @Test
  fun signOutFailureMapsToUnknownWithCause() {
    val error = IllegalStateException("sign out failed")
    every { auth.signOut() } throws error

    val returned = repository.signOut().exceptionOrNull()

    assertTrue("returned $returned", returned is AuthException.Unknown)
    assertSame(error, returned?.cause)
  }

  // ---------- default dependencies ----------

  @Test
  fun defaultConstructorUsesFirebaseAuthInstanceAndRealGoogleHelper() = runTest {
    mockkStatic(FirebaseAuth::class)
    try {
      every { FirebaseAuth.getInstance() } returns auth
      every { auth.currentUser } returns firebaseUser(alice)
      val firebaseCredential = slot<AuthCredential>()
      every { auth.signInWithCredential(capture(firebaseCredential)) } returns
          authResult(firebaseUser(alice))
      val idToken = unsignedIdToken()
      val bundle =
          GoogleIdTokenCredential.Builder().setId(alice.email!!).setIdToken(idToken).build().data

      val defaultRepository = AuthRepositoryFirebase()

      assertEquals(alice, defaultRepository.currentUser)
      val user =
          defaultRepository.signInWithGoogle(
              CustomCredential(GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL, bundle)
          )
      assertEquals(Result.success(alice), user)
      assertTrue(firebaseCredential.captured is GoogleAuthCredential)
    } finally {
      unmockkStatic(FirebaseAuth::class)
    }
  }

  // ---------- sign-up name ----------

  private fun nameUpdate(
      user: FirebaseUser,
      task: Task<Void>,
  ): CapturingSlot<UserProfileChangeRequest> {
    val request = slot<UserProfileChangeRequest>()
    every { user.updateProfile(capture(request)) } returns task
    return request
  }

  @Test
  fun signUpSavesTrimmedFullName() = runTest {
    val user = firebaseUser(alice)
    val request = nameUpdate(user, Tasks.forResult(null))
    Operation.SIGN_UP.stub(auth, authResult(user))

    val result = repository.signUpWithEmail("alice@example.test", "pw", "  Alice Example ")

    assertEquals(Result.success(alice), result)
    assertEquals("Alice Example", request.captured.displayName)
    verify(exactly = 1) { user.sendEmailVerification() }
  }

  private fun currentFirebaseUser(): FirebaseUser =
      firebaseUser(alice).also { every { auth.currentUser } returns it }

  @Test
  fun verificationEmailMapsNetworkFailure() = runTest {
    val user = currentFirebaseUser()
    every { user.sendEmailVerification() } returns Tasks.forException(FirebaseNetworkException("x"))
    assertTrue(repository.sendEmailVerification().exceptionOrNull() is AuthException.Network)
  }

  @Test
  fun reloadMapsRateLimiting() = runTest {
    val user = currentFirebaseUser()
    every { user.reload() } returns Tasks.forException(FirebaseTooManyRequestsException("x"))
    assertTrue(repository.reloadCurrentUser().exceptionOrNull() is AuthException.TooManyRequests)
  }

  @Test
  fun firebaseCancelledVerificationTaskMapsToUnknown() = runTest {
    val user = currentFirebaseUser()
    every { user.sendEmailVerification() } returns Tasks.forCanceled()
    assertTrue(repository.sendEmailVerification().exceptionOrNull() is AuthException.Unknown)
  }

  @Test
  fun reloadRejectsAnAccountSwitch() = runTest {
    val user = currentFirebaseUser()
    every { user.reload() } answers
        {
          every { auth.currentUser } returns firebaseUser(bob)
          Tasks.forResult(null)
        }
    assertTrue(repository.reloadCurrentUser().exceptionOrNull() is AuthException.SessionChanged)
  }

  @Test
  fun reloadRefreshesTokenOnlyWhenVerified() = runTest {
    val user = currentFirebaseUser()
    every { user.reload() } returns Tasks.forResult(null)
    every { user.getIdToken(true) } returns Tasks.forResult(null)
    assertEquals(alice, repository.reloadCurrentUser().getOrThrow())
    verify(exactly = 0) { user.getIdToken(true) }
    every { user.isEmailVerified } returns true
    assertEquals(alice.copy(isEmailVerified = true), repository.reloadCurrentUser().getOrThrow())
    verify(exactly = 1) { user.getIdToken(true) }
  }

  @Test
  fun verificationWithoutSessionFailsAndReloadReturnsNull() = runTest {
    every { auth.currentUser } returns null
    assertTrue(repository.sendEmailVerification().exceptionOrNull() is AuthException.SessionChanged)
    assertEquals(Result.success(null), repository.reloadCurrentUser())
  }

  @Test
  fun signUpWithoutNameDoesNotUpdateProfile() = runTest {
    val user = firebaseUser(alice)
    Operation.SIGN_UP.stub(auth, authResult(user))

    repository.signUpWithEmail("alice@example.test", "pw", "  ")

    verify(exactly = 0) { user.updateProfile(any()) }
  }

  @Test
  fun signUpSucceedsWhenSavingNameFails() = runTest {
    val user = firebaseUser(alice)
    nameUpdate(user, Tasks.forException(FirebaseNetworkException("offline")))
    Operation.SIGN_UP.stub(auth, authResult(user))

    assertEquals(Result.success(alice), repository.signUpWithEmail("a@b.test", "pw", "Alice"))
  }

  @Test
  fun observersSeeNewAccountOnlyAfterNameIsSaved() = runTest {
    val listener = slot<FirebaseAuth.AuthStateListener>()
    every { auth.addAuthStateListener(capture(listener)) } just Runs
    every { auth.removeAuthStateListener(any()) } just Runs
    every { auth.currentUser } returns null
    val user = firebaseUser(alice)
    val nameSaved = TaskCompletionSource<Void>()
    nameUpdate(user, nameSaved.task)
    Operation.SIGN_UP.stub(auth, authResult(user))
    val emissions = mutableListOf<AuthUser?>()
    val dispatcher = UnconfinedTestDispatcher(testScheduler)
    backgroundScope.launch(dispatcher) {
      repository.observeAuthState().collect { emissions.add(it) }
    }

    val signUp = launch(dispatcher) { repository.signUpWithEmail("a@b.test", "pw", "Alice") }
    // Firebase signs the new account in before its name is saved.
    every { auth.currentUser } returns user
    listener.captured.onAuthStateChanged(auth)
    assertEquals(listOf<AuthUser?>(null), emissions)

    nameSaved.setResult(null)
    signUp.join()
    assertEquals(listOf(null, alice), emissions)
  }

  @Test
  fun observerStartedDuringNameSaveSeesUserWhenSaveEndsBeforeItSubscribes() = runTest {
    val user = firebaseUser(alice)
    val nameSaved = TaskCompletionSource<Void>()
    nameUpdate(user, nameSaved.task)
    Operation.SIGN_UP.stub(auth, authResult(user))
    every { auth.currentUser } returns user
    every { auth.removeAuthStateListener(any()) } just Runs
    // The save ends after the initial emission but before the sign-up collector subscribes.
    every { auth.addAuthStateListener(any()) } answers { nameSaved.setResult(null) }
    val dispatcher = UnconfinedTestDispatcher(testScheduler)
    val signUp = launch(dispatcher) { repository.signUpWithEmail("a@b.test", "pw", "Alice") }
    val emissions = mutableListOf<AuthUser?>()

    backgroundScope.launch(dispatcher) {
      repository.observeAuthState().collect { emissions.add(it) }
    }
    signUp.join()

    assertEquals(listOf(null, alice), emissions)
  }

  // ---------- current user ----------

  @Test
  fun currentUserIsConverted() {
    every { auth.currentUser } returns firebaseUser(alice)
    assertEquals(alice, repository.currentUser)
  }

  @Test
  fun currentUserIsNullWhenSignedOut() {
    every { auth.currentUser } returns null
    assertNull(repository.currentUser)
  }

  // ---------- observeAuthState ----------

  @Test
  fun observeAuthStateEmitsChangesWithoutDuplicatesAndRemovesListener() = runTest {
    val listener = slot<FirebaseAuth.AuthStateListener>()
    every { auth.addAuthStateListener(capture(listener)) } just Runs
    every { auth.removeAuthStateListener(any()) } just Runs
    every { auth.currentUser } returns null
    val emissions = mutableListOf<AuthUser?>()
    val job =
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
          repository.observeAuthState().collect { emissions.add(it) }
        }
    verify(exactly = 1) { auth.addAuthStateListener(any()) }
    assertEquals(listOf<AuthUser?>(null), emissions)

    fun change(user: AuthUser?) {
      every { auth.currentUser } returns user?.let { firebaseUser(it) }
      listener.captured.onAuthStateChanged(auth)
    }

    change(null)
    assertEquals(listOf<AuthUser?>(null), emissions)
    change(alice)
    assertEquals(listOf(null, alice), emissions)
    change(alice.copy())
    assertEquals(listOf(null, alice), emissions)
    change(bob)
    change(null)
    change(null)
    assertEquals(listOf(null, alice, bob, null), emissions)
    verify(exactly = 0) { auth.removeAuthStateListener(any()) }

    job.cancel()
    advanceUntilIdle()

    verify(exactly = 1) { auth.removeAuthStateListener(listener.captured) }
  }

  @Test
  fun reloadRepublishesTheVerifiedUserToObservers() = runTest {
    every { auth.addAuthStateListener(any()) } just Runs
    every { auth.removeAuthStateListener(any()) } just Runs
    val user = firebaseUser(alice)
    every { auth.currentUser } returns user
    every { user.reload() } returns Tasks.forResult(null)
    every { user.getIdToken(true) } returns Tasks.forResult(null)
    val emissions = mutableListOf<AuthUser?>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      repository.observeAuthState().collect { emissions.add(it) }
    }
    every { user.isEmailVerified } returns true
    repository.reloadCurrentUser()
    assertEquals(listOf(alice, alice.copy(isEmailVerified = true)), emissions)
  }

  @Test
  fun observeAuthStateEmitsInitialSignedInUserOnce() = runTest {
    val listener = slot<FirebaseAuth.AuthStateListener>()
    every { auth.addAuthStateListener(capture(listener)) } just Runs
    every { auth.removeAuthStateListener(any()) } just Runs
    every { auth.currentUser } returns firebaseUser(alice)
    val emissions = mutableListOf<AuthUser?>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      repository.observeAuthState().collect { emissions.add(it) }
    }

    assertEquals(listOf<AuthUser?>(alice), emissions)
    listener.captured.onAuthStateChanged(auth)
    assertEquals(listOf<AuthUser?>(alice), emissions)
  }

  @Test
  fun eachCollectorRegistersAndRemovesItsOwnListener() = runTest {
    val listeners = mutableListOf<FirebaseAuth.AuthStateListener>()
    every { auth.addAuthStateListener(capture(listeners)) } just Runs
    every { auth.removeAuthStateListener(any()) } just Runs
    every { auth.currentUser } returns null
    val first = mutableListOf<AuthUser?>()
    val second = mutableListOf<AuthUser?>()
    val dispatcher = UnconfinedTestDispatcher(testScheduler)
    val firstJob = launch(dispatcher) { repository.observeAuthState().collect { first.add(it) } }
    val secondJob = launch(dispatcher) { repository.observeAuthState().collect { second.add(it) } }

    assertEquals(2, listeners.size)
    assertNotSame(listeners[0], listeners[1])
    every { auth.currentUser } returns firebaseUser(alice)
    listeners.forEach { it.onAuthStateChanged(auth) }
    assertEquals(listOf(null, alice), first)
    assertEquals(listOf(null, alice), second)

    firstJob.cancel()
    advanceUntilIdle()
    verify(exactly = 1) { auth.removeAuthStateListener(listeners[0]) }
    verify(exactly = 0) { auth.removeAuthStateListener(listeners[1]) }

    every { auth.currentUser } returns null
    listeners[1].onAuthStateChanged(auth)
    assertEquals(listOf(null, alice), first)
    assertEquals(listOf(null, alice, null), second)

    secondJob.cancel()
    advanceUntilIdle()
    verify(exactly = 1) { auth.removeAuthStateListener(listeners[1]) }
  }

  private companion object {
    fun googleCredential(): CustomCredential =
        CustomCredential(GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL, Bundle())

    /** Unsigned JWT that the Google ID library can parse; never a real token. */
    fun unsignedIdToken(): String {
      fun encode(json: JSONObject): String =
          Base64.encodeToString(
              json.toString().toByteArray(),
              Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
          )
      val payload = JSONObject(mapOf("sub" to "alice", "email" to "alice@example.test"))
      return "${encode(JSONObject(mapOf("alg" to "none")))}.${encode(payload)}.sig"
    }
  }
}
