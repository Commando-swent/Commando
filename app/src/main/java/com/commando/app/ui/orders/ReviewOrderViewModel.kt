package com.commando.app.ui.orders

// AI assistance: OpenAI Codex (order editing); Claude Code (Long CHF formatter, #147; saved order
// intent, #620).
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.*
import com.commando.app.data.repository.OrderError
import com.commando.app.data.repository.OrderRepository
import com.commando.app.data.repository.OrderResult
import com.commando.app.model.*
import java.math.BigDecimal
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

internal fun commissionCents(text: String): Int? =
    text
        .trim()
        .replace(',', '.')
        .takeIf { it.matches(Regex("[0-9]+(\\.[0-9]{1,2})?")) }
        ?.let { runCatching { BigDecimal(it).movePointRight(2).intValueExact() }.getOrNull() }

private const val CENTS_PER_FRANC = 100

/** Formats optional CHF [cents]; a missing amount shows a dash. */
internal fun money(cents: Int?) = cents?.let { money(it.toLong()) } ?: "—"

/** Formats CHF [cents] as `CHF x.yy`; Long, so an order total cannot overflow. */
internal fun money(cents: Long): String =
    String.format(Locale.ROOT, "CHF %d.%02d", cents / CENTS_PER_FRANC, cents % CENTS_PER_FRANC)

data class ReviewOrderState(
    val draft: OrderDraft,
    val commission: String,
    val saving: Boolean = false,
    val error: OrderError? = null,
    val order: Order? = null,
    val tripMatches: Boolean = true,
    val editing: Boolean = false,
    /** Send is refused offline; the basket is kept for an explicit send once back online. */
    val offline: Boolean = false,
    /**
     * The last attempt may have created the order: [draft] is the exact saved intent, locked until
     * a retry with the same ID settles it (docs/offline-writes.md).
     */
    val uncertain: Boolean = false,
) {
  val commissionCents
    get() = commissionCents(commission)

  val productsCents
    get() = runCatching {
      draft.items.fold(0) { sum, item ->
        require(item.quantity > 0 && item.unitPriceCents >= 0)
        Math.addExact(sum, Math.multiplyExact(item.unitPriceCents, item.quantity))
      }
    }
        .getOrNull()

  val totalCents
    get() = commissionCents?.let { fee ->
      productsCents?.let { runCatching { Math.addExact(it, fee) }.getOrNull() }
    }

  val editable
    get() =
        !saving && order == null && tripMatches && !uncertain && error !is OrderError.AlreadyDecided

  /** An uncertain attempt can only be resent as it was, and only online. */
  val canRetryIntent
    get() = uncertain && !saving && !offline

  val hasTooManyProducts: Boolean
    get() = draft.items.size > MAX_ORDER_PRODUCTS

  val canSubmit
    get() =
        editable &&
            draft.tripId.isNotBlank() &&
            draft.items.isNotEmpty() &&
            !hasTooManyProducts &&
            totalCents != null
}

/**
 * Catalogue and Review receive the SAME draft holder. There is no second editable cart. A new
 * order's intent ID and exact data are saved in [savedState] for [userId] before the first attempt,
 * so a retry after an uncertain result or process death never creates a second order (#620).
 */
class ReviewOrderViewModel(
    private val repository: OrderRepository,
    private val shared: OrderDraftState,
    private val editOrderId: String? = null,
    private val savedState: SavedStateHandle,
    private val userId: String? = null,
    private val online: StateFlow<Boolean> = MutableStateFlow(true),
    private val newIntentId: () -> String = repository::newOrderId,
) : ViewModel() {
  private val expectedRevision =
      if (editOrderId != null) requireNotNull(shared.expectedRevision) else null
  private val initial = shared.draft.value
  private val tripId = initial.tripId
  /** One intent per trip, so an uncertain order is still there when its trip is reopened. */
  private val intentKey = orderIntentKey(tripId)

  /** Another account's intent, another trip's or an unreadable one is not this user's to resend. */
  private var intent: Pair<String, OrderDraft>? =
      userId
          ?.takeIf { editOrderId == null }
          ?.let { owner -> savedState.get<ArrayList<String>>(intentKey)?.toSavedDraft(owner) }
          ?.takeIf { it.second.tripId == tripId }
    set(value) {
      field = value
      // An edit never owns this key: it must not erase the trip's uncertain new order.
      if (editOrderId != null) return
      savedState[intentKey] = userId?.let { owner ->
        value?.let { (id, d) -> d.toSavedState(owner, id) }
      }
    }

  private val form =
      MutableStateFlow(
          (intent?.second ?: initial).let { draft ->
            ReviewOrderState(
                draft,
                money(draft.commissionCents).removePrefix("CHF "),
                editing = editOrderId != null,
                offline = !online.value,
                uncertain = intent != null,
                error = intent?.let { OrderError.Unknown },
            )
          }
      )
  val uiState = form.asStateFlow()

  init {
    viewModelScope.launch {
      shared.draft.collect { draft ->
        form.update { state ->
          state.copy(
              draft = if (state.order == null && !state.uncertain) draft else state.draft,
              tripMatches = draft.tripId == tripId,
          )
        }
      }
    }
    viewModelScope.launch { online.collect { up -> form.update { it.copy(offline = !up) } } }
  }

  fun updateCommission(value: String) {
    if (!editable()) return
    form.update { it.copy(commission = value, error = null) }
    commissionCents(value)?.let(shared::updateCommission)
  }

  fun changeQuantity(productId: String, delta: Int) {
    if (!editable() || (delta != -1 && delta != 1)) return
    val item = shared.draft.value.items.find { it.productId == productId } ?: return
    if (delta == 1 && item.quantity == Int.MAX_VALUE) return
    shared.updateQuantity(productId, item.quantity + delta)
    form.update { it.copy(error = null) }
  }

  /** Sends on an explicit tap only; reconnecting never sends, even a restored intent. */
  fun submit() {
    val state = form.value
    if (state.saving || state.order != null || !state.tripMatches) return
    val (id, input) = intent ?: newAttempt(state) ?: return
    // The repository never queues an order offline either; this only avoids a doomed attempt.
    if (!online.value) return
    if (editOrderId == null) intent = id to input
    form.value = state.copy(saving = true, error = null)
    viewModelScope.launch { send(id, input) }
  }

  /** A first attempt from the current basket, or null when it cannot be sent. */
  private fun newAttempt(state: ReviewOrderState): Pair<String, OrderDraft>? {
    if (!editable()) return null
    val current = state.copy(draft = shared.draft.value)
    if (!current.canSubmit) return null
    return (if (editOrderId == null) newIntentId() else "") to
        current.draft.copy(commissionCents = checkNotNull(current.commissionCents))
  }

  private suspend fun send(id: String, input: OrderDraft) {
    try {
      when (
          val result =
              if (editOrderId == null) repository.createOrder(input, id)
              else repository.editOrder(editOrderId, input, checkNotNull(expectedRevision))
      ) {
        is OrderResult.Success -> {
          intent = null
          if (shared.draft.value == input) shared.clear()
          form.update { it.copy(order = result.data, draft = input, uncertain = false) }
        }
        is OrderResult.Error -> settle(result.error)
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      settle(OrderError.Unknown)
    } finally {
      form.update { it.copy(saving = false) }
    }
  }

  /** Network and unknown failures may follow a commit, so the intent stays; others release it. */
  private fun settle(error: OrderError) {
    val uncertain =
        intent != null && (error == OrderError.Unknown || error == OrderError.NetworkError)
    if (!uncertain) intent = null
    form.update {
      // A released intent unlocks the basket as it now is.
      it.copy(
          error = error,
          uncertain = uncertain,
          draft = if (uncertain || !it.uncertain) it.draft else shared.draft.value,
      )
    }
  }

  private fun editable() = form.value.editable && shared.draft.value.tripId == tripId
}
