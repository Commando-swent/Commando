package com.commando.app.data.repository

// AI assistance: OpenAI Codex. Incoming feed filters and permanent session identity (#669).
import com.commando.app.data.repository.common.FirestoreDocument
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.*
import com.commando.app.model.*
import com.google.firebase.Timestamp
import io.mockk.*
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IncomingOrderObservationTest {
  @Test
  fun unconfirmedForeignMalformedAndPreviousAccountSnapshotsCannotPublishRows() = runTest {
    var uid: String? = "owner"
    val updates = MutableStateFlow<List<OrderFirestoreDocument>?>(null)
    val source = mockk<OrderFirestoreDataSource>()
    every { source.observeForTrip("trip", "owner") } returns updates
    coEvery { source.getTrip("trip") } returns mapOf("ownerId" to "owner")
    val repository = OrderRepositoryFirestore(source, { uid })
    val seen = mutableListOf<OrderResult<List<Order>>?>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      repository.observeOrdersForTrip("trip").collect { seen += it }
    }
    assertNull(seen.last())
    updates.value = emptyList()
    runCurrent()
    assertEquals(RepositoryResult.Success(emptyList<Order>()), seen.last())
    val draft = OrderDraft("trip", listOf(OrderItem("milk", "Milk", 200, 1)))
    val document =
        FirestoreDocument(
            "owned",
            draft.firestoreFields("requester") +
                ("createdAt" to Timestamp(Instant.parse("2030-01-01T00:00:00Z"))),
        )
    updates.value = listOf(document)
    runCurrent()
    assertEquals("owned", (seen.last() as RepositoryResult.Success).data.single().id)
    updates.value = listOf(document.copy(data = document.data + ("tripId" to "other-trip")))
    runCurrent()
    assertEquals(RepositoryResult.Error(OrderError.PermissionDenied), seen.last())
    updates.value = listOf(document.copy(data = emptyMap()))
    runCurrent()
    assertEquals(RepositoryResult.Error(OrderError.InvalidData), seen.last())
    uid = "other-owner"
    updates.value = emptyList()
    runCurrent()
    assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), seen.last())
  }
}
