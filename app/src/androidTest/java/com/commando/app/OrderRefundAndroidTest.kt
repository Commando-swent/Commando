package com.commando.app

import android.app.Activity
import android.app.LocaleManager
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.payments.FakePaymentRepository
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.PaymentResult
import com.commando.app.data.repository.profile.PublicProfileRepository
import com.commando.app.data.repository.ratings.FakeRatingRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.*
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.navigation.AppTestTags
import com.commando.app.ui.navigation.CommandoApp
import com.commando.app.ui.orders.*
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.MyTripsTestTags
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Device navigation, recreation and localized refund recovery using isolated repository data. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class OrderRefundAndroidTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val now = Instant.now()
  private val trip =
      Trip(
          "refund-trip",
          "owner",
          TripLocations.stores.first(),
          now.plusSeconds(3600),
          TripLocations.handoffPoints.first(),
          TripStatus.PUBLISHED,
          now,
          now,
      )
  private val order =
      Order(
          "refund-order",
          trip.id,
          "requester",
          listOf(OrderItem("milk", "Milk", 230, 3)),
          150,
          OrderStatus.ACCEPTED,
          now,
      )
  private val payment =
      Payment(
          order.id,
          order.id,
          order.requesterId,
          order.totalCents,
          PaymentMethod.TWINT,
          PaymentStatus.CONFIRMED,
      )
  private val refund =
      Refund(
          "refund-operation",
          order.id,
          payment.id,
          order.requesterId,
          trip.ownerId,
          payment.amountCents,
          RefundStatus.CONFIRMED,
      )
  private val auth = FakeAuthRepository(FakeAuthRepository.campusUser(trip.ownerId))
  private val trips = FakeTripRepository(trip.ownerId, initialTrips = listOf(trip))
  private val orders =
      FakeOrderRepository({ auth.currentUser?.uid }, listOf(order), tripRepository = trips)
  @Volatile private var saved: Refund? = refund.copy(status = RefundStatus.PENDING)
  @Volatile private var refundUnavailable = false
  @Volatile private var paymentUnavailable = false
  @Volatile private var paid = true
  private val submitted = CompletableDeferred<Refund>()
  private val payments =
      object :
          PaymentRepository by FakePaymentRepository(
              { auth.currentUser?.uid },
              listOf(order),
              mapOf(trip.id to trip.ownerId),
              listOf(payment),
          ) {
        override suspend fun getPayment(orderId: String): PaymentResult<Payment?> =
            if (paymentUnavailable) RepositoryResult.Error(PaymentError.UNKNOWN)
            else RepositoryResult.Success(payment.takeIf { paid })

        override suspend fun getRefund(orderId: String): PaymentResult<Refund?> =
            if (refundUnavailable) RepositoryResult.Error(PaymentError.UNKNOWN)
            else RepositoryResult.Success(saved)

        override suspend fun refundForCancellation(orderId: String): PaymentResult<Refund> {
          val result = submitted.await()
          saved = result
          return RepositoryResult.Success(result)
        }
      }
  private val profiles =
      object : PublicProfileRepository {
        override suspend fun getDisplayName(ownerId: String) = "Alex"

        override suspend fun publishDisplayName(displayName: String) = Unit

        override suspend fun removeDisplayName() = Unit
      }
  private val recreated = ActivityLifecycleCallback { activity: Activity, stage: Stage ->
    if (stage == Stage.CREATED && activity.javaClass == ComponentActivity::class.java) {
      render(activity as ComponentActivity)
    }
  }

  private fun render(activity: ComponentActivity) = activity.setContent {
    CommandoTheme {
      CommandoApp(
          auth,
          trips,
          orderRepositoryFactory = { orders },
          paymentRepositoryFactory = { payments },
          connectivityMonitor = FakeConnectivityMonitor(),
          publicProfileRepositoryFactory = { profiles },
          ratingRepositoryFactory = { identity -> FakeRatingRepository(identity, orders, trips) },
      )
    }
  }

  private fun openOrder() {
    instrumentation.runOnMainSync {
      ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(recreated)
    }
    compose.activityRule.scenario.onActivity(::render)
    click(AppTestTags.COMMANDO_MODE)
    click(AppTestTags.TRIPS_BUTTON)
    click(MyTripsTestTags.TRIP_CARD_PREFIX + trip.id)
    compose.onNodeWithText(text(R.string.trip_details_view_orders)).performScrollTo().performClick()
    click(IncomingOrdersTestTags.ORDER_CARD_PREFIX + order.id)
    compose.onNodeWithTag(OrderRefundTestTags.REFRESH).performScrollTo().assertExists()
  }

  private fun text(id: Int) = compose.activity.getString(id)

  private fun click(tag: String) {
    compose.waitUntil(WAIT_MILLIS) {
      compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }
    val node = compose.onNodeWithTag(tag)
    if (tag == OrderRefundTestTags.REFRESH || tag == OrderDetailsTestTags.CANCEL)
        node.performScrollTo()
    node.performClick()
  }

  private fun assertFeedback(message: Int) {
    compose.waitUntil(WAIT_MILLIS) {
      compose.onAllNodesWithText(text(message)).fetchSemanticsNodes().isNotEmpty()
    }
    compose
        .onNodeWithText(text(message))
        .performScrollTo()
        .assertIsDisplayed()
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
  }

  private fun capture(name: String) {
    compose.waitForIdle()
    val output = File(instrumentation.targetContext.getExternalFilesDir(null), "refund-$name.png")
    val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
    try {
      output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    } finally {
      bitmap.recycle()
    }
  }

  @After
  fun cleanUp() {
    submitted.complete(refund)
    instrumentation.runOnMainSync {
      ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(recreated)
    }
    compose.activityRule.scenario.onActivity { activity ->
      activity.getSystemService(LocaleManager::class.java).applicationLocales =
          LocaleList.getEmptyLocaleList()
      activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
  }

  @Test
  fun refundFeedbackAndProcessingSurviveRealDeviceRotationInEnglishAndFrench() {
    openOrder()
    val messages =
        mapOf(
            RefundStatus.PENDING to R.string.refund_pending,
            RefundStatus.FAILED to R.string.refund_failed,
            RefundStatus.UNCERTAIN to R.string.refund_uncertain,
            RefundStatus.CONFIRMED to R.string.refund_confirmed,
        )
    for (language in listOf("en", "fr")) {
      compose.activityRule.scenario.onActivity { activity ->
        activity.getSystemService(LocaleManager::class.java).applicationLocales =
            LocaleList.forLanguageTags(language)
      }
      compose.waitUntil(WAIT_MILLIS) {
        compose.activity.resources.configuration.locales[0].language == language
      }
      for ((status, message) in messages) {
        saved = refund.copy(status = status)
        click(OrderRefundTestTags.REFRESH)
        assertFeedback(message)
        compose.onNodeWithTag(OrderDetailsTestTags.MARK_READY_FOR_HANDOFF).assertDoesNotExist()
        capture("$language-${status.name.lowercase()}")
      }
      refundUnavailable = true
      click(OrderRefundTestTags.REFRESH)
      assertFeedback(R.string.refund_unavailable)
      capture("$language-unavailable")
      refundUnavailable = false
    }
    saved = null
    click(OrderRefundTestTags.REFRESH)
    assertFeedback(R.string.refund_required)
    click(OrderDetailsTestTags.CANCEL)
    click(OrderDetailsTestTags.CONFIRM_CANCEL)
    assertFeedback(R.string.refund_processing)
    compose.onNodeWithTag(OrderRefundTestTags.REFRESH).assertIsNotEnabled()
    capture("fr-processing")
    compose.activityRule.scenario.onActivity {
      it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
    }
    compose.waitUntil(WAIT_MILLIS) {
      compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }
    assertFeedback(R.string.refund_processing)
    compose.onNodeWithTag(OrderRefundTestTags.REFRESH).assertIsNotEnabled()
    capture("fr-processing-landscape")
    submitted.complete(refund)
    compose.waitUntil(WAIT_MILLIS) {
      compose
          .onAllNodesWithText(text(R.string.order_details_cancelled))
          .fetchSemanticsNodes()
          .isNotEmpty()
    }
    capture("fr-cancelled")
  }

  @Test
  fun refreshRecoversAnUnpaidOrderAfterAnUnreadablePayment() {
    paymentUnavailable = true
    paid = false
    saved = null
    openOrder()
    assertFeedback(R.string.refund_unavailable)
    paymentUnavailable = false
    click(OrderRefundTestTags.REFRESH)
    compose.waitUntil(WAIT_MILLIS) {
      compose.onAllNodesWithTag(OrderRefundTestTags.STATUS).fetchSemanticsNodes().isEmpty()
    }
    click(OrderDetailsTestTags.CANCEL)
    click(OrderDetailsTestTags.CONFIRM_CANCEL)
    compose.waitUntil(WAIT_MILLIS) {
      compose
          .onAllNodesWithText(text(R.string.order_details_cancelled))
          .fetchSemanticsNodes()
          .isNotEmpty()
    }
    assertNull(saved)
    capture("unpaid-recovered")
  }

  private companion object {
    const val WAIT_MILLIS = 15_000L
  }
}
