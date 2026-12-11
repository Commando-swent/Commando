package com.commando.app.ui.orders

// AI assistance: Claude Code (independent tests, #620).
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.model.Order
import com.commando.app.model.OrderDraft
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The new-order basket comes back from saved state only for its account and trip. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionOrderBasketTest {
  private val time = Instant.parse("2030-01-01T12:00:00Z")
  private val milk = OrderItem("milk", "Milk", 220, 2)
  private val bread = OrderItem("bread", "Bread", 300, 1)
  private val saved = SavedStateHandle()
  private val store = ViewModelStore()
  private var count = 0

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    store.clear()
    Dispatchers.resetMain()
  }

  private fun session(user: String = "alice") =
      SessionOrderViewModel(user, FakeAuthRepository(AuthUser(user)), saved) {
            FakeOrderRepository(it, now = { time })
          }
          .also { store.put("session-${++count}", it) }

  @Test
  fun sameAccountAndTripGetsTheBasketBack() = runTest {
    session().draftFor("trip-1").apply {
      addItem(milk)
      addItem(bread)
      updateCommission(250)
    }
    advanceUntilIdle()
    val restored = session().draftFor("trip-1")
    assertEquals(OrderDraft("trip-1", listOf(milk, bread), 250), restored.draft.value)
  }

  @Test
  fun anotherAccountNeverSeesTheBasket() = runTest {
    session().draftFor("trip-1").addItem(milk)
    advanceUntilIdle()
    val other = session("bob").draftFor("trip-1")
    assertTrue(other.draft.value.items.isEmpty())
  }

  @Test
  fun anotherTripStartsEmpty() = runTest {
    session().draftFor("trip-1").addItem(milk)
    advanceUntilIdle()
    assertTrue(session().draftFor("trip-2").draft.value.items.isEmpty())
  }

  @Test
  fun editDraftsAreNeitherRestoredNorSaved() = runTest {
    val first = session()
    first.draftFor("trip-1").addItem(milk)
    advanceUntilIdle()
    val placed = Order("placed", "trip-1", "alice", listOf(bread), 90, OrderStatus.PENDING, time)
    first.draftForEdit(placed).updateQuantity("bread", 4)
    advanceUntilIdle()
    val next = session()
    assertEquals(listOf(bread), next.draftForEdit(placed).draft.value.items)
    assertEquals(listOf(milk), next.draftFor("trip-1").draft.value.items)
  }

  @Test
  fun aClearedBasketIsNotRestored() = runTest {
    val basket = session().draftFor("trip-1")
    basket.addItem(milk)
    advanceUntilIdle()
    basket.clear()
    advanceUntilIdle()
    assertTrue(session().draftFor("trip-1").draft.value.items.isEmpty())
  }

  /**
   * The catalogue lets a basket exceed the order limit (Review then asks to remove products), so
   * such a basket is still the user's and must survive process death like any other (#620).
   */
  @Test
  fun aBasketOverTheProductLimitIsStillRestored() = runTest {
    val items = (1..6).map { OrderItem("p$it", "Product $it", 100, 1) }
    session().draftFor("trip-1").apply { items.forEach(::addItem) }
    advanceUntilIdle()
    assertEquals(items, session().draftFor("trip-1").draft.value.items)
  }

  /** The Catalogue's lock follows this account's saved intent for that trip only (#620). */
  @Test
  fun pendingIntentFollowsTheSavedIntentOfThisAccountAndTrip() = runTest {
    val draft = OrderDraft("trip-1", listOf(milk), 150)
    assertEquals(false, session().pendingIntent("trip-1").first())
    saved[orderIntentKey("trip-1")] = draft.toSavedState("alice", "intent-1")
    assertEquals(true, session().pendingIntent("trip-1").first())
    assertEquals(false, session().pendingIntent("trip-2").first())
    assertEquals(false, session("bob").pendingIntent("trip-1").first())
    // A saved entry naming another trip never locks this one.
    saved[orderIntentKey("trip-2")] = draft.toSavedState("alice", "intent-1")
    assertEquals(false, session().pendingIntent("trip-2").first())
    saved[orderIntentKey("trip-1")] = null
    assertEquals(false, session().pendingIntent("trip-1").first())
  }
}
