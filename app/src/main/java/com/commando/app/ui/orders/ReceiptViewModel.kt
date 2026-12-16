package com.commando.app.ui.orders

// AI assistance: OpenAI Codex (receipt state, lifecycle guards and review regressions).

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.ReceiptRepository
import com.commando.app.model.Order
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.model.Trip
import com.commando.app.ui.session.SessionGuard
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Distinguishes failed reads from failed attachment attempts without losing the repository error.
 */
sealed interface ReceiptFailure {
  data class Load(val error: OrderError) : ReceiptFailure

  data class Save(val error: OrderError) : ReceiptFailure
}

/** Private, server-confirmed image and independent read/write feedback for one order. */
data class ReceiptState(
    val visible: Boolean = false,
    val image: ImageBitmap? = null,
    val loading: Boolean = false,
    val saving: Boolean = false,
    val failure: ReceiptFailure? = null,
    val canWrite: Boolean = false,
) {
  val failed: Boolean
    get() = failure != null
}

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
  private var pendingOrderRefresh: (() -> Unit)? = null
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
          val writable = current.canAttachReceipt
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
    pendingOrderRefresh = null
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

  private fun activeContent(): OrderDetailsUiState.Content? {
    if (!valid()) return null
    return visibleContent(details.value).also { if (it == null) clear() }
  }

  /** Reloads persisted evidence, including after an uncertain write, without repeating it. */
  fun refresh() {
    if (
        activeContent() == null ||
            !state.value.visible ||
            job?.isActive == true ||
            selectionToken != null
    )
        return
    mutable.value = state.value.copy(loading = true, failure = null)
    run {
      val result = repository.load(orderId)
      currentCoroutineContext().ensureActive()
      if (result is RepositoryResult.Error) {
        if (activeContent() != null)
            mutable.value = state.value.copy(failure = ReceiptFailure.Load(result.error))
        return@run
      }
      val image = (result as RepositoryResult.Success).data?.let { decode(it) }
      currentCoroutineContext().ensureActive()
      if (activeContent() != null) mutable.value = state.value.copy(image = image)
    }
  }

  private fun canStartPhoto(content: OrderDetailsUiState.Content) =
      content.canAttachReceipt && !state.value.loading && !state.value.saving

  /** Single-use picker token; losing eligibility invalidates every outstanding selection. */
  fun beginPhotoSelection(): String? {
    val current = activeContent() ?: return null
    if (!canStartPhoto(current)) return null
    return UUID.randomUUID().toString().also { selectionToken = it }
  }

  /** A resume reload must not remove the picker launcher or cancel its in-flight upload. */
  internal fun refreshOrderWhenReceiptIdle(refreshOrder: () -> Unit) {
    if (!valid()) return
    // Undated orders refresh only payment and never replace the receipt panel with Loading.
    if (!details.value.requiresOrderReload()) return refreshOrder()
    pendingOrderRefresh = refreshOrder
    finishOrderRefresh()
  }

  /** Cancelling an older picker cannot release a newer selection's resume guard. */
  internal fun cancelPhotoSelection(selectedBy: String) {
    if (selectedBy != selectionToken) return
    selectionToken = null
    finishOrderRefresh()
  }

  internal val photoInProgress: Boolean
    get() = selectionToken != null || state.value.saving

  /** A refresh with identical server data must not restart observation during capture. */
  internal fun matchesPendingPhoto(order: Order, trip: Trip): Boolean {
    val current = details.value as? OrderDetailsUiState.Content ?: return false
    return photoInProgress && current.order == order && current.trip == trip
  }

  private fun finishOrderRefresh() {
    if (photoInProgress) return
    val refresh = pendingOrderRefresh ?: return
    pendingOrderRefresh = null
    if (valid()) refresh()
  }

  /** Consumes the picker token and rechecks current eligibility immediately before the write. */
  fun save(selectedBy: String, source: ProfilePhotoSource) {
    if (selectedBy != selectionToken) return
    selectionToken = null
    val current = activeContent() ?: return
    if (!canStartPhoto(current)) return
    val tripId = current.trip.id
    mutable.value = state.value.copy(saving = true, failure = null)
    run(writing = true) {
      val bytes = encode(source)
      currentCoroutineContext().ensureActive()
      val latest = activeContent() ?: return@run
      if (!latest.canAttachReceipt || latest.trip.id != tripId) return@run
      val result = repository.save(tripId, listOf(orderId), bytes)
      currentCoroutineContext().ensureActive()
      if (result is RepositoryResult.Error) {
        if (activeContent() != null)
            mutable.value = state.value.copy(failure = ReceiptFailure.Save(result.error))
        return@run
      }
      val image = decode(bytes)
      currentCoroutineContext().ensureActive()
      if (activeContent() != null) mutable.value = state.value.copy(image = image)
    }
  }

  /** Displays recoverable picker/camera failures with the same feedback as image failures. */
  fun photoFailure() {
    selectionToken = null
    pendingOrderRefresh = null
    if (activeContent() != null && state.value.visible)
        mutable.value = state.value.copy(failure = ReceiptFailure.Save(OrderError.Unknown))
  }

  private suspend fun decode(bytes: ByteArray): ImageBitmap =
      withContext(ioDispatcher) {
        checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)).asImageBitmap()
      }

  private fun run(writing: Boolean = false, action: suspend () -> Unit) {
    val started = generation
    job = viewModelScope.launch {
      try {
        action()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        if (started == generation && valid())
            mutable.value =
                state.value.copy(
                    failure =
                        if (writing) ReceiptFailure.Save(OrderError.Unknown)
                        else ReceiptFailure.Load(OrderError.Unknown)
                )
      } finally {
        finishRequest(started, writing)
      }
    }
  }

  private fun finishRequest(started: Int, writing: Boolean) {
    if (started != generation || !valid()) return
    mutable.value = state.value.copy(loading = false, saving = false)
    if (!writing) return
    // A reload would hide the save error. The next resume can refresh normally.
    if (state.value.failure is ReceiptFailure.Save) pendingOrderRefresh = null
    else finishOrderRefresh()
  }
}

/** Without receipt support, negotiation confirmation always refreshes the order. */
internal fun ReceiptViewModel?.refreshAfterNegotiation(
    order: Order,
    trip: Trip,
    refresh: () -> Unit,
) {
  if (this?.matchesPendingPhoto(order, trip) != true) refresh()
}
