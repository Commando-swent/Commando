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
    private val details: StateFlow<OrderDetailsUiState>,
    private val encode: suspend (ProfilePhotoSource) -> ByteArray,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
  private val session = SessionGuard(currentUserId)
  private val repository = repositoryFactory {
    session.initialUserId.takeUnless { session.hasEnded() }
  }
  private val mutable = MutableStateFlow(ReceiptState())
  val state = mutable.asStateFlow()
  private var selectionToken: String? = null
  private var job: Job? = null
  private var generation = 0

  init {
    viewModelScope.launch { sessionChanges.collect { if (session.hasEnded(it)) clear() } }
    viewModelScope.launch {
      details.collect { latest ->
        val current = visibleContent(latest)
        if (!valid() || current == null) clear()
        else {
          val first = !state.value.visible
          val writable = current.canAttachReceipt()
          if (!writable) selectionToken = null
          mutable.value = state.value.copy(visible = true, canWrite = writable)
          if (first) refresh()
        }
      }
    }
  }

  private fun clear() {
    generation++
    selectionToken = null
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

  private fun visibleContent(details: OrderDetailsUiState): OrderDetailsUiState.Content? =
      (details as? OrderDetailsUiState.Content)?.takeIf {
        it.live &&
            it.isChatParticipant &&
            it.viewerId == session.initialUserId &&
            it.order.id == orderId
      }

  private fun OrderDetailsUiState.Content.canAttachReceipt() =
      viewerId == trip.ownerId &&
          order.status in listOf(OrderStatus.ACCEPTED, OrderStatus.READY_FOR_HANDOFF)

  private fun activeContent(): OrderDetailsUiState.Content? {
    if (!valid()) return null
    return visibleContent(details.value).also { if (it == null) clear() }
  }

  /** Reloads persisted evidence, including after an uncertain write, without repeating it. */
  fun refresh() {
    if (activeContent() == null || !state.value.visible || job?.isActive == true) return
    mutable.value = state.value.copy(loading = true, failed = false)
    run {
      val result = repository.load(orderId)
      check(result is OrderResult.Success)
      val image = result.data?.let { decode(it) }
      currentCoroutineContext().ensureActive()
      if (activeContent() != null) mutable.value = state.value.copy(image = image)
    }
  }

  /** Single-use picker token; losing eligibility invalidates every outstanding selection. */
  fun beginPhotoSelection(): String? {
    val current = activeContent() ?: return null
    if (!current.canAttachReceipt() || state.value.loading || state.value.saving) return null
    return java.util.UUID.randomUUID().toString().also { selectionToken = it }
  }

  /** Consumes the picker token and rechecks current eligibility immediately before the write. */
  fun save(selectedBy: String, source: ProfilePhotoSource) {
    if (selectedBy != selectionToken) return
    selectionToken = null
    val current = activeContent() ?: return
    if (!current.canAttachReceipt() || state.value.loading || state.value.saving) return
    val tripId = current.trip.id
    mutable.value = state.value.copy(saving = true, failed = false)
    run {
      val bytes = encode(source)
      currentCoroutineContext().ensureActive()
      val latest = activeContent() ?: return@run
      if (!latest.canAttachReceipt() || latest.trip.id != tripId) return@run
      check(repository.save(tripId, listOf(orderId), bytes) is OrderResult.Success)
      val image = decode(bytes)
      currentCoroutineContext().ensureActive()
      if (activeContent() != null) mutable.value = state.value.copy(image = image)
    }
  }

  /** Displays recoverable picker/camera failures with the same feedback as image failures. */
  fun photoFailure() {
    selectionToken = null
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
