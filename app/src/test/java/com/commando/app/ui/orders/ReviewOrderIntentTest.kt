package com.commando.app.ui.orders

// AI assistance: Claude Code (independent tests, #620).
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.Order
import com.commando.app.model.OrderDraft
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A new order's intent survives an uncertain result and a new ViewModel reading the same saved
 * state, only for its account and trip, and is never sent without an explicit tap online.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewOrderIntentTest {
  private val time = Instant.parse("2030-01-01T12:00:00Z")
  private val milk = OrderItem("milk", "Milk", 220, 2)
  private val bread = OrderItem("bread", "Bread", 300, 1)
  private val key = "reviewOrderIntent/trip-1"
  private var user: String? = "alice"
  private val fake = FakeOrderRepository({ user }, now = { time })
  private val repository = Recorder(fake)
  private val saved = SavedStateHandle()
  private val online = MutableStateFlow(true)
  private val store = ViewModelStore()
  private var ids = 0
  private var models = 0

  /** Records every creation; [next] may replace the outcome after or instead of the real write. */
  private class Recorder(val fake: FakeOrderRepository) : OrderRepository by fake {
    val calls = mutableListOf<Pair<OrderDraft, String?>>()
    var gate: CompletableDeferred<Unit>? = null
    val next = ArrayDeque<suspend (suspend () -> OrderResult<Order>) -> OrderResult<Order>>()

    override suspend fun createOrder(draft: OrderDraft, intentId: String?): OrderResult<Order> {
      calls += draft to intentId
      gate?.await()
      val write: suspend () -> OrderResult<Order> = { fake.createOrder(draft, intentId) }
      return next.removeFirstOrNull()?.invoke(write) ?: write()
    }
  }

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    store.clear()
    Dispatchers.resetMain()
  }

  private fun basket(trip: String = "trip-1") =
      OrderDraftState(trip).apply {
        addItem(milk)
        updateCommission(150)
      }

  private fun review(
      shared: OrderDraftState,
      owner: String? = "alice",
      editId: String? = null,
  ): ReviewOrderViewModel =
      ReviewOrderViewModel(
              repository,
              shared,
              editId,
              OrderIntents(saved, owner),
              online,
              newIntentId = { "intent-${++ids}" },
          )
          .also { store.put("review-${++models}", it as ViewModel) }

  private val original = OrderDraft("trip-1", listOf(milk), 150)

  private fun committedThenLost(error: OrderError) =
      repository.next.addLast { write ->
        write()
        RepositoryResult.Error(error)
      }

  private fun failedBeforeWrite(error: OrderError) =
      repository.next.addLast { RepositoryResult.Error(error) }

  private fun myOrders() =
      kotlinx.coroutines.runBlocking { (fake.getMyOrders() as RepositoryResult.Success).data }

  @Test
  fun intentIsSavedBeforeTheFirstAttemptInTheFlatFormat() = runTest {
    repository.gate = CompletableDeferred()
    val vm = review(basket())
    vm.submit()
    advanceUntilIdle()
    assertEquals(
        listOf("alice", "intent-1", "trip-1", "150", "milk", "Milk", "220", "2"),
        saved.get<ArrayList<String>>(key),
    )
    assertTrue(vm.uiState.value.saving)
    repository.gate!!.complete(Unit)
    advanceUntilIdle()
    assertNull(saved.get<ArrayList<String>>(key))
  }

  @Test
  fun newInstanceRestoresTheIntentForTheSameAccountAndTripAndRetriesItExactly() = runTest {
    committedThenLost(OrderError.Unknown)
    val shared = basket()
    review(shared).submit()
    advanceUntilIdle()
    // The basket changes before the screen is rebuilt, for example after process death.
    shared.addItem(bread)
    val restored = review(shared)
    advanceUntilIdle()
    val state = restored.uiState.value
    assertTrue(state.uncertain)
    assertFalse(state.editable)
    assertEquals(original, state.draft)
    restored.submit()
    advanceUntilIdle()
    assertEquals(listOf(original to "intent-1", original to "intent-1"), repository.calls)
    assertEquals("intent-1", restored.uiState.value.order?.id)
    assertEquals(1, myOrders().size)
    assertNull(saved.get<ArrayList<String>>(key))
    // The changed basket is another purchase: it is not cleared.
    assertEquals(listOf(milk, bread), shared.draft.value.items)
  }

  @Test
  fun anotherAccountNeverSeesOrResendsTheIntent() = runTest {
    failedBeforeWrite(OrderError.NetworkError)
    review(basket()).submit()
    advanceUntilIdle()
    val savedIntent = saved.get<ArrayList<String>>(key)
    user = "bob"
    val other = review(basket().apply { addItem(bread) }, owner = "bob")
    advanceUntilIdle()
    assertFalse(other.uiState.value.uncertain)
    assertNull(other.uiState.value.error)
    assertEquals(listOf(milk, bread), other.uiState.value.draft.items)
    assertEquals(savedIntent, saved.get<ArrayList<String>>(key))
    other.submit()
    advanceUntilIdle()
    assertEquals("intent-2", repository.calls.last().second)
    assertEquals("bob", other.uiState.value.order?.requesterId)
  }

  @Test
  fun anotherTripsIntentIsNotRestored() = runTest {
    failedBeforeWrite(OrderError.Unknown)
    review(basket()).submit()
    advanceUntilIdle()
    val elsewhere = review(basket("trip-2"))
    advanceUntilIdle()
    assertFalse(elsewhere.uiState.value.uncertain)
    // Even a saved entry under this trip's key is dropped when it names another trip.
    saved["reviewOrderIntent/trip-3"] = original.toSavedState("alice", "forged")
    val forged = review(basket("trip-3"))
    advanceUntilIdle()
    assertFalse(forged.uiState.value.uncertain)
    assertEquals("trip-3", forged.uiState.value.draft.tripId)
  }

  @Test
  fun editsIgnoreAndKeepASavedIntent() = runTest {
    val placed = Order("placed", "trip-1", "alice", listOf(milk), 150, OrderStatus.PENDING, time)
    val edits =
        object : OrderRepository by FakeOrderRepository({ "alice" }, listOf(placed)) {
          var created = 0

          override suspend fun createOrder(
              draft: OrderDraft,
              intentId: String?,
          ): OrderResult<Order> {
            created++
            error("Editing must not create")
          }

          override suspend fun editOrder(
              orderId: String,
              draft: OrderDraft,
              expectedRevision: Int,
          ): OrderResult<Order> =
              RepositoryResult.Success(placed.copy(items = draft.items, revision = 1))
        }
    val entry = original.toSavedState("alice", "intent-x")
    saved[key] = entry
    val shared = OrderDraftState("trip-1", OrderDraft("trip-1", listOf(milk), 150), 0)
    val vm =
        ReviewOrderViewModel(
            edits,
            shared,
            "placed",
            OrderIntents(saved, "alice"),
            online,
            newIntentId = { "never" },
        )
    store.put("edit", vm)
    advanceUntilIdle()
    assertFalse(vm.uiState.value.uncertain)
    assertNull(vm.uiState.value.error)
    vm.changeQuantity("milk", 1)
    vm.submit()
    advanceUntilIdle()
    assertEquals(3, vm.uiState.value.order?.items?.single()?.quantity)
    assertEquals(0, edits.created)
    assertEquals(entry, saved.get<ArrayList<String>>(key))
  }

  @Test
  fun malformedSavedIntentsAreIgnored() = runTest {
    val good = original.toSavedState("alice", "intent-x")
    val malformed =
        listOf(
            arrayListOf("alice", "intent-x", "trip-1"),
            ArrayList(good.dropLast(1)),
            ArrayList(good.toMutableList().also { it[3] = "1.50" }),
            ArrayList(good.toMutableList().also { it[3] = "-1" }),
            ArrayList(good.toMutableList().also { it[6] = "99999999999" }),
            ArrayList(good.toMutableList().also { it[7] = "0" }),
            ArrayList(good.toMutableList().also { it[4] = " " }),
            ArrayList(good + listOf("milk", "Milk", "220", "1")), // Duplicate product.
            ArrayList(good.toMutableList().also { it[2] = "" }),
        )
    for (entry in malformed) {
      saved[key] = entry
      val vm = review(basket())
      advanceUntilIdle()
      assertFalse("Restored $entry", vm.uiState.value.uncertain)
      assertNull(vm.uiState.value.error)
    }
    assertNull(arrayListOf<String>().toSavedDraft("alice"))
    assertEquals("intent-x" to original, good.toSavedDraft("alice"))
  }

  @Test
  fun offlineSubmitSendsAndSavesNothing() = runTest {
    online.value = false
    val vm = review(basket())
    advanceUntilIdle()
    assertTrue(vm.uiState.value.offline)
    vm.submit()
    advanceUntilIdle()
    assertTrue(repository.calls.isEmpty())
    assertNull(saved.get<ArrayList<String>>(key))
    assertFalse(vm.uiState.value.saving)
    assertEquals(original, vm.uiState.value.draft)
  }

  @Test
  fun reconnectingNeverSendsEvenARestoredIntent() = runTest {
    failedBeforeWrite(OrderError.NetworkError)
    val shared = basket()
    review(shared).submit()
    advanceUntilIdle()
    online.value = false
    val restored = review(shared)
    val fresh = review(basket("trip-2"))
    restored.submit()
    fresh.submit()
    advanceUntilIdle()
    online.value = true
    advanceUntilIdle()
    assertEquals(1, repository.calls.size)
    assertTrue(restored.uiState.value.uncertain)
    assertFalse(restored.uiState.value.offline)
    assertTrue(restored.uiState.value.canRetryIntent)
    // Going offline again while uncertain disables Retry.
    online.value = false
    advanceUntilIdle()
    assertFalse(restored.uiState.value.canRetryIntent)
  }

  @Test
  fun uncertainOutcomesLockTheBasketAndRetryWithTheSameIdAndData() = runTest {
    val outcomes: List<(Recorder) -> Unit> =
        listOf(
            { committedThenLost(OrderError.Unknown) },
            { failedBeforeWrite(OrderError.NetworkError) },
            { it.next.addLast { write -> write().also { throw IllegalStateException("lost") } } },
            { it.next.addLast { throw IllegalStateException("offline") } },
        )
    for ((index, outcome) in outcomes.withIndex()) {
      val trip = "trip-u$index"
      val shared = basket(trip)
      val expected = OrderDraft(trip, listOf(milk), 150)
      outcome(repository)
      val vm = review(shared)
      vm.submit()
      advanceUntilIdle()
      val state = vm.uiState.value
      assertTrue("Outcome $index", state.uncertain)
      assertTrue(state.canRetryIntent)
      assertFalse(state.editable)
      val id = repository.calls.last().second
      // The basket may change elsewhere; the locked intent and its form do not.
      shared.addItem(bread)
      shared.updateCommission(500)
      vm.updateCommission("9")
      vm.changeQuantity("milk", 1)
      advanceUntilIdle()
      assertEquals(expected, vm.uiState.value.draft)
      vm.submit()
      advanceUntilIdle()
      assertEquals(expected to id, repository.calls.last())
      assertEquals(id, vm.uiState.value.order?.id)
      assertFalse(vm.uiState.value.uncertain)
      assertNull(saved.get<ArrayList<String>>("reviewOrderIntent/$trip"))
    }
    assertEquals(outcomes.size, myOrders().size)
  }

  /** Lina's review of #624: another trip empties the shared basket while an intent is locked. */
  @Test
  fun aBasketEmptiedByAnotherTripComesBackWhenARetryIsRefused() = runTest {
    val session =
        SessionOrderViewModel("alice", FakeAuthRepository(AuthUser("alice")), saved) { repository }
            .also { store.put("session", it) }
    val shared = session.draftFor("trip-1").apply { restore(original) }
    failedBeforeWrite(OrderError.Unknown)
    review(shared).submit()
    advanceUntilIdle()
    // Switching trips and back empties the shared basket; a new Review restores the intent.
    session.draftFor("trip-2")
    assertEquals(OrderDraft("trip-1", emptyList()), session.draftFor("trip-1").draft.value)
    val vm = review(shared)
    advanceUntilIdle()
    assertTrue(vm.uiState.value.uncertain)
    assertEquals(original, vm.uiState.value.draft)

    failedBeforeWrite(OrderError.InvalidData)
    vm.submit()
    advanceUntilIdle()
    assertEquals(original, shared.draft.value)
    assertEquals(original, vm.uiState.value.draft)
    assertTrue(vm.uiState.value.editable)
    vm.changeQuantity(milk.productId, 1)
    advanceUntilIdle()
    val edited = original.copy(items = listOf(milk.copy(quantity = milk.quantity + 1)))
    assertEquals(edited, shared.draft.value)
    vm.submit()
    advanceUntilIdle()
    assertEquals(
        edited,
        vm.uiState.value.order?.let { OrderDraft(it.tripId, it.items, it.commissionCents) },
    )
    assertEquals(1, myOrders().size)
  }

  @Test
  fun aRefusedIntentNeverOverwritesABasketBuiltSince() = runTest {
    val shared = basket()
    failedBeforeWrite(OrderError.Unknown)
    val vm = review(shared)
    vm.submit()
    advanceUntilIdle()
    shared.clear()
    shared.addItem(bread)
    failedBeforeWrite(OrderError.InvalidData)
    vm.submit()
    advanceUntilIdle()
    assertEquals(listOf(bread), shared.draft.value.items)
    assertEquals(listOf(bread), vm.uiState.value.draft.items)
  }

  @Test
  fun definitiveRefusalReleasesTheIntentAndUnlocksTheCurrentBasket() = runTest {
    // A refusal on the first attempt never saved anything to release.
    failedBeforeWrite(OrderError.InvalidData)
    review(basket()).submit()
    advanceUntilIdle()
    assertNull(saved.get<ArrayList<String>>(key))
    for (refusal in
        listOf(OrderError.InvalidData, OrderError.PermissionDenied, OrderError.NotAuthenticated)) {
      repository.calls.clear()
      val shared = basket()
      failedBeforeWrite(OrderError.Unknown)
      failedBeforeWrite(refusal)
      val vm = review(shared)
      vm.submit()
      advanceUntilIdle()
      shared.addItem(bread)
      vm.submit()
      advanceUntilIdle()
      val state = vm.uiState.value
      assertFalse("$refusal", state.uncertain)
      assertEquals(refusal, state.error)
      assertTrue(state.editable)
      assertNull(saved.get<ArrayList<String>>(key))
      assertEquals(listOf(milk, bread), state.draft.items)
      assertEquals(repository.calls[0].second, repository.calls[1].second)
      // The next send is a new intent for the basket as it now is.
      vm.submit()
      advanceUntilIdle()
      assertNotEquals(repository.calls[1].second, repository.calls[2].second)
      assertEquals(listOf(milk, bread), repository.calls[2].first.items)
    }
  }

  @Test
  fun successClearsTheIntentAndTheUnchangedBasket() = runTest {
    val shared = basket()
    val vm = review(shared)
    vm.submit()
    advanceUntilIdle()
    assertNull(saved.get<ArrayList<String>>(key))
    assertTrue(shared.draft.value.items.isEmpty())
    assertEquals(original.items, vm.uiState.value.draft.items)
    // A rebuilt screen after success restores nothing.
    val again = review(basket())
    assertFalse(again.uiState.value.uncertain)
  }

  /** Back during a send cancels the attempt; the intent stays and the next Review retries it. */
  @Test
  fun leavingReviewDuringASendKeepsTheIntentForTheSameId() = runTest {
    val shared = basket()
    val gate = CompletableDeferred<Unit>()
    repository.gate = gate
    review(shared).submit()
    advanceUntilIdle()
    store.clear() // Back: the entry and its scope are gone while the send is in flight.
    repository.gate = null
    val again = review(shared)
    advanceUntilIdle()
    assertTrue(again.uiState.value.uncertain)
    assertTrue(again.uiState.value.canRetryIntent)
    again.submit()
    advanceUntilIdle()
    assertEquals(listOf("intent-1", "intent-1"), repository.calls.map { it.second })
    assertEquals("intent-1", again.uiState.value.order?.id)
    assertNull(saved.get<ArrayList<String>>(key))
  }
}
