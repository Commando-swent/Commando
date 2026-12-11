package com.commando.app.ui.notifications

// AI assistance: OpenAI Codex.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.notifications.NotificationRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.NotificationPreferences
import com.commando.app.model.OrderNotification
import com.commando.app.ui.session.SessionGuard
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Independent state for either notification page; an empty inbox is Content with an empty list. */
sealed interface NotificationPageState<out T> {
  /** A page load is in progress, without keeping stale account data in this state. */
  data object Loading : NotificationPageState<Nothing>

  /** Confirmed values with separate errors for failed writes and background reloads. */
  data class Content<T>(
      val value: T,
      val isSaving: Boolean = false,
      val saveError: OrderError? = null,
      val refreshError: OrderError? = null,
      val isRefreshing: Boolean = false,
  ) : NotificationPageState<T>

  /** A failed load, retryable through the corresponding page refresh. */
  data class Error(val error: OrderError) : NotificationPageState<Nothing>

  /** Terminal for this instance; a new authenticated graph creates its replacement. */
  data object SessionEnded : NotificationPageState<Nothing>
}

/**
 * Session-bound inbox and Profile preferences. Pages load independently when navigation requests
 * them. Reloads during a save wait for its result, preventing stale read state or settings.
 */
class NotificationsViewModel(
    private val repository: NotificationRepository,
    currentUserId: () -> String?,
    sessionChanges: Flow<String?>,
) : ViewModel() {
  private val session = SessionGuard(currentUserId)
  private val inboxPage = PageController {
    when (val result = repository.getNotifications()) {
      is RepositoryResult.Success ->
          if (result.data.any { it.event.recipientId != session.initialUserId })
              RepositoryResult.Error(OrderError.PermissionDenied)
          else result
      is RepositoryResult.Error -> result
    }
  }
  private val preferencesPage = PageController(read = repository::getPreferences)

  /** Inbox entries in repository order; a failed read update never optimistically marks them. */
  val inbox: StateFlow<NotificationPageState<List<OrderNotification>>> = inboxPage.uiState

  /** Account preferences, independent of inbox loading failures. */
  val preferences: StateFlow<NotificationPageState<NotificationPreferences>> =
      preferencesPage.uiState

  init {
    viewModelScope.launch {
      sessionChanges.collect { uid ->
        if (session.hasEnded(uid) || session.initialUserId.isNullOrBlank()) endSession()
      }
    }
  }

  /** Reloads visible entries on demand or resume, retaining content and failed read retries. */
  fun refreshInbox() = inboxPage.refresh(keepContent = true)

  /** Restores the persisted preferences when their page opens or retries. */
  fun refreshPreferences() = preferencesPage.refresh()

  /** Retries the failed read-state write or background reload within the active session. */
  fun retryReadUpdate() = inboxPage.retry()

  /** Retries failed preference writes or reloads without asking the UI to retain their inputs. */
  fun retryPreferenceUpdate() = preferencesPage.retry()

  /**
   * Marks a visible unread entry. Disable inbox mutation controls while its page isSaving; further
   * writes on that page, unknown entries and already-read entries are ignored.
   */
  fun markAsRead(notificationId: String) = readNotification(notificationId)

  /**
   * Schedules reading and immediately opens a visible entry; only persistence confirms read state.
   * Unread opens are unavailable during another save; already-read entries need no write. [onOpen]
   * runs synchronously in the route, never from write completion or retry.
   */
  fun openNotification(notificationId: String, onOpen: (String) -> Unit) {
    if (!active()) return
    val content = inbox.value as? NotificationPageState.Content ?: return
    val entry = content.value.find { it.event.id == notificationId } ?: return
    if (!entry.isRead && content.isSaving) return
    if (!entry.isRead) readNotification(notificationId)
    if (active()) onOpen(entry.event.orderId)
  }

  private fun readNotification(notificationId: String) {
    if (!active()) return
    val content = inbox.value as? NotificationPageState.Content ?: return
    if (content.value.none { it.event.id == notificationId && !it.isRead }) return
    inboxPage.save(
        { repository.markAsRead(notificationId) },
        isConfirmed = { entries -> entries.any { it.event.id == notificationId && it.isRead } },
    ) { entries ->
      entries.map { if (it.event.id == notificationId) it.copy(isRead = true) else it }
    }
  }

  /**
   * Saves changed toggles, then reloads authoritative settings from all devices. Disable preference
   * controls while their page isSaving; further writes on that page are ignored.
   */
  fun updatePreferences(settings: NotificationPreferences) {
    if (!active()) return
    val previous = (preferences.value as? NotificationPageState.Content)?.value ?: return
    if (previous == settings) return
    preferencesPage.save(
        {
          repository.updatePreferences(
              newOrders = settings.newOrders.takeIf { it != previous.newOrders },
              orderDecisions = settings.orderDecisions.takeIf { it != previous.orderDecisions },
          )
        },
        reloadAfterSuccess = true,
    ) {
      settings
    }
  }

  private fun active(): Boolean =
      if (session.initialUserId.isNullOrBlank() || session.hasEnded()) {
        endSession()
        false
      } else true

  private fun endSession() {
    inboxPage.end()
    preferencesPage.end()
  }

  /** Shared lifecycle for the two pages, without sharing their data, loading or failure state. */
  private inner class PageController<T>(private val read: suspend () -> OrderResult<T>) {
    private val state = MutableStateFlow<NotificationPageState<T>>(NotificationPageState.Loading)
    val uiState: StateFlow<NotificationPageState<T>> = state.asStateFlow()
    private var job: Job? = null
    private var refreshAfterSave = false
    private var retrySave: (() -> Unit)? = null
    // Captures the accepted read's ID; preference saves never resolve through this predicate.
    private var retryConfirmed: (T) -> Boolean = { false }

    fun retry() {
      val content = state.value as? NotificationPageState.Content ?: return
      if (content.saveError != null) retrySave?.invoke()
      else if (content.refreshError != null) refresh(keepContent = true)
    }

    fun refresh(keepContent: Boolean = false) {
      if (!active()) return
      if ((state.value as? NotificationPageState.Content)?.isSaving == true) {
        refreshAfterSave = true
        return
      }
      job?.cancel()
      refreshAfterSave = false
      if (!keepContent) retrySave = null
      val confirmed = (state.value as? NotificationPageState.Content)?.takeIf { keepContent }
      state.value = confirmed?.copy(isRefreshing = true) ?: NotificationPageState.Loading
      job =
          viewModelScope.launch(start = CoroutineStart.LAZY) {
            val result = request(read)
            if (active()) {
              state.value =
                  when (result) {
                    is RepositoryResult.Success -> {
                      val recovered = retrySave != null && retryConfirmed(result.data)
                      if (recovered) retrySave = null
                      confirmed?.copy(
                          value = result.data,
                          saveError = confirmed.saveError.takeUnless { recovered },
                          refreshError = null,
                          isRefreshing = false,
                      ) ?: NotificationPageState.Content(result.data)
                    }
                    is RepositoryResult.Error ->
                        confirmed?.copy(refreshError = result.error, isRefreshing = false)
                            ?: NotificationPageState.Error(result.error)
                  }
            }
          }
      job?.start()
    }

    fun save(
        write: suspend () -> OrderResult<Unit>,
        reloadAfterSuccess: Boolean = false,
        isConfirmed: (T) -> Boolean = { false },
        confirmed: (T) -> T,
    ) {
      if (!active()) return
      val content = state.value as? NotificationPageState.Content ?: return
      if (content.isSaving) return
      job?.cancel()
      retrySave = { save(write, reloadAfterSuccess, isConfirmed, confirmed) }
      retryConfirmed = isConfirmed
      refreshAfterSave = refreshAfterSave || content.isRefreshing
      state.value = content.copy(isSaving = true, saveError = null, isRefreshing = false)
      job =
          viewModelScope.launch(start = CoroutineStart.LAZY) {
            val result = request(write)
            if (!active()) return@launch
            if (result is RepositoryResult.Success) retrySave = null
            state.value =
                when (result) {
                  is RepositoryResult.Success ->
                      content.copy(
                          value = confirmed(content.value),
                          saveError = null,
                          isRefreshing = false,
                      )
                  is RepositoryResult.Error ->
                      content.copy(saveError = result.error, isRefreshing = false)
                }
            if (refreshAfterSave || (result is RepositoryResult.Success && reloadAfterSuccess))
                refresh(keepContent = true)
          }
      job?.start()
    }

    fun end() {
      job?.cancel()
      retrySave = null
      retryConfirmed = { false }
      state.value = NotificationPageState.SessionEnded
    }
  }

  private suspend fun <T> request(action: suspend () -> OrderResult<T>): OrderResult<T> {
    val result =
        try {
          action()
        } catch (_: Exception) {
          currentCoroutineContext().ensureActive()
          RepositoryResult.Error(OrderError.Unknown)
        }
    currentCoroutineContext().ensureActive()
    return result
  }
}
