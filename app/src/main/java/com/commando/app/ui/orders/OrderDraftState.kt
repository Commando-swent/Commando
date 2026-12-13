package com.commando.app.ui.orders

// AI assistance: Claude Code (saved draft format, #620; durable intents, #728); OpenAI Codex
// (package sizes, #676).
import android.content.SharedPreferences
import androidx.lifecycle.SavedStateHandle
import com.commando.app.model.OrderDraft
import com.commando.app.model.OrderItem
import com.commando.app.model.isValidOrderItemSizeText
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONException

private const val SAVED_HEADER = 4
private const val LEGACY_ITEM_FIELDS = 4
private const val SAVED_ITEM_FIELDS = 5
// Version marker on the commission field, which was a plain integer in the original format.
private const val SIZED_DRAFT_PREFIX = "v2:"

/** Where Review keeps a new order's intent for [tripId]; the Catalogue watches the same key. */
internal fun orderIntentKey(tripId: String) = "reviewOrderIntent/$tripId"

/**
 * [owner]'s new-order intents, one per trip, kept in [savedState] across process death. Another
 * account's, another trip's or a malformed intent is never returned; a null [owner] keeps nothing.
 *
 * With [durable], each intent is also written synchronously to this account's private preferences
 * before it is returned to the caller, so it survives force stop, swipe-away and reboot (#728); a
 * new process loads them back into [savedState] here, where Catalogue and Review watch them.
 */
class OrderIntents(
    private val savedState: SavedStateHandle,
    private val owner: String?,
    private val durable: SharedPreferences? = null,
) {
  init {
    val prefix = owner?.let { "$it/" }
    if (prefix != null && durable != null) {
      for ((key, value) in durable.all) {
        if (!key.startsWith(prefix) || value !is String) continue
        val tripKey = orderIntentKey(key.removePrefix(prefix))
        if (savedState.get<ArrayList<String>>(tripKey) == null) {
          // toSavedDraft still checks the owner, trip and every field on read.
          value.toStoredRow()?.let { savedState[tripKey] = it }
        }
      }
    }
  }

  operator fun get(tripId: String): Pair<String, OrderDraft>? =
      owner
          ?.let { savedState.get<ArrayList<String>>(orderIntentKey(tripId))?.toSavedDraft(it) }
          ?.takeIf { it.second.tripId == tripId }

  /** Saves the intent ID and its exact data, or removes the trip's intent for null. */
  fun set(tripId: String, intent: Pair<String, OrderDraft>?) {
    val row = owner?.let { o -> intent?.let { (id, draft) -> draft.toSavedState(o, id) } }
    savedState[orderIntentKey(tripId)] = row
    if (owner == null || durable == null) return
    val key = "$owner/$tripId"
    // commit, not apply: the intent must be on disk before the first attempt is sent. A failed
    // write leaves the #620 saved-state behaviour, which is no worse than before.
    durable
        .edit()
        .apply { if (row == null) remove(key) else putString(key, JSONArray(row).toString()) }
        .commit()
  }

  /** Forgets this account's stored intents; called once its sign-out has succeeded. */
  fun clearStored() {
    val prefix = owner?.let { "$it/" } ?: return
    val prefs = durable ?: return
    prefs
        .edit()
        .apply { prefs.all.keys.filter { it.startsWith(prefix) }.forEach(::remove) }
        .commit()
  }
}

private fun String.toStoredRow(): ArrayList<String>? =
    try {
      val array = JSONArray(this)
      ArrayList<String>().apply { for (i in 0 until array.length()) add(array.getString(i)) }
    } catch (_: JSONException) {
      null
    }

/** Flattens [owner], an intent [id] and this draft for a `SavedStateHandle` (#620). */
internal fun OrderDraft.toSavedState(owner: String, id: String = ""): ArrayList<String> {
  val hasPackageSizes = items.any { it.sizeText != null }
  val commission =
      if (hasPackageSizes) SIZED_DRAFT_PREFIX + commissionCents else commissionCents.toString()
  return arrayListOf(owner, id, tripId, commission).apply {
    items.forEach {
      addAll(listOf(it.productId, it.name, it.unitPriceCents.toString(), it.quantity.toString()))
      if (hasPackageSizes) add(it.sizeText.orEmpty())
    }
  }
}

/** Reads [toSavedState] back; another account's or a malformed entry gives null. */
internal fun List<String>.toSavedDraft(owner: String): Pair<String, OrderDraft>? {
  if (size < SAVED_HEADER || this[0] != owner) return null
  val commission = this[3]
  val itemFields =
      if (commission.startsWith(SIZED_DRAFT_PREFIX)) SAVED_ITEM_FIELDS else LEGACY_ITEM_FIELDS
  if ((size - SAVED_HEADER) % itemFields != 0) return null
  val draft = runCatching {
    val items =
        drop(SAVED_HEADER).chunked(itemFields).map { row ->
          val (product, name, price, count) = row
          OrderItem(product, name, price.toInt(), count.toInt(), row.getOrNull(4)?.ifEmpty { null })
        }
    OrderDraft(this[2], items, commission.removePrefix(SIZED_DRAFT_PREFIX).toInt())
  }
      .getOrNull()
  // Only well-formed rows: a basket over the product limit still comes back for Review to flag.
  val wellFormed =
      draft != null &&
          draft.tripId.isNotBlank() &&
          draft.commissionCents >= 0 &&
          draft.items.distinctBy { it.productId }.size == draft.items.size &&
          draft.items.all {
            it.productId.isNotBlank() &&
                it.name.isNotBlank() &&
                it.unitPriceCents >= 0 &&
                it.quantity > 0 &&
                it.sizeText?.isValidOrderItemSizeText() != false
          }
  return if (wellFormed) this[1] to draft else null
}

/** The chain of a catalogue product ID, which is globally unique as `<store>:<number>`. */
internal fun productStoreId(productId: String): String = productId.substringBefore(':')

/** Inject one flow-scoped instance into Catalogue and Review. Clear after successful save only. */
class OrderDraftState(
    tripId: String,
    initial: OrderDraft? = null,
    /** Revision of the order snapshot used to seed this edit; null for a new-order basket. */
    val expectedRevision: Int? = null,
) {
  private val mutableDraft =
      MutableStateFlow(
          initial?.also { require(it.tripId == tripId) }?.copy(items = initial.items.toList())
              ?: OrderDraft(tripId.also { require(it.isNotBlank()) }, emptyList())
      )
  val draft = mutableDraft.asStateFlow()
  private var recovery: OrderDraft? = null

  /** Retains a new-order basket for the next compatible trip chosen after own-trip rejection. */
  fun prepareTripRecovery() {
    recovery = draft.value.takeIf { expectedRevision == null }
  }

  /**
   * Resolves recovery once the catalogue knows the destination's chains. The basket moves only when
   * [storeIds] serves every product, read from its `<store>:<number>` ID; otherwise it stays empty.
   */
  fun recoverForTrip(tripId: String, storeIds: Collection<String>) {
    if (draft.value.tripId != tripId) return
    val pending = recovery ?: return
    recovery = null
    if (pending.items.all { productStoreId(it.productId) in storeIds })
        mutableDraft.value = pending.copy(tripId = tripId)
  }

  /** Restores a basket saved before process death; an edit or another trip is left alone. */
  fun restore(saved: OrderDraft) {
    if (expectedRevision == null && draft.value.tripId == saved.tripId) mutableDraft.value = saved
  }

  /** Reopening the same trip preserves selection; switching trips starts an empty draft. */
  fun startTrip(tripId: String) {
    require(tripId.isNotBlank())
    mutableDraft.update { if (it.tripId == tripId) it else OrderDraft(tripId, emptyList()) }
  }

  /** Adds or replaces a selected snapshot; repeated IDs never create duplicate rows. */
  fun addItem(item: OrderItem) {
    require(item.productId.isNotBlank() && item.name.isNotBlank())
    require(item.unitPriceCents >= 0 && item.quantity > 0)
    editItems { items ->
      if (items.any { it.productId == item.productId })
          items.map { if (it.productId == item.productId) item else it }
      else items + item
    }
  }

  fun updateQuantity(productId: String, quantity: Int) {
    require(quantity >= 0)
    if (quantity == 0) removeProduct(productId)
    else
        editItems { items ->
          items.map { if (it.productId == productId) it.copy(quantity = quantity) else it }
        }
  }

  fun removeProduct(productId: String) = editItems { items ->
    items.filterNot { it.productId == productId }
  }

  fun updateCommission(commissionCents: Int) {
    require(commissionCents >= 0)
    mutableDraft.update { it.copy(commissionCents = commissionCents) }
  }

  fun clear() {
    recovery = null
    mutableDraft.update { OrderDraft(it.tripId, emptyList()) }
  }

  private fun editItems(edit: (List<OrderItem>) -> List<OrderItem>) {
    mutableDraft.update { it.copy(items = Collections.unmodifiableList(edit(it.items))) }
  }
}
