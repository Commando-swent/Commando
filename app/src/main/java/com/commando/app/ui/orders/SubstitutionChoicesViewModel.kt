package com.commando.app.ui.orders

// AI assistance: Claude Code.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.model.Order
import com.commando.app.model.OrderDraft
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.model.SubstitutionPreference
import com.commando.app.model.preferenceFor
import com.commando.app.ui.common.runUiOperation
import kotlinx.coroutines.CancellationException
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

/**
 * Progress of saving the requester's "Skip it" choices and reference photos once the order is
 * placed (#490).
 */
enum class SubstitutionSaveStatus {
  /** Nothing to save: the order is not placed yet, or no ordered item has a choice to write. */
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

/**
 * Encoded JPEG of a reference photo (#579). Compared by identity, so a new pick is always a change.
 */
class ReferencePhoto(val bytes: ByteArray)

/**
 * Draft of the open "If unavailable" sheet for [productId], committed by "Save preference":
 * [preference], the reference [photo] if any, whether a picked photo is still [preparingPhoto], and
 * whether the last picked one could not be used ([photoFailed]).
 */
data class SubstitutionSheetState(
    val productId: String,
    val preference: SubstitutionPreference,
    val photo: ReferencePhoto? = null,
    val preparingPhoto: Boolean = false,
    val photoFailed: Boolean = false,
)

/** Committed choices of one new order: [preferences] and reference [photos] by product ID. */
data class SubstitutionDraft(
    val preferences: Map<String, SubstitutionPreference> = emptyMap(),
    val photos: Map<String, ReferencePhoto> = emptyMap(),
) {
  /** The choices of [productIds] only. */
  fun only(productIds: Set<String>) =
      SubstitutionDraft(
          preferences.filterKeys(productIds::contains),
          photos.filterKeys(productIds::contains),
      )
}

/**
 * Each trip's [SubstitutionDraft], kept by the order session so that leaving Review, or retrying a
 * restored order intent from a new Review, keeps the choices until the order is placed (#579). They
 * follow the basket or the trip's unsettled order intent (see [retain]). In memory only: photos are
 * too large for saved state.
 */
class SubstitutionDrafts {
  private val byTrip = mutableMapOf<String, SubstitutionDraft>()

  operator fun get(tripId: String) = byTrip[tripId] ?: SubstitutionDraft()

  operator fun set(tripId: String, draft: SubstitutionDraft) {
    if (draft == SubstitutionDraft()) byTrip.remove(tripId) else byTrip[tripId] = draft
  }

  /**
   * Keeps the choices of trips with an unsettled order intent ([pending]) and of [basket]'s items,
   * so an abandoned basket loses its choices and a product added again starts without them.
   */
  fun retain(basket: OrderDraft, pending: (tripId: String) -> Boolean) {
    val inBasket = basket.items.map { it.productId }.toSet()
    byTrip.keys.toList().forEach { trip ->
      when {
        pending(trip) -> Unit
        trip == basket.tripId -> this[trip] = this[trip].only(inBasket)
        else -> byTrip.remove(trip)
      }
    }
  }

  fun clear() = byTrip.clear()
}

/**
 * The requester's choices on Review order: [preferences] and reference [photos] by product ID (an
 * item without a preference uses the default, see `preferenceFor`), the open [sheet] if any, and
 * the [saveStatus] after placement.
 */
data class SubstitutionChoicesUiState(
    val preferences: Map<String, SubstitutionPreference> = emptyMap(),
    val photos: Map<String, ReferencePhoto> = emptyMap(),
    val sheet: SubstitutionSheetState? = null,
    val saveStatus: SubstitutionSaveStatus = SubstitutionSaveStatus.IDLE,
)

/**
 * Keeps the per-item choices while the order is reviewed, and saves the "Skip it" ones and the
 * reference photos once [placedOrder] emits the placed order. [repository] is resolved only when
 * there is something to write; [encodePhoto] turns a picked photo into a stored JPEG off the main
 * thread and throws when it cannot. Committed choices are kept in [drafts] under [tripId] until the
 * order is placed, so a new Review of the same trip starts from them.
 */
class SubstitutionChoicesViewModel(
    private val repository: Lazy<SubstitutionRepository>,
    placedOrder: Flow<Order?>,
    private val encodePhoto: suspend (ProfilePhotoSource) -> ByteArray,
    private val drafts: SubstitutionDrafts = SubstitutionDrafts(),
    private val tripId: String = "",
) : ViewModel() {
  private val state =
      MutableStateFlow(drafts[tripId].let { SubstitutionChoicesUiState(it.preferences, it.photos) })

  /** Read-only choices, sheet draft and save progress. */
  val uiState: StateFlow<SubstitutionChoicesUiState> = state.asStateFlow()

  private var placedOrderId: String? = null
  private val pending = mutableSetOf<String>()
  // Bumped by every pick and by opening or closing a sheet, so a late encoding is dropped.
  private var photoRequest = 0

  init {
    viewModelScope.launch { place(placedOrder.filterNotNull().first()) }
  }

  /** Opens the sheet of [productId] with its current choice as the draft. */
  fun openSheet(productId: String) {
    if (placedOrderId != null) return
    photoRequest++
    state.update {
      it.copy(
          sheet =
              SubstitutionSheetState(
                  productId,
                  it.preferences.preferenceFor(productId),
                  it.photos[productId],
              )
      )
    }
  }

  /** Selects [preference] in the open sheet's draft. */
  fun selectPreference(preference: SubstitutionPreference) {
    state.update { it.copy(sheet = it.sheet?.copy(preference = preference)) }
  }

  /**
   * Prepares the camera or gallery [source] as the open sheet's reference photo. The previous photo
   * stays until the new one is ready; if it cannot be used, the sheet reports it.
   */
  fun attachPhoto(source: ProfilePhotoSource) {
    val productId = state.value.sheet?.productId ?: return
    val request = ++photoRequest
    updateSheet(productId) { it.copy(preparingPhoto = true, photoFailed = false) }
    viewModelScope.launch {
      val photo =
          try {
            ReferencePhoto(encodePhoto(source))
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            null
          }
      if (request != photoRequest) return@launch
      updateSheet(productId) {
        it.copy(photo = photo ?: it.photo, preparingPhoto = false, photoFailed = photo == null)
      }
    }
  }

  /** Removes the reference photo from the open sheet's draft. */
  fun removePhoto() {
    photoRequest++
    state.update {
      it.copy(sheet = it.sheet?.copy(photo = null, preparingPhoto = false, photoFailed = false))
    }
  }

  /**
   * Commits the open sheet's draft ("Save preference") and closes it. "Skip it" needs no photo, so
   * it drops the item's photo. Ignored while a photo is being prepared.
   */
  fun savePreference() {
    val sheet = state.value.sheet ?: return
    if (sheet.preparingPhoto) return
    photoRequest++
    val photo = sheet.photo.takeIf { sheet.preference == SubstitutionPreference.ASK_ME }
    state.update {
      it.copy(
          preferences = it.preferences + (sheet.productId to sheet.preference),
          photos =
              if (photo == null) it.photos - sheet.productId
              else it.photos + (sheet.productId to photo),
          sheet = null,
      )
    }
    drafts[tripId] = state.value.let { SubstitutionDraft(it.preferences, it.photos) }
  }

  /** Closes the open sheet without committing (scrim, handle or Back). */
  fun dismissSheet() {
    photoRequest++
    state.update { it.copy(sheet = null) }
  }

  private fun updateSheet(
      productId: String,
      change: (SubstitutionSheetState) -> SubstitutionSheetState,
  ) = state.update { current ->
    current.copy(sheet = current.sheet?.let { if (it.productId == productId) change(it) else it })
  }

  /** Writes the failed choices again; ignored unless the status is FAILED. */
  fun retrySave() {
    if (state.value.saveStatus != SubstitutionSaveStatus.FAILED) return
    state.update { it.copy(saveStatus = SubstitutionSaveStatus.SAVING) }
    placedOrderId?.let { id -> viewModelScope.launch { writePending(id) } }
  }

  private suspend fun place(order: Order) {
    placedOrderId = order.id
    dismissSheet()
    val (preferences, photos) = state.value.let { it.preferences to it.photos }
    // The placed order owns these choices now; the next order on this trip starts empty.
    drafts[tripId] = SubstitutionDraft()
    order.items
        .filter {
          preferences.preferenceFor(it.productId) == SubstitutionPreference.SKIP ||
              it.productId in photos
        }
        .forEach { pending += it.productId }
    if (pending.isEmpty()) return
    state.update { it.copy(saveStatus = SubstitutionSaveStatus.SAVING) }
    writePending(order.id)
  }

  /** Starts every pending write together, keeps the failed ones and publishes the final status. */
  private suspend fun writePending(orderId: String) {
    val results = coroutineScope {
      pending.toList().map { id -> async { id to writeChoice(orderId, id) } }.awaitAll()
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

  /** An item is either "Skip it" or "Ask me" with a photo: writes the one it needs. */
  private suspend fun writeChoice(orderId: String, productId: String): OrderResult<Unit> =
      runUiOperation(onFailure = { _ -> RepositoryResult.Error(OrderError.Unknown) }) {
        val photo = state.value.photos[productId]
        if (photo != null) repository.value.saveReferencePhoto(orderId, productId, photo.bytes)
        else repository.value.setPreference(orderId, productId, SubstitutionPreference.SKIP)
      }
}
