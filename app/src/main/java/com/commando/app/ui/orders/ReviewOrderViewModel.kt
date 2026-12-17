package com.commando.app.ui.orders

// AI assistance: OpenAI Codex (order editing); Claude Code (Long CHF formatter, #147; saved order
// intent, #620).
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.model.*
import com.commando.app.ui.common.runUiOperation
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
    val products: Map<String, Product> = emptyMap(),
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
 * order's intent ID and exact data are saved in [intents] before the first attempt, so a retry
 * after an uncertain result or process death never creates a second order (#620).
 */
class ReviewOrderViewModel(
    private val repository: OrderRepository,
    private val shared: OrderDraftState,
    private val editOrderId: String? = null,
    private val intents: OrderIntents,
    private val online: StateFlow<Boolean> = MutableStateFlow(true),
    private val newIntentId: () -> String = repository::newOrderId,
    private val loadProducts: (suspend (List<String>) -> List<Product>)? = null,
) : ViewModel() {
  private val expectedRevision =
      if (editOrderId != null) requireNotNull(shared.expectedRevision) else null
  private val initial = shared.draft.value
  private val tripId = initial.tripId
  /** One intent per trip, so an uncertain order is still there when its trip is reopened. */
  private var intent: Pair<String, OrderDraft>? = if (editOrderId == null) intents[tripId] else null

  /** An ID whose intent could not be stored, so nothing was sent; the next attempt reuses it. */
  private var unsavedId: String? = null

  private fun release() {
    intent = null
    // An edit never owns this key: it must not erase the trip's uncertain new order.
    if (editOrderId == null) intents.set(tripId, null)
  }

  private val form =
      MutableStateFlow(
          (intent?.second ?: initial).let { draft ->
            ReviewOrderState(
                draft,
                money(draft.commissionCents).removePrefix("CHF "),
                editing = editOrderId != null,
                products = shared.previewProducts(draft),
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
          val displayed = if (state.order == null && !state.uncertain) draft else state.draft
          state.copy(
              draft = displayed,
              tripMatches = draft.tripId == tripId,
              products = shared.previewProducts(displayed),
          )
        }
      }
    }
    viewModelScope.launch { online.collect { up -> form.update { it.copy(offline = !up) } } }
    loadProducts?.let { lookup -> viewModelScope.launch { hydratePreviews(lookup) } }
  }

  private suspend fun hydratePreviews(lookup: suspend (List<String>) -> List<Product>) {
    val attempted = mutableSetOf<String>()
    uiState
        .map { state ->
          if (state.offline || !state.tripMatches || state.order != null) emptyList()
          else state.draft.items.map(OrderItem::productId).filterNot(state.products::containsKey)
        }
        .distinctUntilChanged()
        .collect { ids ->
          val missing = ids.filter(attempted::add)
          if (missing.isEmpty()) return@collect
          val products = runUiOperation(onFailure = { emptyList() }) { lookup(missing) }
          val current = form.value
          if (shared.draft.value.tripId == tripId && current.order == null) {
            val active = current.draft.items.mapTo(mutableSetOf(), OrderItem::productId)
            shared.rememberPreviewProducts(products.filter { it.id in active && it.id in missing })
            form.update { it.copy(products = shared.previewProducts(it.draft)) }
          }
        }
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
    if (editOrderId == null) {
      // #728: nothing is sent until the exact intent is stored; a later attempt keeps this ID.
      if (!intents.set(tripId, id to input)) {
        unsavedId = id
        form.update { it.copy(error = OrderError.Unknown) }
        return
      }
      unsavedId = null
      intent = id to input
    }
    form.value = state.copy(saving = true, error = null)
    viewModelScope.launch { send(id, input) }
  }

  /** A first attempt from the current basket, or null when it cannot be sent. */
  private fun newAttempt(state: ReviewOrderState): Pair<String, OrderDraft>? {
    if (!editable()) return null
    val current = state.copy(draft = shared.draft.value)
    if (!current.canSubmit) return null
    return (if (editOrderId == null) unsavedId ?: newIntentId() else "") to
        current.draft.copy(commissionCents = checkNotNull(current.commissionCents))
  }

  private suspend fun send(id: String, input: OrderDraft) {
    try {
      when (
          val result =
              if (editOrderId == null) repository.createOrder(input, id)
              else repository.editOrder(editOrderId, input, checkNotNull(expectedRevision))
      ) {
        is RepositoryResult.Success -> {
          release()
          if (shared.draft.value == input) shared.clear()
          form.update { it.copy(order = result.data, draft = input, uncertain = false) }
        }
        is RepositoryResult.Error -> settle(result.error)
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
    val released = intent
    val uncertain =
        released != null && (error == OrderError.Unknown || error == OrderError.NetworkError)
    if (!uncertain) release()
    // Another trip may have emptied the basket meanwhile: give the released items back, never over
    // a basket built since.
    val basket = shared.draft.value
    if (!uncertain && released != null && basket.tripId == tripId && basket.items.isEmpty()) {
      shared.restore(released.second)
    }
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
