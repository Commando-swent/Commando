package com.commando.app.data.repository

// AI assistance: OpenAI Codex.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderProblemRepositoryFirestore
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.OrderProblem
import com.commando.app.model.ProblemType
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.*
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.HttpsCallableResult
import io.mockk.*
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OrderProblemRepositoryFirestoreTest {
  private var user: String? = "owner"
  private val firestore = mockk<FirebaseFirestore>()
  private val functions = mockk<FirebaseFunctions>()
  private val document = mockk<DocumentReference>()
  private val registration = mockk<ListenerRegistration>(relaxed = true)
  private val listener = slot<EventListener<DocumentSnapshot>>()

  private fun repository() = OrderProblemRepositoryFirestore({ user }, firestore, functions)

  init {
    every { firestore.collection("orderProblems").document("order") } returns document
    every { document.addSnapshotListener(MetadataChanges.INCLUDE, capture(listener)) } returns
        registration
  }

  private fun snapshot(
      value: Any? = "NO_SHOW",
      exists: Boolean = true,
      cache: Boolean = false,
      pending: Boolean = false,
  ): DocumentSnapshot {
    val result = mockk<DocumentSnapshot>()
    every { result.get("type") } returns value
    every { result.get("description") } returns "Issue"
    every { result.get("status") } returns "OPEN"
    every { result.exists() } returns exists
    every { result.metadata } returns
        mockk {
          every { isFromCache } returns cache
          every { hasPendingWrites() } returns pending
        }
    return result
  }

  @Test
  fun listenerPublishesAllConfirmedTypesAndRemovesRegistration() = runTest {
    val results = mutableListOf<OrderResult<OrderProblem?>>()
    val job =
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
          repository().observe("order").toList(results)
        }
    ProblemType.entries.forEach { stage ->
      listener.captured.onEvent(snapshot(stage.name), null)
      assertEquals(
          RepositoryResult.Success(OrderProblem("order", stage, "Issue", false)),
          results.last(),
      )
    }
    job.cancelAndJoin()
    verify(exactly = 1) { registration.remove() }
  }

  @Test
  fun cacheAndPendingWritesCannotReplaceConfirmedReport() = runTest {
    val results = mutableListOf<OrderResult<OrderProblem?>>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      repository().observe("order").toList(results)
    }
    listener.captured.onEvent(null, null)
    listener.captured.onEvent(snapshot(cache = true), null)
    listener.captured.onEvent(snapshot(pending = true), null)
    assertTrue(results.isEmpty())
    listener.captured.onEvent(snapshot("OTHER"), null)
    listener.captured.onEvent(snapshot("MISSING_ITEMS", cache = true), null)
    assertEquals(
        listOf(RepositoryResult.Success(OrderProblem("order", ProblemType.OTHER, "Issue", false))),
        results,
    )
  }

  @Test
  fun missingReportIsEmptyButMalformedStoredTypeIsAnError() = runTest {
    val results = mutableListOf<OrderResult<OrderProblem?>>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      repository().observe("order").toList(results)
    }
    listener.captured.onEvent(snapshot(null, exists = false), null)
    assertEquals(RepositoryResult.Success<OrderProblem?>(null), results.last())
    listOf(null, 7, "unsupported").forEach {
      listener.captured.onEvent(snapshot(it), null)
      assertEquals(RepositoryResult.Error(OrderError.InvalidData), results.last())
    }
  }

  @Test
  fun listenerErrorCanRecoverWithANewConfirmedSnapshot() = runTest {
    val results = mutableListOf<OrderResult<OrderProblem?>>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      repository().observe("order").toList(results)
    }
    listener.captured.onEvent(
        null,
        FirebaseFirestoreException("denied", FirebaseFirestoreException.Code.PERMISSION_DENIED),
    )
    assertEquals(RepositoryResult.Error(OrderError.Unknown), results.last())
    listener.captured.onEvent(snapshot(), null)
    assertEquals(
        RepositoryResult.Success(OrderProblem("order", ProblemType.NO_SHOW, "Issue", false)),
        results.last(),
    )
  }

  @Test
  fun changedAccountClosesListenerWithoutLeakingSnapshot() = runTest {
    val results = mutableListOf<OrderResult<OrderProblem?>>()
    val job =
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
          repository().observe("order").toList(results)
        }
    user = "other"
    listener.captured.onEvent(snapshot(), null)
    job.join()
    assertTrue(results.isEmpty())
    verify(exactly = 1) { registration.remove() }
  }

  @Test
  fun invalidReadsNeverRegisterWithFirestore() = runTest {
    val repo = repository()
    listOf("", "a/b").forEach { assertTrue(repo.observe(it).toList().isEmpty()) }
    user = "other"
    assertTrue(repo.observe("order").toList().isEmpty())
    user = null
    assertTrue(repository().observe("order").toList().isEmpty())
    verify { document wasNot Called }
  }

  @Test
  fun reportsUseTrustedCallableWithExactTypePayload() = runTest {
    val repo = repository()
    val callable = mockk<com.google.firebase.functions.HttpsCallableReference>()
    every { functions.getHttpsCallable("reportOrderProblem") } returns callable
    ProblemType.entries.forEach { stage ->
      val payload = mapOf("orderId" to "order", "type" to stage.name, "description" to "Issue")
      every { callable.call(payload) } returns Tasks.forResult(mockk<HttpsCallableResult>())
      assertEquals(RepositoryResult.Success(Unit), repo.report("order", stage, "Issue"))
      verify(exactly = 1) { callable.call(payload) }
    }
  }

  @Test
  fun invalidWritesNeverCallBackend() = runTest {
    val repo = repository()
    assertEquals(
        RepositoryResult.Error(OrderError.InvalidData),
        repo.report("a/b", ProblemType.OTHER, "Issue"),
    )
    user = "other"
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repo.report("order", ProblemType.OTHER, "Issue"),
    )
    user = null
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repository().report("order", ProblemType.OTHER, "Issue"),
    )
    verify { functions wasNot Called }
  }

  @Test
  fun backendFailureIsNotAcknowledgedAsSuccess() = runTest {
    every { functions.getHttpsCallable("reportOrderProblem").call(any()) } returns
        Tasks.forException(IOException("offline"))
    assertEquals(
        RepositoryResult.Error(OrderError.Unknown),
        repository().report("order", ProblemType.OTHER, "Issue"),
    )
  }

  @Test
  fun cancelledWritePropagatesCancellation() = runTest {
    val pending = TaskCompletionSource<HttpsCallableResult>()
    every { functions.getHttpsCallable("reportOrderProblem").call(any()) } returns pending.task
    val request = async { repository().report("order", ProblemType.OTHER, "Issue") }
    runCurrent()
    request.cancelAndJoin()
    assertTrue(request.isCancelled)
  }

  @Test
  fun lateAcknowledgementFromPreviousAccountIsRejected() = runTest {
    val pending = TaskCompletionSource<HttpsCallableResult>()
    every { functions.getHttpsCallable("reportOrderProblem").call(any()) } returns pending.task
    val request = async { repository().report("order", ProblemType.OTHER, "Issue") }
    runCurrent()
    user = "other"
    pending.setResult(mockk())
    assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), request.await())
  }

  @Test
  fun malformedReportFieldsAreRejectedAndResolutionIsDecoded() = runTest {
    val results = mutableListOf<OrderResult<OrderProblem?>>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      repository().observe("order").toList(results)
    }
    for ((description, status) in
        listOf(null to "OPEN", "" to "OPEN", "Issue" to null, "Issue" to "unsupported")) {
      val item = snapshot()
      every { item.get("description") } returns description
      every { item.get("status") } returns status
      listener.captured.onEvent(item, null)
      assertEquals(RepositoryResult.Error(OrderError.InvalidData), results.last())
    }
    val resolved = snapshot()
    every { resolved.get("status") } returns "RESOLVED"
    listener.captured.onEvent(resolved, null)
    assertEquals(
        RepositoryResult.Success(OrderProblem("order", ProblemType.NO_SHOW, "Issue", true)),
        results.last(),
    )
  }

  @Test
  fun invalidDescriptionsNeverReachCallable() = runTest {
    for (description in listOf("", "x".repeat(501))) {
      assertEquals(
          RepositoryResult.Error(OrderError.InvalidData),
          repository().report("order", ProblemType.OTHER, description),
      )
    }
    verify { functions wasNot Called }
  }
}
