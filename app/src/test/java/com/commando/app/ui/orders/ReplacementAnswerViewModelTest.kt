package com.commando.app.ui.orders

// AI assistance: Claude Code.
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.REPLACEMENT_ANSWER_WINDOW_MINUTES
import com.commando.app.model.ReplacementProposal
import com.commando.app.model.ReplacementResponse
import com.commando.app.model.ReplacementStatus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReplacementAnswerViewModelTest {
  @get:Rule val main = MainDispatcherRule()

  private val start = Instant.parse("2026-12-10T12:00:00Z")
  private val milk = OrderItem("milk", "Milk", 230, 2)
  private val bread = OrderItem("bread", "Bread", 400, 1)
  private val eggs = OrderItem("eggs", "Eggs", 500, 1)
  private val order =
      OrderPaymentFixture.order.copy(
          items = listOf(milk, bread, eggs),
          status = OrderStatus.ACCEPTED,
      )
  private val content = OrderDetailsUiState.Content(order, OrderPaymentFixture.trip, "requester")
  private val details = MutableStateFlow<OrderDetailsUiState>(content)
  private val sessions = MutableSharedFlow<String?>()
  private var user: String? = "requester"
  private val repository = mockk<SubstitutionRepository>()
  private val photo = byteArrayOf(1, 2, 3)

  private fun proposal(productId: String, name: String) =
      ReplacementProposal(productId, name, 210, ReplacementResponse.PENDING, start)

  private val proposals =
      mapOf(
          "bread" to proposal("bread", "Rye bread"),
          "milk" to proposal("milk", "Oat milk"),
          // A proposal for a product that is not in the order is not shown.
          "ghost" to proposal("ghost", "Ghost"),
      )

  /** [aheadSeconds] puts this device's clock ahead of the server's, which wrote proposedAt. */
  private fun model(aheadSeconds: Long = 0) =
      ReplacementAnswerViewModel(
          order.id,
          lazy { repository },
          { user },
          sessions,
          details,
          { start.plusSeconds(aheadSeconds).plusMillis(main.dispatcher.scheduler.currentTime) },
      )

  private fun stubLoad() {
    coEvery { repository.getReplacements(order.id) } returns RepositoryResult.Success(proposals)
    coEvery { repository.loadReplacementPhoto(order.id, "milk") } returns
        RepositoryResult.Success(photo)
    coEvery { repository.loadReplacementPhoto(order.id, "bread") } returns
        RepositoryResult.Error(OrderError.NetworkError)
  }

  @Test
  fun panelIsHiddenForAnyoneButTheRequesterOfAnAcceptedOrder() =
      runTest(main.dispatcher) {
        for (hidden in
            listOf(
                OrderDetailsUiState.Loading,
                content.copy(live = false),
                content.copy(viewerId = null),
                content.copy(viewerId = OrderPaymentFixture.trip.ownerId),
                content.copy(order = order.copy(id = "other")),
                content.copy(order = order.copy(status = OrderStatus.PENDING)),
            )) {
          details.value = hidden
          val vm = model()
          advanceUntilIdle()
          vm.refresh()
          vm.answer("milk", accept = true)
          assertEquals(ReplacementAnswersState(), vm.state.value)
        }
        coVerify(exactly = 0) { repository.getReplacements(any()) }
      }

  @Test
  fun loadsProposalsInOrderItemOrderWithTheirPhotos() =
      runTest(main.dispatcher) {
        stubLoad()
        val vm = model()
        runCurrent()

        val state = vm.state.value
        assertTrue(state.visible)
        assertTrue(state.canAnswer)
        assertFalse(state.loading)
        assertEquals(listOf(milk, bread), state.answers.map { it.item })
        assertEquals("Oat milk", state.answers[0].proposal.name)
        assertArrayEquals(photo, state.answers[0].photo?.bytes)
        // A photo that fails to load leaves the proposal answerable without it.
        assertNull(state.answers[1].photo)
        assertEquals(start, state.now)
        assertEquals(ReplacementStatus.PENDING, state.answers[0].statusAt(state.now))

        // A new Order Details state (here READY_FOR_HANDOFF) keeps the answers but stops answering.
        details.value = content.copy(order = order.copy(status = OrderStatus.READY_FOR_HANDOFF))
        runCurrent()
        assertFalse(vm.state.value.canAnswer)
        assertEquals(2, vm.state.value.answers.size)
        vm.answer("milk", accept = true)
        coVerify(exactly = 1) { repository.getReplacements(order.id) }
        coVerify(exactly = 0) { repository.respondToReplacement(any(), any(), any()) }
      }

  @Test
  fun countdownTicksUntilEveryProposalExpires() =
      runTest(main.dispatcher) {
        stubLoad()
        val vm = model()
        runCurrent()

        advanceTimeBy(REPLACEMENT_COUNTDOWN_TICK_MILLIS * 3)
        runCurrent()
        assertEquals(start.plusSeconds(3), vm.state.value.now)

        // advanceUntilIdle only returns because the countdown stops once nothing is pending.
        advanceUntilIdle()
        val now = vm.state.value.now
        assertEquals(
            start.plusSeconds(TimeUnit.MINUTES.toSeconds(REPLACEMENT_ANSWER_WINDOW_MINUTES)),
            now,
        )
        assertTrue(vm.state.value.answers.all { it.statusAt(now) == ReplacementStatus.EXPIRED })

        // Late on this clock only: the answer is still sent, and the server's EXPIRED is final.
        coEvery { repository.respondToReplacement(order.id, "milk", true) } returns
            RepositoryResult.Success(ReplacementStatus.EXPIRED)
        assertTrue(vm.state.value.answers[0].answerable)
        vm.answer("milk", accept = true)
        runCurrent()
        assertFalse(vm.state.value.answers[0].answerable)
        vm.answer("milk", accept = true)
        coVerify(exactly = 1) { repository.respondToReplacement(order.id, "milk", true) }
      }

  @Test
  fun deviceClockAheadOfTheServerStillAnswersInTime() =
      runTest(main.dispatcher) {
        stubLoad()
        coEvery { repository.respondToReplacement(order.id, "milk", true) } returns
            RepositoryResult.Success(ReplacementStatus.ACCEPTED)
        // Six minutes ahead: this clock already sees the fresh proposal as expired.
        val vm = model(aheadSeconds = 6 * 60)
        runCurrent()
        val milk = vm.state.value.answers[0]
        assertEquals(ReplacementStatus.EXPIRED, milk.statusAt(vm.state.value.now))

        vm.answer("milk", accept = true)
        runCurrent()
        coVerify(exactly = 1) { repository.respondToReplacement(order.id, "milk", true) }
        assertEquals(
            ReplacementStatus.ACCEPTED,
            vm.state.value.answers[0].statusAt(vm.state.value.now),
        )
      }

  @Test
  fun loadErrorCanBeRetried() =
      runTest(main.dispatcher) {
        coEvery { repository.getReplacements(order.id) } returns
            RepositoryResult.Error(OrderError.NetworkError)
        val vm = model()
        runCurrent()
        assertEquals(OrderError.NetworkError, vm.state.value.error)
        assertFalse(vm.state.value.loading)

        stubLoad()
        vm.refresh()
        assertTrue(vm.state.value.loading)
        assertNull(vm.state.value.error)
        runCurrent()
        assertEquals(2, vm.state.value.answers.size)
      }

  @Test
  fun answersShowTheServerStatus() =
      runTest(main.dispatcher) {
        stubLoad()
        val reply = CompletableDeferred<OrderResult<ReplacementStatus>>()
        coEvery { repository.respondToReplacement(order.id, "milk", true) } coAnswers
            {
              reply.await()
            }
        // The server's clock decided the answer was late.
        coEvery { repository.respondToReplacement(order.id, "bread", false) } returns
            RepositoryResult.Success(ReplacementStatus.EXPIRED)
        val vm = model()
        runCurrent()

        vm.answer("milk", accept = true)
        runCurrent()
        assertTrue(vm.state.value.answers[0].answering)
        // A second tap while the first answer is on its way sends nothing.
        vm.answer("milk", accept = false)
        vm.answer("unknown", accept = true)
        reply.complete(RepositoryResult.Success(ReplacementStatus.ACCEPTED))
        runCurrent()
        val accepted = vm.state.value.answers[0]
        assertFalse(accepted.answering)
        assertEquals(ReplacementStatus.ACCEPTED, accepted.statusAt(vm.state.value.now))

        vm.answer("bread", accept = false)
        runCurrent()
        assertEquals(ReplacementStatus.EXPIRED, vm.state.value.answers[1].statusAt(start))

        coVerify(exactly = 1) { repository.respondToReplacement(order.id, "milk", any()) }
        // Nothing is pending any more, so the countdown has stopped.
        advanceUntilIdle()
      }

  @Test
  fun answerErrorIsShownAndCanBeRetried() =
      runTest(main.dispatcher) {
        stubLoad()
        coEvery { repository.respondToReplacement(order.id, "milk", false) } returnsMany
            listOf(
                RepositoryResult.Error(OrderError.PermissionDenied),
                RepositoryResult.Success(ReplacementStatus.DECLINED),
            )
        val vm = model()
        runCurrent()

        vm.answer("milk", accept = false)
        runCurrent()
        assertEquals(OrderError.PermissionDenied, vm.state.value.answers[0].error)
        assertFalse(vm.state.value.answers[0].answering)

        vm.answer("milk", accept = false)
        assertNull(vm.state.value.answers[0].error)
        runCurrent()
        assertEquals(ReplacementStatus.DECLINED, vm.state.value.answers[0].answeredStatus)
      }

  @Test
  fun sessionChangeDropsLateResults() =
      runTest(main.dispatcher) {
        val load = CompletableDeferred<OrderResult<Map<String, ReplacementProposal>>>()
        coEvery { repository.getReplacements(order.id) } coAnswers { load.await() }
        val vm = model()
        runCurrent()
        assertTrue(vm.state.value.loading)

        user = "someone-else"
        sessions.emit(user)
        load.complete(RepositoryResult.Success(proposals))
        runCurrent()
        assertEquals(ReplacementAnswersState(), vm.state.value)

        // The old account's panel cannot be reopened.
        details.value = content.copy(order = order.copy(revision = 1))
        runCurrent()
        vm.refresh()
        assertEquals(ReplacementAnswersState(), vm.state.value)
      }

  @Test
  fun hiddenPanelDropsALateAnswer() =
      runTest(main.dispatcher) {
        stubLoad()
        val reply = CompletableDeferred<OrderResult<ReplacementStatus>>()
        coEvery { repository.respondToReplacement(order.id, "milk", true) } coAnswers
            {
              reply.await()
            }
        val vm = model()
        runCurrent()
        vm.answer("milk", accept = true)
        runCurrent()

        details.value = OrderDetailsUiState.Loading
        runCurrent()
        reply.complete(RepositoryResult.Success(ReplacementStatus.ACCEPTED))
        runCurrent()
        assertEquals(ReplacementAnswersState(), vm.state.value)
      }

  @Test
  fun anotherAccountCannotAnswerOrReloadAndLatePhotosAreDropped() =
      runTest(main.dispatcher) {
        stubLoad()
        val late = CompletableDeferred<OrderResult<ByteArray?>>()
        coEvery { repository.loadReplacementPhoto(order.id, "milk") } coAnswers { late.await() }
        val vm = model()
        runCurrent()
        // The same account signing in again changes nothing.
        sessions.emit(user)
        // A reload drops the photo of the first load and restarts the countdown.
        vm.refresh()
        late.complete(RepositoryResult.Success(photo))
        runCurrent()
        assertEquals(2, vm.state.value.answers.size)
        coVerify(exactly = 2) { repository.getReplacements(order.id) }

        user = "someone-else"
        vm.answer("milk", accept = true)
        vm.refresh()
        coVerify(exactly = 0) { repository.respondToReplacement(any(), any(), any()) }
        coVerify(exactly = 2) { repository.getReplacements(order.id) }
      }

  @Test
  fun defaultClockIsTheSystemClock() {
    details.value = OrderDetailsUiState.Loading
    val vm = ReplacementAnswerViewModel(order.id, lazy { repository }, { user }, sessions, details)
    assertEquals(ReplacementAnswersState(), vm.state.value)
  }
}
