package com.commando.app.data.repository

// AI assistance: OpenAI Codex (#484).
import com.commando.app.data.repository.payments.FirebasePayoutOnboardingRepository
import com.commando.app.data.repository.payments.PayoutOnboarding
import com.commando.app.data.repository.payments.PayoutSetupStatus
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.HttpsCallableResult
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PayoutOnboardingRepositoryTest {
  private val auth = mockk<FirebaseAuth>()
  private val functions = mockk<FirebaseFunctions>()
  private val user = mockk<FirebaseUser> { every { uid } returns "beneficiary" }
  private val result = mockk<HttpsCallableResult>()
  private val repository = FirebasePayoutOnboardingRepository(user.uid, auth, functions)

  init {
    every { auth.currentUser } returns user
    every { functions.getHttpsCallable("getStripeOnboardingStatus").call() } returns
        Tasks.forResult(result)
    every { functions.getHttpsCallable("startStripeOnboarding").call() } returns
        Tasks.forResult(result)
  }

  @Test
  fun reportsOnlyProviderVerifiedProgress() = runTest {
    for ((data, expected) in
        listOf(
            emptyMap<String, Any>() to PayoutSetupStatus.Required,
            mapOf("started" to true, "transfersEnabled" to true) to PayoutSetupStatus.Incomplete,
            mapOf("started" to true, "detailsSubmitted" to true, "informationRequired" to true) to
                PayoutSetupStatus.Incomplete,
            mapOf("started" to true, "detailsSubmitted" to true) to
                PayoutSetupStatus.VerificationPending,
            mapOf("transfersEnabled" to true, "payoutsEnabled" to true) to PayoutSetupStatus.Ready,
        )) {
      every { result.getData() } returns data
      assertEquals(expected, repository.status())
    }
    val url = "https://connect.stripe.com/setup/test"
    every { result.getData() } returns mapOf("started" to true, "onboardingUrl" to url)
    assertEquals(PayoutOnboarding(PayoutSetupStatus.Incomplete, url), repository.startOrResume())
    every { result.getData() } returns mapOf("onboardingUrl" to false)
    assertNull(repository.startOrResume().onboardingUrl)
  }

  @Test
  fun rejectsMalformedRepliesAndRequestsOutsideTheOriginalSession() {
    every { result.getData() } returns "invalid"
    assertThrows(IllegalStateException::class.java) { runBlocking { repository.status() } }
    every { auth.currentUser } returnsMany listOf(user, null)
    assertThrows(IllegalStateException::class.java) { runBlocking { repository.status() } }
    every { auth.currentUser } returns null
    assertThrows(IllegalStateException::class.java) { runBlocking { repository.startOrResume() } }
  }
}
