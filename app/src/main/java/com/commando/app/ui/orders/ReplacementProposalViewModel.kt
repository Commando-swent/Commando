package com.commando.app.ui.orders

// AI assistance: Claude Code.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.OrderError
import com.commando.app.data.repository.OrderRepository
import com.commando.app.data.repository.OrderResult
import com.commando.app.data.repository.SubstitutionRepository
import com.commando.app.model.MAX_REPLACEMENT_NAME_LENGTH
import com.commando.app.model.OrderStatus
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.SubstitutionPreference
import com.commando.app.model.isValidReplacement
import com.commando.app.model.preferenceFor
import com.commando.app.model.statusAt
import java.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * One accepted order containing the unavailable product, as the Commando sees it: the requester's
 * [preference] and [referencePhoto], the [originalUnitPriceCents] they paid, and the replacement
 * already proposed for it, if any ([proposalName], [proposalPriceCents], [status]).
 */
data class ReplacementLine(
    val orderId: String,
    val quantity: Int,
    val originalUnitPriceCents: Int,
    val preference: SubstitutionPreference,
    val referencePhoto: ReferencePhoto? = null,
    val proposalName: String? = null,
    val proposalPriceCents: Int? = null,
    val status: ReplacementStatus? = null,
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
 * The open "unavailable" sheet of [productId] ([itemName]): its [lines] once loaded, the load
 * [error], and the open [form].
 */
data class ReplacementSheetState(
    val productId: String,
    val itemName: String,
    val loading: Boolean = true,
    val lines: List<ReplacementLine> = emptyList(),
    val error: OrderError? = null,
    val form: ReplacementForm? = null,
)

/**
 * The replacement's price in cents when [form] can be sent for [line]: a photo is ready, the name
 * is valid, and the price is at most what the requester paid, as the rules require for paid orders.
 */
fun ReplacementForm.sendablePriceCents(line: ReplacementLine): Int? {
  if (photo == null || preparingPhoto || sending) return null
  // Same CHF parsing as the commission ("2.5" or "2,50").
  val cents = commissionCents(price) ?: return null
  return cents.takeIf { isValidReplacement(name.trim(), it) && it <= line.originalUnitPriceCents }
}

/**
 * Lets the trip owner of [tripId] mark a checklist item as unavailable and propose a replacement to
 * each accepted order that asked to be asked first (#655). [repository] is resolved only when a
 * sheet opens; [encodePhoto] turns a picked photo into a stored JPEG and throws when it cannot.
 * Opening or closing a sheet drops the late results of the previous one.
 */
class ReplacementProposalViewModel(
    private val orderRepository: OrderRepository,
    private val repository: Lazy<SubstitutionRepository>,
    private val tripId: String,
    private val encodePhoto: suspend (ProfilePhotoSource) -> ByteArray,
    private val clock: Clock = Clock.systemUTC(),
) : ViewModel() {
  private val state = MutableStateFlow<ReplacementSheetState?>(null)

  /** The open sheet, or null when none is open. */
  val uiState: StateFlow<ReplacementSheetState?> = state.asStateFlow()

  // Bumped by opening and closing a sheet, so a late load or send of the previous one is dropped.
  private var sheetRequest = 0
  // Bumped by every pick and by opening or closing a form, so a late encoding is dropped.
  private var photoRequest = 0

  /** Opens, or reloads, the sheet of [productId] named [itemName] and loads its orders. */
  fun open(productId: String, itemName: String) {
    val request = ++sheetRequest
    photoRequest++
    state.value = ReplacementSheetState(productId, itemName)
    viewModelScope.launch {
      val result =
          try {
            OrderResult.Success(loadLines(productId))
          } catch (failure: LoadFailure) {
            OrderResult.Error(failure.error)
          }
      if (request != sheetRequest) return@launch
      state.update {
        it?.copy(
            loading = false,
            lines = (result as? OrderResult.Success)?.data.orEmpty(),
            error = (result as? OrderResult.Error)?.error,
        )
      }
    }
  }

  /** Reloads the open sheet, e.g. to see whether the requester answered. */
  fun refresh() {
    state.value?.let { open(it.productId, it.itemName) }
  }

  /** Closes the sheet and drops its pending results. */
  fun close() {
    sheetRequest++
    photoRequest++
    state.value = null
  }

  /** Opens an empty replacement form for [orderId]. */
  fun startProposal(orderId: String) {
    photoRequest++
    state.update { it?.copy(form = ReplacementForm(orderId)) }
  }

  /** Closes the form without sending. */
  fun cancelProposal() {
    photoRequest++
    state.update { it?.copy(form = null) }
  }

  /** Sets the replacement name, cut at [MAX_REPLACEMENT_NAME_LENGTH]. */
  fun setName(name: String) = updateForm { it.copy(name = name.take(MAX_REPLACEMENT_NAME_LENGTH)) }

  /** Sets the replacement price as typed. */
  fun setPrice(price: String) = updateForm { it.copy(price = price) }

  /**
   * Prepares the camera or gallery [source] as the replacement photo. The previous photo stays
   * until the new one is ready; if it cannot be used, the form reports it.
   */
  fun attachPhoto(source: ProfilePhotoSource) {
    if (state.value?.form == null) return
    val request = ++photoRequest
    updateForm { it.copy(preparingPhoto = true, photoFailed = false) }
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
      updateForm {
        it.copy(photo = photo ?: it.photo, preparingPhoto = false, photoFailed = photo == null)
      }
    }
  }

  /**
   * Sends the form once it is valid; the sheet then reloads to show the proposal. A failed send
   * keeps the form so the Commando can retry.
   */
  fun send() {
    val sheet = state.value ?: return
    val form = sheet.form ?: return
    val line = sheet.lines.firstOrNull { it.orderId == form.orderId } ?: return
    val cents = form.sendablePriceCents(line) ?: return
    val photo = form.photo ?: return
    val request = sheetRequest
    updateForm { it.copy(sending = true, error = null) }
    viewModelScope.launch {
      val result =
          repository.value.proposeReplacement(
              form.orderId,
              sheet.productId,
              form.name,
              cents,
              photo.bytes,
          )
      if (request != sheetRequest) return@launch
      when (result) {
        is OrderResult.Success -> open(sheet.productId, sheet.itemName)
        is OrderResult.Error -> updateForm { it.copy(sending = false, error = result.error) }
      }
    }
  }

  private fun updateForm(change: (ReplacementForm) -> ReplacementForm) {
    state.update { sheet -> sheet?.form?.let { sheet.copy(form = change(it)) } ?: sheet }
  }

  /**
   * The accepted orders of the trip containing [productId], oldest first, with their substitution
   * data. Proposals are only accepted while an order is ACCEPTED, so other orders are left out.
   */
  private suspend fun loadLines(productId: String): List<ReplacementLine> {
    val substitutions = repository.value
    val now = clock.instant()
    return orderRepository
        .getOrdersForTrip(tripId)
        .orFail()
        .filter { it.tripId == tripId && it.status == OrderStatus.ACCEPTED }
        .sortedWith(compareBy({ it.createdAt }, { it.id }))
        .mapNotNull { order ->
          val item = order.items.firstOrNull { it.productId == productId } ?: return@mapNotNull null
          val proposal = substitutions.getReplacements(order.id).orFail()[productId]
          ReplacementLine(
              orderId = order.id,
              quantity = item.quantity,
              originalUnitPriceCents = item.unitPriceCents,
              preference = substitutions.getPreferences(order.id).orFail().preferenceFor(productId),
              referencePhoto =
                  substitutions.loadReferencePhoto(order.id, productId).orFail()?.let {
                    ReferencePhoto(it)
                  },
              proposalName = proposal?.name,
              proposalPriceCents = proposal?.unitPriceCents,
              status = proposal?.statusAt(now),
          )
        }
  }

  private class LoadFailure(val error: OrderError) : Exception()

  private fun <T> OrderResult<T>.orFail(): T =
      when (this) {
        is OrderResult.Success -> data
        is OrderResult.Error -> throw LoadFailure(error)
      }
}
