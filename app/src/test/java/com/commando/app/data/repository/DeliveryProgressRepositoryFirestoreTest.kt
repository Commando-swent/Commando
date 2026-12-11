package com.commando.app.data.repository

// AI assistance: OpenAI Codex.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.DeliveryProgressRepositoryFirestore
import com.commando.app.data.repository.orders.DeliveryStage
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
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
class DeliveryProgressRepositoryFirestoreTest {
  private var user: String? = "owner"
  private val firestore = mockk<FirebaseFirestore>()
  private val functions = mockk<FirebaseFunctions>()
  private val document = mockk<DocumentReference>()
  private val registration = mockk<ListenerRegistration>(relaxed = true)
  private val listener = slot<EventListener<DocumentSnapshot>>()

  private fun repository() = DeliveryProgressRepositoryFirestore({ user }, firestore, functions)

  init {
    every { firestore.collection("deliveryProgress").document("order") } returns document
    every { document.addSnapshotListener(MetadataChanges.INCLUDE, capture(listener)) } returns
        registration
  }

  private fun snapshot(
      value: Any? = "SHOPPING",
      exists: Boolean = true,
      cache: Boolean = false,
      pending: Boolean = false,
  ): DocumentSnapshot {
    val result = mockk<DocumentSnapshot>()
    every { result.get("state") } returns value
    every { result.exists() } returns exists
    every { result.metadata } returns
        mockk {
          every { isFromCache } returns cache
          every { hasPendingWrites() } returns pending
        }
    return result
  }

  @Test
  fun listenerPublishesAllConfirmedStagesAndRemovesRegistration() = runTest {
    val results = mutableListOf<OrderResult<DeliveryStage?>>()
    val job =
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
          repository().observe("order").toList(results)
        }
    DeliveryStage.entries.forEach { stage ->
      listener.captured.onEvent(snapshot(stage.name), null)
      assertEquals(RepositoryResult.Success(stage), results.last())
    }
    job.cancelAndJoin()
    verify(exactly = 1) { registration.remove() }
  }

  @Test
  fun cacheAndPendingWritesCannotReplaceConfirmedState() = runTest {
    val results = mutableListOf<OrderResult<DeliveryStage?>>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      repository().observe("order").toList(results)
    }
    listener.captured.onEvent(null, null)
    listener.captured.onEvent(snapshot(cache = true), null)
    listener.captured.onEvent(snapshot(pending = true), null)
    assertTrue(results.isEmpty())
    listener.captured.onEvent(snapshot("ARRIVED"), null)
    listener.captured.onEvent(snapshot("DELAYED", cache = true), null)
    assertEquals(listOf(RepositoryResult.Success(DeliveryStage.ARRIVED)), results)
  }

  @Test
  fun missingProgressIsEmptyButMalformedStoredStateIsAnError() = runTest {
    val results = mutableListOf<OrderResult<DeliveryStage?>>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      repository().observe("order").toList(results)
    }
    listener.captured.onEvent(snapshot(null, exists = false), null)
    assertEquals(RepositoryResult.Success<DeliveryStage?>(null), results.last())
    listOf(null, 7, "unsupported").forEach {
      listener.captured.onEvent(snapshot(it), null)
      assertEquals(RepositoryResult.Error(OrderError.InvalidData), results.last())
    }
  }

  @Test
  fun listenerErrorCanRecoverWithANewConfirmedSnapshot() = runTest {
    val results = mutableListOf<OrderResult<DeliveryStage?>>()
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      repository().observe("order").toList(results)
    }
    listener.captured.onEvent(
        null,
        FirebaseFirestoreException("denied", FirebaseFirestoreException.Code.PERMISSION_DENIED),
    )
    assertEquals(RepositoryResult.Error(OrderError.Unknown), results.last())
    listener.captured.onEvent(snapshot(), null)
    assertEquals(RepositoryResult.Success(DeliveryStage.SHOPPING), results.last())
  }

  @Test
  fun changedAccountClosesListenerWithoutLeakingSnapshot() = runTest {
    val results = mutableListOf<OrderResult<DeliveryStage?>>()
    val job =
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
          repository().observe("order").toList(results)
        }
    user = "other"
    listener.captured.onEvent(snapshot(), null)
    job.join()
    assertEquals(listOf(RepositoryResult.Error(OrderError.NotAuthenticated)), results)
    verify(exactly = 1) { registration.remove() }
  }

  @Test
  fun invalidReadsNeverRegisterWithFirestore() = runTest {
    val repo = repository()
    listOf("", "a/b").forEach {
      assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), repo.observe(it).first())
    }
    user = "other"
    assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), repo.observe("order").first())
    user = null
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repository().observe("order").first(),
    )
    verify { document wasNot Called }
  }

  @Test
  fun updatesUseTrustedCallableWithExactStagePayload() = runTest {
    val repo = repository()
    val callable = mockk<com.google.firebase.functions.HttpsCallableReference>()
    every { functions.getHttpsCallable("updateDeliveryProgress") } returns callable
    DeliveryStage.entries.forEach { stage ->
      val payload = mapOf("orderId" to "order", "state" to stage.name)
      every { callable.call(payload) } returns Tasks.forResult(mockk<HttpsCallableResult>())
      assertEquals(RepositoryResult.Success(Unit), repo.update("order", stage))
      verify(exactly = 1) { callable.call(payload) }
    }
  }

  @Test
  fun invalidWritesNeverCallBackend() = runTest {
    val repo = repository()
    assertEquals(
        RepositoryResult.Error(OrderError.InvalidData),
        repo.update("a/b", DeliveryStage.ARRIVED),
    )
    user = "other"
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repo.update("order", DeliveryStage.ARRIVED),
    )
    user = null
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repository().update("order", DeliveryStage.ARRIVED),
    )
    verify { functions wasNot Called }
  }

  @Test
  fun backendFailureIsNotAcknowledgedAsSuccess() = runTest {
    every { functions.getHttpsCallable("updateDeliveryProgress").call(any()) } returns
        Tasks.forException(IOException("offline"))
    assertEquals(
        RepositoryResult.Error(OrderError.Unknown),
        repository().update("order", DeliveryStage.ARRIVED),
    )
  }

  @Test
  fun cancelledWritePropagatesCancellation() = runTest {
    val pending = TaskCompletionSource<HttpsCallableResult>()
    every { functions.getHttpsCallable("updateDeliveryProgress").call(any()) } returns pending.task
    val request = async { repository().update("order", DeliveryStage.ARRIVED) }
    runCurrent()
    request.cancelAndJoin()
    assertTrue(request.isCancelled)
  }

  @Test
  fun lateAcknowledgementFromPreviousAccountIsRejected() = runTest {
    val pending = TaskCompletionSource<HttpsCallableResult>()
    every { functions.getHttpsCallable("updateDeliveryProgress").call(any()) } returns pending.task
    val request = async { repository().update("order", DeliveryStage.ARRIVED) }
    runCurrent()
    user = "other"
    pending.setResult(mockk())
    assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), request.await())
  }
}
