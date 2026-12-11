package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Scripted boundary, not an emulator E2E test.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.OrderDecision
import com.commando.app.model.OrderNegotiation
import com.commando.app.model.OrderStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class OrderNegotiationRecoveryTest : NegotiationViewModelTestBase() {
  @Test
  fun recreationReloadsWithoutAutomaticallyReplayingAnUncertainDecision() = runTest {
    write = { throw IllegalStateException("Lost acknowledgement") }
    val first = loaded()
    first.respond(OrderDecision.ACCEPT)
    advanceUntilIdle()
    val recreated = loaded()
    assertEquals(1, writes.size)
    assertEquals(NegotiationNotice.UNCERTAIN, content(recreated).notice)
    recreated.retry()
    advanceUntilIdle()
    assertEquals(writes.first(), writes.last())
  }

  @Test
  fun initialOfflineEntryDoesNotReadOrWrite() = runTest {
    online.value = false
    val vm = loaded()
    vm.retry()
    vm.respond(OrderDecision.ACCEPT)
    advanceUntilIdle()
    assertEquals(0, reads)
    assertTrue(writes.isEmpty())
    assertEquals(OrderNegotiationState.Unavailable, vm.uiState.value)
  }

  @Test
  fun reconnectionRefreshesButNeverResendsPendingOperations() = runTest {
    write = { RepositoryResult.Error(OrderError.Unknown) }
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    online.value = false
    advanceUntilIdle()
    assertFalse(content(vm).online)
    vm.retry()
    advanceUntilIdle()
    online.value = true
    advanceUntilIdle()
    assertEquals(1, writes.size)
    assertEquals(2, reads)
    assertFalse(content(vm).canAct)
  }

  @Test
  fun accountSwitchClearsPrivateStateEvenIfOriginalAccountReturns() = runTest {
    write = { RepositoryResult.Error(OrderError.Unknown) }
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    user = initial.order.requesterId
    sessions.emit(user)
    advanceUntilIdle()
    user = initial.trip.ownerId
    sessions.emit(user)
    advanceUntilIdle()
    vm.retry()
    vm.propose(terms)
    advanceUntilIdle()
    assertEquals(OrderNegotiationState.SessionEnded, vm.uiState.value)
    assertNull(identity?.invoke())
    assertNull(saved.get<Any>(PendingNegotiation.KEY))
    assertEquals(1, writes.size)
  }

  @Test
  fun lateResponseCannotRestoreAnotherSession() = runTest {
    val response = CompletableDeferred<OrderResult<OrderNegotiation>>()
    read = { withContext(NonCancellable) { response.await() } }
    val vm = model()
    runCurrent()
    user = null
    sessions.emit(null)
    runCurrent()
    response.complete(RepositoryResult.Success(initial))
    advanceUntilIdle()
    assertEquals(OrderNegotiationState.SessionEnded, vm.uiState.value)
    assertTrue(confirmed.isEmpty())
  }

  @Test
  fun checkoutRereadsThePersistedAgreedFeeAndHandoff() = runTest {
    user = initial.order.requesterId
    read = { RepositoryResult.Success(agreed) }
    val vm = loaded()
    vm.checkout()
    advanceUntilIdle()
    assertEquals(2, reads)
    assertTrue(content(vm).checkoutReady)
    assertEquals(agreed.order, content(vm).snapshot.checkoutOrder)
    vm.onCheckoutHandled()
    assertFalse(content(vm).checkoutReady)
  }

  @Test
  fun checkoutWithoutConfirmedTermsDoesNotRead() = runTest {
    user = initial.order.requesterId
    read = { RepositoryResult.Error(OrderError.Unknown) }
    val vm = loaded()
    vm.checkout()
    vm.onCheckoutHandled()
    advanceUntilIdle()
    assertEquals(1, reads)
    assertEquals(OrderNegotiationState.Unavailable, vm.uiState.value)
  }

  @Test
  fun handlingCheckoutBeforeItIsReadyKeepsTheState() = runTest {
    user = initial.order.requesterId
    read = { RepositoryResult.Success(agreed) }
    val vm = loaded()
    val before = vm.uiState.value
    vm.onCheckoutHandled()
    assertEquals(before, vm.uiState.value)
    assertFalse(content(vm).checkoutReady)
  }

  @Test
  fun competingChangePreventsCheckoutWithPreviouslyAgreedTerms() = runTest {
    user = initial.order.requesterId
    read = { RepositoryResult.Success(agreed) }
    val vm = loaded()
    read = { RepositoryResult.Success(counter) }
    vm.checkout()
    advanceUntilIdle()
    assertEquals(counter, content(vm).snapshot)
    assertEquals(NegotiationNotice.SUPERSEDED, content(vm).notice)
    assertFalse(content(vm).checkoutReady)
  }

  @Test
  fun failedRevalidationDoesNotOpenCheckout() = runTest {
    user = initial.order.requesterId
    read = { RepositoryResult.Success(agreed) }
    val vm = loaded()
    read = { RepositoryResult.Error(OrderError.Unknown) }
    vm.checkout()
    advanceUntilIdle()
    assertEquals(2, reads)
    assertEquals(agreed, content(vm).snapshot)
    assertEquals(NegotiationNotice.FAILED, content(vm).notice)
    assertFalse(content(vm).checkoutReady)
  }

  @Test
  fun ownerCannotOpenRequesterCheckout() = runTest {
    read = { RepositoryResult.Success(agreed) }
    val vm = loaded()
    vm.checkout()
    advanceUntilIdle()
    assertEquals(1, reads)
    assertNull(content(vm).notice)
    assertFalse(content(vm).checkoutReady)
  }

  @Test
  fun signOutBeforeLoadingDoesNotConstructAPrivateSnapshot() = runTest {
    user = null
    val vm = loaded()
    vm.refresh()
    vm.checkout()
    advanceUntilIdle()
    assertEquals(0, reads)
    assertEquals(OrderNegotiationState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun aSecondCheckoutCannotRaceAnInFlightRevalidation() = runTest {
    user = initial.order.requesterId
    read = { RepositoryResult.Success(agreed) }
    val vm = loaded()
    val response = CompletableDeferred<OrderResult<OrderNegotiation>>()
    read = { response.await() }
    vm.checkout()
    runCurrent()
    vm.checkout()
    response.complete(RepositoryResult.Success(agreed))
    advanceUntilIdle()
    assertTrue(content(vm).checkoutReady)
    assertEquals(2, reads)
  }

  @Test
  fun uncertainAcknowledgementBlocksCheckoutWithoutReading() = runTest {
    write = { RepositoryResult.Error(OrderError.Unknown) }
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    vm.checkout()
    advanceUntilIdle()
    assertEquals(1, reads)
    assertFalse(content(vm).checkoutReady)
    assertEquals(1, writes.size)
  }

  @Test
  fun offlineRefreshPreservesKnownTermsButBlocksCheckout() = runTest {
    val vm = loaded()
    online.value = false
    advanceUntilIdle()
    vm.refresh()
    vm.propose(terms)
    vm.checkout()
    advanceUntilIdle()
    assertEquals(initial, content(vm).snapshot)
    assertFalse(content(vm).checkoutReady)
    assertEquals(1, reads)
    assertTrue(writes.isEmpty())
  }

  @Test
  fun checkoutPermissionLossHidesTermsAndDoesNotNavigate() = runTest {
    user = initial.order.requesterId
    read = { RepositoryResult.Success(agreed) }
    val vm = loaded()
    read = { RepositoryResult.Error(OrderError.NotFound) }
    vm.checkout()
    advanceUntilIdle()
    assertEquals(OrderNegotiationState.Unavailable, vm.uiState.value)
  }

  @Test
  fun anUnknownWriteCanRecoverAfterRecreationWithNoInitialSnapshot() = runTest {
    PendingNegotiation("pending", 0, terms).save(saved, user!!, initial.order.id)
    read = { RepositoryResult.Error(OrderError.Unknown) }
    val vm = loaded()
    assertEquals(OrderNegotiationState.Unavailable, vm.uiState.value)
    vm.propose(terms)
    vm.retry()
    advanceUntilIdle()
    assertEquals("pending", writes.single().id)
    assertEquals(counter, content(vm).snapshot)
  }

  @Test
  fun mismatchedPersistedFeeDoesNotReachCheckout() = runTest {
    user = initial.order.requesterId
    read = { RepositoryResult.Success(agreed) }
    val vm = loaded()
    read = {
      RepositoryResult.Success(
          agreed.copy(order = agreed.order.copy(commissionCents = terms.feeCents + 1))
      )
    }
    vm.checkout()
    advanceUntilIdle()
    assertNull(content(vm).snapshot.checkoutOrder)
    assertEquals(NegotiationNotice.SUPERSEDED, content(vm).notice)
    assertFalse(content(vm).checkoutReady)
  }

  @Test
  fun agreedButCancelledOrderShowsSupersededInsteadOfLoadFailure() = runTest {
    user = initial.order.requesterId
    read = { RepositoryResult.Success(agreed) }
    val vm = loaded()
    read = {
      RepositoryResult.Success(
          agreed.copy(order = agreed.order.copy(status = OrderStatus.CANCELLED))
      )
    }
    vm.checkout()
    advanceUntilIdle()
    assertEquals(NegotiationNotice.SUPERSEDED, content(vm).notice)
    assertFalse(content(vm).checkoutReady)
  }

  @Test
  fun losingConnectivityDuringTheFirstLoadKeepsLoadingUntilTheResult() = runTest {
    val response = CompletableDeferred<OrderResult<OrderNegotiation>>()
    read = { response.await() }
    val vm = model()
    runCurrent()
    online.value = false
    runCurrent()
    assertEquals(OrderNegotiationState.Loading, vm.uiState.value)
    response.complete(RepositoryResult.Success(initial))
    advanceUntilIdle()
    assertEquals(initial, content(vm).snapshot)
    assertEquals(1, reads)
  }

  @Test
  fun unchangedSessionDoesNotClearConfirmedTerms() = runTest {
    val vm = loaded()
    sessions.emit(user)
    advanceUntilIdle()
    assertEquals(initial, content(vm).snapshot)
    assertTrue(content(vm).canAct)
    assertEquals(user, identity?.invoke())
  }

  @Test
  fun coldOfflineEntryLoadsWhenConnectivityReturns() = runTest {
    online.value = false
    val vm = loaded()
    online.value = true
    advanceUntilIdle()
    assertEquals(initial, content(vm).snapshot)
    assertTrue(content(vm).online)
    assertEquals(1, reads)
    assertTrue(writes.isEmpty())
  }

  @Test
  fun checkoutRevalidationCannotNavigateAfterSignOut() = runTest {
    user = initial.order.requesterId
    read = { RepositoryResult.Success(agreed) }
    val vm = loaded()
    read = {
      user = null
      RepositoryResult.Success(agreed)
    }
    vm.checkout()
    advanceUntilIdle()
    assertEquals(OrderNegotiationState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun connectivityLostDuringCheckoutReadPreventsNavigation() = runTest {
    user = initial.order.requesterId
    read = { RepositoryResult.Success(agreed) }
    val vm = loaded()
    read = {
      online.value = false
      RepositoryResult.Success(agreed)
    }
    vm.checkout()
    advanceUntilIdle()
    assertFalse(content(vm).online)
    assertFalse(content(vm).checkoutReady)
    assertFalse(content(vm).canAct)
  }
}
