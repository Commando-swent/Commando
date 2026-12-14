package com.commando.app.data.repository

// AI assistance: OpenAI Codex.
import com.commando.app.data.repository.common.FirestoreDocument
import com.commando.app.data.repository.common.observeServerDocuments
import com.commando.app.data.repository.orders.FirebaseOrderFirestoreDataSource
import com.google.firebase.auth.*
import com.google.firebase.firestore.*
import io.mockk.*
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** SDK callback contracts: unconfirmed data, quiet logout and cancellation cleanup. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class LiveFirestoreQueryTest(private val documentFeed: Boolean) {
  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "document={0}")
    fun feeds() = listOf(arrayOf(false), arrayOf(true))
  }

  private val document = mockk<DocumentReference>()
  private val documents = slot<EventListener<DocumentSnapshot>>()

  private val db = mockk<FirebaseFirestore>()
  private val auth = mockk<FirebaseAuth>()
  private val query = mockk<Query>()
  private val registration = mockk<ListenerRegistration>(relaxed = true)
  private val snapshots = slot<EventListener<QuerySnapshot>>()
  private val sessions = slot<FirebaseAuth.AuthStateListener>()
  private var user: FirebaseUser? = mockk { every { uid } returns "viewer" }

  @Before
  fun setup() {
    mockkStatic(FirebaseAuth::class)
    val collection = mockk<CollectionReference>()
    every { db.collection("orders") } returns collection
    every { collection.document("order") } returns document
    every {
      document.addSnapshotListener(any<Executor>(), MetadataChanges.INCLUDE, capture(documents))
    } returns registration
    every { db.app } returns mockk()
    every { FirebaseAuth.getInstance(any()) } returns auth
    every { auth.currentUser } answers { user }
    every { auth.addAuthStateListener(capture(sessions)) } just Runs
    every { auth.removeAuthStateListener(any()) } just Runs
    every {
      query.addSnapshotListener(any<Executor>(), MetadataChanges.INCLUDE, capture(snapshots))
    } returns registration
  }

  @After fun clear() = unmockkAll()

  @Test
  fun cacheAndPendingAreUnknownUntilServerConfirmationAndCancellationCleansUp() = runTest {
    val values = mutableListOf<List<FirestoreDocument>?>()
    val job = backgroundScope.launch { feed().collect { values += it } }
    runCurrent()
    sessions.captured.onAuthStateChanged(auth)
    sendSnapshot(null, null)
    runCurrent()
    for ((cache, pending) in
        listOf(false to false, false to true, false to false, true to false, true to true)) {
      val metadata =
          mockk<SnapshotMetadata> {
            every { isFromCache } returns cache
            every { hasPendingWrites() } returns pending
          }
      val snapshot =
          mockk<QuerySnapshot> {
            every { this@mockk.metadata } returns metadata
            every { documents } returns emptyList()
          }
      sendSnapshot(snapshot, null)
      runCurrent()
    }
    val expected = mutableListOf<List<FirestoreDocument>?>(null, null, emptyList())
    if (!documentFeed) expected.add(null)
    expected.addAll(listOf(emptyList(), null, null))
    assertEquals(expected, values)
    job.cancel()
    runCurrent()
    verify(exactly = 1) {
      registration.remove()
      auth.removeAuthStateListener(sessions.captured)
    }
  }

  @Test
  fun confirmedExistingDocumentEmitsItsFields() = runTest {
    val values = mutableListOf<List<FirestoreDocument>?>()
    val job = backgroundScope.launch { feed().collect { values += it } }
    runCurrent()
    val metadata =
        mockk<SnapshotMetadata> {
          every { isFromCache } returns false
          every { hasPendingWrites() } returns false
        }
    val snapshot =
        mockk<DocumentSnapshot> {
          every { this@mockk.metadata } returns metadata
          every { exists() } returns true
          every { id } returns "order"
          every { data } returns mapOf("status" to "PENDING")
        }
    if (documentFeed) documents.captured.onEvent(snapshot, null)
    else
        snapshots.captured.onEvent(
            mockk {
              every { this@mockk.metadata } returns metadata
              every { documents } returns listOf(snapshot)
            },
            null,
        )
    runCurrent()
    assertEquals(listOf(FirestoreDocument("order", mapOf("status" to "PENDING"))), values.last())
    job.cancel()
  }

  @Test
  fun sdkFailurePropagatesAndRemovesBothListeners() = runTest {
    var failure: Throwable? = null
    backgroundScope.launch { feed().catch { failure = it }.collect() }
    runCurrent()
    val denied =
        FirebaseFirestoreException("Denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
    sendSnapshot(null, denied)
    runCurrent()
    assertSame(denied, failure)
    verify(exactly = 1) {
      registration.remove()
      auth.removeAuthStateListener(sessions.captured)
    }
  }

  @Test fun quietLogoutClosesTheQueryAndReleasesBothListeners() = assertLogout(false)

  @Test fun snapshotAfterLogoutCannotEmitPreviousSessionData() = assertLogout(true)

  private fun assertLogout(viaSnapshot: Boolean) = runTest {
    var failure: Throwable? = null
    val job = backgroundScope.launch { feed().catch { failure = it }.collect() }
    runCurrent()
    user = null
    if (viaSnapshot) sendSnapshot(null, null) else sessions.captured.onAuthStateChanged(auth)
    runCurrent()
    assertTrue(job.isCompleted)
    assertEquals(
        FirebaseFirestoreException.Code.UNAUTHENTICATED,
        (failure as FirebaseFirestoreException).code,
    )
    verify(exactly = 1) {
      registration.remove()
      auth.removeAuthStateListener(sessions.captured)
    }
  }

  private fun feed(): Flow<List<FirestoreDocument>?> =
      if (documentFeed) FirebaseOrderFirestoreDataSource(db).observeOrder("order", "viewer")
      else query.observeServerDocuments(db, "viewer")

  private fun sendSnapshot(snapshot: QuerySnapshot?, error: FirebaseFirestoreException?) {
    if (documentFeed) {
      val mapped = snapshot?.let { querySnapshot ->
        mockk<DocumentSnapshot> {
          every { metadata } returns querySnapshot.metadata
          every { exists() } returns false
        }
      }
      documents.captured.onEvent(mapped, error)
    } else snapshots.captured.onEvent(snapshot, error)
  }
}
