package com.commando.app.data.repository

// AI assistance: OpenAI Codex (#391 / #392); Claude Code for the list reads (#463).
import com.commando.app.data.repository.common.FirestoreDocument
import com.commando.app.data.repository.trips.FirebaseTripFirestoreDataSource
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.SnapshotMetadata
import com.google.firebase.firestore.Source
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

/** Pending local writes must never become confirmed trip details, even with a SERVER read. */
class TripReadConfirmationTest {
  private val firestore = mockk<FirebaseFirestore>()
  private val collection = mockk<CollectionReference>()
  private val reference = mockk<DocumentReference>()
  private val snapshot = mockk<DocumentSnapshot>()
  private val metadata = mockk<SnapshotMetadata>()

  private fun source(
      cached: Boolean = false,
      pending: Boolean = false,
  ): FirebaseTripFirestoreDataSource {
    every { firestore.collection("trips") } returns collection
    every { collection.document("trip") } returns reference
    every { reference.get(Source.SERVER) } returns Tasks.forResult(snapshot)
    every { snapshot.metadata } returns metadata
    every { metadata.isFromCache } returns cached
    every { metadata.hasPendingWrites() } returns pending
    return FirebaseTripFirestoreDataSource(firestore)
  }

  @Test
  fun confirmedDocumentIsReturned() = runTest {
    val source = source()
    every { snapshot.exists() } returns true
    every { snapshot.id } returns "trip"
    every { snapshot.data } returns mapOf("ownerId" to "owner")

    assertEquals(FirestoreDocument("trip", mapOf("ownerId" to "owner")), source.getTrip("trip"))
    verify(exactly = 1) { reference.get(Source.SERVER) }
  }

  @Test
  fun confirmedAbsenceIsReturnedAsNull() = runTest {
    val source = source()
    every { snapshot.exists() } returns false
    assertNull(source.getTrip("trip"))
  }

  @Test
  fun pendingWriteIsRejectedBeforeDecodingOrReportingAbsence() = runTest {
    assertUnconfirmed(source(pending = true))
  }

  @Test
  fun cachedSnapshotIsRejectedBeforeDecodingOrReportingAbsence() = runTest {
    assertUnconfirmed(source(cached = true))
  }

  @Test
  fun ownerQueryReadsTheServerAndRejectsCachedResults() = runTest {
    val source = source(cached = true)
    val query = mockk<Query>()
    val results = mockk<QuerySnapshot>()
    every { collection.whereEqualTo("ownerId", "owner") } returns query
    every { query.get(Source.SERVER) } returns Tasks.forResult(results)
    every { results.metadata } returns metadata
    try {
      source.getTripsByOwner("owner")
      fail("A cached owner query must fail")
    } catch (error: FirebaseFirestoreException) {
      assertEquals(FirebaseFirestoreException.Code.UNAVAILABLE, error.code)
    }
    verify(exactly = 0) { results.documents }
  }

  @Test
  fun upcomingQueryReadsTheServerAndRejectsCachedResults() = runTest {
    val source = source(cached = true)
    val query = mockk<Query>()
    val results = mockk<QuerySnapshot>()
    every { collection.whereEqualTo("status", "PUBLISHED") } returns query
    every { query.whereGreaterThan(any<String>(), any()) } returns query
    every { query.orderBy(any<String>(), any()) } returns query
    every { query.get(Source.SERVER) } returns Tasks.forResult(results)
    every { results.metadata } returns metadata
    try {
      source.getUpcomingTrips("PUBLISHED", Instant.EPOCH)
      fail("A cached upcoming query must fail")
    } catch (error: FirebaseFirestoreException) {
      assertEquals(FirebaseFirestoreException.Code.UNAVAILABLE, error.code)
    }
    verify(exactly = 0) { results.documents }
  }

  private suspend fun assertUnconfirmed(source: FirebaseTripFirestoreDataSource) {
    try {
      source.getTrip("trip")
      fail("Unconfirmed data must fail")
    } catch (error: FirebaseFirestoreException) {
      assertEquals(FirebaseFirestoreException.Code.UNAVAILABLE, error.code)
    }
    verify(exactly = 0) {
      snapshot.exists()
      snapshot.data
    }
  }
}
