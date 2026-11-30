package com.commando.app.ui.notifications

// AI assistance: OpenAI Codex.
import androidx.lifecycle.viewModelScope
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.*
import com.commando.app.data.repository.NotificationRepository
import com.commando.app.data.repository.OrderError
import com.commando.app.data.repository.OrderResult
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

  @Test
  fun interruptedRefreshResumesAfterFailedOpenRetryWithoutNavigation() = runTest {
    val opened = mutableListOf<String>()
    repository.mark = { OrderResult.Error(OrderError.Unknown) }
    val vm = model()
    vm.refreshInbox()
    advanceUntilIdle()
    val stale = CompletableDeferred<OrderResult<List<OrderNotification>>>()
    repository.loadInbox = { withContext(NonCancellable) { stale.await() } }
    vm.refreshInbox()
    runCurrent()
    repository.loadInbox = { OrderResult.Success(listOf(notice)) }
    vm.openNotification(notice.event.id, opened::add)
    advanceUntilIdle()
    assertFalse((vm.inbox.value as NotificationPageState.Content).value.single().isRead)
    assertTrue(opened.isEmpty())
    assertEquals(OrderError.Unknown, (vm.inbox.value as NotificationPageState.Content).saveError)
    repository.mark = { OrderResult.Success(Unit) }
    vm.retryReadUpdate()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(listOf(notice.copy(isRead = true))), vm.inbox.value)
    assertEquals(listOf(notice.event.id, notice.event.id), repository.markedIds)
    assertTrue(opened.isEmpty())
    assertEquals(2, repository.inboxReads)
    stale.complete(OrderResult.Success(listOf(notice)))
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(listOf(notice.copy(isRead = true))), vm.inbox.value)
  }

  @Test
  fun refreshErrorSurvivesSaveRecoveryAndClearsOnlyAfterSuccessfulRefresh() = runTest {
    val vm = model()
    vm.refreshInbox()
    runCurrent()
    repository.loadInbox = { OrderResult.Error(OrderError.Unknown) }
    vm.refreshInbox()
    runCurrent()
    val previous = NotificationPageState.Content(listOf(notice), refreshError = OrderError.Unknown)
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    vm.markAsRead(notice.event.id)
    runCurrent()
    assertEquals(previous.copy(isSaving = true), vm.inbox.value)
    saved.complete(OrderResult.Error(OrderError.NotFound))
    runCurrent()
    assertEquals(previous.copy(saveError = OrderError.NotFound), vm.inbox.value)
    vm.refreshInbox()
    runCurrent()
    assertEquals(previous.copy(saveError = OrderError.NotFound), vm.inbox.value)
    repository.mark = { OrderResult.Success(Unit) }
    vm.retryReadUpdate()
    assertEquals(previous.copy(isSaving = true), vm.inbox.value)
    runCurrent()
    val confirmed = previous.copy(value = listOf(notice.copy(isRead = true)))
    assertEquals(confirmed, vm.inbox.value)
    val refreshed = CompletableDeferred<OrderResult<List<OrderNotification>>>()
    repository.loadInbox = { refreshed.await() }
    vm.retryReadUpdate()
    runCurrent()
    assertEquals(confirmed.copy(isRefreshing = true), vm.inbox.value)
    refreshed.complete(OrderResult.Success(listOf(notice)))
    runCurrent()
    assertEquals(NotificationPageState.Content(confirmed.value), vm.inbox.value)
    assertEquals(listOf(notice.event.id, notice.event.id), repository.markedIds)
  }

  @Test
  fun openingWaitsForConfirmationAndRejectsConflictingActions() = runTest {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    val other = notice.copy(event = notice.event.copy(orderId = "other"))
    repository.entries = listOf(notice, other)
    val vm = model()
    vm.refreshInbox()
    advanceUntilIdle()
    val stale = CompletableDeferred<OrderResult<List<OrderNotification>>>()
    repository.loadInbox = { withContext(NonCancellable) { stale.await() } }
    vm.refreshInbox()
    runCurrent()
    val reconciled = listOf(notice.copy(isRead = true), other.copy(isRead = true))
    repository.loadInbox = { OrderResult.Success(listOf(notice, other.copy(isRead = true))) }
    val opened = mutableListOf<String>()
    vm.openNotification(notice.event.id) {
      assertTrue((vm.inbox.value as NotificationPageState.Content).value.first().isRead)
      opened += it
    }
    runCurrent()
    vm.openNotification(notice.event.id, opened::add)
    vm.openNotification(other.event.id, opened::add)
    vm.markAsRead(other.event.id)
    vm.retryReadUpdate()
    assertTrue(opened.isEmpty())
    assertEquals(NotificationPageState.Content(repository.entries, isSaving = true), vm.inbox.value)
    saved.complete(OrderResult.Success(Unit))
    advanceUntilIdle()
    assertEquals(listOf(notice.event.orderId), opened)
    assertEquals(listOf(notice.event.id), repository.markedIds)
    assertEquals(NotificationPageState.Content(reconciled), vm.inbox.value)
    stale.complete(OrderResult.Success(listOf(notice, other)))
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(reconciled), vm.inbox.value)
  }

  @Test
  fun alreadyReadOpeningNavigatesWithoutWritingAndIgnoresUnknownIds() = runTest {
    val vm = model()
    val opened = mutableListOf<String>()
    vm.openNotification(notice.event.id, opened::add)
    repository.entries = listOf(notice.copy(isRead = true))
    vm.refreshInbox()
    advanceUntilIdle()
    vm.openNotification("missing", opened::add)
    vm.openNotification(notice.event.id, opened::add)
    assertEquals(listOf(notice.event.orderId), opened)
    assertTrue(repository.markedIds.isEmpty())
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
    delayed.complete(OrderResult.Success(listOf(notice)))
    advanceUntilIdle()
    assertEquals(NotificationPageState.SessionEnded, vm.inbox.value)
  }

  @Test
  fun refreshReconcilesOtherDeviceReadsWithoutRevertingConfirmedReads() = runTest {
    val vm = model()
    vm.refreshInbox()
    advanceUntilIdle()
    repository.entries = listOf(notice.copy(isRead = true))
    vm.refreshInbox()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(repository.entries), vm.inbox.value)
    repository.entries = listOf(notice)
    vm.refreshInbox()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(listOf(notice.copy(isRead = true))), vm.inbox.value)
    assertTrue(repository.markedIds.isEmpty())
  }

  @Test
  fun retryPreferencesKeepsTheFailedSnapshotAndCannotCrossAccounts() = runTest {
    val settings = NotificationPreferences(false, false)
    repository.savePreferences = { OrderResult.Error(OrderError.Unknown) }
    val vm = model()
    vm.refreshPreferences()
    advanceUntilIdle()
    vm.updatePreferences(settings)
    advanceUntilIdle()
    repository.savePreferences = { OrderResult.Success(Unit) }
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
    repository.loadInbox = { OrderResult.Error(OrderError.Unknown) }
    val vm = model()
    vm.refreshInbox()
    vm.refreshPreferences()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Error(OrderError.Unknown), vm.inbox.value)
    assertEquals(NotificationPageState.Content(NotificationPreferences()), vm.preferences.value)
    repository.loadInbox = { OrderResult.Success(repository.entries) }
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
    repository.loadInbox = { OrderResult.Success(emptyList()) }
    vm.refreshInbox()
    runCurrent()
    delayed.complete(OrderResult.Success(listOf(notice)))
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
    saved.complete(OrderResult.Success(Unit))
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
    repository.mark = { OrderResult.Error(OrderError.Unknown) }
    vm.markAsRead(notice.event.id)
    vm.refreshInbox()
    advanceUntilIdle()
    vm.refreshInbox()
    advanceUntilIdle()
    assertEquals(
        NotificationPageState.Content(listOf(notice), saveError = OrderError.Unknown),
        vm.inbox.value,
    )
    repository.mark = { OrderResult.Success(Unit) }
    vm.markAsRead(notice.event.id)
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(listOf(notice.copy(isRead = true))), vm.inbox.value)
    vm.markAsRead(notice.event.id)
    vm.markAsRead("unknown")
    assertEquals(2, repository.markedIds.size)
  }

  @Test
  fun refreshDuringFailedReadSaveRunsAfterSuccessfulRetry() = runTest {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    val vm = model()
    vm.refreshInbox()
    advanceUntilIdle()
    vm.markAsRead(notice.event.id)
    runCurrent()
    vm.refreshInbox()
    saved.complete(OrderResult.Error(OrderError.Unknown))
    advanceUntilIdle()
    assertEquals(1, repository.inboxReads)
    assertEquals(OrderError.Unknown, (vm.inbox.value as NotificationPageState.Content).saveError)
    repository.mark = { OrderResult.Success(Unit) }
    vm.retryReadUpdate()
    advanceUntilIdle()
    assertEquals(2, repository.inboxReads)
    assertEquals(NotificationPageState.Content(listOf(notice.copy(isRead = true))), vm.inbox.value)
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
    saved.complete(OrderResult.Success(Unit))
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
    saved.complete(OrderResult.Success(Unit))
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
    repository.loadPreferences = { OrderResult.Error(OrderError.Unknown) }
    val vm = model()
    vm.refreshPreferences()
    advanceUntilIdle()
    assertEquals(NotificationPageState.Error(OrderError.Unknown), vm.preferences.value)
    repository.loadPreferences = { OrderResult.Success(repository.settings) }
    vm.refreshPreferences()
    advanceUntilIdle()
    val changed = NotificationPreferences(orderDecisions = false)
    repository.savePreferences = { OrderResult.Error(OrderError.Unknown) }
    vm.updatePreferences(changed)
    advanceUntilIdle()
    assertEquals(
        NotificationPageState.Content(NotificationPreferences(), saveError = OrderError.Unknown),
        vm.preferences.value,
    )
    repository.savePreferences = { OrderResult.Success(Unit) }
    vm.updatePreferences(changed)
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(changed), vm.preferences.value)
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
    identity.value = null
    runCurrent()
    identity.value = "alice"
    runCurrent()
    delayed.complete(OrderResult.Success(Unit))
    advanceUntilIdle()
    vm.refreshInbox()
    vm.refreshPreferences()
    assertEquals(NotificationPageState.SessionEnded, vm.inbox.value)
    assertEquals(NotificationPageState.SessionEnded, vm.preferences.value)
    assertTrue(opened.isEmpty())
  }

  @Test
  fun accountSnapshotChangeBeforeTapPreventsAnyWrite() = runTest {
    val vm = model()
    vm.refreshInbox()
    advanceUntilIdle()
    identity.value = "bob"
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
    repository.loadPreferences = { OrderResult.Success(latest) }
    vm.refreshPreferences()
    stale.complete(OrderResult.Success(NotificationPreferences(newOrders = false)))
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
    reload.complete(OrderResult.Error(OrderError.Unknown))
    advanceUntilIdle()
    assertEquals(
        NotificationPageState.Content(changed, refreshError = OrderError.Unknown),
        vm.preferences.value,
    )
    val latest = NotificationPreferences(false, false)
    repository.loadPreferences = { OrderResult.Success(latest) }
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
    repository.loadPreferences = { OrderResult.Success(repository.settings) }
    val latest = NotificationPreferences(false, false)
    vm.updatePreferences(latest)
    runCurrent()
    stale.complete(OrderResult.Success(first))
    advanceUntilIdle()
    assertEquals(NotificationPageState.Content(latest), vm.preferences.value)
    assertEquals(listOf(first, latest), repository.savedSettings)
  }

  @Test
  fun tapsBeforeLoadingAndOnUnknownOrReadEntriesNeverWrite() = runTest {
    val vm = model()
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
    OrderResult.Success(entries)
  }
  var loadPreferences: suspend () -> OrderResult<NotificationPreferences> = {
    OrderResult.Success(settings)
  }
  var mark: suspend (String) -> OrderResult<Unit> = { OrderResult.Success(Unit) }
  var savePreferences: suspend (NotificationPreferences) -> OrderResult<Unit> = {
    OrderResult.Success(Unit)
  }

  override suspend fun getNotifications() = loadInbox().also { inboxReads++ }

  override suspend fun getPreferences() = loadPreferences().also { preferenceReads++ }

  override suspend fun markAsRead(notificationId: String) =
      mark(notificationId).also {
        markedIds += notificationId
        if (it is OrderResult.Success)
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
      if (it is OrderResult.Success) settings = preferences
    }
  }
}
