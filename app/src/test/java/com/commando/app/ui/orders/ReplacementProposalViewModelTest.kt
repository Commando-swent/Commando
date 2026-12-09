package com.commando.app.ui.orders

// AI assistance: Claude Code.
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.OrderError
import com.commando.app.data.repository.OrderRepository
import com.commando.app.data.repository.OrderResult
import com.commando.app.data.repository.SubstitutionRepository
import com.commando.app.model.MAX_REPLACEMENT_NAME_LENGTH
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.model.REPLACEMENT_ANSWER_WINDOW_MINUTES
import com.commando.app.model.ReplacementProposal
import com.commando.app.model.ReplacementResponse
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.SubstitutionPreference.ASK_ME
import com.commando.app.model.SubstitutionPreference.SKIP
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Tests of [ReplacementProposalViewModel]: loading the orders of an item and proposing (#655). */
class ReplacementProposalViewModelTest {
  @get:Rule val main = MainDispatcherRule()

  private val now = Instant.parse("2030-01-01T12:00:00Z")
  private val orders = mockk<OrderRepository>()
  private val substitutions = mockk<SubstitutionRepository>()
  private val source = ProfilePhotoSource.Gallery(mockk())
  private val jpeg = byteArrayOf(1, 2, 3)

  private fun order(id: String, minutes: Long, status: OrderStatus = OrderStatus.ACCEPTED) =
      Order(
          id,
          "trip-1",
          "requester-$id",
          listOf(OrderItem("milk", "Milk", 250, 2), OrderItem("eggs", "Eggs", 400, 1)),
          150,
          status,
          now.plusSeconds(minutes * 60),
      )

  private fun proposal(minutesAgo: Long) =
      ReplacementProposal(
          "milk",
          "Oat milk",
          200,
          ReplacementResponse.PENDING,
          now.minusSeconds(minutesAgo * 60),
      )

  private fun viewModel(encodePhoto: suspend (ProfilePhotoSource) -> ByteArray = { jpeg }) =
      ReplacementProposalViewModel(
          orders,
          lazyOf(substitutions),
          "trip-1",
          encodePhoto,
          Clock.fixed(now, ZoneOffset.UTC),
      )

  @Before
  fun setUp() {
    coEvery { orders.getOrdersForTrip("trip-1") } returns
        OrderResult.Success(
            listOf(
                order("late", 2),
                order("early", 1),
                order("pending", 0, OrderStatus.PENDING),
                order("other-trip", 0).copy(tripId = "trip-2"),
                order("no-milk", 0).copy(items = listOf(OrderItem("eggs", "Eggs", 400, 1))),
            )
        )
    coEvery { substitutions.getPreferences(any()) } returns OrderResult.Success(emptyMap())
    coEvery { substitutions.getPreferences("late") } returns
        OrderResult.Success(mapOf("milk" to SKIP))
    coEvery { substitutions.getReplacements(any()) } returns OrderResult.Success(emptyMap())
    coEvery { substitutions.loadReferencePhoto(any(), any()) } returns OrderResult.Success(null)
    coEvery { substitutions.loadReferencePhoto("early", "milk") } returns OrderResult.Success(jpeg)
  }

  /** Opens milk's sheet, starts a proposal for "early" and fills a valid form. */
  private fun ReplacementProposalViewModel.fillValidForm() {
    open("milk", "Milk")
    main.dispatcher.scheduler.advanceUntilIdle()
    startProposal("early")
    attachPhoto(source)
    main.dispatcher.scheduler.advanceUntilIdle()
    setName(" Oat milk ")
    setPrice("2,5")
  }

  @Test
  fun open_listsAcceptedOrdersOfTheTripWithTheItemOldestFirst() =
      runTest(main.dispatcher) {
        val vm = viewModel()
        vm.open("milk", "Milk")
        assertTrue(vm.uiState.value!!.loading)
        advanceUntilIdle()
        val sheet = vm.uiState.value!!
        assertFalse(sheet.loading)
        assertNull(sheet.error)
        assertEquals(listOf("early", "late"), sheet.lines.map { it.orderId })
        val early = sheet.lines[0]
        assertEquals(ASK_ME, early.preference)
        assertEquals(2, early.quantity)
        assertEquals(250, early.originalUnitPriceCents)
        assertArrayEquals(jpeg, early.referencePhoto!!.bytes)
        assertNull(early.status)
        assertEquals(SKIP, sheet.lines[1].preference)
        assertNull(sheet.lines[1].referencePhoto)
      }

  @Test
  fun open_showsProposalStatusAtTheClockTime() =
      runTest(main.dispatcher) {
        coEvery { substitutions.getReplacements("early") } returns
            OrderResult.Success(mapOf("milk" to proposal(minutesAgo = 1)))
        coEvery { substitutions.getReplacements("late") } returns
            OrderResult.Success(
                mapOf("milk" to proposal(minutesAgo = REPLACEMENT_ANSWER_WINDOW_MINUTES))
            )
        val vm = viewModel()
        vm.open("milk", "Milk")
        advanceUntilIdle()
        val (early, late) = vm.uiState.value!!.lines
        assertEquals(ReplacementStatus.PENDING, early.status)
        assertEquals("Oat milk", early.proposalName)
        assertEquals(200, early.proposalPriceCents)
        assertEquals(ReplacementStatus.EXPIRED, late.status)
      }

  @Test
  fun loadError_isShownAndRefreshRetries() =
      runTest(main.dispatcher) {
        coEvery { substitutions.getReplacements("late") } returns
            OrderResult.Error(OrderError.NetworkError)
        val vm = viewModel()
        vm.open("milk", "Milk")
        advanceUntilIdle()
        assertEquals(OrderError.NetworkError, vm.uiState.value!!.error)
        assertEquals(emptyList<ReplacementLine>(), vm.uiState.value!!.lines)

        coEvery { substitutions.getReplacements("late") } returns OrderResult.Success(emptyMap())
        vm.refresh()
        advanceUntilIdle()
        assertNull(vm.uiState.value!!.error)
        assertEquals(2, vm.uiState.value!!.lines.size)
      }

  @Test
  fun closingDropsALateLoad() =
      runTest(main.dispatcher) {
        val gate = CompletableDeferred<OrderResult<List<Order>>>()
        coEvery { orders.getOrdersForTrip("trip-1") } coAnswers { gate.await() }
        val vm = viewModel()
        vm.open("milk", "Milk")
        advanceUntilIdle()
        vm.close()
        gate.complete(OrderResult.Success(listOf(order("early", 1))))
        advanceUntilIdle()
        assertNull(vm.uiState.value)
      }

  @Test
  fun form_canBeSentOnlyWithPhotoValidNameAndPriceUpToThePricePaid() =
      runTest(main.dispatcher) {
        val vm = viewModel()
        vm.fillValidForm()
        val line = vm.uiState.value!!.lines.first()
        val form = vm.uiState.value!!.form!!
        assertEquals(250, form.copy(price = "2.50").sendablePriceCents(line))
        assertEquals(250, form.sendablePriceCents(line))
        assertNull(form.copy(photo = null).sendablePriceCents(line))
        assertNull(form.copy(preparingPhoto = true).sendablePriceCents(line))
        assertNull(form.copy(sending = true).sendablePriceCents(line))
        assertNull(form.copy(name = "  ").sendablePriceCents(line))
        assertNull(form.copy(price = "2.51").sendablePriceCents(line))
        assertNull(form.copy(price = "two").sendablePriceCents(line))
        assertEquals(0, form.copy(price = "0").sendablePriceCents(line))

        vm.setName("x".repeat(MAX_REPLACEMENT_NAME_LENGTH + 1))
        assertEquals(MAX_REPLACEMENT_NAME_LENGTH, vm.uiState.value!!.form!!.name.length)
      }

  @Test
  fun send_storesTheProposalAndReloads() =
      runTest(main.dispatcher) {
        coEvery {
          substitutions.proposeReplacement("early", "milk", " Oat milk ", 250, jpeg)
        } returns OrderResult.Success(Unit)
        val vm = viewModel()
        vm.fillValidForm()
        coEvery { substitutions.getReplacements("early") } returns
            OrderResult.Success(mapOf("milk" to proposal(minutesAgo = 0)))
        vm.send()
        assertTrue(vm.uiState.value!!.form!!.sending)
        advanceUntilIdle()
        coVerify(exactly = 1) {
          substitutions.proposeReplacement(any(), any(), any(), any(), any())
        }
        val sheet = vm.uiState.value!!
        assertNull(sheet.form)
        assertEquals(ReplacementStatus.PENDING, sheet.lines.first().status)
      }

  @Test
  fun failedSend_keepsTheFormWithItsError() =
      runTest(main.dispatcher) {
        coEvery { substitutions.proposeReplacement(any(), any(), any(), any(), any()) } returns
            OrderResult.Error(OrderError.PermissionDenied)
        val vm = viewModel()
        vm.fillValidForm()
        vm.send()
        advanceUntilIdle()
        val form = vm.uiState.value!!.form!!
        assertFalse(form.sending)
        assertEquals(OrderError.PermissionDenied, form.error)
        assertEquals(" Oat milk ", form.name)
      }

  @Test
  fun invalidFormIsNotSent() =
      runTest(main.dispatcher) {
        val vm = viewModel()
        vm.fillValidForm()
        vm.setPrice("9")
        vm.send()
        advanceUntilIdle()
        coVerify(exactly = 0) {
          substitutions.proposeReplacement(any(), any(), any(), any(), any())
        }
        vm.cancelProposal()
        assertNull(vm.uiState.value!!.form)
      }

  @Test
  fun unusablePhotoKeepsThePreviousOneAndCancelDropsALateEncoding() =
      runTest(main.dispatcher) {
        var encode: suspend (ProfilePhotoSource) -> ByteArray = { jpeg }
        val vm = viewModel { encode(it) }
        vm.fillValidForm()
        encode = { error("unreadable") }
        vm.attachPhoto(source)
        advanceUntilIdle()
        val form = vm.uiState.value!!.form!!
        assertTrue(form.photoFailed)
        assertArrayEquals(jpeg, form.photo!!.bytes)

        val gate = CompletableDeferred<ByteArray>()
        encode = { gate.await() }
        vm.attachPhoto(source)
        assertTrue(vm.uiState.value!!.form!!.preparingPhoto)
        vm.cancelProposal()
        vm.startProposal("early")
        gate.complete(byteArrayOf(9))
        advanceUntilIdle()
        assertEquals(ReplacementForm("early"), vm.uiState.value!!.form)
      }
}
