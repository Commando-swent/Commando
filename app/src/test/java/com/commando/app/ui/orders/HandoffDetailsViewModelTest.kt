package com.commando.app.ui.orders

// AI assistance: Claude Code (#557).
import com.commando.app.MainDispatcherRule
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.HandoffDetailsRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.MAX_HANDOFF_INSTRUCTIONS_LENGTH
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HandoffDetailsViewModelTest {
  @get:Rule val main = MainDispatcherRule()
  private var user: String? = "requester"
  private val sessions = MutableSharedFlow<String?>()
  private val online = MutableStateFlow(true)
  private val cache = SessionCache { user }
  private val key = SessionCache.key<String>("${HANDOFF_DETAILS_CACHE_PREFIX}order")
  private var reads = 0
  private val saved = mutableListOf<String>()
  private var read: suspend () -> OrderResult<String> = { RepositoryResult.Success("By the café") }
  private var write: suspend () -> OrderResult<Unit> = { RepositoryResult.Success(Unit) }
  private val repository =
      object : HandoffDetailsRepository {
        override suspend fun get(orderId: String): OrderResult<String> {
          reads++
          return read()
        }

        override suspend fun save(orderId: String, instructions: String): OrderResult<Unit> {
          saved += instructions
          return write()
        }
      }

  private fun model() =
      HandoffDetailsViewModel("order", repository, { user }, sessions, online, cache)

  /** A model that has read [text] from the server and is editing it. */
  private suspend fun kotlinx.coroutines.test.TestScope.editing(text: String = "By the café") =
      model().also {
        read = { RepositoryResult.Success(text) }
        it.start()
        advanceUntilIdle()
        it.edit()
      }

  @Test
  fun nothingIsReadBeforeStart() = runTest {
    model()
    advanceUntilIdle()
    assertEquals(0, reads)
  }

  @Test
  fun startShowsAndCachesTheConfirmedInstructions() = runTest {
    val vm = model()
    vm.start()
    vm.start()
    advanceUntilIdle()
    assertEquals(1, reads)
    assertEquals("By the café", vm.state.value.instructions)
    assertNull(vm.state.value.cachedAt)
    assertEquals("By the café", cache.get(key)?.value)
  }

  @Test
  fun offlineShowsTheLastConfirmedCopyReadOnlyAndReconnectReadsAgain() = runTest {
    val vm = model()
    vm.start()
    advanceUntilIdle()
    read = { RepositoryResult.Error(OrderError.Unknown) }
    online.value = false
    advanceUntilIdle()
    assertEquals("By the café", vm.state.value.instructions)
    assertNotNull(vm.state.value.cachedAt)
    vm.edit()
    assertNull(vm.state.value.draft)
    read = { RepositoryResult.Success("North entrance") }
    online.value = true
    advanceUntilIdle()
    assertEquals("North entrance", vm.state.value.instructions)
    assertNull(vm.state.value.cachedAt)
  }

  @Test
  fun deniedReadDropsTheCachedCopy() = runTest {
    cache.put(key, "By the café")
    read = { RepositoryResult.Error(OrderError.PermissionDenied) }
    val vm = model()
    vm.start()
    advanceUntilIdle()
    assertNull(vm.state.value.instructions)
    assertTrue(vm.state.value.failed)
    assertNull(cache.get(key))
  }

  @Test
  fun failureWithoutCopyCanBeRetried() = runTest {
    read = { RepositoryResult.Error(OrderError.Unknown) }
    val vm = model()
    vm.start()
    advanceUntilIdle()
    assertTrue(vm.state.value.failed)
    read = { RepositoryResult.Success("") }
    vm.retry()
    advanceUntilIdle()
    assertEquals("", vm.state.value.instructions)
    assertFalse(vm.state.value.failed)
  }

  @Test
  fun requesterSavesTheTrimmedDraftAndReadsAgain() = runTest {
    val vm = editing()
    assertEquals("By the café", vm.state.value.draft)
    vm.updateDraft("  North entrance  ")
    read = { RepositoryResult.Success("North entrance") }
    vm.save()
    vm.save()
    advanceUntilIdle()
    assertEquals(listOf("  North entrance  "), saved)
    assertEquals("North entrance", vm.state.value.instructions)
    assertNull(vm.state.value.draft)
    assertEquals("North entrance", cache.get(key)?.value)
    assertEquals(2, reads)
  }

  @Test
  fun draftIsCappedAtTheLimit() = runTest {
    val vm = editing()
    vm.updateDraft("x".repeat(MAX_HANDOFF_INSTRUCTIONS_LENGTH + 5))
    assertEquals(MAX_HANDOFF_INSTRUCTIONS_LENGTH, vm.state.value.draft?.length)
  }

  @Test
  fun failedSaveKeepsTheDraftUntilCancelled() = runTest {
    val vm = editing()
    vm.updateDraft("North entrance")
    write = { RepositoryResult.Error(OrderError.Unknown) }
    // The failed save may still have committed: it reads again and keeps the draft.
    read = { RepositoryResult.Success("North entrance") }
    vm.save()
    advanceUntilIdle()
    assertTrue(vm.state.value.saveFailed)
    assertEquals("North entrance", vm.state.value.draft)
    assertEquals("North entrance", vm.state.value.instructions)
    assertEquals(2, reads)
    vm.cancelEdit()
    assertNull(vm.state.value.draft)
    assertFalse(vm.state.value.saveFailed)
  }

  @Test
  fun offlineSaveIsNotAttempted() = runTest {
    val vm = editing()
    online.value = false
    vm.save()
    advanceUntilIdle()
    assertTrue(saved.isEmpty())
  }

  @Test
  fun lateReadAfterAccountChangeIsDropped() = runTest {
    val pending = CompletableDeferred<OrderResult<String>>()
    read = { pending.await() }
    val vm = model()
    vm.start()
    advanceUntilIdle()
    user = "other"
    sessions.emit("other")
    pending.complete(RepositoryResult.Success("By the café"))
    advanceUntilIdle()
    assertEquals(HandoffDetailsState(), vm.state.value)
    assertTrue(cache.isEmpty())
  }

  @Test
  fun lateSaveAfterAccountChangeIsDropped() = runTest {
    val vm = editing()
    val pending = CompletableDeferred<OrderResult<Unit>>()
    write = { pending.await() }
    vm.save()
    advanceUntilIdle()
    user = "other"
    sessions.emit("other")
    pending.complete(RepositoryResult.Success(Unit))
    advanceUntilIdle()
    assertEquals(HandoffDetailsState(), vm.state.value)
    vm.edit()
    vm.start()
    assertNull(vm.state.value.draft)
  }

  @Test
  fun cachedCopyShownOnlineAfterAFailedReadIsNotEditable() = runTest {
    cache.put(key, "By the café")
    read = { RepositoryResult.Error(OrderError.Unknown) }
    val vm = model()
    vm.start()
    advanceUntilIdle()
    assertNotNull(vm.state.value.cachedAt)
    vm.edit()
    assertNull(vm.state.value.draft)
  }

  @Test
  fun confirmedTextIsNotEditableOnceOffline() = runTest {
    val vm = model()
    vm.start()
    advanceUntilIdle()
    read = { CompletableDeferred<OrderResult<String>>().await() }
    online.value = false
    advanceUntilIdle()
    assertNull(vm.state.value.cachedAt)
    vm.edit()
    assertNull(vm.state.value.draft)
  }

  @Test
  fun savedTextIsShownTrimmedBeforeTheNextRead() = runTest {
    val vm = editing()
    read = { CompletableDeferred<OrderResult<String>>().await() }
    vm.updateDraft("  North entrance  ")
    vm.save()
    advanceUntilIdle()
    assertEquals("North entrance", vm.state.value.instructions)
    assertEquals("North entrance", cache.get(key)?.value)
  }

  @Test
  fun deniedReadWhileEditingDropsTheDraft() = runTest {
    val vm = editing()
    read = { RepositoryResult.Error(OrderError.PermissionDenied) }
    vm.retry()
    advanceUntilIdle()
    assertNull(vm.state.value.draft)
  }

  @Test
  fun returningToTheSameAccountDoesNotReviveAnEndedModel() = runTest {
    val pending = CompletableDeferred<OrderResult<String>>()
    read = { pending.await() }
    val vm = model()
    vm.start()
    advanceUntilIdle()
    user = "other"
    sessions.emit("other")
    user = "requester"
    sessions.emit("requester")
    pending.complete(RepositoryResult.Success("By the café"))
    advanceUntilIdle()
    assertEquals(HandoffDetailsState(), vm.state.value)
  }

  @Test
  fun signedOutModelNeverReads() = runTest {
    user = null
    model().start()
    advanceUntilIdle()
    assertEquals(0, reads)
  }

  @Test
  fun reconnectAfterAccountChangeDoesNotRead() = runTest {
    val vm = model()
    vm.start()
    advanceUntilIdle()
    user = "other"
    sessions.emit("other")
    online.value = false
    advanceUntilIdle()
    assertEquals(1, reads)
  }

  @Test
  fun worksWithoutASessionCache() = runTest {
    val vm = HandoffDetailsViewModel("order", repository, { user }, sessions, online)
    vm.start()
    advanceUntilIdle()
    assertEquals("By the café", vm.state.value.instructions)
    vm.edit()
    vm.updateDraft("North entrance")
    vm.save()
    advanceUntilIdle()
    assertEquals(listOf("North entrance"), saved)
    read = { RepositoryResult.Error(OrderError.Unknown) }
    vm.retry()
    advanceUntilIdle()
    assertTrue(vm.state.value.failed)
    read = { RepositoryResult.Error(OrderError.PermissionDenied) }
    vm.retry()
    advanceUntilIdle()
    assertNull(vm.state.value.instructions)
  }

  @Test
  fun draftActionsAreIgnoredWithoutADraftOrWhileSaving() = runTest {
    val vm = model()
    vm.start()
    advanceUntilIdle()
    vm.updateDraft("ignored")
    vm.save()
    assertNull(vm.state.value.draft)
    assertTrue(saved.isEmpty())
    vm.edit()
    val pending = CompletableDeferred<OrderResult<Unit>>()
    write = { pending.await() }
    vm.save()
    advanceUntilIdle()
    vm.updateDraft("changed")
    vm.cancelEdit()
    assertTrue(vm.state.value.saving)
    assertEquals("By the café", vm.state.value.draft)
    pending.complete(RepositoryResult.Success(Unit))
    advanceUntilIdle()
    assertFalse(vm.state.value.saving)
  }

  @Test
  fun retryAndSaveDoNothingOnceTheAccountChanged() = runTest {
    val vm = editing()
    user = "other"
    vm.retry()
    vm.save()
    advanceUntilIdle()
    assertEquals(1, reads)
    assertTrue(saved.isEmpty())
  }

  @Test
  fun onlyResumesAfterTheFirstReadAgain() = runTest {
    val vm = model()
    vm.resume()
    vm.start()
    advanceUntilIdle()
    assertEquals(1, reads)
    vm.resume()
    advanceUntilIdle()
    assertEquals(2, reads)
  }
}
