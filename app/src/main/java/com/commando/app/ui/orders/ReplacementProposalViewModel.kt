package com.commando.app.ui.orders

// AI assistance: Claude Code.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.model.MAX_REPLACEMENT_NAME_LENGTH
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.SubstitutionPreference
import com.commando.app.model.isValidReplacement
import com.commando.app.model.preferenceFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * One order of the unavailable checklist item, as the Commando sees it: the requester's
 * [preference] and [referencePhoto]. [replacementSent] is true once a replacement exists for it
 * (only one is allowed); [proposedName] and [proposedPriceCents] are set when this sheet sent it.
 */
data class ReplacementLine(
    val orderId: String,
    val quantity: Int,
    val preference: SubstitutionPreference,
    val referencePhoto: ReferencePhoto? = null,
    val replacementSent: Boolean = false,
    val proposedName: String? = null,
    val proposedPriceCents: Int? = null,
)

/**
 * Replacement being written for [orderId]: its [name], [price] as typed in CHF, and [photo], with
 * the photo and sending progress and the last send [error].
 */
data class ReplacementForm(
    val orderId: String,
    val name: String = "",
    val price: String = "",
    val photo: ReferencePhoto? = null,
    val preparingPhoto: Boolean = false,
    val photoFailed: Boolean = false,
    val sending: Boolean = false,
    val error: OrderError? = null,
)

/**
 * The open "unavailable" sheet of [item]: its [lines] once loaded, the load [error], and the open
 * [form].
 */
data class ReplacementSheetState(
    val item: ShoppingChecklistItem,
    val loading: Boolean = true,
    val lines: List<ReplacementLine> = emptyList(),
    val error: OrderError? = null,
    val form: ReplacementForm? = null,
)

/**
 * True when the loaded sheet has a line for [orderId] whose requester chose "Ask me" and that has
 * no replacement yet, so a proposal can be written for it.
 */
fun ReplacementSheetState.canPropose(orderId: String): Boolean =
    !loading &&
        lines.any {
          it.orderId == orderId &&
              it.preference == SubstitutionPreference.ASK_ME &&
              !it.replacementSent
        }

/**
 * The replacement's price in cents when this form can be sent: a photo is ready, the name is valid,
 * and the price is at most [paidUnitPriceCents], as the rules require for paid orders.
 */
fun ReplacementForm.sendablePriceCents(paidUnitPriceCents: Int): Int? {
  if (photo == null || preparingPhoto || sending) return null
  // Same CHF parsing as the commission ("2.5" or "2,50").
  val cents = commissionCents(price) ?: return null
  return cents.takeIf { isValidReplacement(name.trim(), it) && it <= paidUnitPriceCents }
}

/**
 * Lets the trip owner mark a shopping checklist item as unavailable and propose a replacement to
 * each of its orders that asked to be asked first (#655). [repository] is resolved only when a
 * sheet opens; [encodePhoto] turns a picked photo into a stored JPEG and throws when it cannot.
 * Opening or closing a sheet drops the late results of the previous one.
 */
class ReplacementProposalViewModel(
    private val repository: Lazy<SubstitutionRepository>,
    private val encodePhoto: suspend (ProfilePhotoSource) -> ByteArray,
) : ViewModel() {
  private val state = MutableStateFlow<ReplacementSheetState?>(null)

  /** The open sheet, or null when none is open. */
  val uiState: StateFlow<ReplacementSheetState?> = state.asStateFlow()

  // Bumped by opening and closing a sheet, so a late load or send of the previous one is dropped.
  private var sheetRequest = 0
  // Bumped by every pick and by opening or closing a form, so a late encoding is dropped.
  private var photoRequest = 0

  /** Opens, or reloads, the sheet of [item] and loads each order's choice and reference photo. */
  fun open(item: ShoppingChecklistItem) {
    val request = ++sheetRequest
    photoRequest++
    state.value = ReplacementSheetState(item)
    viewModelScope.launch {
      val result =
          try {
            RepositoryResult.Success(
                item.lines.map { load(it.orderId, it.quantity, item.productId) }
            )
          } catch (failure: LoadFailure) {
            RepositoryResult.Error(failure.error)
          }
      if (request != sheetRequest) return@launch
      state.update {
        it?.copy(
            loading = false,
            lines = (result as? RepositoryResult.Success)?.data.orEmpty(),
            error = (result as? RepositoryResult.Error)?.error,
        )
      }
    }
  }

  /** Reloads the open sheet after a load error. */
  fun refresh() {
    state.value?.let { open(it.item) }
  }

  /** Closes the sheet and drops its pending results. */
  fun close() {
    sheetRequest++
    photoRequest++
    state.value = null
  }

  /**
   * Opens an empty replacement form for [orderId] when [canPropose] allows it. While a form is
   * being sent, no other form opens, so its result cannot land on another one.
   */
  fun startProposal(orderId: String) {
    val sheet = state.value ?: return
    if (sheet.form?.sending == true || !sheet.canPropose(orderId)) return
    photoRequest++
    state.value = sheet.copy(form = ReplacementForm(orderId))
  }

  /** Closes the form without sending; a form being sent stays until its result arrives. */
  fun cancelProposal() {
    if (state.value?.form?.sending == true) return
    photoRequest++
    state.update { it?.copy(form = null) }
  }

  /** Sets the replacement name, cut at [MAX_REPLACEMENT_NAME_LENGTH]. */
  fun setName(name: String) = editForm { it.copy(name = name.take(MAX_REPLACEMENT_NAME_LENGTH)) }

  /** Sets the replacement price as typed. */
  fun setPrice(price: String) = editForm { it.copy(price = price) }

  /**
   * Prepares the camera or gallery [source] as the replacement photo. The previous photo stays
   * until the new one is ready; if it cannot be used, the form reports it.
   */
  fun attachPhoto(source: ProfilePhotoSource) {
    val form = state.value?.form
    if (form == null || form.sending) return
    val request = ++photoRequest
    updateForm { it.copy(preparingPhoto = true, photoFailed = false) }
    viewModelScope.launch {
      val photo =
          try {
            ReferencePhoto(encodePhoto(source))
          } catch (cancelled: CancellationException) {
            // A cleared ViewModel stops here; an encoder that gave up only fails this photo.
            currentCoroutineContext().ensureActive()
            null
          } catch (_: Exception) {
            null
          }
      if (request != photoRequest) return@launch
      updateForm {
        it.copy(photo = photo ?: it.photo, preparingPhoto = false, photoFailed = photo == null)
      }
    }
  }

  /**
   * Sends the form once it is valid; its line then shows the proposal. A failed send keeps the form
   * so the Commando can retry.
   */
  fun send() {
    val sheet = state.value ?: return
    val form = sheet.form ?: return
    val photo = form.photo ?: return
    // The form exists only for a line that canPropose allowed, and a reload closes it.
    val cents = form.sendablePriceCents(sheet.item.unitPriceCents) ?: return
    val request = sheetRequest
    updateForm { it.copy(sending = true, error = null) }
    viewModelScope.launch {
      val result =
          repository.value.proposeReplacement(
              form.orderId,
              sheet.item.productId,
              form.name,
              cents,
              photo.bytes,
          )
      if (request != sheetRequest) return@launch
      when (result) {
        is RepositoryResult.Success ->
            state.update { current ->
              current?.copy(
                  form = null,
                  lines =
                      current.lines.map {
                        if (it.orderId != form.orderId) it
                        else
                            it.copy(
                                replacementSent = true,
                                proposedName = form.name.trim(),
                                proposedPriceCents = cents,
                            )
                      },
              )
            }
        is RepositoryResult.Error -> updateForm { it.copy(sending = false, error = result.error) }
      }
    }
  }

  // Edits of the user, ignored while the form is being sent so the sent values stay shown.
  private fun editForm(change: (ReplacementForm) -> ReplacementForm) {
    if (state.value?.form?.sending != true) updateForm(change)
  }

  private fun updateForm(change: (ReplacementForm) -> ReplacementForm) {
    state.update { sheet -> sheet?.form?.let { sheet.copy(form = change(it)) } ?: sheet }
  }

  /**
   * The requester's choice and reference photo for [productId] in order [orderId]. A proposal and
   * its photo are written together, so a stored replacement photo means one was already sent.
   */
  private suspend fun load(orderId: String, quantity: Int, productId: String): ReplacementLine {
    val substitutions = repository.value
    return ReplacementLine(
        orderId = orderId,
        quantity = quantity,
        preference = substitutions.getPreferences(orderId).orFail().preferenceFor(productId),
        referencePhoto =
            substitutions.loadReferencePhoto(orderId, productId).orFail()?.let {
              ReferencePhoto(it)
            },
        replacementSent = substitutions.loadReplacementPhoto(orderId, productId).orFail() != null,
    )
  }

  private class LoadFailure(val error: OrderError) : Exception()

  private fun <T> OrderResult<T>.orFail(): T =
      when (this) {
        is RepositoryResult.Success -> data
        is RepositoryResult.Error -> throw LoadFailure(error)
      }
}
