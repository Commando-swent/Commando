package com.commando.app.ui.orders

// AI assistance: Claude Code.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.model.Order
import com.commando.app.model.SubstitutionPreference
import com.commando.app.model.preferenceFor
import com.commando.app.ui.common.runUiOperation
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Progress of saving the requester's "Skip it" choices once the order is placed (#490). */
enum class SubstitutionSaveStatus {
  /** Nothing to save: the order is not placed yet, or no ordered item is set to "Skip it". */
  IDLE,
  /** Writes are running. */
  SAVING,
  /** Every write succeeded. */
  SAVED,
  /** A write failed; [SubstitutionChoicesViewModel.retrySave] writes the failed ones again. */
  FAILED,
  /** The order can no longer be changed (PermissionDenied), so retrying is pointless. */
  LOCKED,
}

/** Draft of the open "If unavailable" sheet for [productId], committed by "Save preference". */
data class SubstitutionSheetState(val productId: String, val preference: SubstitutionPreference)

/**
 * The requester's choices on Review order: [preferences] by product ID (an item without one uses
 * the default, see `preferenceFor`), the open [sheet] if any, and the [saveStatus] after placement.
 */
data class SubstitutionChoicesUiState(
    val preferences: Map<String, SubstitutionPreference> = emptyMap(),
    val sheet: SubstitutionSheetState? = null,
    val saveStatus: SubstitutionSaveStatus = SubstitutionSaveStatus.IDLE,
)

/**
 * Keeps the per-item choices while the order is reviewed, and saves the "Skip it" ones once
 * [placedOrder] emits the placed order. [repository] is resolved only when there is something to
 * write.
 */
class SubstitutionChoicesViewModel(
    private val repository: Lazy<SubstitutionRepository>,
    placedOrder: Flow<Order?>,
) : ViewModel() {
  private val state = MutableStateFlow(SubstitutionChoicesUiState())

  /** Read-only choices, sheet draft and save progress. */
  val uiState: StateFlow<SubstitutionChoicesUiState> = state.asStateFlow()

  private var placedOrderId: String? = null
  private val pending = mutableSetOf<String>()

  init {
    viewModelScope.launch { place(placedOrder.filterNotNull().first()) }
  }

  /** Opens the sheet of [productId] with its current choice as the draft. */
  fun openSheet(productId: String) {
    if (placedOrderId != null) return
    state.update {
      it.copy(sheet = SubstitutionSheetState(productId, it.preferences.preferenceFor(productId)))
    }
  }

  /** Selects [preference] in the open sheet's draft. */
  fun selectPreference(preference: SubstitutionPreference) {
    state.update { it.copy(sheet = it.sheet?.copy(preference = preference)) }
  }

  /** Commits the open sheet's draft ("Save preference") and closes it. */
  fun savePreference() {
    val sheet = state.value.sheet ?: return
    state.update {
      it.copy(preferences = it.preferences + (sheet.productId to sheet.preference), sheet = null)
    }
  }

  /** Closes the open sheet without committing (scrim, handle or Back). */
  fun dismissSheet() = state.update { it.copy(sheet = null) }

  /** Writes the failed choices again; ignored unless the status is FAILED. */
  fun retrySave() {
    if (state.value.saveStatus != SubstitutionSaveStatus.FAILED) return
    state.update { it.copy(saveStatus = SubstitutionSaveStatus.SAVING) }
    placedOrderId?.let { id -> viewModelScope.launch { writePending(id) } }
  }

  private suspend fun place(order: Order) {
    placedOrderId = order.id
    dismissSheet()
    val preferences = state.value.preferences
    order.items
        .filter { preferences.preferenceFor(it.productId) == SubstitutionPreference.SKIP }
        .forEach { pending += it.productId }
    if (pending.isEmpty()) return
    state.update { it.copy(saveStatus = SubstitutionSaveStatus.SAVING) }
    writePending(order.id)
  }

  /** Starts every pending write together, keeps the failed ones and publishes the final status. */
  private suspend fun writePending(orderId: String) {
    val results = coroutineScope {
      pending.toList().map { id -> async { id to writeSkip(orderId, id) } }.awaitAll()
    }
    results.forEach { (id, result) -> if (result is RepositoryResult.Success) pending.remove(id) }
    val errors = results.mapNotNull { (it.second as? RepositoryResult.Error)?.error }
    val status =
        when {
          OrderError.PermissionDenied in errors -> SubstitutionSaveStatus.LOCKED
          errors.isNotEmpty() -> SubstitutionSaveStatus.FAILED
          else -> SubstitutionSaveStatus.SAVED
        }
    state.update { it.copy(saveStatus = status) }
  }

  private suspend fun writeSkip(orderId: String, productId: String): OrderResult<Unit> =
      runUiOperation(onFailure = { _ -> RepositoryResult.Error(OrderError.Unknown) }) {
        repository.value.setPreference(orderId, productId, SubstitutionPreference.SKIP)
      }
}
