package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Claude Code: session ended before sign-out (#464); basket saved for
// this account across process death (#620); order intents across force stop (#728).
import android.content.SharedPreferences
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.model.Order
import com.commando.app.model.OrderDraft
import com.commando.app.model.authentication.AuthRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Session-scoped repository and carts, retained on rotation and cleared with the App entry. */
class SessionOrderViewModel(
    val userId: String,
    private val auth: AuthRepository,
    /** Survives process death; only this class and [intents] read or write it. */
    private val savedState: SavedStateHandle,
    /** This device's private store for order intents across force stop and reboot (#728). */
    intentStore: SharedPreferences? = null,
    createRepository: (() -> String?) -> OrderRepository,
) : ViewModel() {
  private var active = true

  /** Ends the session identity while sign-out checks pending writes, so no repository writes. */
  var signingOut = false
  val repository = createRepository(::currentUserId)

  fun currentUserId(): String? =
      auth.currentUser?.uid?.takeIf { active && !signingOut && it == userId }

  val sessionChanges =
      auth.observeAuthState().map { it?.uid?.takeIf { id -> active && id == userId } }

  /** Review's new-order intents for this account, kept beyond its own navigation entry. */
  val intents = OrderIntents(savedState, userId, intentStore)

  /**
   * Review's committed substitution choices by trip, so a retried intent still saves them. They
   * follow the basket: a discarded basket loses them unless its order intent is unsettled.
   */
  val substitutionDrafts = SubstitutionDrafts()

  val isDemo: Boolean
    get() = repository is FakeOrderRepository

  private var sharedDraft: OrderDraftState? = null
  private val editDrafts = mutableMapOf<String, OrderDraftState>()

  /** Separate drafts by persisted order ID so editing cannot replace a new-order basket. */
  fun draftForEdit(order: Order): OrderDraftState {
    check(currentUserId() == order.requesterId) { "Order session has ended" }
    return editDrafts.getOrPut(order.id) {
      OrderDraftState(
          order.tripId,
          OrderDraft(order.tripId, order.items, order.commissionCents),
          order.revision,
      )
    }
  }

  /** Drops a completed or abandoned edit without affecting a new-order basket. */
  fun finishEdit(orderId: String?) {
    orderId?.let(editDrafts::remove)?.clear()
  }

  /** Catalogue and Review must use this same instance, including when returning with Back. */
  fun draftFor(tripId: String): OrderDraftState {
    check(active && auth.currentUser?.uid == userId) { "Order session has ended" }
    return sharedDraft?.also {
      it.startTrip(tripId)
      // Now, not in the collector: a quick return to the old trip must not skip the switch.
      retainSubstitutions(it.draft.value)
    }
        ?: OrderDraftState(tripId).also { draft ->
          sharedDraft = draft
          // Only this account's basket comes back; another account's is never shown (#620).
          savedState.get<ArrayList<String>>(BASKET_KEY)?.toSavedDraft(userId)?.let {
            draft.restore(it.second)
          }
          viewModelScope.launch {
            draft.draft.collect { basket ->
              savedState[BASKET_KEY] = basket.toSavedState(userId)
              retainSubstitutions(basket)
            }
          }
        }
  }

  private fun retainSubstitutions(basket: OrderDraft) =
      substitutionDrafts.retain(basket) { intents[it] != null }

  /**
   * Whether this account has an unsettled new order on [tripId]; its basket stays locked (#620).
   */
  fun pendingIntent(tripId: String): Flow<Boolean> =
      savedState.getStateFlow<ArrayList<String>?>(orderIntentKey(tripId), null).map {
        it?.toSavedDraft(userId)?.second?.tripId == tripId
      }

  private companion object {
    const val BASKET_KEY = "orderBasket"
  }

  override fun onCleared() {
    active = false
    sharedDraft?.clear()
    sharedDraft = null
    editDrafts.values.forEach { it.clear() }
    editDrafts.clear()
    substitutionDrafts.clear()
  }
}
