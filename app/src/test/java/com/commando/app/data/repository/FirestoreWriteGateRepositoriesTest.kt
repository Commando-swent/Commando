package com.commando.app.data.repository

// AI assistance: Claude Code (#542).
import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.model.ShoppingChecklistItem
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import com.google.firebase.firestore.WriteBatch
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Each queued write path hands its write to the SDK through the gate, and only when open (#542).
 */
class FirestoreWriteGateRepositoriesTest {
  private val done = Tasks.forResult<Void>(null)
  private val document = mockk<DocumentReference>(relaxed = true)
  private val collection = mockk<CollectionReference> { every { document(any()) } returns document }
  private val batch = mockk<WriteBatch>()
  private val firestore =
      mockk<FirebaseFirestore>(relaxed = true) {
        every { collection(any()) } returns collection
        every { batch() } returns batch
        every { runBatch(any()) } returns done
      }
  private val open = FirestoreWriteGate()
  private val frozen = FirestoreWriteGate().apply { freeze() }
  private val item = ShoppingChecklistItem("migros:1", "Milk", 2, false)

  init {
    every { document.collection(any()) } returns collection
    every { document.set(any()) } returns done
    every { document.delete() } returns done
    every { batch.delete(any()) } returns batch
    every { batch.commit() } returns done
    mockkStatic(FirebaseAuth::class)
    val auth =
        mockk<FirebaseAuth>(relaxed = true) {
          every { currentUser } returns mockk { every { uid } returns "alice" }
        }
    every { FirebaseAuth.getInstance(any()) } returns auth
  }

  @After fun tearDown() = unmockkAll()

  private fun Throwable?.code() = (this as FirebaseFirestoreException).code

  private fun positions(gate: FirestoreWriteGate) =
      CommandoPositionRepositoryFirestore({ "alice" }, firestore, writes = gate)

  @Test
  fun frozenChecklistReportsNotAuthenticatedWithoutWriting() = runTest {
    val checklist = ShoppingChecklistRepositoryFirestore({ "alice" }, firestore, frozen)
    for (purchased in listOf(true, false)) {
      assertEquals(
          OrderResult.Error(OrderError.NotAuthenticated),
          checklist.setPurchased("trip", item, purchased),
      )
    }
    verify(exactly = 0) { document.set(any()) }
    verify(exactly = 0) { document.delete() }
  }

  @Test
  fun openChecklistWrites() = runTest {
    // Each tick runs in one transaction, which Firestore never queues offline (#621).
    val transaction = mockk<Transaction>(relaxed = true)
    every { firestore.runTransaction(any<Transaction.Function<Any?>>()) } answers
        {
          firstArg<Transaction.Function<Any?>>().apply(transaction)
          Tasks.forResult(null)
        }
    val checklist = ShoppingChecklistRepositoryFirestore({ "alice" }, firestore, open)
    assertEquals(OrderResult.Success(Unit), checklist.setPurchased("trip", item, true))
    assertEquals(OrderResult.Success(Unit), checklist.setPurchased("trip", item, false))
    verify(exactly = 1) { transaction.set(document, any()) }
    verify(exactly = 1) { transaction.delete(document) }
  }

  @Test
  fun checklistNetworkFailureIsANetworkErrorAndOtherFailuresKeepTheirMeaning() = runTest {
    val checklist = ShoppingChecklistRepositoryFirestore({ "alice" }, firestore, open)
    for ((code, error) in
        listOf(
            FirebaseFirestoreException.Code.UNAVAILABLE to OrderError.NetworkError,
            FirebaseFirestoreException.Code.PERMISSION_DENIED to OrderError.PermissionDenied,
        )) {
      every { firestore.runTransaction(any<Transaction.Function<Any?>>()) } returns
          Tasks.forException(FirebaseFirestoreException("failed", code))
      assertEquals(OrderResult.Error(error), checklist.setPurchased("trip", item, true))
    }
  }

  @Test
  fun frozenPublicProfileRefusesWithoutWriting() = runTest {
    val profiles = PublicProfileRepositoryFirestore({ "alice" }, firestore, frozen)
    val code = FirebaseFirestoreException.Code.UNAUTHENTICATED
    assertEquals(code, runCatching { profiles.publishDisplayName("Alex") }.exceptionOrNull().code())
    assertEquals(code, runCatching { profiles.removeDisplayName() }.exceptionOrNull().code())
    verify(exactly = 0) { document.set(any()) }
    verify(exactly = 0) { document.delete() }
  }

  @Test
  fun openPublicProfileWrites() = runTest {
    val profiles = PublicProfileRepositoryFirestore({ "alice" }, firestore, open)
    profiles.publishDisplayName("Alex")
    profiles.removeDisplayName()
    verify(exactly = 1) { document.set(mapOf("displayName" to "Alex")) }
    verify(exactly = 1) { document.delete() }
  }

  @Test
  fun frozenFavouriteReportsPermissionDeniedWithoutWriting() = runTest {
    val products =
        ProductRepositoryFirestore(FirebaseProductFirestoreDataSource(firestore, frozen)) { "a" }
    for (favourite in listOf(true, false)) {
      assertEquals(
          ProductResult.Error(ProductError.PermissionDenied),
          products.setFavourite("migros", "migros:1", favourite),
      )
    }
    verify(exactly = 0) { document.set(any()) }
    verify(exactly = 0) { document.delete() }
  }

  @Test
  fun openFavouriteWrites() = runTest {
    val products =
        ProductRepositoryFirestore(FirebaseProductFirestoreDataSource(firestore, open)) { "a" }
    assertEquals(ProductResult.Success(Unit), products.setFavourite("migros", "migros:1", true))
    assertEquals(ProductResult.Success(Unit), products.setFavourite("migros", "migros:1", false))
    verify(exactly = 1) { document.set(any()) }
    verify(exactly = 1) { document.delete() }
  }

  @Test
  fun frozenPositionStopAndViewerPointerRefuseWithoutWriting() = runTest {
    val code = FirebaseFirestoreException.Code.UNAUTHENTICATED
    assertEquals(code, runCatching { positions(frozen).stopSharing() }.exceptionOrNull().code())
    val observing = runCatching { positions(frozen).observe("owner", "order").first() }
    assertEquals(code, observing.exceptionOrNull().code())
    verify(exactly = 0) { batch.commit() }
    verify(exactly = 0) { document.set(any()) }
  }

  @Test
  fun openPositionStopAndViewerPointerWrite() = runTest {
    positions(open).stopSharing()
    backgroundScope.launch { positions(open).observe("owner", "order").first() }
    runCurrent()
    verify(exactly = 1) { batch.commit() }
    verify(exactly = 1) { document.set(mapOf("orderId" to "order")) }
  }

  @Test
  fun frozenOrderIsNeverHandedToATransaction() = runTest {
    every { document.get(Source.SERVER) } returns Tasks.forResult(tripSnapshot())
    val create = runCatching {
      FirebaseOrderFirestoreDataSource(firestore, frozen).create("o", trip)
    }
    assertEquals(FirebaseFirestoreException.Code.UNAUTHENTICATED, create.exceptionOrNull().code())
    assertEquals(
        OrderError.NotAuthenticated,
        (create.exceptionOrNull() as Exception).toOrderError(),
    )
    verify(exactly = 0) { firestore.runTransaction(any<Transaction.Function<Any>>()) }
  }

  @Test
  fun openOrderRunsInOneTransaction() = runTest {
    every { firestore.runTransaction(any<Transaction.Function<Any>>()) } returns
        Tasks.forResult(null)
    every { document.get(Source.SERVER) } returns Tasks.forResult(tripSnapshot())
    // The confirming read afterwards is outside this test: only the hand-off matters.
    runCatching { FirebaseOrderFirestoreDataSource(firestore, open).create("o", trip) }
    verify(exactly = 1) { firestore.runTransaction(any<Transaction.Function<Any>>()) }
    verify(exactly = 0) { firestore.runBatch(any()) }
  }

  private val trip = mapOf<String, Any?>("tripId" to "trip")

  private fun tripSnapshot() =
      mockk<DocumentSnapshot> {
        every { exists() } returns true
        every { data } returns mapOf("ownerId" to "bob")
        every { getString("ownerId") } returns "bob"
      }
}
