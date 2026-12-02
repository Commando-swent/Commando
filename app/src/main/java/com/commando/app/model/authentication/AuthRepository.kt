package com.commando.app.model.authentication

// AI assistance: Claude Code (#397).
import androidx.credentials.Credential
import kotlinx.coroutines.flow.Flow

/**
 * Authentication operations and session state shared by production and test implementations.
 *
 * Every [Result.failure] returned by this interface holds an [AuthException]. Cancellation of the
 * calling coroutine is rethrown, never wrapped in a [Result].
 */
interface AuthRepository {
  /** Local session snapshot; this does not validate the session with a server. */
  val currentUser: AuthUser?

  /**
   * Observes session state: emits the current user on collection, then each change. Equal
   * consecutive values are not re-emitted; this is not an event history.
   */
  fun observeAuthState(): Flow<AuthUser?>

  /**
   * Creates an account and signs it in. A non-blank [fullName] becomes the user's display name; the
   * new session is only observed once that name is saved.
   */
  suspend fun signUpWithEmail(
      email: String,
      password: String,
      fullName: String? = null,
  ): Result<AuthUser>

  suspend fun signInWithEmail(email: String, password: String): Result<AuthUser>

  suspend fun signInWithGoogle(credential: Credential): Result<AuthUser>

  /**
   * Saves the signed-in user's name and requests verification before changing their email.
   * [ProfileUpdateResult.user] contains confirmed values; a requested email is separate.
   */
  suspend fun updateProfile(fullName: String, email: String): Result<ProfileUpdateResult>

  /**
   * Requests a password-reset email for the trimmed [email] without changing the session. Unknown
   * accounts also succeed, so callers never reveal whether an email is registered.
   */
  suspend fun sendPasswordResetEmail(email: String): Result<Unit>

  /**
   * Requests a verification link for the current account; success confirms the send request.
   * Returns SessionChanged when no account is signed in. Sending does not establish eligibility.
   */
  suspend fun sendEmailVerification(): Result<Unit>

  /**
   * Reloads the signed-in account and refreshes its ID token when verified, then republishes it.
   * Returns null when no session exists and a failure if the account differs when the reload
   * finishes. Verification alone does not imply campus eligibility; use
   * [CampusEligibility.isEligible].
   */
  suspend fun reloadCurrentUser(): Result<AuthUser?>

  fun signOut(): Result<Unit>
}
