package com.commando.app.ui.orders

// AI assistance: Claude Code (#557).
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.HandoffDetailsRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.model.MAX_HANDOFF_INSTRUCTIONS_LENGTH
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Private handoff instructions of one order (#557). Shows only server-confirmed text: offline, the
 * account's last confirmed copy from [cache], read-only and marked with its time. A session change
 * clears everything, so the next account never sees them.
 */
class HandoffDetailsViewModel(
    private val orderId: String,
    private val repository: HandoffDetailsRepository,
    private val currentUserId: () -> String?,
    sessionChanges: Flow<String?>,
    private val online: StateFlow<Boolean>,
    private val cache: SessionCache? = null,
) : ViewModel() {
  private val user = currentUserId()
  private var ended = user == null
  private var started = false
  private var resumed = false
  private val refresh = MutableStateFlow(0)
  private val key = SessionCache.key<String>("$HANDOFF_DETAILS_CACHE_PREFIX$orderId")
  private val mutable = MutableStateFlow(HandoffDetailsState(online = online.value))
  val state: StateFlow<HandoffDetailsState> = mutable.asStateFlow()

  init {
    viewModelScope.launch {
      sessionChanges.collect {
        if (it != user) {
          ended = true
          mutable.value = HandoffDetailsState()
        }
      }
    }
  }

  /**
   * Starts reading, on each reconnection too. Called once the order is active, because the rules
   * deny reads before; later calls do nothing.
   */
  fun start() {
    if (started || !validSession()) return
    started = true
    viewModelScope.launch {
      online
          .combine(refresh) { connected, _ -> connected }
          .collectLatest { connected ->
            mutable.update { it.copy(online = connected) }
            read()
          }
    }
  }

  /**
   * Reads again on each return to the screen, from the chat or another app. The first resume comes
   * with start()'s own read, so it is skipped. Kept here, not in the composition, because the card
   * leaves the composition while the chat is open.
   */
  fun resume() {
    if (resumed) retry() else resumed = true
  }

  /** Reads again after a failure. */
  fun retry() {
    if (validSession()) refresh.value++
  }

  /** Requester only: edits the confirmed instructions; never a stale copy or offline. */
  fun edit() {
    mutable.update {
      if (it.instructions == null || it.cachedAt != null || !online.value) it
      else it.copy(draft = it.instructions, saveFailed = false)
    }
  }

  fun updateDraft(text: String) {
    mutable.update {
      if (it.draft == null || it.saving) it
      else it.copy(draft = text.take(MAX_HANDOFF_INSTRUCTIONS_LENGTH))
    }
  }

  fun cancelEdit() {
    mutable.update { if (it.saving) it else it.copy(draft = null, saveFailed = false) }
  }

  /** Saves the draft once; a failure keeps it so the same text can be saved again. */
  fun save() {
    val current = state.value
    val draft = current.draft ?: return
    if (!validSession() || !online.value || current.saving) return
    mutable.value = current.copy(saving = true, saveFailed = false)
    viewModelScope.launch {
      val saved = repository.save(orderId, draft) is RepositoryResult.Success
      if (!validSession()) return@launch
      if (saved) {
        val text = draft.trim()
        cache?.put(key, text)
        mutable.update {
          it.copy(instructions = text, cachedAt = null, draft = null, saving = false)
        }
        // A read started before the save may still return the old text; read again after it.
        refresh.value++
      } else {
        mutable.update { it.copy(saving = false, saveFailed = true) }
        // The save may still have committed ("uncertain is not failed"): read again, keeping the
        // draft, so Cancel does not show outdated text as current.
        refresh.value++
      }
    }
  }

  private suspend fun read() {
    if (!validSession()) return
    val result = repository.get(orderId)
    if (!validSession()) return
    when (result) {
      is RepositoryResult.Success -> {
        cache?.put(key, result.data)
        mutable.update { it.copy(instructions = result.data, cachedAt = null, failed = false) }
      }
      is RepositoryResult.Error -> {
        // A denial is definitive (order ended, or not a participant): drop the copy. A missing
        // document reads as "", and a missing order is denied by the rules.
        val definitive = result.error == OrderError.PermissionDenied
        if (definitive) cache?.remove(key)
        val last = if (definitive) null else cache?.get(key)
        mutable.update {
          it.copy(
              instructions = last?.value,
              cachedAt = last?.confirmedAt,
              failed = last == null,
              draft = if (definitive) null else it.draft,
          )
        }
      }
    }
  }

  private fun validSession() = !ended && currentUserId() == user
}

/**
 * [instructions] is null until confirmed text is available ("" when none are saved); [cachedAt] is
 * set while it shows the last confirmed copy instead of the server's. [draft] is non-null while the
 * requester edits.
 */
data class HandoffDetailsState(
    val instructions: String? = null,
    val cachedAt: Instant? = null,
    val failed: Boolean = false,
    val online: Boolean = false,
    val draft: String? = null,
    val saving: Boolean = false,
    val saveFailed: Boolean = false,
)

internal const val HANDOFF_DETAILS_CACHE_PREFIX = "handoffDetails/"
