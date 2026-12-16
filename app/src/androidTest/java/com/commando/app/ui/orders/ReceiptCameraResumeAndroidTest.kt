package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Device regression for the camera-result/resume upload race (#684).

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.commando.app.R
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.orders.ReceiptPhotoEncoder
import com.commando.app.data.repository.orders.ReceiptRepository
import com.commando.app.data.repository.orders.ReceiptRepositoryFirestore
import com.commando.app.model.Location
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.ui.navigation.RefreshOnResume
import com.commando.app.ui.navigation.RefreshProviderOrderOnResume
import com.commando.app.ui.navigation.firestoreFields
import com.commando.app.ui.navigation.firestoreFixture
import com.commando.app.ui.navigation.orderJourneyClient
import com.commando.app.ui.navigation.signInCampusUser
import com.commando.app.ui.theme.CommandoTheme
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Controlled camera result, actual lifecycle/FileProvider/encoding, and production emulator rules.
 */
@RunWith(AndroidJUnit4::class)
class ReceiptCameraResumeAndroidTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun cameraReturnSavesOnceBeforeResumeRefreshAndReceiptReloads() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val host = InstrumentationRegistry.getArguments().getString("firebaseEmulatorHost")
    assumeTrue("Requires Auth/Firestore emulators", !host.isNullOrBlank())
    val owner = orderJourneyClient(requireNotNull(host))
    val requester = orderJourneyClient(host)
    val ownerId = runBlocking { owner.auth.signInCampusUser() }
    val requesterId = runBlocking { requester.auth.signInCampusUser() }
    val content = acceptedOrder(host, ownerId, requesterId)
    val order = content.order
    val trip = content.trip
    val details = MutableStateFlow<OrderDetailsUiState>(content)
    val writes = AtomicInteger()
    val refreshes = AtomicInteger()
    val commit = CompletableDeferred<Unit>()
    var stored: ByteArray? = null
    val persisted = ReceiptRepositoryFirestore({ owner.auth.currentUser?.uid }, { owner.firestore })
    val repository =
        object : ReceiptRepository {
          override suspend fun load(orderId: String): OrderResult<ByteArray?> =
              persisted.load(orderId)

          override suspend fun save(
              tripId: String,
              orderIds: List<String>,
              photo: ByteArray,
          ): OrderResult<Unit> {
            assertEquals(trip.id, tripId)
            assertEquals(listOf(order.id), orderIds)
            writes.incrementAndGet()
            commit.await()
            val result = persisted.save(tripId, orderIds, photo)
            if (result is RepositoryResult.Success) stored = photo.copyOf()
            return result
          }
        }
    val encoder =
        ReceiptPhotoEncoder(context.contentResolver, "${context.packageName}.receipt-files")
    lateinit var model: ReceiptViewModel
    lateinit var capture: Uri
    var request = 0
    val registry =
        object : ActivityResultRegistry() {
          override fun <I, O> onLaunch(
              requestCode: Int,
              contract: ActivityResultContract<I, O>,
              input: I,
              options: ActivityOptionsCompat?,
          ) {
            capture = input as Uri
            request = requestCode
          }
        }
    val registryOwner =
        object : ActivityResultRegistryOwner {
          override val activityResultRegistry = registry
        }
    instrumentation.runOnMainSync {
      model =
          ReceiptViewModel(
              order.id,
              { repository },
              { trip.ownerId },
              MutableStateFlow(trip.ownerId),
              details,
              encoder::encode,
          )
    }
    try {
      compose.setContent {
        CommandoTheme {
          CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
            RefreshProviderOrderOnResume(model, model) {
              if (request != 0) {
                refreshes.incrementAndGet()
                details.value = OrderDetailsUiState.Loading
              }
            }
            RefreshOnResume(model, model::refresh)
            val current by details.collectAsState()
            if (current is OrderDetailsUiState.Content) ReceiptEntry(model)
          }
        }
      }
      compose.waitUntil(30_000) { model.state.value.canWrite && !model.state.value.loading }
      compose.onNodeWithText(context.getString(R.string.profile_photo_camera)).performClick()
      compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
      writeCameraImage(capture)
      instrumentation.runOnMainSync { registry.dispatchResult(request, true) }
      compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
      compose.waitUntil(30_000) { writes.get() == 1 }
      assertEquals(0, refreshes.get())
      commit.complete(Unit)
      compose.waitUntil(30_000) { refreshes.get() == 1 || model.state.value.failure != null }
      assertEquals("Upload failed: ${model.state.value.failure}", 1, refreshes.get())
      assertNotNull(stored)
      val requesterReceipt = runBlocking {
        ReceiptRepositoryFirestore({ requester.auth.currentUser?.uid }, { requester.firestore })
            .load(order.id)
      }
      assertTrue(requesterReceipt is RepositoryResult.Success)
      assertArrayEquals(stored, (requesterReceipt as RepositoryResult.Success).data)
      compose.runOnIdle { details.value = content }
      compose.waitUntil(30_000) { model.state.value.image != null && !model.state.value.loading }
      compose
          .onNodeWithContentDescription(context.getString(R.string.receipt_image))
          .assertIsDisplayed()
      assertEquals(1, writes.get())
      File(context.cacheDir, "receipt-camera-resume.png").outputStream().use {
        assertTrue(
            compose
                .onRoot()
                .captureToImage()
                .asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        )
      }
    } finally {
      instrumentation.runOnMainSync { model.viewModelScope.cancel() }
      firestoreFixture(host, "orders/${order.id}/receipts/current", null)
      firestoreFixture(host, "orders/${order.id}", null)
      firestoreFixture(host, "trips/${trip.id}", null)
      runBlocking {
        owner.firestore.terminate().await()
        requester.firestore.terminate().await()
      }
      owner.app.delete()
      requester.app.delete()
    }
  }

  private fun writeCameraImage(capture: Uri) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val image = Bitmap.createBitmap(600, 1200, Bitmap.Config.ARGB_8888)
    try {
      image.eraseColor(Color.RED)
      context.contentResolver.openOutputStream(capture).use {
        assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 95, requireNotNull(it)))
      }
    } finally {
      image.recycle()
    }
  }

  private fun acceptedOrder(
      host: String,
      ownerId: String,
      requesterId: String,
  ): OrderDetailsUiState.Content {
    val now = Instant.now()
    val suffix = UUID.randomUUID().toString()
    val trip =
        Trip(
            "receipt-trip-$suffix",
            ownerId,
            Location("Migros EPFL", 46.52, 6.63),
            now,
            Location("UX-P2 handoff", 46.52, 6.63),
            TripStatus.PUBLISHED,
            now,
            now,
        )
    val order =
        Order(
            "receipt-order-$suffix",
            trip.id,
            requesterId,
            listOf(OrderItem("pasta", "Pasta", 130, 1)),
            100,
            OrderStatus.ACCEPTED,
            now,
            paymentDueAt = now.plusSeconds(1800),
        )
    // Isolated demo fixtures supply the accepted state normally established by negotiation.
    firestoreFixture(host, "trips/${trip.id}", firestoreFields(mapOf("ownerId" to ownerId)))
    firestoreFixture(
        host,
        "orders/${order.id}",
        firestoreFields(
            mapOf("tripId" to trip.id, "requesterId" to requesterId, "status" to "ACCEPTED")
        ),
    )
    return OrderDetailsUiState.Content(order, trip, trip.ownerId)
  }
}
