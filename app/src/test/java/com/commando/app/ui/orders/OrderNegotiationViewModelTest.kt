package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Scripted boundary, not an emulator E2E test.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.model.OfferStatus
import com.commando.app.model.OrderDecision
import com.commando.app.model.OrderNegotiation
import com.commando.app.model.OrderStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class OrderNegotiationViewModelTest : NegotiationViewModelTestBase() {
  @Test
  fun initialTermsAreReadFromTheRepository() = runTest {
    val vm = loaded()
    assertEquals(initial, content(vm).snapshot)
    assertEquals(listOf(initial), confirmed)
    assertEquals(user, identity?.invoke())
  }

  @Test
  fun newerOrderRevisionRefreshesTheOfferWithoutWriting() = runTest {
    val vm = loaded()
    val revised = initial.order.copy(revision = initial.order.revision + 1)
    val latest = counter.copy(order = revised)
    read = { RepositoryResult.Success(latest) }

    vm.onOrderChanged(revised)
    advanceUntilIdle()
    assertEquals(latest, content(vm).snapshot)
    assertTrue(writes.isEmpty())
  }

  @Test
  fun acceptanceAtTheSameRevisionRefreshesTheOffer() = runTest {
    val vm = loaded()
    val accepted = initial.order.copy(status = OrderStatus.ACCEPTED)
    val latest = initial.copy(order = accepted, status = OfferStatus.AGREED)
    read = { RepositoryResult.Success(latest) }

    vm.onOrderChanged(accepted)
    advanceUntilIdle()
    assertEquals(latest, content(vm).snapshot)
    assertTrue(writes.isEmpty())
  }

  @Test
  fun anUnrelatedOrderDoesNotRefreshTheOffer() = runTest {
    val vm = loaded()
    val readsBeforeUpdate = reads

    vm.onOrderChanged(initial.order.copy(id = "other", revision = initial.order.revision + 1))
    advanceUntilIdle()
    assertEquals(readsBeforeUpdate, reads)
    assertTrue(writes.isEmpty())
  }

  @Test
  fun ownerCanAcceptOriginalTermsWithoutCountering() = runTest {
    write = {
      RepositoryResult.Success(
          initial.copy(
              status = OfferStatus.AGREED,
              order = initial.order.copy(status = OrderStatus.ACCEPTED),
          )
      )
    }
    val vm = loaded()
    vm.respond(OrderDecision.ACCEPT)
    advanceUntilIdle()
    assertEquals(OrderDecision.ACCEPT, writes.single().decision)
    assertEquals(0, writes.single().revision)
    assertEquals(300, content(vm).snapshot.checkoutOrder?.commissionCents)
  }

  @Test
  fun ownerCounterofferIncludesTheDisplayedRevision() = runTest {
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    assertEquals(terms, writes.single().terms)
    assertEquals(0, writes.single().revision)
    assertFalse(content(vm).canAct)
  }

  @Test
  fun requesterCanCounterAnOwnerOffer() = runTest {
    user = initial.order.requesterId
    read = { RepositoryResult.Success(counter) }
    val vm = loaded()
    vm.propose(terms.copy(feeCents = 400))
    advanceUntilIdle()
    assertEquals(1, writes.single().revision)
    assertEquals(400, writes.single().terms?.feeCents)
  }

  @Test
  fun requesterCanDeclineAnOwnerOffer() = runTest {
    user = initial.order.requesterId
    read = { RepositoryResult.Success(counter) }
    write = {
      RepositoryResult.Success(
          counter.copy(
              status = OfferStatus.DECLINED,
              order = initial.order.copy(status = OrderStatus.REJECTED),
          )
      )
    }
    val vm = loaded()
    vm.respond(OrderDecision.REJECT)
    advanceUntilIdle()
    assertEquals(OrderDecision.REJECT, writes.single().decision)
    assertEquals(OfferStatus.DECLINED, content(vm).snapshot.status)
  }

  @Test
  fun proposerCannotAcceptOwnTerms() = runTest {
    user = initial.order.requesterId
    val vm = loaded()
    vm.respond(OrderDecision.ACCEPT)
    advanceUntilIdle()
    assertTrue(writes.isEmpty())
  }

  @Test
  fun counterofferBelowOriginalFeeNeverReachesTheRepository() = runTest {
    val vm = loaded()
    vm.propose(terms.copy(feeCents = initial.order.commissionCents - 1))
    advanceUntilIdle()
    assertTrue(writes.isEmpty())
  }

  @Test
  fun invalidCounterofferNeverReachesTheRepository() = runTest {
    val vm = loaded()
    vm.propose(terms.copy(feeCents = -1))
    advanceUntilIdle()
    assertTrue(writes.isEmpty())
  }

  @Test
  fun expiredOfferCannotBeAccepted() = runTest {
    read = {
      RepositoryResult.Success(
          initial.copy(offer = initial.offer.copy(terms = terms.copy(at = NegotiationFixture.now)))
      )
    }
    val vm = loaded()
    vm.respond(OrderDecision.ACCEPT)
    advanceUntilIdle()
    assertTrue(writes.isEmpty())
  }

  @Test
  fun doubleTapSubmitsOnlyOnce() = runTest {
    val vm = loaded()
    vm.propose(terms)
    vm.propose(terms)
    advanceUntilIdle()
    assertEquals(1, writes.size)
  }

  @Test
  fun staleResponseReloadsLatestTermsInsteadOfOverwritingThem() = runTest {
    val vm = loaded()
    read = { RepositoryResult.Success(counter) }
    write = { RepositoryResult.Error(OrderError.AlreadyDecided(counter.order)) }
    vm.respond(OrderDecision.ACCEPT)
    advanceUntilIdle()
    assertEquals(counter, content(vm).snapshot)
    assertEquals(NegotiationNotice.SUPERSEDED, content(vm).notice)
    assertNull(saved.get<Any>(PendingNegotiation.KEY))
  }

  @Test
  fun uncertainRetryKeepsTheSameIdRevisionAndPayload() = runTest {
    write = { RepositoryResult.Error(OrderError.NetworkError) }
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    assertEquals(NegotiationNotice.UNCERTAIN, content(vm).notice)
    vm.propose(terms.copy(feeCents = 1))
    advanceUntilIdle()
    assertEquals(1, writes.size)
    write = { RepositoryResult.Success(counter) }
    vm.retry()
    advanceUntilIdle()
    assertEquals(writes.first(), writes.last())
    assertNull(saved.get<Any>(PendingNegotiation.KEY))
  }

  @Test
  fun blankIdentityDoesNotReadPrivateData() = runTest {
    user = ""
    val vm = loaded()
    assertEquals(OrderNegotiationState.SessionEnded, vm.uiState.value)
    assertEquals(0, reads)
  }

  @Test
  fun unrelatedViewerDoesNotReceiveTerms() = runTest {
    user = "unrelated"
    val vm = loaded()
    assertEquals(OrderNegotiationState.Unavailable, vm.uiState.value)
    assertTrue(confirmed.isEmpty())
  }

  @Test
  fun mismatchedOrderIsNotPublished() = runTest {
    read = { RepositoryResult.Success(initial.copy(order = initial.order.copy(id = "other"))) }
    val vm = loaded()
    assertEquals(OrderNegotiationState.Unavailable, vm.uiState.value)
  }

  @Test
  fun malformedWriteAcknowledgementStaysUncertain() = runTest {
    write = { RepositoryResult.Success(counter.copy(offer = counter.offer.copy(revision = -1))) }
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    assertEquals(initial, content(vm).snapshot)
    assertEquals(NegotiationNotice.UNCERTAIN, content(vm).notice)
  }

  @Test
  fun permissionRevocationHidesPreviouslyVisibleTerms() = runTest {
    val vm = loaded()
    read = { RepositoryResult.Error(OrderError.PermissionDenied) }
    vm.refresh()
    advanceUntilIdle()
    assertEquals(OrderNegotiationState.Unavailable, vm.uiState.value)
  }

  @Test
  fun readFailurePreservesKnownTermsWithARetryNotice() = runTest {
    val vm = loaded()
    read = { RepositoryResult.Error(OrderError.NetworkError) }
    vm.refresh()
    advanceUntilIdle()
    assertEquals(initial, content(vm).snapshot)
    assertEquals(NegotiationNotice.FAILED, content(vm).notice)
    assertFalse(content(vm).busy)
  }

  @Test
  fun initialReadFailureCanBeRetried() = runTest {
    read = { RepositoryResult.Error(OrderError.Unknown) }
    val vm = loaded()
    assertEquals(OrderNegotiationState.Unavailable, vm.uiState.value)
    read = { RepositoryResult.Success(initial) }
    vm.retry()
    advanceUntilIdle()
    assertEquals(initial, content(vm).snapshot)
  }

  @Test
  fun definiteInvalidDataAllowsANewCorrectedAction() = runTest {
    write = { RepositoryResult.Error(OrderError.InvalidData) }
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    assertEquals(NegotiationNotice.FAILED, content(vm).notice)
    assertNull(saved.get<Any>(PendingNegotiation.KEY))
    write = { RepositoryResult.Success(counter) }
    vm.propose(terms)
    advanceUntilIdle()
    assertNotEquals(writes.first().id, writes.last().id)
  }

  @Test
  fun fullTripAcceptanceIsDefiniteAndClearsThePendingOperation() = runTest {
    write = { RepositoryResult.Error(OrderError.TripFull) }
    val vm = loaded()
    vm.respond(OrderDecision.ACCEPT)
    advanceUntilIdle()
    assertEquals(NegotiationNotice.TRIP_FULL, content(vm).notice)
    assertFalse(content(vm).busy)
    assertNull(saved.get<Any>(PendingNegotiation.KEY))
  }

  @Test
  fun unauthenticatedWriteEndsTheSession() = runTest {
    write = { RepositoryResult.Error(OrderError.NotAuthenticated) }
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    assertEquals(OrderNegotiationState.SessionEnded, vm.uiState.value)
    vm.retry()
    advanceUntilIdle()
    assertEquals(OrderNegotiationState.SessionEnded, vm.uiState.value)
    assertEquals(1, writes.size)
  }

  @Test
  fun forbiddenWriteDropsThePrivateSnapshot() = runTest {
    write = { RepositoryResult.Error(OrderError.PermissionDenied) }
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    assertEquals(OrderNegotiationState.Unavailable, vm.uiState.value)
  }

  @Test
  fun requestTimeoutKeepsTheOperationForExplicitRetry() = runTest {
    write = { awaitCancellation() }
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    assertEquals(NegotiationNotice.UNCERTAIN, content(vm).notice)
    assertNotNull(saved.get<Any>(PendingNegotiation.KEY))
  }

  @Test
  fun cancellationIsNotConvertedIntoARepositoryError() = runTest {
    write = { throw CancellationException() }
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    assertTrue(content(vm).busy)
    assertNull(content(vm).notice)
  }

  @Test
  fun failedStaleReloadDoesNotClaimToShowTheLatestOffer() = runTest {
    val vm = loaded()
    write = { RepositoryResult.Error(OrderError.AlreadyDecided(counter.order)) }
    read = { RepositoryResult.Error(OrderError.NetworkError) }
    vm.respond(OrderDecision.ACCEPT)
    advanceUntilIdle()
    assertEquals(initial, content(vm).snapshot)
    assertEquals(NegotiationNotice.FAILED, content(vm).notice)
  }

  @Test
  fun unauthenticatedReadCannotBeRetriedIntoTheOldSession() = runTest {
    read = { RepositoryResult.Error(OrderError.NotAuthenticated) }
    val vm = loaded()
    vm.retry()
    advanceUntilIdle()
    assertEquals(1, reads)
    assertEquals(OrderNegotiationState.SessionEnded, vm.uiState.value)
  }

  @Test
  fun deletedOrderClearsAnUncertainWriteInsteadOfReplayingIt() = runTest {
    write = { RepositoryResult.Error(OrderError.Unknown) }
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    write = { RepositoryResult.Error(OrderError.NotFound) }
    vm.retry()
    advanceUntilIdle()
    assertNull(saved.get<Any>(PendingNegotiation.KEY))
    assertEquals(OrderNegotiationState.Unavailable, vm.uiState.value)
  }

  @Test
  fun ownTripRejectionIsDefiniteAndDoesNotLeaveAnUncertainWrite() = runTest {
    write = { RepositoryResult.Error(OrderError.OwnTrip) }
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    assertEquals(NegotiationNotice.FAILED, content(vm).notice)
    assertNull(saved.get<Any>(PendingNegotiation.KEY))
  }

  @Test
  fun unavailableTripClearsThePendingOfferWithoutRetrying() = runTest {
    write = { RepositoryResult.Error(OrderError.TripUnavailable) }
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    assertEquals(NegotiationNotice.FAILED, content(vm).notice)
    assertNull(saved.get<Any>(PendingNegotiation.KEY))
  }

  @Test
  fun missingIdentityDoesNotReadPrivateData() = runTest {
    user = null
    assertEquals(OrderNegotiationState.SessionEnded, loaded().uiState.value)
    assertEquals(0, reads)
  }

  @Test
  fun offlineInitialLoadDoesNotReadOrSubmit() = runTest {
    online.value = false
    val vm = loaded()
    vm.retry()
    vm.propose(terms)
    vm.respond(OrderDecision.ACCEPT)
    advanceUntilIdle()
    assertEquals(OrderNegotiationState.Unavailable, vm.uiState.value)
    assertEquals(0, reads)
    assertTrue(writes.isEmpty())
  }

  @Test
  fun offlineRefreshKeepsConfirmedTermsWithoutARead() = runTest {
    val vm = loaded()
    online.value = false
    vm.refresh()
    advanceUntilIdle()
    assertEquals(initial, content(vm).snapshot)
    assertEquals(1, reads)
    assertFalse(content(vm).online)
    assertFalse(content(vm).canAct)
  }

  @Test
  fun offlineProposalUpdatesPresentationWithoutSubmitting() = offlineAction { it.propose(terms) }

  @Test
  fun offlineDecisionUpdatesPresentationWithoutSubmitting() = offlineAction {
    it.respond(OrderDecision.ACCEPT)
  }

  @Test fun offlineRetryUpdatesPresentationWithoutSubmitting() = offlineAction { it.retry() }

  private fun offlineAction(action: (OrderNegotiationViewModel) -> Unit) = runTest {
    val vm = loaded()
    online.value = false
    action(vm)
    advanceUntilIdle()
    assertFalse(content(vm).online)
    assertFalse(content(vm).canAct)
    assertEquals(initial, content(vm).snapshot)
    assertEquals(1, reads)
    assertTrue(writes.isEmpty())
  }

  @Test
  fun offlineRetryPreservesAnUncertainOperation() = runTest {
    write = { RepositoryResult.Error(OrderError.NetworkError) }
    val vm = loaded()
    vm.propose(terms)
    advanceUntilIdle()
    val pending = saved.get<Any>(PendingNegotiation.KEY)
    online.value = false
    vm.retry()
    advanceUntilIdle()
    assertFalse(content(vm).online)
    assertFalse(content(vm).canAct)
    assertEquals(NegotiationNotice.UNCERTAIN, content(vm).notice)
    assertEquals(pending, saved.get<Any>(PendingNegotiation.KEY))
    assertEquals(1, writes.size)
  }

  @Test
  fun inFlightReadRejectsRefreshRetryAndDecisions() = runTest {
    read = {
      delay(100)
      RepositoryResult.Success(initial)
    }
    val vm = model()
    vm.refresh()
    vm.retry()
    vm.respond(OrderDecision.ACCEPT)
    advanceUntilIdle()
    assertEquals(1, reads)
    assertTrue(writes.isEmpty())
  }

  @Test
  fun unavailableSnapshotCannotBeUsedForADecision() = runTest {
    read = { RepositoryResult.Error(OrderError.NotFound) }
    val vm = loaded()
    vm.respond(OrderDecision.ACCEPT)
    advanceUntilIdle()
    assertTrue(writes.isEmpty())
  }

  @Test
  fun accountSwitchDuringReadDropsTheResult() = runTest {
    read = {
      user = "another-account"
      RepositoryResult.Success(initial)
    }
    val vm = loaded()
    assertEquals(OrderNegotiationState.SessionEnded, vm.uiState.value)
    assertNull(identity?.invoke())
    assertTrue(confirmed.isEmpty())
  }

  @Test
  fun accountSwitchDuringWriteDropsTheAcknowledgement() = runTest {
    val vm = loaded()
    write = {
      user = "another-account"
      RepositoryResult.Success(counter)
    }
    vm.propose(terms)
    advanceUntilIdle()
    assertEquals(OrderNegotiationState.SessionEnded, vm.uiState.value)
    assertEquals(listOf(initial), confirmed)
    assertNull(saved.get<Any>(PendingNegotiation.KEY))
  }

  @Test
  fun thrownTransportFailureDoesNotClaimSuccess() = runTest {
    read = { throw IllegalStateException("transport unavailable") }
    assertEquals(OrderNegotiationState.Unavailable, loaded().uiState.value)
    assertTrue(confirmed.isEmpty())
  }

  @Test
  fun restoredOperationWaitsForExplicitRetryAfterReadFailure() = runTest {
    val pending = PendingNegotiation("restored-operation", 0, terms)
    pending.save(saved, requireNotNull(user), initial.order.id)
    read = { RepositoryResult.Error(OrderError.NetworkError) }
    val vm = loaded()
    assertTrue(writes.isEmpty())
    vm.retry()
    advanceUntilIdle()
    assertEquals(listOf(pending), writes)
    assertEquals(NegotiationNotice.SAVED, content(vm).notice)
  }

  @Test
  fun confirmedReadKeepsARestoredWriteUncertain() = runTest {
    PendingNegotiation("restored-operation", 0, terms)
        .save(saved, requireNotNull(user), initial.order.id)
    val vm = loaded()
    assertEquals(NegotiationNotice.UNCERTAIN, content(vm).notice)
    assertTrue(writes.isEmpty())
  }

  @Test
  fun blankRequesterSnapshotIsRejected() =
      invalidSnapshot(initial.copy(order = initial.order.copy(requesterId = "")))

  @Test
  fun blankOwnerSnapshotIsRejected() =
      invalidSnapshot(initial.copy(trip = initial.trip.copy(ownerId = "")))

  @Test
  fun unrelatedProposerSnapshotIsRejected() =
      invalidSnapshot(initial.copy(offer = initial.offer.copy(proposerId = "unrelated")))

  @Test
  fun negativeFeeSnapshotIsRejected() =
      invalidSnapshot(initial.copy(offer = initial.offer.copy(terms = terms.copy(feeCents = -1))))

  @Test
  fun blankLocationSnapshotIsRejected() =
      invalidSnapshot(initial.copy(offer = initial.offer.copy(terms = terms.copy(location = " "))))

  private fun invalidSnapshot(snapshot: OrderNegotiation) = runTest {
    read = { RepositoryResult.Success(snapshot) }
    assertEquals(OrderNegotiationState.Unavailable, loaded().uiState.value)
    assertTrue(confirmed.isEmpty())
  }
}
