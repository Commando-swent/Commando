package com.commando.app.ui.orders

// AI assistance: Claude Code (#621); per-line progress and operation IDs (#593); proposals on a
// row (#655); late paid lines on a pending change (#674).
// AI assistance: OpenAI Codex; landed tick with a late paid line review regression (#674).
import com.commando.app.MainDispatcherRule
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.FakeShoppingChecklistRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.orders.ShoppingChecklistRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.*
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Offline copy and pending ticks of the shopping checklist (#621). */
@OptIn(ExperimentalCoroutinesApi::class)
class ShoppingChecklistOfflineTest {
  @get:Rule val main = MainDispatcherRule()
  private val now = Instant.parse("2026-10-06T12:00:00Z")
  private val place = Location("Migros", 46.52, 6.63)
  private val trip = Trip("trip-1", "owner", place, now, place, TripStatus.PUBLISHED, now, now)
  private val milk = OrderItem("migros:milk", "Milk", unitPriceCents = 190, quantity = 2)
  private val bread = OrderItem("migros:bread", "Bread", unitPriceCents = 300, quantity = 1)
  private var sessionUser: String? = "owner"
  private val trips = FakeTripRepository("owner", now = { now }, initialTrips = listOf(trip))
  private val orders =
      FakeOrderRepository(
          { sessionUser },
          listOf(
              Order("a", trip.id, "requester", listOf(milk, bread), 0, OrderStatus.ACCEPTED, now),
              Order("p", trip.id, "requester", listOf(milk), 0, OrderStatus.PENDING, now),
          ),
          tripRepository = trips,
      )
  private val server = FakeShoppingChecklistRepository { sessionUser }
  /** Every save the ViewModel sends, in order, and the operation ID of each. */
  private val sent = mutableListOf<Pair<String, Boolean>>()
  private val operations = mutableListOf<String>()
  /** Holds every save until completed, to interrupt a replay. */
  private var gate: CompletableDeferred<Unit>? = null
  /** Refuses saves only, reads still succeed. */
  private var refusal: OrderError? = null
  private val checklist =
      object : ShoppingChecklistRepository by server {
        override suspend fun setPurchased(
            tripId: String,
            item: ShoppingChecklistItem,
            purchased: Boolean,
            operationId: String,
        ): OrderResult<Map<String, Long>> {
          sent += item.productId to purchased
          operations += operationId
          gate?.await()
          refusal?.let {
            return RepositoryResult.Error(it)
          }
          return server.setPurchased(tripId, item, purchased, operationId)
        }
      }
  private val cache = SessionCache { sessionUser }
  private val online = MutableStateFlow(true)

  /** The shown row of [product]. */
  private fun ShoppingChecklistViewModel.row(product: OrderItem) =
      content().items.single { it.productId == product.productId }

  /** The server's purchased state of [product], read like a fresh load. */
  private suspend fun serverPurchased(product: OrderItem): Boolean {
    val accepted = (orders.getOrdersForTrip(trip.id) as RepositoryResult.Success).data
    val read = server.getChecklist(trip.id, accepted) as RepositoryResult.Success
    return read.data.items.single { it.productId == product.productId }.purchased
  }

  private fun TestScope.model(session: SessionCache = cache) =
      ShoppingChecklistViewModel(orders, checklist, trip.id, session, online).also {
        it.refresh()
        advanceUntilIdle()
      }

  private fun ShoppingChecklistViewModel.content() =
      uiState.value as ShoppingChecklistUiState.Content

  private fun TestScope.goOffline() {
    online.value = false
    advanceUntilIdle()
  }

  @Test
  fun offlineShowsTheConfirmedCopyWithItsTimeAndWithoutACopySaysSo() = runTest {
    online.value = false
    assertEquals(ShoppingChecklistUiState.OfflineUnavailable, model().uiState.value)

    online.value = true
    val viewModel = model()
    assertNull(viewModel.content().confirmedAt)
    val shown = viewModel.content()
    val confirmedAt = requireNotNull(cache.get(checklistCopyKey(trip.id))).confirmedAt
    goOffline()
    assertEquals(confirmedAt, viewModel.content().confirmedAt)
    assertEquals(shown.items, viewModel.content().items)
    assertEquals(shown.totalAmountCents, viewModel.content().totalAmountCents)
  }

  @Test
  fun anOfflineTickIsShownAsSyncingThenSentOnceOnReconnect() = runTest {
    val viewModel = model()
    goOffline()
    val row = viewModel.row(milk)
    viewModel.setPurchased(row, true)
    assertTrue(viewModel.row(milk).purchased)
    assertEquals(setOf(row.key), viewModel.content().syncing)
    assertTrue(sent.isEmpty())

    online.value = true
    advanceUntilIdle()
    assertEquals(listOf(milk.productId to true), sent)
    assertEquals(emptySet<String>(), viewModel.content().syncing)
    assertNull(viewModel.content().confirmedAt)
    assertTrue(serverPurchased(milk))
    // The server's new version is kept, so a later tick is not refused as stale.
    assertEquals(1L, viewModel.row(milk).lines.single().version)
    viewModel.refresh()
    advanceUntilIdle()
    assertEquals(1, sent.size)
  }

  @Test
  fun anOfflineUntickAfterAnOnlineTickIsSentOnReconnect() = runTest {
    server.now = now
    val viewModel = model()
    viewModel.setPurchased(viewModel.row(milk), true)
    advanceUntilIdle()
    // The save's time stays on the server: the shown copy keeps the time of the last read.
    goOffline()
    viewModel.setPurchased(viewModel.row(milk), false)

    online.value = true
    advanceUntilIdle()
    assertEquals(listOf(milk.productId to true, milk.productId to false), sent)
    assertEquals(emptySet<String>(), viewModel.content().overridden)
    assertFalse(viewModel.row(milk).purchased)
    assertFalse(serverPurchased(milk))
  }

  @Test
  fun leavingTheScreenKeepsThePendingTickAndTogglingBackDropsIt() = runTest {
    model()
    goOffline()
    val first = model()
    first.setPurchased(first.row(bread), true)
    val again = model()
    assertEquals(setOf(again.row(bread).key), again.content().syncing)
    again.setPurchased(again.row(bread), false)
    assertEquals(emptySet<String>(), again.content().syncing)
    online.value = true
    advanceUntilIdle()
    assertTrue(sent.isEmpty())
  }

  @Test
  fun theServerVersionWinsAndAChangeAlreadyOnTheServerIsNotResent() = runTest {
    val viewModel = model()
    goOffline()
    val milkRow = viewModel.row(milk)
    val breadRow = viewModel.row(bread)
    viewModel.setPurchased(milkRow, true)
    viewModel.setPurchased(breadRow, true)
    // Meanwhile another order with milk is accepted (a new line), and the bread save landed
    // although its reply was lost, e.g. after a timeout.
    orders.decideOrder("p", OrderDecision.ACCEPT, expectedRevision = 0)
    server.setPurchased(trip.id, breadRow, true, "landed")
    online.value = true
    advanceUntilIdle()
    assertTrue(sent.isEmpty())
    assertEquals(setOf(milkRow.key), viewModel.content().overridden)
    assertTrue(viewModel.row(bread).purchased)
    assertEquals(4L, viewModel.row(milk).requiredQuantity)
    assertEquals(0L, viewModel.row(milk).purchasedQuantity)
  }

  @Test
  fun aLandedTickIsNotResentWhenTheRowGainsALateUnboughtLine() = runTest {
    val viewModel = model()
    goOffline()
    val milkRow = viewModel.row(milk)
    viewModel.setPurchased(milkRow, true)
    // The original line's save landed without a reply, then a later paid line arrived unbought.
    server.setPurchased(trip.id, milkRow, true, "landed")
    orders.decideOrder("p", OrderDecision.ACCEPT, expectedRevision = 0)
    online.value = true
    advanceUntilIdle()
    assertTrue(sent.isEmpty())
    assertEquals(emptySet<String>(), viewModel.content().overridden)
    assertEquals(emptySet<String>(), viewModel.content().syncing)
    assertEquals(4L, viewModel.row(milk).requiredQuantity)
    assertEquals(2L, viewModel.row(milk).purchasedQuantity)
  }

  @Test
  fun anOfflineTickOnARowThatIsGoneIsReportedAsOverriddenAndNotSent() = runTest {
    val viewModel = model()
    goOffline()
    val breadRow = viewModel.row(bread)
    viewModel.setPurchased(breadRow, true)
    // Order a, the only one with bread, is cancelled meanwhile: its row is gone.
    orders.cancelAcceptedOrder("a")
    online.value = true
    advanceUntilIdle()
    assertTrue(sent.isEmpty())
    assertEquals(setOf(breadRow.key), viewModel.content().overridden)
    assertTrue(viewModel.content().items.none { it.key == breadRow.key })
  }

  @Test
  fun anOfflineUntickOnARowThatGainedALatePaidLineIsReportedAsOverridden() = runTest {
    val viewModel = model()
    viewModel.setPurchased(viewModel.row(milk), true)
    advanceUntilIdle()
    goOffline()
    val milkRow = viewModel.row(milk)
    viewModel.setPurchased(milkRow, false)
    // A later order with milk is paid: its new, unbought line leaves the row unticked.
    orders.decideOrder("p", OrderDecision.ACCEPT, expectedRevision = 0)
    online.value = true
    advanceUntilIdle()
    assertEquals(listOf(milk.productId to true), sent)
    assertEquals(setOf(milkRow.key), viewModel.content().overridden)
    assertEquals(emptySet<String>(), viewModel.content().syncing)
    assertEquals(4L, viewModel.row(milk).requiredQuantity)
    assertEquals(2L, viewModel.row(milk).purchasedQuantity)
  }

  @Test
  fun aProposalChangingOnAnotherLineOfTheRowKeepsTheOfflineTick() = runTest {
    // Milk's row holds order a's line and order p's PENDING proposal.
    orders.decideOrder("p", OrderDecision.ACCEPT, expectedRevision = 0)
    server.now = now
    server.replacementsFor = { order ->
      if (order.id == "p")
          mapOf(
              milk.productId to
                  ReplacementProposal(
                      milk.productId,
                      "Oat milk",
                      150,
                      ReplacementResponse.PENDING,
                      now,
                  )
          )
      else emptyMap()
    }
    val viewModel = model()
    val milkRow = viewModel.row(milk)
    assertEquals(listOf("a"), milkRow.lines.map { it.orderId })
    goOffline()
    viewModel.setPurchased(milkRow, true)
    // p's proposal expires while offline; a's line, quantity and version are unchanged.
    server.now = now.plusSeconds(REPLACEMENT_ANSWER_WINDOW_MINUTES * 60 + 1)
    online.value = true
    advanceUntilIdle()
    assertEquals(listOf(milk.productId to true), sent)
    assertEquals(emptySet<String>(), viewModel.content().overridden)
    assertTrue(viewModel.row(milk).purchased)
    assertEquals(
        listOf(ReplacementStatus.EXPIRED),
        viewModel.row(milk).proposals.map { it.status },
    )
  }

  @Test
  fun aNetworkFailureKeepsTheTickPendingAndResendsItWithTheSameOperation() = runTest {
    val viewModel = model()
    server.forcedError = OrderError.NetworkError
    val row = viewModel.row(bread)
    viewModel.setPurchased(row, true)
    advanceUntilIdle()
    assertEquals(setOf(row.key), viewModel.content().syncing)
    // Still failing on the next load: the saved copy keeps the tick pending.
    viewModel.refresh()
    advanceUntilIdle()
    assertEquals(setOf(row.key), viewModel.content().syncing)
    server.forcedError = null
    viewModel.refresh()
    advanceUntilIdle()
    assertEquals(listOf(bread.productId to true, bread.productId to true), sent)
    // If the first attempt had landed, the resend would replay its receipt instead.
    assertEquals(1, operations.toSet().size)
    assertEquals(emptySet<String>(), viewModel.content().syncing)
    assertTrue(serverPurchased(bread))
  }

  @Test
  fun anotherAccountNeverSeesNorSendsThePendingTicks() = runTest {
    val viewModel = model()
    goOffline()
    viewModel.setPurchased(viewModel.row(milk), true)
    sessionUser = "other"
    val other = SessionCache { sessionUser }
    online.value = true
    advanceUntilIdle()
    val otherModel = model(other)
    assertTrue(sent.isEmpty())
    // The other account cannot read the owner's list, and nothing of the owner's is shown.
    assertTrue(otherModel.uiState.value is ShoppingChecklistUiState.Error)
  }

  @Test
  fun aRefreshDuringAReplayNeverSendsAChangeTwice() = runTest {
    val viewModel = model()
    goOffline()
    viewModel.setPurchased(viewModel.row(bread), true)
    viewModel.setPurchased(viewModel.row(milk), true)
    val held = CompletableDeferred<Unit>()
    gate = held
    online.value = true
    runCurrent()
    assertEquals(1, sent.size)
    // A resume or a connection flap starts a new load while the first change is being sent.
    viewModel.refresh()
    runCurrent()
    held.complete(Unit)
    advanceUntilIdle()
    assertEquals(
        listOf(bread.productId to true, milk.productId to true),
        sent.sortedBy { it.first },
    )
    assertEquals(emptySet<String>(), viewModel.content().syncing)
    // The new load read after the first change landed, so both items are shown checked.
    assertTrue(viewModel.content().items.all { it.purchased })
  }

  @Test
  fun aRefusedReplayIsReportedAndNotKeptPending() = runTest {
    val viewModel = model()
    goOffline()
    viewModel.setPurchased(viewModel.row(milk), true)
    refusal = OrderError.PermissionDenied
    online.value = true
    advanceUntilIdle()
    assertEquals(OrderError.PermissionDenied, viewModel.content().saveError)
    assertFalse(viewModel.row(milk).purchased)
    assertEquals(emptySet<String>(), viewModel.content().syncing)
    assertEquals(listOf(milk.productId to true), sent)
  }

  @Test
  fun aSaveEndingAfterAnOfflineTickOfTheSameItemIsNotResent() = runTest {
    val viewModel = model()
    val held = CompletableDeferred<Unit>()
    gate = held
    val row = viewModel.row(milk)
    viewModel.setPurchased(row, true)
    runCurrent()
    // The connection drops before the reply and milk, still shown unticked, is ticked again.
    goOffline()
    viewModel.setPurchased(row, true)
    held.complete(Unit)
    advanceUntilIdle()
    assertTrue(viewModel.row(milk).purchased)
    assertEquals(emptySet<String>(), viewModel.content().syncing)
    online.value = true
    advanceUntilIdle()
    assertEquals(listOf(milk.productId to true), sent)
  }

  @Test
  fun aResendFailingOnTheNetworkStaysPendingAndANewerTickIsKept() = runTest {
    val viewModel = model()
    goOffline()
    val row = viewModel.row(milk)
    viewModel.setPurchased(row, true)
    refusal = OrderError.NetworkError
    online.value = true
    advanceUntilIdle()
    assertEquals(setOf(row.key), viewModel.content().syncing)
    assertTrue(viewModel.row(milk).purchased)
    // The connection drops during the next resend and milk, now shown unticked, is ticked again.
    val held = CompletableDeferred<Unit>()
    gate = held
    viewModel.refresh()
    runCurrent()
    goOffline()
    viewModel.setPurchased(row, true)
    held.complete(Unit)
    advanceUntilIdle()
    assertEquals(setOf(row.key), viewModel.content().syncing)
    assertEquals(listOf(milk.productId to true, milk.productId to true), sent)
  }
}
