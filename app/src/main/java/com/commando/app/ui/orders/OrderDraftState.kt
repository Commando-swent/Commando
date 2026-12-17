package com.commando.app.ui.orders

// AI assistance: Claude Code (saved draft format, #620; durable intents, #728); OpenAI Codex
// (package sizes, #676).
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.lifecycle.SavedStateHandle
import com.commando.app.model.OrderDraft
import com.commando.app.model.OrderItem
import com.commando.app.model.Product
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
 * With [durable], this account's private preferences are the record (#728): [set] writes them
 * synchronously first and reports failure, so nothing is sent before the exact intent is on disk. A
 * new process loads them into [savedState], where Catalogue and Review watch them; an older
 * saved-state snapshot never overrides them nor brings back an intent they no longer hold.
 */
class OrderIntents(
    private val savedState: SavedStateHandle,
    private val owner: String?,
    private val durable: SharedPreferences? = null,
) {
  init {
    if (owner != null && durable != null) reconcile(owner, durable)
  }

  private fun reconcile(owner: String, durable: SharedPreferences) {
    val prefix = "$owner/"
    val stored =
        durable.all.mapNotNull { (key, value) ->
          if (key.startsWith(prefix) && value is String) key.removePrefix(prefix) to value else null
        }
    val saved =
        savedState
            .keys()
            .filter { it.startsWith(orderIntentKey("")) }
            .map { it.removePrefix(orderIntentKey("")) }
            .filter { this[it] != null }
    val tracked = durable.contains("$owner$TRACKED_SUFFIX")
    // commit = true: the marker and any migrated row are on disk before Review can send.
    durable.edit(commit = true) {
      // First run with the store: an intent saved only in saved state (#620) is migrated.
      if (!tracked) {
        saved
            .filter { trip -> stored.none { it.first == trip } }
            .forEach { trip ->
              putString(
                  prefix + trip,
                  JSONArray(savedState.get<ArrayList<String>>(orderIntentKey(trip))).toString(),
              )
            }
      }
      putBoolean("$owner$TRACKED_SUFFIX", true)
    }
    // The store is the record: drop saved-state intents it does not hold, then load its rows.
    if (tracked)
        saved
            .filter { trip -> stored.none { it.first == trip } }
            .forEach { savedState[orderIntentKey(it)] = null }
    // toSavedDraft still checks the owner, trip and every field on read.
    stored.forEach { (trip, value) ->
      value.toStoredRow()?.let { savedState[orderIntentKey(trip)] = it }
    }
  }

  operator fun get(tripId: String): Pair<String, OrderDraft>? =
      owner
          ?.let { savedState.get<ArrayList<String>>(orderIntentKey(tripId))?.toSavedDraft(it) }
          ?.takeIf { it.second.tripId == tripId }

  /**
   * Saves the intent ID and its exact data, or removes the trip's intent for null. With [durable],
   * the disk write comes first: false means it failed and nothing changed, so the caller must not
   * send this intent yet.
   */
  fun set(tripId: String, intent: Pair<String, OrderDraft>?): Boolean {
    val row = owner?.let { o -> intent?.let { (id, draft) -> draft.toSavedState(o, id) } }
    if (owner != null && durable != null) {
      val key = "$owner/$tripId"
      // commit, not apply: the intent must be on disk before the first attempt is sent.
      val written =
          durable
              .edit()
              .apply { if (row == null) remove(key) else putString(key, JSONArray(row).toString()) }
              .commit()
      if (!written && row != null) return false
    }
    savedState[orderIntentKey(tripId)] = row
    return true
  }

  /** Forgets this account's stored intents; called once its sign-out has succeeded. */
  fun clearStored() {
    val prefix = owner?.let { "$it/" } ?: return
    val prefs = durable ?: return
    prefs.edit(commit = true) { prefs.all.keys.filter { it.startsWith(prefix) }.forEach(::remove) }
  }

  private companion object {
    /** Marks that the store is this account's record; not a trip key, which uses "/". */
    const val TRACKED_SUFFIX = "#tracked"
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

  // Display data stays with this basket and is never sent with the order.
  private val catalogue = mutableMapOf<String, Product>()

  internal fun addProduct(product: Product) {
    catalogue[product.id] = product
    addItem(
        OrderItem(
            product.id,
            product.name,
            product.priceCents,
            1,
            product.sizeText?.takeIf(String::isValidOrderItemSizeText),
        )
    )
  }

  internal fun previewProducts(draft: OrderDraft): Map<String, Product> =
      draft.items.mapNotNull { item -> catalogue[item.productId] }.associateBy(Product::id)

  internal fun rememberPreviewProducts(products: List<Product>) {
    products.forEach { catalogue.putIfAbsent(it.id, it) }
  }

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

  fun removeProduct(productId: String) {
    catalogue.remove(productId)
    editItems { items -> items.filterNot { it.productId == productId } }
  }

  fun updateCommission(commissionCents: Int) {
    require(commissionCents >= 0)
    mutableDraft.update { it.copy(commissionCents = commissionCents) }
  }

  fun clear() {
    catalogue.clear()
    recovery = null
    mutableDraft.update { OrderDraft(it.tripId, emptyList()) }
  }

  private fun editItems(edit: (List<OrderItem>) -> List<OrderItem>) {
    mutableDraft.update { it.copy(items = Collections.unmodifiableList(edit(it.items))) }
  }
}
