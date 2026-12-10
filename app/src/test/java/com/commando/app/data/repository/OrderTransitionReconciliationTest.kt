package com.commando.app.data.repository

// AI assistance: OpenAI Codex authored targeted #387/#509 adapter failure regressions for human
// review.
import com.commando.app.data.repository.orders.FirebaseOrderFirestoreDataSource
import com.commando.app.data.repository.orders.OrderFirestoreDocument
import com.commando.app.data.repository.orders.firestoreFields
import com.commando.app.data.repository.payments.firestoreFields
import com.commando.app.model.OrderDraft
import com.commando.app.model.OrderStatus
import com.commando.app.testing.PaymentFixtures
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.*
import io.mockk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Script SDK outcomes to reach reconciliation failures without emulator timing or network races.
 */
@RunWith(RobolectricTestRunner::class)
class OrderTransitionReconciliationTest {
  private val order = PaymentFixtures.order
  private val firestore = mockk<FirebaseFirestore>(relaxed = true)
  private val transaction = mockk<Transaction>()
  private val orderRef = mockk<DocumentReference>()
  private val tripRef = mockk<DocumentReference>()
  private var actor = order.requesterId
  private val source = FirebaseOrderFirestoreDataSource(firestore) { actor }
  private val denied =
      FirebaseFirestoreException(
          "initial denial",
          FirebaseFirestoreException.Code.PERMISSION_DENIED,
      )
  private val offline =
      FirebaseFirestoreException("offline", FirebaseFirestoreException.Code.UNAVAILABLE)

  @Before
  fun setup() {
    mockkStatic(FirebaseAuth::class)
    val auth = mockk<FirebaseAuth>()
    every { FirebaseAuth.getInstance(any()) } returns auth
    every { auth.currentUser } returns mockk { every { uid } answers { actor } }
    every { firestore.collection("orders").document(order.id) } returns orderRef
    every { firestore.collection("trips").document(order.tripId) } returns tripRef
    every { orderRef.firestore } returns firestore
    every { firestore.runTransaction(any<Transaction.Function<OrderFirestoreDocument>>()) } answers
        {
          try {
            Tasks.forResult(
                firstArg<Transaction.Function<OrderFirestoreDocument>>().apply(transaction)
            )
          } catch (error: Exception) {
            Tasks.forException(error)
          }
        }
  }

  @After fun teardown() = unmockkStatic(FirebaseAuth::class)

  @Test
  fun missingTripOwnerAbortsDeliveryBeforeAnyWrite() =
      missingTripOwnerAbortsBeforeAnyWrite(OrderStatus.READY_FOR_HANDOFF) {
        source.confirmReceipt(order.id, actor)
      }

  @Test
  fun missingTripOwnerAbortsRequesterCancellationBeforeAnyWrite() =
      missingTripOwnerAbortsBeforeAnyWrite(OrderStatus.PENDING) { source.cancel(order.id, actor) }

  private fun missingTripOwnerAbortsBeforeAnyWrite(
      status: OrderStatus,
      operation: suspend () -> OrderFirestoreDocument,
  ) = runTest {
    val stored = document(status)
    every { transaction.get(orderRef) } returns
        mockk {
          every { exists() } returns true
          every { id } returns stored.id
          every { data } returns stored.data
        }
    every { transaction.get(tripRef) } returns mockk { every { getString("ownerId") } returns null }

    val failure = runCatching { operation() }.exceptionOrNull()

    assertTrue(failure is FirebaseFirestoreException)
    assertEquals(
        FirebaseFirestoreException.Code.INVALID_ARGUMENT,
        (failure as FirebaseFirestoreException).code,
    )
    verify(exactly = 1) {
      transaction.get(orderRef)
      transaction.get(tripRef)
    }
    confirmVerified(transaction)
    verifyAttempts(1)
  }

  @Test
  fun lostLateCancellationReplyKeepsOriginalErrorWhenOrderRemainsAccepted() = runTest {
    actor = PaymentFixtures.OWNER
    respond(
        Tasks.forException(denied),
        Tasks.forResult(document(OrderStatus.ACCEPTED)),
        Tasks.forException(offline),
        Tasks.forResult(document(OrderStatus.ACCEPTED)),
    )

    assertSame(offline, runCatching { source.cancelAccepted(order.id, actor) }.exceptionOrNull())
    verifyAttempts(4)
  }

  @Test
  fun secondDenialReturnsACompetingPersistedTransition() = runTest {
    actor = PaymentFixtures.OWNER
    val persisted = document(OrderStatus.READY_FOR_HANDOFF)
    val secondDenial =
        FirebaseFirestoreException("late denial", FirebaseFirestoreException.Code.PERMISSION_DENIED)
    respond(
        Tasks.forException(denied),
        Tasks.forResult(document(OrderStatus.ACCEPTED)),
        Tasks.forException(secondDenial),
        Tasks.forResult(persisted),
    )

    assertEquals(persisted, source.cancelAccepted(order.id, actor))
    verifyAttempts(4)
  }

  @Test
  fun requesterRecoversCancellationCommittedBeforeTimeout() = runTest {
    val cancelled = document(OrderStatus.CANCELLED)
    val deadline =
        FirebaseFirestoreException("lost reply", FirebaseFirestoreException.Code.DEADLINE_EXCEEDED)
    respond(Tasks.forException(deadline), Tasks.forResult(cancelled))
    assertEquals(cancelled, source.cancel(order.id, actor))
    verifyAttempts(2)
  }

  @Test
  fun ambiguousOwnerCancellationReturnsTheCompetingHandoff() = runTest {
    actor = PaymentFixtures.OWNER
    val handoff = document(OrderStatus.READY_FOR_HANDOFF)
    respond(Tasks.forException(offline), Tasks.forResult(handoff))
    assertEquals(handoff, source.cancelAccepted(order.id, actor))
    verifyAttempts(2)
  }

  @Test
  fun failedReadBackAfterDenialDoesNotTriggerAFurtherAttempt() = runTest {
    actor = PaymentFixtures.OWNER
    respond(Tasks.forException(denied), Tasks.forException(offline))
    assertSame(offline, runCatching { source.cancelAccepted(order.id, actor) }.exceptionOrNull())
    verifyAttempts(2)
  }

  @Test
  fun unchangedRequesterOrderPreservesDenialWithoutALateCancellationAttempt() = runTest {
    respond(Tasks.forException(denied), Tasks.forResult(document(OrderStatus.PENDING)))
    assertSame(denied, runCatching { source.cancel(order.id, actor) }.exceptionOrNull())
    verifyAttempts(2)
  }

  @Test
  fun unchangedOrderAfterTwoDenialsPreservesTheFirstDenial() = runTest {
    actor = PaymentFixtures.OWNER
    val secondDenial =
        FirebaseFirestoreException("late denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
    respond(
        Tasks.forException(denied),
        Tasks.forResult(document(OrderStatus.ACCEPTED)),
        Tasks.forException(secondDenial),
        Tasks.forResult(document(OrderStatus.ACCEPTED)),
    )
    assertSame(denied, runCatching { source.cancelAccepted(order.id, actor) }.exceptionOrNull())
    verifyAttempts(4)
  }

  @Test
  fun revokedAccessDuringCancellationRecoveryDoesNotReplayTheWrite() = runTest {
    respond(Tasks.forException(offline), Tasks.forException(denied))
    assertSame(denied, runCatching { source.cancel(order.id, actor) }.exceptionOrNull())
    verifyAttempts(2)
  }

  @Test
  fun unrelatedReceiptTimeoutDoesNotOpenCancellationRecovery() = runTest {
    respond(Tasks.forException(offline))
    assertSame(offline, runCatching { source.confirmReceipt(order.id, actor) }.exceptionOrNull())
    verifyAttempts(1)
  }

  @Test
  fun ownerRecoversTheCommittedLateCancellationWithoutASecondMutation() = runTest {
    actor = PaymentFixtures.OWNER
    val cancelled = document(OrderStatus.CANCELLED)
    respond(
        Tasks.forException(denied),
        Tasks.forResult(document(OrderStatus.ACCEPTED)),
        Tasks.forException(offline),
        Tasks.forResult(cancelled),
    )
    assertEquals(cancelled, source.cancelAccepted(order.id, actor))
    verifyAttempts(4)
  }

  @Test
  fun unchangedPendingOrderPreservesTheOriginalTransportFailure() = runTest {
    respond(Tasks.forException(offline), Tasks.forResult(document(OrderStatus.PENDING)))
    assertSame(offline, runCatching { source.cancel(order.id, actor) }.exceptionOrNull())
    verifyAttempts(2)
  }

  @Test
  fun unknownCancellationFailureDoesNotReadOrRetry() = runTest {
    val failure = FirebaseFirestoreException("internal", FirebaseFirestoreException.Code.INTERNAL)
    respond(Tasks.forException(failure))
    assertSame(failure, runCatching { source.cancel(order.id, actor) }.exceptionOrNull())
    verifyAttempts(1)
  }

  @Test
  fun coroutineCancellationNeverTriggersRecovery() = runTest {
    val cancelled = CancellationException("cancelled operation")
    respond(Tasks.forException(cancelled))
    assertSame(cancelled, runCatching { source.cancel(order.id, actor) }.exceptionOrNull())
    verifyAttempts(1)
  }

  @Test
  fun accountChangeAfterTransportFailurePreventsRecoveryDocumentAccess() = runTest {
    var attempts = 0
    every { firestore.runTransaction(any<Transaction.Function<OrderFirestoreDocument>>()) } answers
        {
          if (attempts++ == 0) {
            actor = "another-account"
            Tasks.forException(offline)
          } else {
            try {
              Tasks.forResult(
                  firstArg<Transaction.Function<OrderFirestoreDocument>>().apply(transaction)
              )
            } catch (failure: Exception) {
              Tasks.forException(failure)
            }
          }
        }
    val failure = runCatching { source.cancel(order.id, order.requesterId) }.exceptionOrNull()
    assertEquals(
        FirebaseFirestoreException.Code.UNAUTHENTICATED,
        (failure as FirebaseFirestoreException).code,
    )
    verify { transaction wasNot Called }
    verifyAttempts(2)
  }

  @Test
  fun recoveryReadsTheAuthorizedOrderWithoutWritingAnyDocument() = runTest {
    val stored = document(OrderStatus.CANCELLED)
    every { transaction.get(orderRef) } returns
        mockk {
          every { exists() } returns true
          every { id } returns stored.id
          every { data } returns stored.data
        }
    var attempts = 0
    every { firestore.runTransaction(any<Transaction.Function<OrderFirestoreDocument>>()) } answers
        {
          if (attempts++ == 0) Tasks.forException(offline)
          else
              Tasks.forResult(
                  firstArg<Transaction.Function<OrderFirestoreDocument>>().apply(transaction)
              )
        }
    assertEquals(stored, source.cancel(order.id, actor))
    verify(exactly = 1) { transaction.get(orderRef) }
    confirmVerified(transaction)
    verifyAttempts(2)
  }

  private fun document(status: OrderStatus) =
      OrderFirestoreDocument(
          order.id,
          OrderDraft(order.tripId, order.items, order.commissionCents)
              .firestoreFields(order.requesterId) +
              mapOf("createdAt" to Timestamp(order.createdAt), "status" to status.name),
      )

  private fun respond(vararg responses: Task<OrderFirestoreDocument>) {
    every {
      firestore.runTransaction(any<Transaction.Function<OrderFirestoreDocument>>())
    } returnsMany responses.toList()
  }

  private fun verifyAttempts(count: Int) {
    verify(exactly = count) {
      firestore.runTransaction(any<Transaction.Function<OrderFirestoreDocument>>())
    }
  }
}
