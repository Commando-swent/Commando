package com.commando.app.data.repository

// AI assistance: Claude Code (#542).
import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.data.repository.catalogue.FirebaseProductFirestoreDataSource
import com.commando.app.data.repository.catalogue.ProductError
import com.commando.app.data.repository.catalogue.ProductRepositoryFirestore
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.CommandoPositionRepositoryFirestore
import com.commando.app.data.repository.orders.FirebaseOrderFirestoreDataSource
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.ShoppingChecklistRepositoryFirestore
import com.commando.app.data.repository.orders.toOrderError
import com.commando.app.data.repository.profile.PublicProfileRepositoryFirestore
import com.commando.app.model.ShoppingChecklistItem
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.WriteBatch
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.async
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
          RepositoryResult.Error(OrderError.NotAuthenticated),
          checklist.setPurchased("trip", item, purchased),
      )
    }
    verify(exactly = 0) { document.set(any()) }
    verify(exactly = 0) { document.delete() }
  }

  @Test
  fun openChecklistWrites() = runTest {
    val checklist = ShoppingChecklistRepositoryFirestore({ "alice" }, firestore, open)
    assertEquals(RepositoryResult.Success(Unit), checklist.setPurchased("trip", item, true))
    assertEquals(RepositoryResult.Success(Unit), checklist.setPurchased("trip", item, false))
    verify(exactly = 1) { document.set(any()) }
    verify(exactly = 1) { document.delete() }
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
          RepositoryResult.Error(ProductError.PermissionDenied),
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
    assertEquals(RepositoryResult.Success(Unit), products.setFavourite("migros", "migros:1", true))
    assertEquals(RepositoryResult.Success(Unit), products.setFavourite("migros", "migros:1", false))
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
  fun orderFrozenDuringItsTripReadIsNeverBatched() = runTest {
    val tripRead = TaskCompletionSource<DocumentSnapshot>()
    every { document.get(Source.SERVER) } returns tripRead.task
    val gate = FirestoreWriteGate()
    val create = async {
      runCatching { FirebaseOrderFirestoreDataSource(firestore, gate).create("o", trip) }
    }
    runCurrent() // Admitted, suspended on the trip read.
    gate.freeze() // Sign-out starts.
    tripRead.setResult(tripSnapshot())
    assertEquals(
        FirebaseFirestoreException.Code.UNAUTHENTICATED,
        create.await().exceptionOrNull().code(),
    )
    assertEquals(
        OrderError.NotAuthenticated,
        (create.await().exceptionOrNull() as Exception).toOrderError(),
    )
    verify(exactly = 0) { firestore.runBatch(any()) }
  }

  @Test
  fun openOrderIsBatched() = runTest {
    every { document.get(Source.SERVER) } returns Tasks.forResult(tripSnapshot())
    // The confirming read afterwards is outside this test: only the hand-off matters.
    runCatching { FirebaseOrderFirestoreDataSource(firestore, open).create("o", trip) }
    verify(exactly = 1) { firestore.runBatch(any()) }
  }

  private val trip = mapOf<String, Any?>("tripId" to "trip")

  private fun tripSnapshot() =
      mockk<DocumentSnapshot> {
        every { exists() } returns true
        every { data } returns mapOf("ownerId" to "bob")
      }
}
