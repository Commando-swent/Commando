package com.commando.app.data.repository

// AI assistance: OpenAI Codex. Incoming feed filters and permanent session identity (#669).
import com.commando.app.data.repository.common.FirestoreDocument
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.*
import com.commando.app.model.*
import com.google.firebase.Timestamp
import io.mockk.*
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CancellationException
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

  @Test
  fun invalidIdentityAndTerminalErrorsDoNotBecomeConfirmedLists() = runTest {
    var uid: String? = null
    val source = mockk<OrderFirestoreDataSource>()
    val repo = OrderRepositoryFirestore(source, { uid })
    for (missing in listOf(null, "", " ")) {
      uid = missing
      assertEquals(
          RepositoryResult.Error(OrderError.NotAuthenticated),
          repo.observeOrdersForTrip("trip").toList().single(),
      )
    }
    uid = "owner"
    assertEquals(
        RepositoryResult.Error(OrderError.InvalidData),
        repo.observeOrdersForTrip("bad/path").toList().single(),
    )
    coEvery { source.getTrip("trip") } coAnswers
        {
          uid = "other"
          mapOf("ownerId" to "owner")
        }
    every { source.observeForTrip("trip", "owner") } returns flowOf(emptyList())
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repo.observeOrdersForTrip("trip").toList().single(),
    )
    uid = "owner"
    every { source.observeForTrip("trip", "owner") } returns flow { throw IOException("offline") }
    assertEquals(
        RepositoryResult.Error(OrderError.Unknown),
        repo.observeOrdersForTrip("trip").toList().single(),
    )
    for (failure in listOf(CancellationException("cancel"), AssertionError("fatal"))) {
      every { source.observeForTrip("trip", "owner") } returns flow { throw failure }
      try {
        repo.observeOrdersForTrip("trip").toList().single()
        fail("must propagate")
      } catch (actual: Throwable) {
        assertSame(failure, actual)
      }
    }
    val fake = FakeOrderRepository({ null })
    val observed = mutableListOf<OrderResult<List<Order>>?>()
    val watching = backgroundScope.launch {
      fake.observeOrdersForTrip("trip").collect { observed += it }
    }
    runCurrent()
    assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), observed.single())
    watching.cancel()
    val unsupported =
        object : OrderRepository by fake {
          override fun observeOrdersForTrip(tripId: String) =
              super<OrderRepository>.observeOrdersForTrip(tripId)
        }
    assertTrue(unsupported.observeOrdersForTrip("trip").toList().isEmpty())
    val unsupportedSource =
        object : OrderFirestoreDataSource by source {
          override fun observeForTrip(id: String, uid: String) =
              super<OrderFirestoreDataSource>.observeForTrip(id, uid)
        }
    assertTrue(unsupportedSource.observeForTrip("id", "owner").toList().isEmpty())
  }
}
