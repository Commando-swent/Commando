package com.commando.app.ui.notifications

// AI assistance: OpenAI Codex; replacement proposal opening (#656): Claude Code.
import androidx.lifecycle.viewModelScope
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.notifications.NotificationRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.*
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Exercises confirmed updates, independent pages and replies that cross load/session changes. */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationsViewModelTest {
  @get:Rule val main = MainDispatcherRule()
  private val identity = MutableStateFlow<String?>("alice")
  private val notice =
      OrderNotification(
          OrderNotificationEvent(
              "order %+#42",
              "alice",
              NotificationEventType.ORDER_ACCEPTED,
              Instant.EPOCH,
          )
      )
  private val repository = RecordingNotifications(listOf(notice))
  private val models = mutableListOf<NotificationsViewModel>()

  private fun model() =
      NotificationsViewModel(repository, { identity.value }, identity).also { models += it }

  @After fun closeModels() = models.forEach { it.viewModelScope.cancel() }

  private fun TestScope.loadedInbox(): NotificationsViewModel {
    val vm = model()
    vm.refreshInbox()
    runCurrent()
    return vm
  }

  private fun TestScope.inboxWithRefreshFailure(): NotificationsViewModel {
    val vm = loadedInbox()
    repository.loadInbox = { RepositoryResult.Error(OrderError.Unknown) }
    vm.refreshInbox()
    runCurrent()
    return vm
  }

  @Test
  fun successfulSavePreservesRefreshError() = runTest {
    refreshErrorSurvivesSave(RepositoryResult.Success(Unit))
  }

  @Test
  fun failedSavePreservesRefreshError() = runTest {
    refreshErrorSurvivesSave(RepositoryResult.Error(OrderError.NotFound))
  }

  private fun TestScope.refreshErrorSurvivesSave(result: OrderResult<Unit>) {
    val vm = inboxWithRefreshFailure()
    val previous = NotificationPageState.Content(listOf(notice), refreshError = OrderError.Unknown)
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    vm.markAsRead(notice.event.id)
    runCurrent()
    assertEquals(previous.copy(isSaving = true), vm.inbox.value)
    saved.complete(result)
    runCurrent()
    val expected =
        when (result) {
          is RepositoryResult.Success -> previous.copy(value = listOf(notice.copy(isRead = true)))
          is RepositoryResult.Error -> previous.copy(saveError = result.error)
        }
    assertEquals(expected, vm.inbox.value)
  }

  @Test
  fun refreshRetryKeepsErrorUntilSuccessfulServerResponse() = runTest {
    val vm = inboxWithRefreshFailure()
    val refreshed = CompletableDeferred<OrderResult<List<OrderNotification>>>()
    repository.loadInbox = { refreshed.await() }
    vm.retryReadUpdate()
    runCurrent()
    assertEquals(
        NotificationPageState.Content(
            listOf(notice),
            refreshError = OrderError.Unknown,
            isRefreshing = true,
        ),
        vm.inbox.value,
    )
    refreshed.complete(RepositoryResult.Error(OrderError.Unknown))
    runCurrent()
    assertEquals(OrderError.Unknown, (vm.inbox.value as NotificationPageState.Content).refreshError)
    repository.loadInbox = { RepositoryResult.Success(repository.entries) }
    vm.retryReadUpdate()
    runCurrent()
    assertEquals(NotificationPageState.Content(listOf(notice)), vm.inbox.value)
    assertTrue(repository.markedIds.isEmpty())
  }

  @Test
  fun unreadOpenNavigatesSynchronouslyBeforePersistenceCompletes() = runTest {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    val vm = loadedInbox()
    val opened = mutableListOf<String>()
    vm.openNotification(notice.event.id, opened::add)
    assertEquals(listOf(notice.event.orderId), opened)
    runCurrent()
    assertFalse(saved.isCompleted)
    saved.complete(RepositoryResult.Success(Unit))
    runCurrent()
    assertEquals(listOf(notice.event.orderId), opened)
  }

  @Test
  fun replacementProposalOpensItsOrderAndIsReadByItsItemId() = runTest {
    val event =
        notice.event.copy(
            type = NotificationEventType.REPLACEMENT_PROPOSED,
            itemKey = "a".repeat(64),
        )
    repository.entries = listOf(notice, OrderNotification(event))
    val vm = loadedInbox()
    val opened = mutableListOf<String>()
    vm.openNotification(event.id, opened::add)
    runCurrent()
    assertEquals(listOf(notice.event.orderId), opened)
    assertEquals(listOf(event.id), repository.markedIds)
  }

  @Test
  fun pendingOpenKeepsUnreadStateAndCountUntilConfirmed() = runTest {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    val vm = loadedInbox()
    vm.openNotification(notice.event.id) {}
    runCurrent()
    assertEquals(NotificationPageState.Content(listOf(notice), isSaving = true), vm.inbox.value)
    assertEquals(1, (vm.inbox.value as NotificationPageState.Content).value.count { !it.isRead })
    saved.complete(RepositoryResult.Success(Unit))
    runCurrent()
    assertEquals(NotificationPageState.Content(listOf(notice.copy(isRead = true))), vm.inbox.value)
    assertEquals(0, (vm.inbox.value as NotificationPageState.Content).value.count { !it.isRead })
  }

  @Test
  fun failedReadDoesNotPreventOrderOpening() = runTest {
    val vm = loadedInbox()
    repository.mark = { RepositoryResult.Error(OrderError.Unknown) }
    val opened = mutableListOf<String>()
    vm.openNotification(notice.event.id, opened::add)
    runCurrent()
    assertEquals(listOf(notice.event.orderId), opened)
    assertEquals(
        NotificationPageState.Content(listOf(notice), saveError = OrderError.Unknown),
        vm.inbox.value,
    )
  }

  @Test
  fun retryingFailedOpenOnlySavesWithoutNavigatingAgain() = runTest {
    val vm = loadedInbox()
    val opened = mutableListOf<String>()
    repository.mark = { RepositoryResult.Error(OrderError.Unknown) }
    vm.openNotification(notice.event.id, opened::add)
    runCurrent()
    vm.refreshInbox()
    runCurrent()
    assertEquals(OrderError.Unknown, (vm.inbox.value as NotificationPageState.Content).saveError)
    repository.mark = { RepositoryResult.Success(Unit) }
    vm.retryReadUpdate()
    runCurrent()
    assertEquals(listOf(notice.event.orderId), opened)
    assertEquals(listOf(notice.event.id, notice.event.id), repository.markedIds)
    assertEquals(NotificationPageState.Content(listOf(notice.copy(isRead = true))), vm.inbox.value)
  }

  @Test
  fun confirmedAffectedReadClearsObsoleteRecoveryWithoutWritingOrNavigating() = runTest {
    val vm = loadedInbox()
    val opened = mutableListOf<String>()
    repository.mark = { RepositoryResult.Error(OrderError.Unknown) }
    vm.openNotification(notice.event.id, opened::add)
    runCurrent()
    assertEquals(OrderError.Unknown, (vm.inbox.value as NotificationPageState.Content).saveError)
    repository.entries = listOf(notice.copy(isRead = true))
    vm.refreshInbox()
    runCurrent()
    assertEquals(NotificationPageState.Content(repository.entries), vm.inbox.value)
    vm.retryReadUpdate()
    runCurrent()
    assertEquals(listOf(notice.event.id), repository.markedIds)
    assertEquals(listOf(notice.event.orderId), opened)
  }

  @Test
  fun refreshWithoutAffectedReadKeepsRecoveryForTheOriginalId() = runTest {
    val otherRead = notice.copy(event = notice.event.copy(orderId = "other"), isRead = true)
    for (fresh in listOf(emptyList(), listOf(notice, otherRead))) {
      repository.entries = listOf(notice)
      repository.markedIds.clear()
      val vm = loadedInbox()
      repository.mark = { RepositoryResult.Error(OrderError.Unknown) }
      vm.markAsRead(notice.event.id)
      runCurrent()
      repository.entries = fresh
      vm.refreshInbox()
      runCurrent()
      assertEquals(
          NotificationPageState.Content(fresh, saveError = OrderError.Unknown),
          vm.inbox.value,
      )
      vm.retryReadUpdate()
      runCurrent()
      assertEquals(listOf(notice.event.id, notice.event.id), repository.markedIds)
    }
  }

  @Test
  fun savingOneUnreadEntryRejectsAnotherUnreadOpen() = runTest {
    val other = notice.copy(event = notice.event.copy(orderId = "other"))
    repository.entries = listOf(notice, other)
    val vm = loadedInbox()
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    vm.markAsRead(notice.event.id)
    runCurrent()
    val opened = mutableListOf<String>()
    vm.openNotification(other.event.id, opened::add)
    assertTrue(opened.isEmpty())
    saved.complete(RepositoryResult.Success(Unit))
    runCurrent()
    assertEquals(listOf(notice.event.id), repository.markedIds)
  }

  @Test
  fun cancelledPreWriteRefreshCannotRevertConfirmedRead() = runTest {
    val vm = loadedInbox()
    val stale = CompletableDeferred<OrderResult<List<OrderNotification>>>()
    repository.loadInbox = { withContext(NonCancellable) { stale.await() } }
    vm.refreshInbox()
    runCurrent()
    repository.loadInbox = { RepositoryResult.Success(repository.entries) }
    vm.markAsRead(notice.event.id)
    runCurrent()
    val confirmed = NotificationPageState.Content(listOf(notice.copy(isRead = true)))
    assertEquals(confirmed, vm.inbox.value)
    stale.complete(RepositoryResult.Success(listOf(notice)))
    runCurrent()
    assertEquals(confirmed, vm.inbox.value)
  }

  @Test
  fun alreadyReadEntryRemainsOpenableDuringAnotherSave() = runTest {
    val read = notice.copy(event = notice.event.copy(orderId = "read"), isRead = true)
    repository.entries = listOf(notice, read)
    val vm = loadedInbox()
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    vm.markAsRead(notice.event.id)
    runCurrent()
    val opened = mutableListOf<String>()
    vm.openNotification(read.event.id, opened::add)
    assertEquals(listOf(read.event.orderId), opened)
    saved.complete(RepositoryResult.Success(Unit))
    runCurrent()
    assertEquals(listOf(notice.event.id), repository.markedIds)
  }

  @Test
  fun accountSwitchDiscardsALateInboxRefresh() = runTest {
    val delayed = CompletableDeferred<OrderResult<List<OrderNotification>>>()
    repository.loadInbox = { withContext(NonCancellable) { delayed.await() } }
    val vm = model()
    vm.refreshInbox()
    runCurrent()
    identity.value = "bob"
    runCurrent()
    delayed.complete(RepositoryResult.Success(listOf(notice)))
    advanceUntilIdle()
    assertEquals(NotificationPageState.SessionEnded, vm.inbox.value)
  }

  @Test
  fun refreshAdoptsConfirmedReadsFromAnotherClient() = runTest {
    val vm = loadedInbox()
    repository.entries = listOf(notice.copy(isRead = true))
    vm.refreshInbox()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(repository.entries), vm.inbox.value)
    assertTrue(repository.markedIds.isEmpty())
  }

  @Test
  fun confirmedServerSnapshotReplacesEarlierLocalReadState() = runTest {
    val vm = loadedInbox()
    vm.markAsRead(notice.event.id)
    runCurrent()
    repository.entries = listOf(notice)
    vm.refreshInbox()
    runCurrent()
    assertEquals(NotificationPageState.Content(listOf(notice)), vm.inbox.value)
  }

  @Test
  fun retryPreferencesKeepsTheFailedSnapshotAndCannotCrossAccounts() = runTest {
    val settings = NotificationPreferences(false, false)
    repository.savePreferences = { RepositoryResult.Error(OrderError.Unknown) }
    val vm = model()
    vm.refreshPreferences()
    advanceUntilIdle()
    vm.updatePreferences(settings)
    advanceUntilIdle()
    repository.savePreferences = { RepositoryResult.Success(Unit) }
    vm.retryPreferenceUpdate()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(settings), vm.preferences.value)
    vm.updatePreferences(NotificationPreferences())
    advanceUntilIdle()
    identity.value = "bob"
    vm.retryPreferenceUpdate()
    advanceUntilIdle()
    assertEquals(NotificationPageState.SessionEnded, vm.preferences.value)
  }

  @Test
  fun inboxPreservesRepositoryOrderAndDoesNotLoadPreferences() = runTest {
    val read = notice.copy(event = notice.event.copy(orderId = "older"), isRead = true)
    repository.entries = listOf(notice, read)
    val vm = model()
    assertEquals(NotificationPageState.Loading, vm.inbox.value)
    vm.refreshInbox()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(listOf(notice, read)), vm.inbox.value)
    assertEquals(0, repository.preferenceReads)
  }

  @Test
  fun emptyInboxIsAConfirmedEmptyList() = runTest {
    repository.entries = emptyList()
    val vm = model()
    vm.refreshInbox()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(emptyList<OrderNotification>()), vm.inbox.value)
  }

  @Test
  fun inboxFailureCanRetryWithoutBlockingPreferences() = runTest {
    repository.loadInbox = { RepositoryResult.Error(OrderError.Unknown) }
    val vm = model()
    vm.refreshInbox()
    vm.refreshPreferences()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Error(OrderError.Unknown), vm.inbox.value)
    assertEquals(NotificationPageState.Content(NotificationPreferences()), vm.preferences.value)
    repository.loadInbox = { RepositoryResult.Success(repository.entries) }
    vm.refreshInbox()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(listOf(notice)), vm.inbox.value)
  }

  @Test
  fun supersededLoadCannotReplaceTheLatestResponse() = runTest {
    val delayed = CompletableDeferred<OrderResult<List<OrderNotification>>>()
    repository.loadInbox = { withContext(NonCancellable) { delayed.await() } }
    val vm = model()
    vm.refreshInbox()
    runCurrent()
    repository.loadInbox = { RepositoryResult.Success(emptyList()) }
    vm.refreshInbox()
    runCurrent()
    delayed.complete(RepositoryResult.Success(listOf(notice)))
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(emptyList<OrderNotification>()), vm.inbox.value)
  }

  @Test
  fun reloadDuringReadSaveWaitsAndKeepsTheConfirmedReadState() = runTest {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    val vm = model()
    vm.refreshInbox()
    advanceUntilIdle()
    vm.markAsRead(notice.event.id)
    runCurrent()
    vm.refreshInbox()
    vm.refreshInbox()
    vm.markAsRead(notice.event.id)
    assertEquals(NotificationPageState.Content(listOf(notice), isSaving = true), vm.inbox.value)
    assertEquals(1, repository.inboxReads)
    saved.complete(RepositoryResult.Success(Unit))
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(listOf(notice.copy(isRead = true))), vm.inbox.value)
    assertEquals(listOf(notice.event.id), repository.markedIds)
    assertEquals(2, repository.inboxReads)
  }

  @Test
  fun failedReadSaveKeepsUnreadStateAndAllowsRetry() = runTest {
    val vm = model()
    vm.refreshInbox()
    advanceUntilIdle()
    repository.mark = { RepositoryResult.Error(OrderError.Unknown) }
    vm.markAsRead(notice.event.id)
    vm.refreshInbox()
    advanceUntilIdle()
    vm.refreshInbox()
    advanceUntilIdle()
    assertEquals(
        NotificationPageState.Content(listOf(notice), saveError = OrderError.Unknown),
        vm.inbox.value,
    )
    repository.mark = { RepositoryResult.Success(Unit) }
    vm.markAsRead(notice.event.id)
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(listOf(notice.copy(isRead = true))), vm.inbox.value)
    vm.markAsRead(notice.event.id)
    vm.markAsRead("unknown")
    assertEquals(2, repository.markedIds.size)
  }

  @Test
  fun queuedRefreshesCoalesceAfterFailedSaveAndPreserveRetry() = runTest {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    val vm = model()
    vm.refreshInbox()
    advanceUntilIdle()
    vm.markAsRead(notice.event.id)
    runCurrent()
    vm.refreshInbox()
    vm.refreshInbox()
    saved.complete(RepositoryResult.Error(OrderError.Unknown))
    advanceUntilIdle()
    assertEquals(2, repository.inboxReads)
    assertEquals(OrderError.Unknown, (vm.inbox.value as NotificationPageState.Content).saveError)
    repository.mark = { RepositoryResult.Success(Unit) }
    vm.retryReadUpdate()
    advanceUntilIdle()
    assertEquals(2, repository.inboxReads)
    assertEquals(NotificationPageState.Content(listOf(notice.copy(isRead = true))), vm.inbox.value)
    assertEquals(listOf(notice.event.id, notice.event.id), repository.markedIds)
  }

  @Test
  fun interruptedRefreshResumesAfterFailedSaveWithoutWaitingForRetry() = runTest {
    val vm = loadedInbox()
    val interrupted = CompletableDeferred<OrderResult<List<OrderNotification>>>()
    repository.loadInbox = { interrupted.await() }
    vm.refreshInbox()
    runCurrent()
    repository.loadInbox = { RepositoryResult.Success(repository.entries) }
    repository.mark = { RepositoryResult.Error(OrderError.Unknown) }
    vm.markAsRead(notice.event.id)
    runCurrent()
    assertEquals(3, repository.inboxReads)
    assertEquals(
        NotificationPageState.Content(listOf(notice), saveError = OrderError.Unknown),
        vm.inbox.value,
    )
    repository.mark = { RepositoryResult.Success(Unit) }
    vm.retryReadUpdate()
    runCurrent()
    assertEquals(NotificationPageState.Content(listOf(notice.copy(isRead = true))), vm.inbox.value)
    assertEquals(listOf(notice.event.id, notice.event.id), repository.markedIds)
  }

  @Test
  fun failedResumedRefreshDoesNotLoopOrAutomaticallyRetryWrite() = runTest {
    val vm = loadedInbox()
    repository.mark = { RepositoryResult.Error(OrderError.NotFound) }
    repository.loadInbox = { RepositoryResult.Error(OrderError.Unknown) }
    vm.markAsRead(notice.event.id)
    vm.refreshInbox()
    vm.refreshInbox()
    advanceUntilIdle()
    assertEquals(
        NotificationPageState.Content(
            listOf(notice),
            saveError = OrderError.NotFound,
            refreshError = OrderError.Unknown,
        ),
        vm.inbox.value,
    )
    assertEquals(2, repository.inboxReads)
    assertEquals(listOf(notice.event.id), repository.markedIds)
    repository.mark = { RepositoryResult.Success(Unit) }
    vm.retryReadUpdate()
    advanceUntilIdle()
    assertEquals(2, repository.inboxReads)
    assertEquals(listOf(notice.event.id, notice.event.id), repository.markedIds)
    assertEquals(OrderError.Unknown, (vm.inbox.value as NotificationPageState.Content).refreshError)
  }

  @Test
  fun savingOneInboxEntryRejectsAnotherWriteButDoesNotBlockPreferences() = runTest {
    val other = notice.copy(event = notice.event.copy(orderId = "other"))
    repository.entries = listOf(notice, other)
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    val vm = model()
    vm.refreshInbox()
    advanceUntilIdle()
    vm.markAsRead(notice.event.id)
    runCurrent()
    vm.markAsRead(other.event.id)
    vm.refreshPreferences()
    runCurrent()
    assertEquals(NotificationPageState.Content(NotificationPreferences()), vm.preferences.value)
    saved.complete(RepositoryResult.Success(Unit))
    advanceUntilIdle()
    assertEquals(listOf(notice.event.id), repository.markedIds)
    assertEquals(
        NotificationPageState.Content(listOf(notice.copy(isRead = true), other)),
        vm.inbox.value,
    )
  }

  @Test
  fun preferenceSaveSurvivesConcurrentRefreshAndReopening() = runTest {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.savePreferences = { saved.await() }
    val vm = model()
    vm.refreshPreferences()
    advanceUntilIdle()
    val changed = NotificationPreferences(newOrders = false)
    vm.updatePreferences(changed)
    runCurrent()
    vm.refreshPreferences()
    vm.updatePreferences(NotificationPreferences(orderDecisions = false))
    assertEquals(
        NotificationPageState.Content(NotificationPreferences(), isSaving = true),
        vm.preferences.value,
    )
    saved.complete(RepositoryResult.Success(Unit))
    advanceUntilIdle()
    assertEquals(listOf(changed), repository.savedSettings)
    val reopened = model()
    reopened.refreshPreferences()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(changed), reopened.preferences.value)
    reopened.updatePreferences(changed)
    assertEquals(1, repository.savedSettings.size)
    assertEquals(0, repository.inboxReads)
  }

  @Test
  fun preferenceFailuresKeepConfirmedValuesAndRetry() = runTest {
    repository.loadPreferences = { RepositoryResult.Error(OrderError.Unknown) }
    val vm = model()
    vm.refreshPreferences()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Error(OrderError.Unknown), vm.preferences.value)
    repository.loadPreferences = { RepositoryResult.Success(repository.settings) }
    vm.refreshPreferences()
    advanceUntilIdle()
    val changed = NotificationPreferences(orderDecisions = false)
    repository.savePreferences = { RepositoryResult.Error(OrderError.Unknown) }
    vm.updatePreferences(changed)
    advanceUntilIdle()
    assertEquals(
        NotificationPageState.Content(NotificationPreferences(), saveError = OrderError.Unknown),
        vm.preferences.value,
    )
    assertEquals(2, repository.preferenceReads)
    repository.savePreferences = { RepositoryResult.Success(Unit) }
    vm.updatePreferences(changed)
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(changed), vm.preferences.value)
    assertEquals(3, repository.preferenceReads)
  }

  @Test
  fun signOutClearsBothPagesEvenWhenTheOriginalAccountReturns() = runTest {
    val opened = mutableListOf<String>()
    val delayed = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { withContext(NonCancellable) { delayed.await() } }
    val vm = model()
    vm.refreshInbox()
    vm.refreshPreferences()
    advanceUntilIdle()
    vm.openNotification(notice.event.id, opened::add)
    runCurrent()
    assertEquals(listOf(notice.event.orderId), opened)
    identity.value = null
    runCurrent()
    identity.value = "alice"
    runCurrent()
    delayed.complete(RepositoryResult.Success(Unit))
    advanceUntilIdle()
    vm.refreshInbox()
    vm.refreshPreferences()
    assertEquals(NotificationPageState.SessionEnded, vm.inbox.value)
    assertEquals(NotificationPageState.SessionEnded, vm.preferences.value)
    assertEquals(listOf(notice.event.orderId), opened)
  }

  @Test
  fun accountSnapshotChangeBeforeTapPreventsAnyWrite() = runTest {
    val vm = model()
    vm.refreshInbox()
    advanceUntilIdle()
    identity.value = "bob"
    vm.openNotification(notice.event.id) { fail("An ended account must not open an order") }
    vm.markAsRead(notice.event.id)
    assertTrue(repository.markedIds.isEmpty())
    assertEquals(NotificationPageState.SessionEnded, vm.inbox.value)
    assertEquals(NotificationPageState.SessionEnded, vm.preferences.value)
  }

  @Test
  fun unchangedPreferenceTapStillClearsAnEndedAccount() = runTest {
    val vm = model()
    vm.refreshPreferences()
    advanceUntilIdle()
    identity.value = "bob"
    vm.updatePreferences(repository.settings)
    assertTrue(repository.savedSettings.isEmpty())
    assertEquals(NotificationPageState.SessionEnded, vm.inbox.value)
    assertEquals(NotificationPageState.SessionEnded, vm.preferences.value)
  }

  @Test
  fun foreignRowsAndUnexpectedExceptionsFailClosed() = runTest {
    repository.entries = listOf(notice.copy(event = notice.event.copy(recipientId = "bob")))
    val vm = model()
    vm.refreshInbox()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Error(OrderError.PermissionDenied), vm.inbox.value)
    repository.loadInbox = { throw IllegalStateException("fixture failure") }
    vm.refreshInbox()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Error(OrderError.Unknown), vm.inbox.value)
  }

  @Test
  fun savingOneToggleReloadsTheOtherDevicesChange() = runTest {
    val vm = model()
    vm.refreshPreferences()
    advanceUntilIdle()
    repository.settings = NotificationPreferences(orderDecisions = false)
    vm.updatePreferences(NotificationPreferences(newOrders = false))
    advanceUntilIdle()
    val bothDisabled = NotificationPreferences(false, false)
    assertEquals(listOf(bothDisabled), repository.savedSettings)
    assertEquals(NotificationPageState.Content(bothDisabled), vm.preferences.value)
  }

  @Test
  fun reloadAfterImmediateSaveCannotOverwriteANewerRefresh() = runTest {
    Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
    val vm = model()
    vm.refreshPreferences()
    val stale = CompletableDeferred<OrderResult<NotificationPreferences>>()
    repository.loadPreferences = { stale.await() }
    vm.updatePreferences(NotificationPreferences(newOrders = false))
    val latest = NotificationPreferences(false, false)
    repository.loadPreferences = { RepositoryResult.Success(latest) }
    vm.refreshPreferences()
    stale.complete(RepositoryResult.Success(NotificationPreferences(newOrders = false)))
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(latest), vm.preferences.value)
  }

  @Test
  fun failedReloadAfterSaveKeepsConfirmedSettingsAndRetryOnlyReads() = runTest {
    val vm = model()
    vm.refreshPreferences()
    advanceUntilIdle()
    val reload = CompletableDeferred<OrderResult<NotificationPreferences>>()
    repository.loadPreferences = { reload.await() }
    val changed = NotificationPreferences(newOrders = false)
    vm.updatePreferences(changed)
    runCurrent()
    // The confirmed switches stay on screen while the background reload is pending.
    assertEquals(NotificationPageState.Content(changed, isRefreshing = true), vm.preferences.value)
    reload.complete(RepositoryResult.Error(OrderError.Unknown))
    advanceUntilIdle()
    assertEquals(
        NotificationPageState.Content(changed, refreshError = OrderError.Unknown),
        vm.preferences.value,
    )
    val latest = NotificationPreferences(false, false)
    repository.loadPreferences = { RepositoryResult.Success(latest) }
    vm.retryPreferenceUpdate()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(latest), vm.preferences.value)
    assertEquals(listOf(changed), repository.savedSettings)
  }

  @Test
  fun aNewPreferenceSaveRejectsTheOlderBackgroundReload() = runTest {
    val vm = model()
    vm.refreshPreferences()
    advanceUntilIdle()
    val stale = CompletableDeferred<OrderResult<NotificationPreferences>>()
    repository.loadPreferences = { withContext(NonCancellable) { stale.await() } }
    val first = NotificationPreferences(newOrders = false)
    vm.updatePreferences(first)
    runCurrent()
    repository.loadPreferences = { RepositoryResult.Success(repository.settings) }
    val latest = NotificationPreferences(false, false)
    vm.updatePreferences(latest)
    runCurrent()
    stale.complete(RepositoryResult.Success(first))
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(latest), vm.preferences.value)
    assertEquals(listOf(first, latest), repository.savedSettings)
  }

  @Test
  fun tapsBeforeLoadingAndOnUnknownOrReadEntriesNeverWrite() = runTest {
    val vm = model()
    vm.openNotification(notice.event.id) { fail("An unloaded inbox must not open an order") }
    vm.markAsRead(notice.event.id)
    vm.updatePreferences(NotificationPreferences(false, false))
    vm.retryReadUpdate()
    vm.retryPreferenceUpdate()
    advanceUntilIdle()
    assertTrue(repository.markedIds.isEmpty())
    assertTrue(repository.savedSettings.isEmpty())
    repository.entries = listOf(notice.copy(isRead = true))
    vm.refreshInbox()
    vm.refreshPreferences()
    advanceUntilIdle()
    vm.markAsRead("missing")
    vm.openNotification("missing") { fail("An unknown notification must not open an order") }
    vm.markAsRead(notice.event.id)
    vm.updatePreferences(repository.settings)
    vm.retryReadUpdate()
    vm.retryPreferenceUpdate()
    advanceUntilIdle()
    assertTrue(repository.markedIds.isEmpty())
    assertTrue(repository.savedSettings.isEmpty())
    assertEquals(NotificationPageState.Content(repository.entries), vm.inbox.value)
  }

  @Test
  fun missingSessionDoesNotLoadAnyProtectedData() = runTest {
    identity.value = null
    val vm = model()
    vm.refreshInbox()
    vm.refreshPreferences()
    advanceUntilIdle()
    assertEquals(NotificationPageState.SessionEnded, vm.inbox.value)
    assertEquals(NotificationPageState.SessionEnded, vm.preferences.value)
    assertEquals(0, repository.inboxReads + repository.preferenceReads)
  }
}

/** Records interface calls and injects suspended responses; it does not emulate Firebase rules. */
internal class RecordingNotifications(var entries: List<OrderNotification>) :
    NotificationRepository {
  var settings = NotificationPreferences()
  var inboxReads = 0
  var preferenceReads = 0
  val markedIds = mutableListOf<String>()
  val savedSettings = mutableListOf<NotificationPreferences>()
  var loadInbox: suspend () -> OrderResult<List<OrderNotification>> = {
    RepositoryResult.Success(entries)
  }
  var loadPreferences: suspend () -> OrderResult<NotificationPreferences> = {
    RepositoryResult.Success(settings)
  }
  var mark: suspend (String) -> OrderResult<Unit> = { RepositoryResult.Success(Unit) }
  var savePreferences: suspend (NotificationPreferences) -> OrderResult<Unit> = {
    RepositoryResult.Success(Unit)
  }

  override suspend fun getNotifications(): OrderResult<List<OrderNotification>> {
    inboxReads++
    return loadInbox()
  }

  override suspend fun getPreferences() = loadPreferences().also { preferenceReads++ }

  override suspend fun markAsRead(notificationId: String) =
      mark(notificationId).also {
        markedIds += notificationId
        if (it is RepositoryResult.Success)
            entries = entries.map { entry ->
              if (entry.event.id == notificationId) entry.copy(isRead = true) else entry
            }
      }

  override suspend fun updatePreferences(
      newOrders: Boolean?,
      orderDecisions: Boolean?,
  ): OrderResult<Unit> {
    val preferences =
        settings.copy(
            newOrders = newOrders ?: settings.newOrders,
            orderDecisions = orderDecisions ?: settings.orderDecisions,
        )
    return savePreferences(preferences).also {
      savedSettings += preferences
      if (it is RepositoryResult.Success) settings = preferences
    }
  }
}
