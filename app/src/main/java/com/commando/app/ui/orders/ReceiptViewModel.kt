package com.commando.app.ui.orders

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.OrderResult
import com.commando.app.data.repository.ReceiptRepository
import com.commando.app.model.OrderStatus
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.ui.session.SessionGuard
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Private, server-confirmed image and independent read/write feedback for one order. */
data class ReceiptState(
    val visible: Boolean = false,
    val image: ImageBitmap? = null,
    val loading: Boolean = false,
    val saving: Boolean = false,
    val failed: Boolean = false,
    val canWrite: Boolean = false,
)

/**
 * Owns receipt loading and photo processing for [orderId]. [repositoryFactory] receives a
 * session-bound identity; [details] controls participant/role eligibility. [encode] reuses the
 * shared camera/gallery encoder. Image decoding runs on [ioDispatcher].
 */
class ReceiptViewModel(
    private val orderId: String,
    repositoryFactory: (() -> String?) -> ReceiptRepository,
    currentUserId: () -> String?,
    sessionChanges: Flow<String?>,
    details: StateFlow<OrderDetailsUiState>,
    private val encode: suspend (ProfilePhotoSource) -> ByteArray,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
  private val session = SessionGuard(currentUserId)
  private val repository = repositoryFactory {
    session.initialUserId.takeUnless { session.hasEnded() }
  }
  private val mutable = MutableStateFlow(ReceiptState())
  val state = mutable.asStateFlow()
  private var content: OrderDetailsUiState.Content? = null
  private var job: Job? = null
  private var generation = 0

  init {
    viewModelScope.launch { sessionChanges.collect { if (session.hasEnded(it)) clear() } }
    viewModelScope.launch {
      details.collect { current ->
        if (
            !valid() ||
                current !is OrderDetailsUiState.Content ||
                !current.live ||
                !current.isChatParticipant ||
                current.viewerId != session.initialUserId ||
                current.order.id != orderId
        )
            clear()
        else {
          content = current
          val first = !state.value.visible
          mutable.value =
              state.value.copy(
                  visible = true,
                  canWrite =
                      current.viewerId == current.trip.ownerId &&
                          current.order.status in
                              listOf(OrderStatus.ACCEPTED, OrderStatus.READY_FOR_HANDOFF),
              )
          if (first) refresh()
        }
      }
    }
  }

  private fun clear() {
    generation++
    content = null
    job?.cancel()
    job = null
    mutable.value = ReceiptState()
  }

  private fun valid(): Boolean {
    if (session.initialUserId == null || session.hasEnded()) {
      clear()
      return false
    }
    return true
  }

  /** Reloads persisted evidence, including after an uncertain write, without repeating it. */
  fun refresh() {
    if (!valid() || !state.value.visible || job?.isActive == true) return
    mutable.value = state.value.copy(loading = true, failed = false)
    run {
      val result = repository.load(orderId)
      check(result is OrderResult.Success)
      val image = result.data?.let { decode(it) }
      currentCoroutineContext().ensureActive()
      if (valid()) mutable.value = state.value.copy(image = image)
    }
  }

  /** Identity captured before launching a picker; stale activity results must pass it back. */
  fun photoOwner(): String? =
      session.initialUserId.takeIf {
        valid() && state.value.canWrite && !state.value.loading && !state.value.saving
      }

  /** Saves only a photo selected by this still-active Commando session. */
  fun save(selectedBy: String, source: ProfilePhotoSource) {
    if (photoOwner() != selectedBy) return
    val tripId = (content ?: return).trip.id
    mutable.value = state.value.copy(saving = true, failed = false)
    run {
      val bytes = encode(source)
      currentCoroutineContext().ensureActive()
      if (!valid() || !state.value.canWrite) return@run
      check(repository.save(tripId, listOf(orderId), bytes) is OrderResult.Success)
      val image = decode(bytes)
      currentCoroutineContext().ensureActive()
      if (valid()) mutable.value = state.value.copy(image = image)
    }
  }

  /** Displays recoverable picker/camera failures with the same feedback as image failures. */
  fun photoFailure() {
    if (valid() && state.value.visible) mutable.value = state.value.copy(failed = true)
  }

  private suspend fun decode(bytes: ByteArray): ImageBitmap =
      withContext(ioDispatcher) {
        checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)).asImageBitmap()
      }

  private fun run(action: suspend () -> Unit) {
    val started = generation
    job = viewModelScope.launch {
      try {
        action()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        if (started == generation && valid()) mutable.value = state.value.copy(failed = true)
      } finally {
        if (started == generation && valid())
            mutable.value = state.value.copy(loading = false, saving = false)
      }
    }
  }
}
