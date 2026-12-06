package com.commando.app.data.repository.payments

// AI assistance: OpenAI Codex (#484).
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.tasks.await

/** Stripe's verified progress for the signed-in beneficiary. */
internal enum class PayoutSetupStatus {
  Required,
  Incomplete,
  VerificationPending,
  Ready,
}

/** Server-verified state and a single-use link when Stripe requires information. */
internal data class PayoutOnboarding(
    val status: PayoutSetupStatus,
    val onboardingUrl: String?,
)

/** Access to the trusted Stripe onboarding operations for one authenticated app session. */
internal interface PayoutOnboardingRepository {
  suspend fun status(): PayoutSetupStatus

  suspend fun startOrResume(): PayoutOnboarding
}

/** Calls Firebase with the current auth token and discards replies after an account change. */
internal class FirebasePayoutOnboardingRepository(
    private val uid: String,
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
    private val functions: FirebaseFunctions = FirebaseFunctions.getInstance("europe-west6"),
) : PayoutOnboardingRepository {
  override suspend fun status(): PayoutSetupStatus = call("getStripeOnboardingStatus").setupStatus()

  override suspend fun startOrResume(): PayoutOnboarding {
    val data = call("startStripeOnboarding")
    return PayoutOnboarding(data.setupStatus(), data["onboardingUrl"] as? String)
  }

  private suspend fun call(name: String): Map<*, *> {
    check(auth.currentUser?.uid == uid)
    val result = functions.getHttpsCallable(name).call().await()
    check(auth.currentUser?.uid == uid)
    return checkNotNull(result.getData() as? Map<*, *>)
  }

  private fun Map<*, *>.setupStatus(): PayoutSetupStatus =
      when {
        this["transfersEnabled"] == true && this["payoutsEnabled"] == true ->
            PayoutSetupStatus.Ready
        this["started"] != true -> PayoutSetupStatus.Required
        this["detailsSubmitted"] != true || this["informationRequired"] == true ->
            PayoutSetupStatus.Incomplete
        else -> PayoutSetupStatus.VerificationPending
      }
}
