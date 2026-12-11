package com.commando.app.data.repository

// AI assistance: Claude Code (independent tests, #620).
import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.data.repository.notifications.NotificationFirestoreData
import com.commando.app.data.repository.orders.FirebaseOrderFirestoreDataSource
import com.commando.app.data.repository.trips.FIELD_LAST_ORDER_ID
import com.commando.app.data.repository.trips.ORDER_COUNTER_WRITES_COLLECTION
import com.commando.app.data.repository.trips.TRIPS_COLLECTION
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Transaction
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The creation transaction writes everything only for an absent order, and nothing otherwise. */
class OrderCreationTransactionTest {
  private val orderRef = mockk<DocumentReference>(relaxed = true)
  private val tripRef = mockk<DocumentReference>(relaxed = true)
  private val eventRef = mockk<DocumentReference>(relaxed = true)
  private val witnessRef = mockk<DocumentReference>(relaxed = true)
  private val transaction = mockk<Transaction>(relaxed = true)
  private val function = slot<Transaction.Function<Any>>()
  private val firestore =
      mockk<FirebaseFirestore>(relaxed = true) {
        every { collection("orders") } returns collection(orderRef)
        every { collection(TRIPS_COLLECTION) } returns collection(tripRef)
        every { collection(NotificationFirestoreData.EVENTS) } returns collection(eventRef)
        every { collection(ORDER_COUNTER_WRITES_COLLECTION) } returns collection(witnessRef)
        every { runTransaction(capture(function)) } answers
            {
              try {
                Tasks.forResult(function.captured.apply(transaction))
              } catch (failure: Exception) {
                Tasks.forException(failure)
              }
            }
      }

  init {
    // The confirming read after the transaction fails fast: only the transaction matters here.
    every { orderRef.get(any<com.google.firebase.firestore.Source>()) } returns
        Tasks.forException(IllegalStateException("not under test"))
    // The trip owner is read before the transaction, so the trip is not a precondition (#620).
    every { tripRef.get(any<com.google.firebase.firestore.Source>()) } answers
        {
          Tasks.forResult(snapshot(exists = true, owner = owner))
        }
  }

  private var owner: String? = "bob"

  private val data = mapOf<String, Any?>("tripId" to "trip", "requesterId" to "alice")

  private fun collection(document: DocumentReference) =
      mockk<CollectionReference> { every { document(any()) } returns document }

  private fun snapshot(exists: Boolean, owner: String? = null) =
      mockk<DocumentSnapshot>(relaxed = true) {
        every { exists() } returns exists
        every { getString("ownerId") } returns owner
      }

  private suspend fun create() = runCatching {
    FirebaseOrderFirestoreDataSource(firestore, FirestoreWriteGate()).create("o", data)
  }

  @Test
  fun absentOrderWritesOrderEventCounterAndWitnessInOneTransaction() = runTest {
    every { transaction.get(orderRef) } returns snapshot(exists = false)
    create() // The confirming read afterwards is outside this test.
    verify(exactly = 0) { transaction.get(tripRef) }
    verify(exactly = 1) { firestore.runTransaction(any<Transaction.Function<Any>>()) }
    verify(exactly = 1) { transaction.set(orderRef, data) }
    verify(exactly = 1) {
      transaction.set(
          eventRef,
          match<Map<String, Any?>> {
            it[NotificationFirestoreData.ORDER_ID] == "o" && it.containsValue("bob")
          },
      )
    }
    verify(exactly = 1) { transaction.update(tripRef, match<Map<String, Any>> { it.size == 1 }) }
    verify(exactly = 1) { transaction.set(witnessRef, mapOf(FIELD_LAST_ORDER_ID to "o")) }
    verify(exactly = 0) { firestore.runBatch(any()) }
  }

  @Test
  fun existingOrderIsLeftUntouchedForTheCallerToCompare() = runTest {
    every { transaction.get(orderRef) } returns snapshot(exists = true)
    create()
    verify(exactly = 0) { transaction.get(tripRef) }
    verify(exactly = 0) { transaction.set(any(), any()) }
    verify(exactly = 0) { transaction.update(any<DocumentReference>(), any<Map<String, Any>>()) }
  }

  @Test
  fun tripWithoutOwnerFailsAsNotFoundWithoutWriting() = runTest {
    owner = null
    val failure = create().exceptionOrNull()
    assertEquals(
        FirebaseFirestoreException.Code.NOT_FOUND,
        (failure as FirebaseFirestoreException).code,
    )
    verify(exactly = 0) { firestore.runTransaction(any<Transaction.Function<Any>>()) }
  }
}
