package com.commando.app.data.repository

// AI assistance: OpenAI Codex (#571).

import com.commando.app.data.repository.payments.EarningsStatus
import com.commando.app.data.repository.payments.FirebaseEarningsRepository
import com.commando.app.data.repository.payments.OrderEarnings
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.Instant
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EarningsRepositoryTest {
  private val auth = mockk<FirebaseAuth>()
  private val firestore = mockk<FirebaseFirestore>()
  private val collection = mockk<CollectionReference>()
  private val query = mockk<Query>()
  private val snapshot = mockk<QuerySnapshot>()
  private val user = mockk<FirebaseUser> { every { uid } returns "commando" }
  private val repository = FirebaseEarningsRepository("commando", auth, firestore)

  init {
    every { auth.currentUser } returns user
    every { firestore.collection("orderPayouts") } returns collection
    every { collection.whereEqualTo("commandoId", "commando") } returns query
    every { query.get(Source.SERVER) } returns Tasks.forResult(snapshot)
    every { snapshot.metadata } returns mockk(relaxed = true)
  }

  private fun record(orderId: String, seconds: Long) =
      mockk<DocumentSnapshot> {
        every { id } returns orderId
        every { getString("orderId") } returns orderId
        every { getString("commandoId") } returns "commando"
        every { getString("status") } returns "SENT"
        every { getLong("amountCents") } returns 975L
        every { getTimestamp("updatedAt") } returns Timestamp(seconds, 0)
      }

  @Test
  fun readsOnlyServerHistoryAndSortsByTimeThenId() = runTest {
    every { snapshot.documents } returns listOf(record("z", 2), record("old", 1), record("a", 2))
    assertEquals(
        listOf("a" to 2L, "z" to 2L, "old" to 1L).map { (id, seconds) ->
          OrderEarnings(id, 975, EarningsStatus.SENT, Instant.ofEpochSecond(seconds))
        },
        repository.load(),
    )
    verify(exactly = 1) { query.get(Source.SERVER) }
  }

  @Test
  fun rejectsReadsWhenTheAccountChangedBeforeOrDuringTheQuery() = runTest {
    every { auth.currentUser } returns null
    assertTrue(runCatching { repository.load() }.exceptionOrNull() is IllegalStateException)
    verify(exactly = 0) { query.get(any<Source>()) }

    val response = TaskCompletionSource<QuerySnapshot>()
    every { auth.currentUser } returns user
    every { query.get(Source.SERVER) } returns response.task
    val read = async(start = CoroutineStart.UNDISPATCHED) { runCatching { repository.load() } }
    every { auth.currentUser } returns null
    response.setResult(snapshot)
    assertTrue(read.await().exceptionOrNull() is IllegalStateException)
  }

  @Test
  fun rejectsCachedSnapshotsAndPendingLocalWrites() = runTest {
    for ((cached, pending) in listOf(true to false, false to true)) {
      every { snapshot.metadata } returns
          mockk {
            every { isFromCache } returns cached
            every { hasPendingWrites() } returns pending
          }
      assertTrue(runCatching { repository.load() }.exceptionOrNull() is IllegalStateException)
    }
    verify(exactly = 0) { snapshot.documents }
  }

  @Test
  fun failsClosedOnIncompleteOrInconsistentEarningsRecords() = runTest {
    val invalidRecords =
        listOf<(DocumentSnapshot) -> Unit>(
            { every { it.getString("orderId") } returns null },
            { every { it.getLong("amountCents") } returns null },
            { every { it.getString("status") } returns null },
            { every { it.getString("status") } returns "UNKNOWN" },
            { every { it.getString("commandoId") } returns "another-account" },
            { every { it.getString("orderId") } returns "another-order" },
            { every { it.getLong("amountCents") } returns -1L },
            { every { it.getTimestamp("updatedAt") } returns null },
        )
    for (invalidate in invalidRecords) {
      val invalid = record("order", 1)
      invalidate(invalid)
      every { snapshot.documents } returns listOf(invalid)
      val failure = runCatching { repository.load() }.exceptionOrNull()
      assertTrue(failure is IllegalStateException || failure is IllegalArgumentException)
    }
  }
}
