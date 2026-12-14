package com.commando.app.ui.orders

// AI assistance: Claude Code (#728).
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.Order
import com.commando.app.model.OrderDraft
import com.commando.app.model.OrderItem
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * An order intent kept in the device store survives what drops saved state (force stop, swipe-away,
 * reboot): a new process restores it, Retry reconciles it by ID, and another account never sees it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DurableOrderIntentTest {
  private val milk = OrderItem("milk", "Milk", 220, 2)
  private val original = OrderDraft("trip-1", listOf(milk), 150)
  private val fake =
      FakeOrderRepository({ "alice" }, now = { Instant.parse("2030-01-01T12:00:00Z") })
  private val repository = Recorder(fake)
  private val online = MutableStateFlow(true)
  private val vms = ViewModelStore()
  private var models = 0
  private lateinit var prefs: SharedPreferences

  /** Records every creation; [next] may replace the outcome after or instead of the real write. */
  private class Recorder(val fake: FakeOrderRepository) : OrderRepository by fake {
    val ids = mutableListOf<String?>()
    val next = ArrayDeque<suspend (suspend () -> OrderResult<Order>) -> OrderResult<Order>>()

    override suspend fun createOrder(draft: OrderDraft, intentId: String?): OrderResult<Order> {
      ids += intentId
      val write: suspend () -> OrderResult<Order> = { fake.createOrder(draft, intentId) }
      return next.removeFirstOrNull()?.invoke(write) ?: write()
    }
  }

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
    prefs =
        ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("orderIntents", Context.MODE_PRIVATE)
    prefs.edit().clear().commit()
  }

  @After
  fun tearDown() {
    vms.clear()
    Dispatchers.resetMain()
  }

  /** A store whose writes fail without persisting while [failing], as `commit()` may. */
  private class FlakyStore(val real: SharedPreferences) : SharedPreferences by real {
    var failing = false

    override fun edit(): SharedPreferences.Editor {
      val editor = real.edit()
      return if (!failing) editor
      else
          object : SharedPreferences.Editor by editor {
            override fun commit() = false
          }
    }
  }

  /** A fresh process: new saved state, same device store. */
  private fun session(user: String = "alice", store: SharedPreferences = prefs) =
      SessionOrderViewModel(user, FakeAuthRepository(AuthUser(user)), SavedStateHandle(), store) {
            repository
          }
          .also { vms.put("session-${++models}", it as ViewModel) }

  private fun review(
      session: SessionOrderViewModel,
      basket: OrderDraftState,
      newId: () -> String = { "intent-1" },
  ) =
      ReviewOrderViewModel(repository, basket, null, session.intents, online, newId).also {
        vms.put("review-${++models}", it as ViewModel)
      }

  private fun basket() =
      OrderDraftState("trip-1").apply {
        addItem(milk)
        updateCommission(150)
      }

  private fun myOrders() = runBlocking { (fake.getMyOrders() as RepositoryResult.Success).data }

  @Test
  fun forceStopRightAfterTheCommitThenRestartAndRetryLeavesExactlyOneOrder() = runTest {
    // The server commits, then the reply is lost as the process is force-stopped.
    repository.next.addLast { write ->
      write()
      RepositoryResult.Error(OrderError.Unknown)
    }
    review(session(), basket()).submit()
    advanceUntilIdle()
    assertEquals(1, myOrders().size)

    val restarted = session()
    assertTrue(restarted.pendingIntent("trip-1").first())
    val retry = review(restarted, OrderDraftState("trip-1"))
    assertTrue(retry.uiState.value.uncertain)
    assertEquals(original, retry.uiState.value.draft)
    retry.submit()
    advanceUntilIdle()

    val order = myOrders().single()
    assertEquals("intent-1", order.id)
    assertEquals(original.items, order.items)
    assertEquals(listOf<String?>("intent-1", "intent-1"), repository.ids)
    assertEquals(order, retry.uiState.value.order)
    assertNull(restarted.intents["trip-1"])
    assertFalse(prefs.contains("alice/trip-1"))
  }

  @Test
  fun anUnsentIntentIsRetriedOnceWithItsOriginalId() = runTest {
    repository.next.addLast { RepositoryResult.Error(OrderError.NetworkError) }
    review(session(), basket()).submit()
    advanceUntilIdle()
    assertTrue(myOrders().isEmpty())

    review(session(), OrderDraftState("trip-1")).submit()
    advanceUntilIdle()

    assertEquals("intent-1", myOrders().single().id)
    assertEquals(listOf<String?>("intent-1", "intent-1"), repository.ids)
  }

  @Test
  fun anotherAccountNeverSeesOrSendsTheStoredIntent() = runTest {
    repository.next.addLast { RepositoryResult.Error(OrderError.Unknown) }
    review(session(), basket()).submit()
    advanceUntilIdle()

    val bob = session("bob")
    assertNull(bob.intents["trip-1"])
    assertFalse(bob.pendingIntent("trip-1").first())
    assertFalse(review(bob, OrderDraftState("trip-1")).uiState.value.uncertain)
    assertEquals(listOf<String?>("intent-1"), repository.ids)
    assertTrue(prefs.contains("alice/trip-1"))
  }

  @Test
  fun signOutForgetsOnlyThatAccountsStoredIntents() {
    session("alice").intents.set("trip-1", "intent-a" to original)
    session("bob").intents.set("trip-1", "intent-b" to original)

    session("alice").intents.clearStored()

    assertNull(session("alice").intents["trip-1"])
    assertEquals("intent-b" to original, session("bob").intents["trip-1"])
  }

  @Test
  fun malformedOrForeignStoredRowsAreIgnored() {
    prefs
        .edit()
        .putString("alice/trip-1", "not json")
        .putString("alice/trip-2", "[\"bob\",\"x\",\"trip-2\",\"0\"]")
        .commit()

    val alice = session()

    assertNull(alice.intents["trip-1"])
    assertNull(alice.intents["trip-2"])
  }

  @Test
  fun aFailedDurableWriteSendsNothingAndTheNextAttemptKeepsItsId() = runTest {
    val store = FlakyStore(prefs).apply { failing = true }
    val ids = ArrayDeque(listOf("intent-1", "intent-2"))
    val vm = review(session(store = store), basket()) { ids.removeFirst() }

    vm.submit()
    advanceUntilIdle()
    assertTrue(repository.ids.isEmpty())
    assertFalse(prefs.contains("alice/trip-1"))
    assertFalse(vm.uiState.value.uncertain)
    assertEquals(OrderError.Unknown, vm.uiState.value.error)

    store.failing = false
    vm.submit()
    advanceUntilIdle()

    assertEquals(listOf<String?>("intent-1"), repository.ids)
    assertEquals("intent-1", myOrders().single().id)
  }

  @Test
  fun aNewerStoredIntentWinsOverAnOlderSavedStateSnapshot() {
    val older = SavedStateHandle()
    OrderIntents(older, "alice", prefs).set("trip-1", "old-intent" to original)
    OrderIntents(SavedStateHandle(), "alice", prefs).set("trip-1", "new-intent" to original)

    assertEquals("new-intent" to original, OrderIntents(older, "alice", prefs)["trip-1"])
  }

  @Test
  fun aClearedIntentIsNotBroughtBackByAnOlderSavedStateSnapshot() {
    val older = SavedStateHandle()
    OrderIntents(older, "alice", prefs).set("trip-1", "old-intent" to original)
    OrderIntents(SavedStateHandle(), "alice", prefs).set("trip-1", null)

    assertNull(OrderIntents(older, "alice", prefs)["trip-1"])
  }

  @Test
  fun anIntentSavedBeforeTheStoreExistedIsKept() {
    val legacy =
        SavedStateHandle(
            mapOf(orderIntentKey("trip-1") to original.toSavedState("alice", "legacy-intent"))
        )

    assertEquals("legacy-intent" to original, OrderIntents(legacy, "alice", prefs)["trip-1"])
    assertTrue(prefs.contains("alice/trip-1"))
  }
}
