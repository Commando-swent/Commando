package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. #593 paid checklist state and CAS save regressions.
// AI assistance: Claude Code; proposed replacements kept on the list (#655).
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.FakeShoppingChecklistRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.orders.ShoppingChecklistRepository
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.Location
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.model.ReplacementProposal
import com.commando.app.model.ReplacementResponse
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.ShoppingChecklist
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.model.answerDeadline
import com.commando.app.model.totalCents
import io.mockk.coEvery
import io.mockk.mockk
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

private const val REFRESH = 1_000L

@OptIn(ExperimentalCoroutinesApi::class)
class ShoppingChecklistViewModelTest {
  @get:Rule val main = MainDispatcherRule()
  private val now = Instant.parse("2026-12-08T12:00:00Z")
  private val place = Location("Migros", 46.52, 6.63)
  private val trip = Trip("trip-1", "owner", place, now, place, TripStatus.PUBLISHED, now, now)
  private val milk = OrderItem("migros:milk", "Milk", 190, 2)
  private var sessionUser: String? = "owner"
  private val trips = FakeTripRepository("owner", now = { now }, initialTrips = listOf(trip))
  private val checklist = FakeShoppingChecklistRepository { sessionUser }.also { it.now = now }
  private val order =
      Order("order", trip.id, "requester", listOf(milk), 0, OrderStatus.ACCEPTED, now)
  private val orders = FakeOrderRepository({ sessionUser }, listOf(order), tripRepository = trips)

  private fun viewModel(
      repository: ShoppingChecklistRepository = checklist,
      orderRepository: OrderRepository = orders,
  ) =
      ShoppingChecklistViewModel(
          orderRepository,
          repository,
          trip.id,
          proposalRefreshMillis = REFRESH,
      )

  private fun ShoppingChecklistViewModel.content() =
      uiState.value as ShoppingChecklistUiState.Content

  @Test
  fun loadsOnlyTheRepositoryConfirmedChecklist() = runTest {
    val viewModel = viewModel()
    assertEquals(ShoppingChecklistUiState.Loading, viewModel.uiState.value)
    viewModel.refresh()
    advanceUntilIdle()

    val content = viewModel.content()
    assertEquals(listOf("migros"), content.items.map { it.storeId })
    assertEquals(order.totalCents, content.totalAmountCents)
  }

  @Test
  fun itemChangesOnlyAfterTheAtomicSaveAndPersistsItsVersion() = runTest {
    val viewModel = viewModel()
    viewModel.refresh()
    advanceUntilIdle()
    val item = viewModel.content().items.single()
    viewModel.setPurchased(item, true)
    assertFalse(viewModel.content().items.single().purchased)
    advanceUntilIdle()

    assertTrue(viewModel.content().items.single().purchased)
    assertEquals(1L, viewModel.content().items.single().lines.single().version)
    val fresh = viewModel()
    fresh.refresh()
    advanceUntilIdle()
    assertTrue(fresh.content().items.single().purchased)
  }

  @Test
  fun duplicateTapWhileSavingCreatesOnlyOneIntent() = runTest {
    val gate = CompletableDeferred<Unit>()
    var calls = 0
    val slow =
        object : ShoppingChecklistRepository by checklist {
          override suspend fun setPurchased(
              tripId: String,
              item: ShoppingChecklistItem,
              purchased: Boolean,
              operationId: String,
          ): OrderResult<Map<String, Long>> {
            calls++
            gate.await()
            return checklist.setPurchased(tripId, item, purchased, operationId)
          }
        }
    val viewModel = viewModel(slow)
    viewModel.refresh()
    advanceUntilIdle()
    val item = viewModel.content().items.single()
    viewModel.setPurchased(item, true)
    runCurrent()
    viewModel.setPurchased(item, true)
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(1, calls)
  }

  @Test
  fun saveFailureKeepsTheServerStateAndReportsTheError() = runTest {
    val refusing =
        object : ShoppingChecklistRepository by checklist {
          override suspend fun setPurchased(
              tripId: String,
              item: ShoppingChecklistItem,
              purchased: Boolean,
              operationId: String,
          ): OrderResult<Map<String, Long>> = RepositoryResult.Error(OrderError.Unknown)
        }
    val viewModel = viewModel(refusing)
    viewModel.refresh()
    advanceUntilIdle()
    viewModel.setPurchased(viewModel.content().items.single(), true)
    advanceUntilIdle()
    assertFalse(viewModel.content().items.single().purchased)
    assertEquals(OrderError.Unknown, viewModel.content().saveError)
  }

  @Test
  fun aSaveRefusedForStaleVersionsReloadsSoTheNextTickSucceeds() = runTest {
    val viewModel = viewModel()
    viewModel.refresh()
    advanceUntilIdle()
    // Another device ticks the row, so this list now holds stale versions.
    val other = viewModel()
    other.refresh()
    advanceUntilIdle()
    other.setPurchased(other.content().items.single(), true)
    advanceUntilIdle()

    viewModel.setPurchased(viewModel.content().items.single(), true)
    advanceUntilIdle()
    val reloaded = viewModel.content()
    assertEquals(OrderError.Unknown, reloaded.saveError)
    assertTrue(reloaded.items.single().purchased)
    assertEquals(1L, reloaded.items.single().lines.single().version)

    viewModel.setPurchased(reloaded.items.single(), false)
    advanceUntilIdle()
    assertEquals(null, viewModel.content().saveError)
    assertFalse(viewModel.content().items.single().purchased)
    assertEquals(2L, viewModel.content().items.single().lines.single().version)
  }

  @Test
  fun uncheckChangesOnlyItsRowAndKeepsVersionsTheServerDidNotReturn() = runTest {
    val bread = OrderItem("migros:bread", "Bread", 300, 1)
    val twoItems =
        FakeOrderRepository(
            { sessionUser },
            listOf(order.copy(items = listOf(milk, bread))),
            tripRepository = trips,
        )
    val silent =
        object : ShoppingChecklistRepository by checklist {
          override suspend fun setPurchased(
              tripId: String,
              item: ShoppingChecklistItem,
              purchased: Boolean,
              operationId: String,
          ): OrderResult<Map<String, Long>> = RepositoryResult.Success(emptyMap())
        }
    val viewModel = ShoppingChecklistViewModel(twoItems, silent, trip.id)
    viewModel.refresh()
    advanceUntilIdle()
    val (breadRow, milkRow) = viewModel.content().items
    val idle = ShoppingChecklistViewModel(twoItems, silent, trip.id)
    idle.setPurchased(milkRow, true)
    assertEquals(ShoppingChecklistUiState.Loading, idle.uiState.value)

    viewModel.setPurchased(milkRow, false)
    advanceUntilIdle()

    val (breadAfter, milkAfter) = viewModel.content().items
    assertEquals(breadRow, breadAfter)
    assertEquals(0L, milkAfter.purchasedQuantity)
    assertEquals(milkRow.lines, milkAfter.lines)
  }

  @Test
  fun noPaidLinesIsEmpty() = runTest {
    val none = FakeOrderRepository({ sessionUser }, emptyList(), tripRepository = trips)
    val viewModel = ShoppingChecklistViewModel(none, checklist, trip.id)
    viewModel.refresh()
    advanceUntilIdle()
    assertEquals(ShoppingChecklistUiState.Empty, viewModel.uiState.value)
  }

  @Test
  fun refreshAndAccountChangeRejectLateResults() = runTest {
    val viewModel = viewModel()
    viewModel.refresh()
    advanceUntilIdle()
    sessionUser = null
    viewModel.refresh()
    advanceUntilIdle()
    assertEquals(
        ShoppingChecklistUiState.Error(OrderError.NotAuthenticated),
        viewModel.uiState.value,
    )
  }

  @Test
  fun anOrderReadErrorOrAnUnexpectedFailureShowsARetryableError() = runTest {
    val offline =
        object : OrderRepository by orders {
          override suspend fun getOrdersForTrip(tripId: String): OrderResult<List<Order>> =
              RepositoryResult.Error(OrderError.NetworkError)
        }
    val broken =
        object : ShoppingChecklistRepository by checklist {
          override suspend fun getChecklist(
              tripId: String,
              orders: List<Order>,
          ): OrderResult<ShoppingChecklist> = error("unexpected")
        }
    val failures =
        listOf(
            ShoppingChecklistViewModel(offline, checklist, trip.id),
            viewModel(broken),
        )
    failures.forEach { it.refresh() }
    advanceUntilIdle()
    assertEquals(
        listOf(OrderError.NetworkError, OrderError.Unknown),
        failures.map { (it.uiState.value as ShoppingChecklistUiState.Error).error },
    )
  }

  @Test
  fun aSaveRefusedWhileTheListReloadsIsReportedOnceItIsBack() = runTest {
    val gate = CompletableDeferred<Unit>()
    val slow =
        object : ShoppingChecklistRepository by checklist {
          override suspend fun setPurchased(
              tripId: String,
              item: ShoppingChecklistItem,
              purchased: Boolean,
              operationId: String,
          ): OrderResult<Map<String, Long>> {
            gate.await()
            return RepositoryResult.Error(OrderError.PermissionDenied)
          }
        }
    val viewModel = viewModel(slow)
    viewModel.refresh()
    advanceUntilIdle()
    viewModel.setPurchased(viewModel.content().items.single(), true)
    runCurrent()
    viewModel.refresh()
    gate.complete(Unit)
    advanceUntilIdle()
    assertFalse(viewModel.content().items.single().purchased)
    assertEquals(OrderError.PermissionDenied, viewModel.content().saveError)
  }

  @Test
  fun sentProposalStaysOnTheRefreshedListAndItsRowCannotBeTicked() = runTest {
    val substitutions = mockk<SubstitutionRepository>()
    coEvery { substitutions.getPreferences(order.id) } returns RepositoryResult.Success(emptyMap())
    coEvery { substitutions.loadReferencePhoto(order.id, milk.productId) } returns
        RepositoryResult.Success(null)
    coEvery { substitutions.loadReplacementPhoto(order.id, milk.productId) } returns
        RepositoryResult.Success(null)
    // The proposal becomes visible to the checklist, as the batch write does on the server.
    coEvery { substitutions.proposeReplacement(order.id, milk.productId, any(), any(), any()) }
        .answers {
          val proposal =
              ReplacementProposal(milk.productId, "Oat milk", 150, ReplacementResponse.PENDING, now)
          checklist.replacementsFor = { mapOf(milk.productId to proposal) }
          RepositoryResult.Success(Unit)
        }
    val list = viewModel()
    list.refresh()
    advanceUntilIdle()
    val sheet = ReplacementProposalViewModel(lazyOf(substitutions)) { byteArrayOf(1) }
    sheet.open(list.content().items.single())
    advanceUntilIdle()
    sheet.startProposal(order.id)
    sheet.attachPhoto(ProfilePhotoSource.Gallery(mockk()))
    advanceUntilIdle()
    sheet.setName("Oat milk")
    sheet.setPrice("1.5")
    sheet.send()
    advanceUntilIdle()

    // Closing the sheet reloads the list: the line stays on Milk's row with its status.
    list.refresh()
    advanceUntilIdle()
    val row = list.content().items.single()
    assertEquals("Milk", row.name)
    assertTrue(row.lines.isEmpty())
    assertEquals(
        listOf(order.id to ReplacementStatus.PENDING),
        row.proposals.map { it.orderId to it.status },
    )
    list.setPurchased(row, true)
    advanceUntilIdle()
    assertFalse(list.content().items.single().purchased)
  }

  private val bread = OrderItem("migros:bread", "Bread", 300, 1)
  /** The same order with milk and bread, to tick bread while milk's proposal waits. */
  private val milkAndBread =
      FakeOrderRepository(
          { sessionUser },
          listOf(order.copy(items = listOf(milk, bread))),
          tripRepository = trips,
      )

  private fun proposal(response: ReplacementResponse) =
      ReplacementProposal(milk.productId, "Oat milk", 150, response, now)

  /**
   * Counts the list reads, to see which reloads [ShoppingChecklistViewModel.followProposals] makes.
   */
  private var reads = 0
  private val counting =
      object : ShoppingChecklistRepository by checklist {
        override suspend fun getChecklist(tripId: String, orders: List<Order>) =
            checklist.getChecklist(tripId, orders).also { reads++ }
      }

  @Test
  fun anAnswerReachesTheOpenListWhichNeverShowsLoading() = runTest {
    checklist.replacementsFor = { mapOf(milk.productId to proposal(ReplacementResponse.PENDING)) }
    val list = viewModel()
    list.refresh()
    advanceUntilIdle()
    val shown = mutableListOf<ShoppingChecklistUiState>()
    backgroundScope.launch { list.uiState.collect { shown += it } }
    list.followProposals()
    runCurrent()
    // The requester accepts: the replacement becomes a row of its own that can be ticked.
    checklist.replacementsFor = { mapOf(milk.productId to proposal(ReplacementResponse.ACCEPTED)) }
    advanceTimeBy(REFRESH + 1)
    runCurrent()
    val row = list.content().items.single()
    assertEquals("Oat milk", row.name)
    assertTrue(row.proposals.isEmpty())
    list.setPurchased(row, true)
    runCurrent()
    assertTrue(list.content().items.single().purchased)
    assertTrue(shown.none { it == ShoppingChecklistUiState.Loading })
    // The follower lives in the ViewModel scope: stop it so the test can end.
    list.stopFollowingProposals()
  }

  @Test
  fun theOpenListReloadsOnlyWhileAProposalWaitsAndNeverOverASave() = runTest {
    val gate = CompletableDeferred<Unit>()
    val slowSaves =
        object : ShoppingChecklistRepository by counting {
          override suspend fun setPurchased(
              tripId: String,
              item: ShoppingChecklistItem,
              purchased: Boolean,
              operationId: String,
          ): OrderResult<Map<String, Long>> {
            gate.await()
            return checklist.setPurchased(tripId, item, purchased, operationId)
          }
        }
    val list = viewModel(slowSaves, milkAndBread)
    list.refresh()
    advanceUntilIdle()
    list.followProposals()
    // Nothing waits for an answer: no reload.
    advanceTimeBy(3 * REFRESH)
    runCurrent()
    assertEquals(1, reads)
    // A proposal waits, but a save is in flight: still no reload.
    checklist.replacementsFor = { mapOf(milk.productId to proposal(ReplacementResponse.PENDING)) }
    list.refresh()
    advanceTimeBy(1)
    runCurrent()
    assertEquals(2, reads)
    val breadRow = list.content().items.single { it.productId == bread.productId }
    list.setPurchased(breadRow, true)
    advanceTimeBy(REFRESH + 1)
    runCurrent()
    assertEquals(2, reads)
    gate.complete(Unit)
    runCurrent()
    assertTrue(list.content().items.single { it.productId == bread.productId }.purchased)
    // Once the save is done, the waiting proposal is followed again.
    advanceTimeBy(REFRESH)
    runCurrent()
    assertEquals(3, reads)
    assertTrue(list.content().items.single { it.productId == bread.productId }.purchased)
    // The follower lives in the ViewModel scope: stop it so the test can end.
    list.stopFollowingProposals()
  }

  @Test
  fun anAnswerGivenJustBeforeTheDeadlineIsReadAfterTheExpiryIsShown() = runTest {
    val deadline = proposal(ReplacementResponse.PENDING).answerDeadline
    var clock = deadline.minusSeconds(1)
    // Read before the deadline, built after it: the row shows the proposal as expired.
    checklist.now = deadline
    checklist.replacementsFor = { mapOf(milk.productId to proposal(ReplacementResponse.PENDING)) }
    val list =
        ShoppingChecklistViewModel(
            orders,
            counting,
            trip.id,
            proposalRefreshMillis = REFRESH,
            now = { clock },
        )
    list.refresh()
    advanceUntilIdle()
    list.followProposals()
    try {
      assertEquals(
          listOf(ReplacementStatus.EXPIRED),
          list.content().items.single().proposals.map { it.status },
      )
      // The requester accepted in time: a read after the deadline shows the replacement.
      checklist.replacementsFor = {
        mapOf(milk.productId to proposal(ReplacementResponse.ACCEPTED))
      }
      clock = deadline.plusSeconds(1)
      advanceTimeBy(REFRESH + 1)
      runCurrent()
      assertEquals("Oat milk", list.content().items.single().name)
      assertEquals(2, reads)
      // Nothing waits anymore: no further reload.
      advanceTimeBy(3 * REFRESH)
      runCurrent()
      assertEquals(2, reads)
    } finally {
      list.stopFollowingProposals()
    }
  }

  @Test
  fun anExpiryReadAfterTheDeadlineIsFinal() = runTest {
    val deadline = proposal(ReplacementResponse.PENDING).answerDeadline
    checklist.now = deadline
    checklist.replacementsFor = { mapOf(milk.productId to proposal(ReplacementResponse.PENDING)) }
    val list =
        ShoppingChecklistViewModel(
            orders,
            counting,
            trip.id,
            proposalRefreshMillis = REFRESH,
            now = { deadline },
        )
    list.refresh()
    advanceUntilIdle()
    list.followProposals()
    try {
      advanceTimeBy(3 * REFRESH)
      runCurrent()
      assertEquals(1, reads)
    } finally {
      list.stopFollowingProposals()
    }
  }

  @Test
  fun aFailedQuietReadKeepsTheListAndAnEmptyOneReplacesIt() = runTest {
    checklist.replacementsFor = { mapOf(milk.productId to proposal(ReplacementResponse.PENDING)) }
    val list = viewModel()
    list.refresh()
    advanceUntilIdle()
    list.followProposals()
    // Stopped even if an assertion fails, or the endless follower would keep the test running.
    try {
      // The read fails: the list stays shown.
      checklist.forcedError = OrderError.Unknown
      advanceTimeBy(REFRESH + 1)
      runCurrent()
      assertEquals(milk.productId, list.content().items.single().productId)
      // The last order leaves the trip while its proposal waits: the list empties.
      checklist.forcedError = null
      checklist.paymentFor = { null }
      advanceTimeBy(REFRESH)
      runCurrent()
      assertEquals(ShoppingChecklistUiState.Empty, list.uiState.value)
    } finally {
      list.stopFollowingProposals()
    }
  }

  @Test
  fun followingAgainKeepsOneFollowerAndStoppingEndsTheReloads() = runTest {
    checklist.replacementsFor = { mapOf(milk.productId to proposal(ReplacementResponse.PENDING)) }
    val list = viewModel(counting, milkAndBread)
    list.refresh()
    advanceUntilIdle()
    // The screen resumes twice: one reload per period, not two.
    list.followProposals()
    list.followProposals()
    advanceTimeBy(REFRESH + 1)
    runCurrent()
    assertEquals(2, reads)
    // The screen pauses: the waiting proposal is no longer followed.
    list.stopFollowingProposals()
    advanceTimeBy(3 * REFRESH)
    runCurrent()
    assertEquals(2, reads)
  }

  @Test
  fun aQuietReloadReadBeforeATickIsDroppedAndOfflineNothingReloads() = runTest {
    val readGate = CompletableDeferred<Unit>()
    var holdReads = false
    val slowReads =
        object : ShoppingChecklistRepository by checklist {
          override suspend fun getChecklist(tripId: String, orders: List<Order>) =
              checklist.getChecklist(tripId, orders).also {
                reads++
                if (holdReads) readGate.await()
              }
        }
    val online = MutableStateFlow(true)
    checklist.replacementsFor = { mapOf(milk.productId to proposal(ReplacementResponse.PENDING)) }
    val list =
        ShoppingChecklistViewModel(
            milkAndBread,
            slowReads,
            trip.id,
            online = online,
            proposalRefreshMillis = REFRESH,
        )
    list.refresh()
    advanceUntilIdle()
    list.followProposals()
    holdReads = true
    advanceTimeBy(REFRESH + 1)
    runCurrent()
    assertEquals(2, reads)
    // Bread is ticked while the quiet reload holds the list as it was before the tick.
    list.setPurchased(list.content().items.single { it.productId == bread.productId }, true)
    runCurrent()
    holdReads = false
    readGate.complete(Unit)
    runCurrent()
    assertTrue(list.content().items.single { it.productId == bread.productId }.purchased)
    // Offline, the open list is not read again.
    online.value = false
    runCurrent()
    advanceTimeBy(3 * REFRESH)
    runCurrent()
    assertEquals(2, reads)
    // The follower lives in the ViewModel scope: stop it so the test can end.
    list.stopFollowingProposals()
  }
}
