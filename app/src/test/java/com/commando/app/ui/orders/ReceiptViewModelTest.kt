package com.commando.app.ui.orders

import android.graphics.Bitmap
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.orders.ReceiptRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.Order
import com.commando.app.model.OrderStatus
import com.commando.app.model.ProfilePhotoSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReceiptViewModelTest {
  @get:Rule val main = MainDispatcherRule()
  private val order =
      OrderPaymentFixture.order.copy(paymentDueAt = java.time.Instant.parse("2099-01-01T00:00:00Z"))
  private val trip = OrderPaymentFixture.trip
  private var user: String? = trip.ownerId
  private val sessions = MutableSharedFlow<String?>()
  private val details =
      MutableStateFlow<OrderDetailsUiState>(OrderDetailsUiState.Content(order, trip, user))
  private var identity: (() -> String?)? = null
  private var reads = 0
  private var writes = 0
  private val source = ProfilePhotoSource.Camera(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888))
  private val photo =
      ByteArrayOutputStream()
          .also { source.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
          .toByteArray()
  private var load: suspend () -> OrderResult<ByteArray?> = { RepositoryResult.Success(null) }
  private var encode: suspend (ProfilePhotoSource) -> ByteArray = { photo }
  private var write: suspend () -> OrderResult<Unit> = { RepositoryResult.Success(Unit) }
  private val repository =
      object : ReceiptRepository {
        override suspend fun load(orderId: String): OrderResult<ByteArray?> {
          reads++
          return load()
        }

        override suspend fun save(
            tripId: String,
            orderIds: List<String>,
            photo: ByteArray,
        ): OrderResult<Unit> {
          assertEquals(trip.id, tripId)
          assertEquals(listOf(order.id), orderIds)
          assertArrayEquals(this@ReceiptViewModelTest.photo, photo)
          writes++
          return write()
        }
      }

  private fun model() =
      ReceiptViewModel(
          order.id,
          { supplied ->
            identity = supplied
            repository
          },
          { user },
          sessions,
          details,
          { encode(it) },
          main.dispatcher,
      )

  @Test
  fun ineligibleDetailsNeverReadOrUploadPrivatePhotos() = runTest {
    val current = details.value as OrderDetailsUiState.Content
    for (state in
        listOf(
            OrderDetailsUiState.Loading,
            current.copy(live = false),
            current.copy(viewerId = "outsider"),
            current.copy(viewerId = order.requesterId),
            current.copy(order = order.copy(id = "other")),
        )) {
      details.value = state
      val vm = model()
      advanceUntilIdle()
      vm.refresh()
      vm.photoFailure()
      vm.save("invalid-selection", source)
      assertEquals(ReceiptState(), vm.state.value)
    }
    user = null
    val ended = model()
    advanceUntilIdle()
    ended.refresh()
    ended.photoFailure()
    assertNull(ended.beginPhotoSelection())
    assertEquals(0, reads)
    assertEquals(0, writes)
  }

  @Test
  fun loadingPreventsDuplicateReadsAndOpeningAPicker() = runTest {
    val gate = CompletableDeferred<Unit>()
    load = {
      gate.await()
      RepositoryResult.Success(null)
    }
    val vm = model()
    runCurrent()
    vm.refresh()
    assertNull(vm.beginPhotoSelection())
    assertEquals(1, reads)
    gate.complete(Unit)
    advanceUntilIdle()
  }

  @Test
  fun endedIdentityCannotPublishAReadBeforeItsSessionEventArrives() = runTest {
    load = {
      user = "other"
      RepositoryResult.Success(null)
    }
    val vm = model()
    advanceUntilIdle()
    assertEquals(ReceiptState(), vm.state.value)
    assertNull(identity?.invoke())
  }

  @Test
  fun endedIdentityCannotPublishAnUploadBeforeItsSessionEventArrives() = runTest {
    val vm = model()
    advanceUntilIdle()
    write = {
      user = "other"
      RepositoryResult.Success(Unit)
    }
    vm.save(requireNotNull(vm.beginPhotoSelection()), source)
    advanceUntilIdle()
    assertEquals(ReceiptState(), vm.state.value)
  }

  @Test
  fun anEndedIdentityCannotPublishAnEncodingFailureOrCancellation() = runTest {
    for (failure in listOf(IOException("Unreadable"), CancellationException())) {
      user = trip.ownerId
      details.value = OrderDetailsUiState.Content(order, trip, user)
      val vm = model()
      advanceUntilIdle()
      encode = {
        user = "other"
        throw failure
      }
      vm.save(requireNotNull(vm.beginPhotoSelection()), source)
      advanceUntilIdle()
      assertEquals(ReceiptState(), vm.state.value)
    }
  }

  @Test
  fun deliveryDuringEncodingWithoutYieldPreventsAnUpload() = runTest {
    val vm = model()
    advanceUntilIdle()
    sessions.emit(user)
    encode = {
      details.value =
          OrderDetailsUiState.Content(order.copy(status = OrderStatus.DELIVERED), trip, user)
      photo
    }
    vm.save(requireNotNull(vm.beginPhotoSelection()), source)
    advanceUntilIdle()
    assertEquals(0, writes)
    assertFalse(vm.state.value.canWrite)
    assertEquals(1, reads)
  }

  @Test
  fun refusedUploadReportsFailureWithoutPublishingTheImage() = runTest {
    val vm = model()
    advanceUntilIdle()
    write = { RepositoryResult.Error(OrderError.PermissionDenied) }
    vm.save(requireNotNull(vm.beginPhotoSelection()), source)
    advanceUntilIdle()
    assertEquals(ReceiptFailure.Save(OrderError.PermissionDenied), vm.state.value.failure)
    assertNull(vm.state.value.image)
  }

  @Test
  fun accountChangeDuringUploadDoesNotExposeItsLateResult() = runTest {
    val gate = CompletableDeferred<Unit>()
    write = {
      withContext(NonCancellable) { gate.await() }
      RepositoryResult.Success(Unit)
    }
    val vm = model()
    advanceUntilIdle()
    vm.save(requireNotNull(vm.beginPhotoSelection()), source)
    runCurrent()
    user = "other"
    sessions.emit(user)
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(ReceiptState(), vm.state.value)
    assertNull(identity?.invoke())
  }

  @Test
  fun confirmedPhotoIsDecodedForTheParticipant() = runTest {
    load = { RepositoryResult.Success(photo) }
    val vm = model()
    advanceUntilIdle()
    assertNotNull(vm.state.value.image)
    assertFalse(vm.state.value.loading)
  }

  @Test
  fun absentReceiptAllowsTheCommandoToAddOne() = runTest {
    val vm = model()
    advanceUntilIdle()
    assertTrue(vm.state.value.visible)
    assertNotNull(vm.beginPhotoSelection())
    assertEquals(user, identity?.invoke())
    assertNull(vm.state.value.image)
  }

  @Test
  fun requesterCanReadButCannotWrite() = runTest {
    user = order.requesterId
    details.value = OrderDetailsUiState.Content(order, trip, user)
    val vm = model()
    advanceUntilIdle()
    assertEquals(1, reads)
    vm.save("invalid-selection", source)
    advanceUntilIdle()
    assertNull(vm.beginPhotoSelection())
    assertEquals(0, writes)
  }

  @Test
  fun readFailureCanBeRefreshedWithoutUploading() = runTest {
    load = { RepositoryResult.Error(OrderError.Unknown) }
    val vm = model()
    advanceUntilIdle()
    assertEquals(ReceiptFailure.Load(OrderError.Unknown), vm.state.value.failure)
    load = { RepositoryResult.Success(null) }
    vm.refresh()
    advanceUntilIdle()
    assertFalse(vm.state.value.failed)
    assertEquals(2, reads)
    assertEquals(0, writes)
  }

  @Test
  fun onlyIdenticalNegotiationDataSkipsReloadDuringCapture() = runTest {
    val vm = model()
    runCurrent()
    var reloads = 0
    val reload: () -> Unit = { reloads++ }
    null.refreshAfterNegotiation(order, trip, reload)
    vm.refreshAfterNegotiation(order, trip, reload)
    assertEquals(2, reloads)
    val token = requireNotNull(vm.beginPhotoSelection())
    vm.refreshAfterNegotiation(order, trip, reload)
    assertEquals(2, reloads)
    vm.refreshAfterNegotiation(order.copy(status = OrderStatus.CANCELLED), trip, reload)
    vm.refreshAfterNegotiation(order, trip.copy(ownerId = "another"), reload)
    assertEquals(4, reloads)
    vm.cancelPhotoSelection(token)
    vm.refreshAfterNegotiation(order, trip, reload)
    details.value = OrderDetailsUiState.Loading
    vm.refreshAfterNegotiation(order, trip, reload)
    assertEquals(6, reloads)
  }

  @Test
  fun failedPickerConfirmationClearsDetailsButCancellationPropagates() = runTest {
    val trips = FakeTripRepository(trip.ownerId, initialTrips = listOf(trip))
    var failure: Exception? = null
    val orders =
        object :
            OrderRepository by FakeOrderRepository(
                { user },
                listOf(order),
                tripRepository = trips,
            ) {
          override fun observeOrder(orderId: String) = flowOf(null)

          override suspend fun getOrderById(orderId: String): OrderResult<Order> {
            failure?.let { throw it }
            return RepositoryResult.Success(order)
          }
        }
    val screen = OrderDetailsViewModel(order.id, orders, trips, { user }, sessions)
    runCurrent()
    failure = CancellationException()
    screen.observeOrderUpdates(returningFromPicker = true)
    runCurrent()
    assertTrue(screen.uiState.value is OrderDetailsUiState.Content)
    failure = IOException()
    screen.observeOrderUpdates(returningFromPicker = true)
    runCurrent()
    assertEquals(OrderDetailsUiState.OfflineUnavailable, screen.uiState.value)
  }

  @Test
  fun pickerReturnReconfirmsInitialNullButLaterLossClearsTheReceipt() = runTest {
    val updates = MutableSharedFlow<OrderResult<Order>?>()
    val trips = FakeTripRepository(trip.ownerId, initialTrips = listOf(trip))
    var lookups = 0
    val orders =
        object :
            OrderRepository by FakeOrderRepository(
                { user },
                listOf(order),
                tripRepository = trips,
            ) {
          override fun observeOrder(orderId: String) = updates

          override suspend fun getOrderById(orderId: String): OrderResult<Order> {
            lookups++
            return RepositoryResult.Success(order)
          }
        }
    val screen = OrderDetailsViewModel(order.id, orders, trips, { user }, sessions)
    val vm =
        ReceiptViewModel(
            order.id,
            { repository },
            { user },
            sessions,
            screen.uiState,
            { photo },
            main.dispatcher,
        )
    runCurrent()
    val token = requireNotNull(vm.beginPhotoSelection())
    val observer = screen.observeOrderUpdates(returningFromPicker = vm.photoInProgress)
    runCurrent()
    val before = lookups
    updates.emit(null)
    runCurrent()
    assertEquals(before + 1, lookups)
    vm.save(token, source)
    runCurrent()
    assertEquals(1, writes)
    assertNotNull(vm.state.value.image)
    updates.emit(RepositoryResult.Success(order))
    runCurrent()
    updates.emit(null)
    runCurrent()
    assertFalse(vm.state.value.visible)
    assertNull(vm.state.value.image)
    assertEquals(before + 1, lookups)
    observer.cancel()
  }

  @Test
  fun restartedObserverReconcilesChangedOrderWithoutCancellingUpload() =
      replayObservationDuringUpload(OrderStatus.READY_FOR_HANDOFF)

  @Test
  fun cancellationSnapshotInvalidatesUploadBeforeReconciliationCompletes() =
      replayObservationDuringUpload(OrderStatus.CANCELLED)

  private fun replayObservationDuringUpload(status: OrderStatus) = runTest {
    val trips = FakeTripRepository(trip.ownerId, initialTrips = listOf(trip))
    val observed = order.copy(status = status)
    val cancel = CompletableDeferred<OrderResult<Order>>()
    val reread = CompletableDeferred<OrderResult<Order>>()
    val orders =
        object :
            OrderRepository by FakeOrderRepository(
                { user },
                listOf(order),
                tripRepository = trips,
            ) {
          override suspend fun cancelAcceptedOrder(orderId: String) = cancel.await()

          override fun observeOrder(orderId: String) = flowOf(RepositoryResult.Success(observed))

          override suspend fun getOrderById(orderId: String) =
              if (cancel.isCompleted) reread.await() else RepositoryResult.Success(order)
        }
    val screen = OrderDetailsViewModel(order.id, orders, trips, { user }, sessions)
    val vm =
        ReceiptViewModel(
            order.id,
            { repository },
            { user },
            sessions,
            screen.uiState,
            { photo },
            main.dispatcher,
        )
    val upload = CompletableDeferred<OrderResult<Unit>>()
    write = { upload.await() }
    runCurrent()
    val token = requireNotNull(vm.beginPhotoSelection())
    screen.cancel()
    vm.save(token, source)
    val observer = screen.observeOrderUpdates(returningFromPicker = true)
    runCurrent()
    assertTrue((screen.uiState.value as OrderDetailsUiState.Content).isSaving)
    assertEquals(1, writes)
    cancel.complete(RepositoryResult.Error(OrderError.NetworkError))
    runCurrent()
    assertEquals(status == OrderStatus.READY_FOR_HANDOFF, vm.state.value.saving)
    reread.complete(RepositoryResult.Success(observed))
    runCurrent()
    assertEquals(observed, (screen.uiState.value as OrderDetailsUiState.Content).order)
    upload.complete(RepositoryResult.Success(Unit))
    advanceUntilIdle()
    assertEquals(status == OrderStatus.READY_FOR_HANDOFF, vm.state.value.image != null)
    observer.cancel()
  }

  @Test
  fun resumeDuringInitialLoadingDoesNotQueueAStaleRefresh() = runTest {
    details.value = OrderDetailsUiState.Loading
    val vm = model()
    runCurrent()
    var refreshes = 0
    vm.refreshOrderWhenReceiptIdle { refreshes++ }
    assertEquals(1, refreshes)
    assertEquals(0, reads)
  }

  @Test
  fun tripChangeDuringEncodingRejectsTheOldPhoto() = runTest {
    val vm = model()
    runCurrent()
    encode = {
      val other = trip.copy(id = "other")
      details.value = OrderDetailsUiState.Content(order.copy(tripId = other.id), other, user)
      photo
    }
    vm.save(requireNotNull(vm.beginPhotoSelection()), source)
    advanceUntilIdle()
    assertEquals(0, writes)
    assertNull(vm.state.value.image)
  }

  @Test
  fun undatedOrderRefreshesPaymentWhilePickerIsOpen() = runTest {
    details.value = OrderDetailsUiState.Content(OrderPaymentFixture.order, trip, user)
    val vm = model()
    runCurrent()
    val token = requireNotNull(vm.beginPhotoSelection())
    var refreshes = 0
    vm.refreshOrderWhenReceiptIdle { refreshes++ }
    assertEquals(1, refreshes)
    vm.cancelPhotoSelection(token)
    assertEquals(1, refreshes)
  }

  @Test
  fun orderResumeWaitsForThePickerAndConfirmedUpload() = runTest {
    val vm = model()
    advanceUntilIdle()
    val selection = requireNotNull(vm.beginPhotoSelection())
    val gate = CompletableDeferred<Unit>()
    write = {
      gate.await()
      RepositoryResult.Success(Unit)
    }
    var refreshes = 0
    vm.refreshOrderWhenReceiptIdle {
      refreshes++
      details.value = OrderDetailsUiState.Loading
    }
    runCurrent()
    assertEquals(0, refreshes)
    vm.save(selection, source)
    runCurrent()
    assertEquals(1, writes)
    assertEquals(0, refreshes)
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(1, refreshes)
  }

  @Test
  fun resumeAfterTheResultWaitsForSavingAndCoalescesRefreshes() = runTest {
    val vm = model()
    advanceUntilIdle()
    val gate = CompletableDeferred<Unit>()
    write = {
      gate.await()
      RepositoryResult.Success(Unit)
    }
    vm.save(requireNotNull(vm.beginPhotoSelection()), source)
    var refreshes = 0
    repeat(2) { vm.refreshOrderWhenReceiptIdle { refreshes++ } }
    runCurrent()
    assertNull(vm.beginPhotoSelection())
    assertEquals(0, refreshes)
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(1, refreshes)
    assertEquals(1, writes)
  }

  @Test
  fun cancelledPickerReleasesTheRefreshWithoutUploading() = runTest {
    val vm = model()
    advanceUntilIdle()
    val selection = requireNotNull(vm.beginPhotoSelection())
    var refreshes = 0
    vm.refreshOrderWhenReceiptIdle { refreshes++ }
    vm.cancelPhotoSelection("older-selection")
    assertEquals(0, refreshes)
    vm.cancelPhotoSelection(selection)
    vm.cancelPhotoSelection(selection)
    assertEquals(1, refreshes)
    vm.refresh()
    advanceUntilIdle()
    assertEquals(2, reads)
    assertEquals(0, writes)
  }

  @Test
  fun failedSaveDoesNotLetResumeEraseItsFeedback() = runTest {
    val vm = model()
    advanceUntilIdle()
    val selection = requireNotNull(vm.beginPhotoSelection())
    vm.refreshOrderWhenReceiptIdle { details.value = OrderDetailsUiState.Loading }
    write = { RepositoryResult.Error(OrderError.Unknown) }
    vm.save(selection, source)
    advanceUntilIdle()
    assertEquals(ReceiptFailure.Save(OrderError.Unknown), vm.state.value.failure)
  }

  @Test
  fun failedUploadKeepsFeedbackAndAllowsANewResumeOrSelection() = runTest {
    val vm = model()
    advanceUntilIdle()
    val selection = requireNotNull(vm.beginPhotoSelection())
    var refreshes = 0
    vm.refreshOrderWhenReceiptIdle { refreshes++ }
    encode = { throw IOException("Unreadable camera capture") }
    vm.save(selection, source)
    advanceUntilIdle()
    assertEquals(0, refreshes)
    assertTrue(vm.state.value.failed)
    vm.refreshOrderWhenReceiptIdle { refreshes++ }
    assertEquals(1, refreshes)
    assertNotNull(vm.beginPhotoSelection())
    assertEquals(0, writes)
  }

  @Test
  fun pickerLaunchFailureKeepsFeedbackWithoutADeferredReload() = runTest {
    val vm = model()
    advanceUntilIdle()
    vm.beginPhotoSelection()
    var refreshes = 0
    vm.refreshOrderWhenReceiptIdle { refreshes++ }
    vm.photoFailure()
    assertEquals(0, refreshes)
    assertTrue(vm.state.value.failed)
  }

  @Test
  fun losingEligibilityDropsTheDeferredRefreshAndLatePhoto() = runTest {
    val vm = model()
    advanceUntilIdle()
    val selection = requireNotNull(vm.beginPhotoSelection())
    var refreshes = 0
    vm.refreshOrderWhenReceiptIdle { refreshes++ }
    details.value = (details.value as OrderDetailsUiState.Content).copy(live = false)
    advanceUntilIdle()
    vm.cancelPhotoSelection(selection)
    vm.save(selection, source)
    advanceUntilIdle()
    assertEquals(0, refreshes)
    assertEquals(0, writes)
  }

  @Test
  fun idleResumeRefreshesImmediatelyButEndedSessionsDoNot() = runTest {
    val vm = model()
    advanceUntilIdle()
    var refreshes = 0
    vm.refreshOrderWhenReceiptIdle { refreshes++ }
    assertEquals(1, refreshes)
    val token = requireNotNull(vm.beginPhotoSelection())
    vm.refreshOrderWhenReceiptIdle { refreshes++ }
    user = "other"
    vm.cancelPhotoSelection(token)
    assertEquals(1, refreshes)
    vm.refreshOrderWhenReceiptIdle { refreshes++ }
    assertEquals(1, refreshes)
    assertEquals(ReceiptState(), vm.state.value)
  }

  @Test
  fun resumeBeforeTheFirstDetailsEmissionLoadsOnlyOnce() = runTest {
    val vm = model()
    vm.refresh()
    assertEquals(0, reads)
    advanceUntilIdle()
    assertEquals(1, reads)
  }

  @Test
  fun resumeReceiptRefreshDoesNotDiscardAnOutstandingPickerResult() = runTest {
    val vm = model()
    advanceUntilIdle()
    val selection = requireNotNull(vm.beginPhotoSelection())
    val gate = CompletableDeferred<Unit>()
    load = {
      gate.await()
      RepositoryResult.Success(null)
    }
    vm.refresh()
    vm.save(selection, source)
    runCurrent()
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(1, writes)
    assertNotNull(vm.state.value.image)
  }

  @Test
  fun duplicateTapsDoNotUploadTwice() = runTest {
    val gate = CompletableDeferred<Unit>()
    write = {
      gate.await()
      RepositoryResult.Success(Unit)
    }
    val vm = model()
    advanceUntilIdle()
    val selection = requireNotNull(vm.beginPhotoSelection())
    vm.save(selection, source)
    vm.save(selection, source)
    runCurrent()
    assertTrue(vm.state.value.saving)
    assertEquals(1, writes)
    gate.complete(Unit)
    advanceUntilIdle()
    assertNotNull(vm.state.value.image)
    assertFalse(vm.state.value.saving)
  }

  @Test
  fun failedEncodingNeverUploads() = runTest {
    encode = { error("Unreadable image") }
    val vm = model()
    advanceUntilIdle()
    vm.save(requireNotNull(vm.beginPhotoSelection()), source)
    advanceUntilIdle()
    assertTrue(vm.state.value.failed)
    assertEquals(0, writes)
  }

  @Test
  fun accountChangeDuringEncodingDiscardsTheOldPhoto() = runTest {
    val gate = CompletableDeferred<Unit>()
    encode = {
      withContext(NonCancellable) { gate.await() }
      photo
    }
    val vm = model()
    advanceUntilIdle()
    vm.save(requireNotNull(vm.beginPhotoSelection()), source)
    runCurrent()
    user = "other"
    sessions.emit(user)
    user = trip.ownerId
    sessions.emit(user)
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(ReceiptState(), vm.state.value)
    assertEquals(0, writes)
  }

  @Test
  fun offlineTransitionRejectsALateServerRead() = runTest {
    val gate = CompletableDeferred<Unit>()
    load = {
      withContext(NonCancellable) { gate.await() }
      RepositoryResult.Success(photo)
    }
    val vm = model()
    runCurrent()
    details.value = (details.value as OrderDetailsUiState.Content).copy(live = false)
    runCurrent()
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(ReceiptState(), vm.state.value)
    vm.refresh()
    assertEquals(1, reads)
  }

  @Test
  fun pickerOpenedBeforeDisconnectCannotUploadAfterReconnection() = runTest {
    val vm = model()
    advanceUntilIdle()
    val selection = requireNotNull(vm.beginPhotoSelection())
    val current = details.value as OrderDetailsUiState.Content
    details.value = current.copy(live = false)
    runCurrent()
    details.value = current
    advanceUntilIdle()
    assertTrue(vm.state.value.canWrite)
    vm.save(selection, source)
    advanceUntilIdle()
    assertEquals(0, writes)
    vm.save(requireNotNull(vm.beginPhotoSelection()), source)
    advanceUntilIdle()
    assertEquals(1, writes)
  }

  @Test
  fun offlineDuringEncodingWithoutYieldPreventsAnUpload() = runTest {
    val vm = model()
    advanceUntilIdle()
    encode = {
      details.value = (details.value as OrderDetailsUiState.Content).copy(live = false)
      photo
    }
    vm.save(requireNotNull(vm.beginPhotoSelection()), source)
    advanceUntilIdle()
    assertEquals(0, writes)
    assertEquals(ReceiptState(), vm.state.value)
  }

  @Test
  fun deliveryBeforeCollectorRunsRejectsAnAlreadySelectedPhoto() = runTest {
    val vm = model()
    advanceUntilIdle()
    val selection = requireNotNull(vm.beginPhotoSelection())
    details.value =
        (details.value as OrderDetailsUiState.Content).copy(
            order = order.copy(status = OrderStatus.DELIVERED)
        )
    vm.save(selection, source)
    advanceUntilIdle()
    assertEquals(0, writes)
    assertFalse(vm.state.value.canWrite)
  }

  @Test
  fun consumedPickerTokenCannotUploadAgainAfterTheFirstWriteFinishes() = runTest {
    val vm = model()
    advanceUntilIdle()
    val selection = requireNotNull(vm.beginPhotoSelection())
    vm.save(selection, source)
    advanceUntilIdle()
    vm.save(selection, source)
    advanceUntilIdle()
    assertEquals(1, writes)
  }

  @Test
  fun pickerFailureGivesRecoverableFeedback() = runTest {
    val vm = model()
    advanceUntilIdle()
    vm.photoFailure()
    assertTrue(vm.state.value.failed)
  }

  @Test
  fun malformedImageIsNotDisplayed() = runTest {
    load = { RepositoryResult.Success(byteArrayOf(1, 2)) }
    val vm = model()
    advanceUntilIdle()
    assertTrue(vm.state.value.failed)
    assertNull(vm.state.value.image)
  }
}
