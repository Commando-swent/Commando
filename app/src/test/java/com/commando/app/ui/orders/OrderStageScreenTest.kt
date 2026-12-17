package com.commando.app.ui.orders

// AI assistance: Claude Code.
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import com.commando.app.R
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.model.*
import com.commando.app.ui.theme.CommandoTheme
import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h915dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OrderStageScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val time = Instant.parse("2026-12-16T16:30:00Z")
  private val trip =
      Trip(
          "trip",
          "owner",
          Location("Migros EPFL", 46.52, 6.57),
          time,
          Location("Rolex Learning Center", 46.52, 6.57),
          TripStatus.PUBLISHED,
          time,
          time,
      )
  private val pending =
      Order(
          "order",
          trip.id,
          "requester",
          listOf(OrderItem("milk", "Oat milk", 220, 2), OrderItem("bread", "Bread", 180, 1)),
          350,
          OrderStatus.PENDING,
          time,
      )
  private val due =
      pending.copy(status = OrderStatus.ACCEPTED, paymentDueAt = time.plusSeconds(3600))
  private val paid =
      Payment(
          due.id,
          due.id,
          due.requesterId,
          due.totalCents,
          PaymentMethod.CARD,
          PaymentStatus.CONFIRMED,
          provider = "stripe",
      )

  private fun content(
      order: Order,
      viewer: String = order.requesterId,
      payment: Payment? = null,
      read: Boolean = true,
      deadlinePassed: Boolean = false,
  ) =
      OrderDetailsUiState.Content(
          order,
          trip,
          viewer,
          payment = if (read) RepositoryResult.Success(payment) else null,
          deadlinePassed = deadlinePassed,
      )

  @Test
  fun stagesFollowPersistedStatusAndConfirmedPaymentOnly() {
    assertEquals(OrderStage.NEGOTIATING, content(pending).stage())
    assertEquals(OrderStage.PAYMENT_DUE, content(due).stage())
    assertEquals(
        OrderStage.PAYMENT_DUE,
        content(due, payment = paid.copy(status = PaymentStatus.FAILED)).stage(),
    )
    assertEquals(OrderStage.PAYMENT_OVERDUE, content(due, deadlinePassed = true).stage())
    assertEquals(OrderStage.PAYMENT_CHECKING, content(due, read = false).stage())
    assertEquals(
        OrderStage.PAYMENT_CHECKING,
        content(due).copy(payment = RepositoryResult.Error(PaymentError.UNKNOWN)).stage(),
    )
    for (status in listOf(PaymentStatus.PENDING, PaymentStatus.UNCERTAIN)) assertEquals(
        OrderStage.PAYMENT_CHECKING,
        content(due, payment = paid.copy(status = status)).stage(),
    )
    assertEquals(OrderStage.CONFIRMED, content(due, payment = paid).stage())
    // A retained confirmation after a failed refresh is display-only, never a success stage.
    assertEquals(
        OrderStage.PAYMENT_CHECKING,
        content(due, payment = paid).copy(paymentRefreshError = PaymentError.UNKNOWN).stage(),
    )
    assertEquals(
        OrderStage.ACCEPTED,
        content(due.copy(paymentDueAt = null), read = false).stage(),
    )
    assertEquals(
        OrderStage.HANDOFF,
        content(due.copy(status = OrderStatus.READY_FOR_HANDOFF)).stage(),
    )
    assertEquals(OrderStage.DELIVERED, content(due.copy(status = OrderStatus.DELIVERED)).stage())
    assertEquals(OrderStage.CANCELLED, content(due.copy(status = OrderStatus.CANCELLED)).stage())
    assertEquals(OrderStage.REJECTED, content(pending.copy(status = OrderStatus.REJECTED)).stage())
    assertEquals(
        OrderStage.EXPIRED,
        content(due.copy(status = OrderStatus.CANCELLED, expiredUnpaid = true)).stage(),
    )
  }

  @Test
  fun mismatchedConfirmedPaymentIsNeverPresentedAsPaid() {
    listOf(
            paid.copy(amountCents = paid.amountCents - 1),
            paid.copy(requesterId = "someone-else"),
            paid.copy(id = "other", orderId = "other"),
        )
        .forEach { assertEquals(OrderStage.PAYMENT_CHECKING, content(due, payment = it).stage()) }
    val wrongProvider = content(due, payment = paid.copy(provider = "manual"))
    assertEquals(
        OrderStage.PAYMENT_CHECKING,
        wrongProvider.copy(providerCheckout = true).stage(),
    )
  }

  @Test
  fun everyStageKeepsEverySectionOnce() {
    OrderStage.entries.forEach {
      val sections = orderSections(it)
      assertEquals(OrderSection.entries.toSet(), sections.toSet())
      assertEquals(sections.size, sections.distinct().size)
    }
    assertEquals(OrderSection.TERMS, orderSections(OrderStage.PAYMENT_DUE).first())
    assertEquals(OrderSection.HANDOFF, orderSections(OrderStage.HANDOFF).first())
    assertEquals(OrderSection.RATING, orderSections(OrderStage.DELIVERED).first())
  }

  @Test
  fun commandoIsNotAskedToPayAndRequesterIs() {
    page { OrderDetailsScreen(content(due, viewer = trip.ownerId), {}, {}, onPay = {}) }
    compose
        .onNodeWithTag(OrderStageTestTags.TITLE)
        .assertTextEquals(string(R.string.order_stage_payment_due_title))
    compose.onNodeWithText("The requester has not paid yet", substring = true).assertDoesNotExist()
    compose.onNodeWithTag(OrderDetailsTestTags.PAY).assertDoesNotExist()
    page { OrderDetailsScreen(content(due), {}, {}, onPay = {}) }
    compose.onNodeWithText(string(R.string.order_stage_payment_due_requester)).assertIsDisplayed()
    compose.onNodeWithTag(OrderDetailsTestTags.PAY).performScrollTo().assertIsEnabled()
  }

  @Test
  fun liveTransitionsSwapTheStageAndRemoveStaleActionsWithoutLosingSectionState() {
    var state by mutableStateOf(content(pending))
    page {
      OrderDetailsScreen(
          state,
          {},
          {},
          receipt = {
            var draft by rememberSaveable { mutableStateOf("") }
            TextField(draft, { draft = it }, Modifier.testTag("receipt_draft"))
          },
      )
    }
    compose.onNodeWithTag(OrderStageTestTags.stage(OrderStage.NEGOTIATING.name)).assertExists()
    compose.onNodeWithTag(OrderDetailsTestTags.CANCEL).assertExists()
    compose.onNodeWithTag("receipt_draft").performScrollTo().performTextInput("kept")
    state = content(due, payment = paid)
    compose.onNodeWithTag(OrderStageTestTags.stage(OrderStage.CONFIRMED.name)).assertExists()
    compose.onNodeWithTag(OrderDetailsTestTags.CANCEL).assertDoesNotExist()
    state = content(due.copy(status = OrderStatus.READY_FOR_HANDOFF), payment = paid)
    compose.onNodeWithTag(OrderDetailsTestTags.CONFIRM_RECEIPT).performScrollTo().assertIsEnabled()
    state = content(due.copy(status = OrderStatus.DELIVERED), payment = paid)
    compose.onNodeWithTag(OrderDetailsTestTags.CONFIRM_RECEIPT).assertDoesNotExist()
    compose.onNodeWithTag("receipt_draft").performScrollTo().assertTextContains("kept")
  }

  @Test
  fun offlineCopyKeepsTheStageButBlocksActions() {
    page { OrderDetailsScreen(content(due).copy(live = false), {}, {}, onPay = {}) }
    compose.onNodeWithTag(OrderStageTestTags.HERO).assertIsDisplayed()
    compose.onNodeWithTag(OrderDetailsTestTags.COPY_ACTIONS).assertExists()
    compose.onNodeWithTag(OrderDetailsTestTags.PAY).assertDoesNotExist()
  }

  @Test
  fun retainedConfirmationAfterAFailedRefreshIsUnverifiedInHeaderAndCard() {
    val state = content(due, payment = paid).copy(paymentRefreshError = PaymentError.UNKNOWN)
    page { OrderDetailsScreen(state, {}, {}) }
    assertPaymentUnverified()
  }

  @Test
  fun confirmationFailingTheAmountCheckIsUnverifiedInHeaderAndCard() {
    page {
      OrderDetailsScreen(
          content(due, payment = paid.copy(amountCents = paid.amountCents - 1)),
          {},
          {},
      )
    }
    assertPaymentUnverified()
  }

  @Test
  fun requesterCanRecheckAMismatchedConfirmationWithoutReachingCheckout() {
    var refreshes = 0
    page {
      OrderDetailsScreen(
          content(due, payment = paid.copy(amountCents = paid.amountCents - 1)),
          {},
          {},
          onPay = {},
          onPaymentRefresh = { refreshes++ },
      )
    }
    compose.onNodeWithTag(OrderDetailsTestTags.PAY).assertDoesNotExist()
    compose
        .onNodeWithText(string(R.string.payment_check_status))
        .performScrollTo()
        .assertIsEnabled()
        .performClick()
    assertEquals(1, refreshes)
    compose.onNodeWithTag(OrderDetailsTestTags.PAY).assertDoesNotExist()
  }

  @Test
  fun savedCopyFromTheCacheSaysPaymentStatusReturnsOnline() {
    // Mirrors OrderDetailsViewModel.cachedDetails(): no payment read, not live, with a save time.
    val cached =
        OrderDetailsUiState.Content(
            due,
            trip,
            due.requesterId,
            live = false,
            cachedAt = time,
            deadlinePassed = false,
        )
    assertEquals(OrderStage.PAYMENT_OFFLINE, cached.stage())
    page { OrderDetailsScreen(cached, {}, {}, onPay = {}) }
    compose
        .onNodeWithTag(OrderStageTestTags.TITLE)
        .assertTextEquals(string(R.string.order_stage_payment_offline_title))
    compose.onNodeWithText(string(R.string.order_stage_payment_checking_title)).assertDoesNotExist()
    compose.onNodeWithTag(OrderDetailsTestTags.PAY).assertDoesNotExist()
  }

  private fun assertPaymentUnverified() {
    compose
        .onNodeWithTag(OrderStageTestTags.TITLE)
        .assertTextEquals(string(R.string.order_stage_payment_checking_title))
    compose
        .onNodeWithTag(OrderDetailsTestTags.PAYMENT_STATUS)
        .performScrollTo()
        .assertTextEquals(string(R.string.payment_status_unverified))
    compose.onNodeWithText("Paid with", substring = true).assertDoesNotExist()
  }

  @Test fun capturesEnglish() = captureAll("en")

  @Test @Config(qualifiers = "fr-rFR-w412dp-h915dp-mdpi") fun capturesFrench() = captureAll("fr")

  @Test
  @Config(qualifiers = "fr-rFR-w320dp-h640dp-mdpi")
  fun largeTextKeepsHeroAndActionsReachable() {
    page(2f) { OrderDetailsScreen(content(due), {}, {}, onPay = {}) }
    capture("payment-due-large-fr")
    compose.onNodeWithTag(OrderStageTestTags.TITLE).assertIsDisplayed()
    compose.onNodeWithTag(OrderDetailsTestTags.PAY).performScrollTo().assertIsDisplayed()
    page(2f) {
      OrderDetailsScreen(
          content(due.copy(status = OrderStatus.READY_FOR_HANDOFF), payment = paid),
          {},
          {},
      )
    }
    capture("handoff-large-fr")
    compose
        .onNodeWithTag(OrderDetailsTestTags.CONFIRM_RECEIPT)
        .performScrollTo()
        .assertIsDisplayed()
  }

  private fun captureAll(locale: String) {
    val fixtures =
        listOf(
            "negotiating" to content(pending),
            "payment-due" to content(due),
            "payment-due-owner" to content(due, viewer = trip.ownerId),
            "payment-overdue" to content(due, deadlinePassed = true),
            "payment-checking" to
                content(due, payment = paid.copy(status = PaymentStatus.UNCERTAIN)),
            "payment-offline" to
                OrderDetailsUiState.Content(
                    due,
                    trip,
                    due.requesterId,
                    live = false,
                    cachedAt = time,
                ),
            "confirmed" to content(due, payment = paid),
            "confirmed-owner" to content(due, viewer = trip.ownerId, payment = paid),
            "handoff" to content(due.copy(status = OrderStatus.READY_FOR_HANDOFF), payment = paid),
            "delivered" to content(due.copy(status = OrderStatus.DELIVERED), payment = paid),
            "cancelled" to content(due.copy(status = OrderStatus.CANCELLED)),
            "rejected" to content(pending.copy(status = OrderStatus.REJECTED)),
            "expired" to content(due.copy(status = OrderStatus.CANCELLED, expiredUnpaid = true)),
        )
    fixtures.forEach { (name, state) ->
      page {
        OrderDetailsScreen(
            state,
            {},
            {},
            onPay = {},
            onChat = {},
            negotiation =
                if (state.order.status == OrderStatus.PENDING) {
                  { Text("Negotiation panel") }
                } else null,
        )
      }
      compose.onNodeWithTag(OrderStageTestTags.stage(state.stage().name)).assertIsDisplayed()
      assertTrue(
          compose.onAllNodesWithTag(OrderStageTestTags.TITLE).fetchSemanticsNodes().size == 1
      )
      capture("$name-$locale")
    }
  }

  private fun string(id: Int) = compose.activity.getString(id)

  private var slot by mutableStateOf<(@androidx.compose.runtime.Composable () -> Unit)?>(null)
  private var started = false

  /** Compose allows one setContent per test, so later pages replace the slot's content. */
  private fun page(
      fontScale: Float = 1f,
      content: @androidx.compose.runtime.Composable () -> Unit,
  ) {
    slot = content
    if (started) {
      compose.waitForIdle()
      return
    }
    started = true
    compose.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
        CommandoTheme {
          Surface(Modifier.fillMaxSize()) {
            slot?.let { current -> androidx.compose.runtime.key(current) { current() } }
          }
        }
      }
    }
  }

  private fun capture(name: String) {
    val target = File("build/reports/order-stages/$name.png")
    checkNotNull(target.parentFile).mkdirs()
    compose.mainClock.autoAdvance = false
    compose.mainClock.advanceTimeBy(1_400)
    target.outputStream().use {
      compose
          .onRoot()
          .captureToImage()
          .asAndroidBitmap()
          .compress(Bitmap.CompressFormat.PNG, 100, it)
    }
    compose.mainClock.autoAdvance = true
  }
}
