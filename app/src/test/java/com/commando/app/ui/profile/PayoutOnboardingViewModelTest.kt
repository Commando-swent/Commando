package com.commando.app.ui.profile

// AI assistance: OpenAI Codex (#484).
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.payments.PayoutOnboarding
import com.commando.app.data.repository.payments.PayoutOnboardingRepository
import com.commando.app.data.repository.payments.PayoutSetupStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PayoutOnboardingViewModelTest {
  @get:Rule val mainDispatcherRule = MainDispatcherRule()

  @Test
  fun checkOnReturnUsesLatestProviderStatus() = runTest {
    val repository = FakeRepository(PayoutSetupStatus.Incomplete)
    val model = PayoutOnboardingViewModel(repository)
    model.refresh()
    runCurrent()
    assertEquals(PayoutSetupStatus.Incomplete, model.uiState.value.status)
    repository.status = PayoutSetupStatus.VerificationPending
    model.refresh()
    runCurrent()
    assertEquals(PayoutSetupStatus.VerificationPending, model.uiState.value.status)
    repository.status = PayoutSetupStatus.Ready
    model.refresh()
    runCurrent()
    assertEquals(PayoutSetupStatus.Ready, model.uiState.value.status)
  }

  @Test
  fun failedRefreshPreservesLastVerifiedStatus() = runTest {
    val repository = FakeRepository(PayoutSetupStatus.Incomplete)
    val model = PayoutOnboardingViewModel(repository)
    model.refresh()
    runCurrent()
    repository.unavailable = true
    model.refresh()
    runCurrent()
    assertEquals(PayoutSetupStatus.Incomplete, model.uiState.value.status)
    assertTrue(model.uiState.value.unavailable)
  }

  @Test
  fun doubleTapCreatesOneLinkAndTheHandoffConsumesIt() = runTest {
    val url = "https://connect.stripe.com/setup/test"
    val repository = FakeRepository(PayoutSetupStatus.Incomplete)
    val model = PayoutOnboardingViewModel(repository)
    model.startOrResume()
    model.startOrResume()
    repository.startResult.complete(PayoutOnboarding(repository.status, url))
    runCurrent()
    assertEquals(1, repository.startCalls)
    assertEquals(url, model.uiState.value.onboardingUrl)
    model.startOrResume()
    runCurrent()
    assertEquals(1, repository.startCalls)
    model.linkHandled(opened = false)
    assertNull(model.uiState.value.onboardingUrl)
    assertTrue(model.uiState.value.unavailable)
    model.startOrResume()
    runCurrent()
    assertEquals(2, repository.startCalls)
    model.linkHandled(opened = true)
    assertNull(model.uiState.value.onboardingUrl)
  }

  private class FakeRepository(var status: PayoutSetupStatus) : PayoutOnboardingRepository {
    var unavailable = false
    var startCalls = 0
    val startResult = CompletableDeferred<PayoutOnboarding>()

    override suspend fun status(): PayoutSetupStatus {
      check(!unavailable)
      return status
    }

    override suspend fun startOrResume(): PayoutOnboarding {
      startCalls += 1
      return startResult.await()
    }
  }
}
