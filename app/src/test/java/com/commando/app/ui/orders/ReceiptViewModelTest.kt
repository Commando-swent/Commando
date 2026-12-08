package com.commando.app.ui.orders

import android.graphics.Bitmap
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.*
import com.commando.app.model.*
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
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
  private val order = OrderPaymentFixture.order
  private val trip = OrderPaymentFixture.trip
  private var user: String? = trip.ownerId
  private val sessions = MutableSharedFlow<String?>()
  private val details =
      MutableStateFlow<OrderDetailsUiState>(OrderDetailsUiState.Content(order, trip, user))
  private var reads = 0
  private var writes = 0
  private val source = ProfilePhotoSource.Camera(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888))
  private val photo =
      ByteArrayOutputStream()
          .also { source.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
          .toByteArray()
  private var load: suspend () -> OrderResult<ByteArray?> = { OrderResult.Success(null) }
  private var encode: suspend (ProfilePhotoSource) -> ByteArray = { photo }
  private var write: suspend () -> OrderResult<Unit> = { OrderResult.Success(Unit) }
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
          { repository },
          { user },
          sessions,
          details,
          { encode(it) },
          main.dispatcher,
      )

  @Test
  fun accountChangeDuringUploadDoesNotExposeItsLateResult() = runTest {
    val gate = CompletableDeferred<Unit>()
    write = {
      withContext(NonCancellable) { gate.await() }
      OrderResult.Success(Unit)
    }
    val vm = model()
    advanceUntilIdle()
    vm.save(user!!, source)
    runCurrent()
    user = "other"
    sessions.emit(user)
    gate.complete(Unit)
    advanceUntilIdle()
    assertEquals(ReceiptState(), vm.state.value)
  }

  @Test
  fun confirmedPhotoIsDecodedForTheParticipant() = runTest {
    load = { OrderResult.Success(photo) }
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
    assertEquals(user, vm.photoOwner())
    assertNull(vm.state.value.image)
  }

  @Test
  fun requesterCanReadButCannotWrite() = runTest {
    user = order.requesterId
    details.value = OrderDetailsUiState.Content(order, trip, user)
    val vm = model()
    advanceUntilIdle()
    assertEquals(1, reads)
    vm.save(user!!, source)
    advanceUntilIdle()
    assertNull(vm.photoOwner())
    assertEquals(0, writes)
  }

  @Test
  fun readFailureCanBeRefreshedWithoutUploading() = runTest {
    load = { OrderResult.Error(OrderError.Unknown) }
    val vm = model()
    advanceUntilIdle()
    assertTrue(vm.state.value.failed)
    load = { OrderResult.Success(null) }
    vm.refresh()
    advanceUntilIdle()
    assertFalse(vm.state.value.failed)
    assertEquals(2, reads)
    assertEquals(0, writes)
  }

  @Test
  fun duplicateTapsDoNotUploadTwice() = runTest {
    val gate = CompletableDeferred<Unit>()
    write = {
      gate.await()
      OrderResult.Success(Unit)
    }
    val vm = model()
    advanceUntilIdle()
    vm.save(user!!, source)
    vm.save(user!!, source)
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
    vm.save(user!!, source)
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
    vm.save(user!!, source)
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
      OrderResult.Success(photo)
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
  fun pickerFailureGivesRecoverableFeedback() = runTest {
    val vm = model()
    advanceUntilIdle()
    vm.photoFailure()
    assertTrue(vm.state.value.failed)
  }

  @Test
  fun malformedImageIsNotDisplayed() = runTest {
    load = { OrderResult.Success(byteArrayOf(1, 2)) }
    val vm = model()
    advanceUntilIdle()
    assertTrue(vm.state.value.failed)
    assertNull(vm.state.value.image)
  }
}
