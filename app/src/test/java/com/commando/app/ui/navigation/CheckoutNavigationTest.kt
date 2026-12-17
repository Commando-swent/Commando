package com.commando.app.ui.navigation

// AI assistance: Claude Code (#419).
import android.app.Activity
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.credentials.Credential
import com.commando.app.R
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.FakeCommandoPositionRepository
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.PaymentResult
import com.commando.app.data.repository.payments.ProviderCheckout
import com.commando.app.data.repository.payments.StripeCheckoutAttempt
import com.commando.app.data.repository.payments.StripeCheckoutOptions
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.*
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.orders.CheckoutTestTags
import com.commando.app.ui.orders.FakeCheckoutPayments
import com.commando.app.ui.orders.MyOrdersTestTags
import com.commando.app.ui.orders.OrderDetailsTestTags
import com.commando.app.ui.theme.CommandoTheme
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp-mdpi")
class CheckoutNavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val auth = FakeAuthRepository(FakeAuthRepository.campusUser("alice", "Alice"))
  private val time = Instant.parse("2030-01-01T12:00:00Z")
  private val trip =
      Trip(
          "trip",
          "bob",
          Location("Migros EPFL", 46.5, 6.5),
          time,
          Location("EPFL", 46.5, 6.5),
          TripStatus.IN_PROGRESS,
          time,
          time,
      )
  private val order =
      Order(
          "order-1",
          trip.id,
          "alice",
          listOf(OrderItem("milk", "Milk", 220, 2)),
          150,
          OrderStatus.ACCEPTED,
          time,
      )
  // One store for the session: Order Details and checkout each build their own repository on it.
  private val payments = FakeCheckoutPayments(order, trip.ownerId, { auth.currentUser?.uid })
  private val trips = FakeTripRepository("alice", initialTrips = listOf(trip))
  private val connectivity = FakeConnectivityMonitor()
  private lateinit var content: @Composable () -> Unit
  private val credentials =
      object : GoogleCredentialClient {
        override suspend fun request(context: Context): Credential? = null

        override suspend fun clearSession() {}
      }

  private fun show(paymentFactory: ((() -> String?) -> PaymentRepository)?) {
    content = { CheckoutTestApp(paymentFactory) }
    compose.setContent(content)
  }

  @Composable
  private fun CheckoutTestApp(paymentFactory: ((() -> String?) -> PaymentRepository)?) {
    CommandoTheme {
      CommandoApp(
          auth,
          trips,
          credentials,
          orderRepositoryFactory = { FakeOrderRepository(it, listOf(order)) },
          ratingRepositoryFactory = { error("Checkout must not initialize ratings") },
          positionRepositoryFactory = {
            FakeCommandoPositionRepository(MutableStateFlow(auth.currentUser?.uid))
          },
          paymentRepositoryFactory = paymentFactory,
          connectivityMonitor = connectivity,
      )
    }
  }

  private fun openOrderDetails() {
    compose.onNodeWithTag(AppTestTags.ORDERS_BUTTON).performClick()
    compose.waitUntil(5_000) {
      compose
          .onAllNodesWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + order.id)
          .fetchSemanticsNodes()
          .isNotEmpty()
    }
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + order.id).performClick()
    waitForTag(OrderDetailsTestTags.PAYMENT_STATUS)
  }

  private fun waitForTag(tag: String) =
      compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

  @Test
  fun acceptedOrderPaysThroughCheckoutAndDetailsReloadTheConfirmedStatus() {
    show { payments }
    openOrderDetails()
    compose
        .onNodeWithTag(OrderDetailsTestTags.PAYMENT_STATUS)
        .assertTextEquals(compose.activity.getString(R.string.payment_status_unpaid))
    compose.onNodeWithTag(OrderDetailsTestTags.PAY).performScrollTo().performClick()
    waitForTag(CheckoutTestTags.TOTAL)
    compose.onNodeWithTag(CheckoutTestTags.TOTAL).assert(hasText("CHF 5.90", substring = true))
    compose.onNodeWithTag(CheckoutTestTags.METHOD_CARD).performScrollTo().performClick()
    compose.onNodeWithTag(CheckoutTestTags.METHOD_CARD).assertIsSelected()
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).performClick()
    waitForTag(CheckoutTestTags.CONFIRMED)
    // A double tap on Done must leave only checkout, not Order Details too.
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).performTouchInput {
      click()
      advanceEventTime(100)
      click()
    }
    waitForTag(OrderDetailsTestTags.PAYMENT_STATUS)
    compose
        .onNodeWithTag(OrderDetailsTestTags.PAYMENT_STATUS)
        .assertTextEquals(
            compose.activity.getString(
                R.string.payment_status_confirmed,
                compose.activity.getString(R.string.payment_card),
            )
        )
    compose.onNodeWithTag(OrderDetailsTestTags.PAY).assertDoesNotExist()
    assertEquals(listOf(PaymentMethod.CARD), payments.calls)
  }

  @Test
  fun providerCheckoutLaunchesPaymentSheetAndReconcilesAClosedSheet() {
    val provider =
        object : PaymentRepository by payments, ProviderCheckout {
          override suspend fun options() =
              RepositoryResult.Success(
                  StripeCheckoutOptions("pk_test_fixture", setOf(PaymentMethod.CARD))
              )

          override suspend fun start(
              orderId: String,
              method: PaymentMethod,
          ): PaymentResult<StripeCheckoutAttempt> {
            assertEquals(order.id, orderId)
            assertEquals(PaymentMethod.CARD, method)
            payments.outcome = { payments.stored(it, PaymentStatus.PENDING) }
            payments.processPayment(orderId, method)
            return RepositoryResult.Success(StripeCheckoutAttempt("pi_fixture_secret_value"))
          }
        }
    show { provider }
    openOrderDetails()
    compose.onNodeWithTag(OrderDetailsTestTags.PAY).performScrollTo().performClick()
    waitForTag(CheckoutTestTags.PRIMARY)
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).performClick()
    compose.waitUntil(5_000) {
      shadowOf(compose.activity).peekNextStartedActivityForResult() != null
    }
    val intent = shadowOf(compose.activity).nextStartedActivityForResult.intent
    assertEquals(
        "com.stripe.android.paymentsheet.PaymentSheetActivity",
        intent.component?.className,
    )
    compose.runOnIdle {
      shadowOf(compose.activity).receiveResult(intent, Activity.RESULT_CANCELED, null)
    }
    compose.waitUntil(5_000) {
      compose.onAllNodesWithText("Resume payment").fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithTag(CheckoutTestTags.CONFIRMED).assertDoesNotExist()
  }

  @Test
  fun systemBackFromCheckoutAlsoReloadsOrderDetails() {
    show { payments }
    openOrderDetails()
    compose.onNodeWithTag(OrderDetailsTestTags.PAY).performScrollTo().performClick()
    waitForTag(CheckoutTestTags.PRIMARY)
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).performClick()
    waitForTag(CheckoutTestTags.CONFIRMED)
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    waitForTag(OrderDetailsTestTags.PAYMENT_STATUS)
    compose
        .onNodeWithTag(OrderDetailsTestTags.PAYMENT_STATUS)
        .assertTextEquals(
            compose.activity.getString(
                R.string.payment_status_confirmed,
                compose.activity.getString(R.string.payment_twint),
            )
        )
  }

  @Test
  fun recreationDuringProcessingKeepsTheSelectedMethodAndSubmitsOnce() {
    val gate = CompletableDeferred<Unit>()
    payments.gate = gate
    show { payments }
    openOrderDetails()
    compose.onNodeWithTag(OrderDetailsTestTags.PAY).performScrollTo().performClick()
    waitForTag(CheckoutTestTags.PRIMARY)
    compose.onNodeWithTag(CheckoutTestTags.METHOD_CARD).performScrollTo().performClick()
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).performClick()
    waitForTag(CheckoutTestTags.PROCESSING)
    compose.activityRule.scenario.recreate()
    compose.activityRule.scenario.onActivity { activity -> activity.setContent(content = content) }
    waitForTag(CheckoutTestTags.PROCESSING)
    compose.onNodeWithTag(CheckoutTestTags.METHOD_CARD).assertIsSelected()
    gate.complete(Unit)
    waitForTag(CheckoutTestTags.CONFIRMED)
    assertEquals(listOf(PaymentMethod.CARD), payments.calls)
  }

  @Test
  fun withoutAPaymentBackendNoPaymentUiIsShown() {
    show(null)
    compose.onNodeWithTag(AppTestTags.ORDERS_BUTTON).performClick()
    compose.waitUntil(5_000) {
      compose
          .onAllNodesWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + order.id)
          .fetchSemanticsNodes()
          .isNotEmpty()
    }
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + order.id).performClick()
    waitForTag(OrderDetailsTestTags.ITEMS)
    compose
        .onNodeWithTag(com.commando.app.ui.orders.OrderDetailsTestTags.ITEMS)
        .performScrollTo()
        .performClick()
    compose.waitUntil(5_000) {
      compose.onAllNodesWithText("Milk", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithTag(OrderDetailsTestTags.PAYMENT_STATUS).assertDoesNotExist()
    compose.onNodeWithTag(OrderDetailsTestTags.PAY).assertDoesNotExist()
  }

  @Test
  fun checkoutRouteEncodesTheOpaqueOrderIdOnce() {
    assertEquals("Checkout/a%20%2F%20%25%20%E9%9B%AA", CommandoScreens.checkoutRoute("a / % 雪"))
  }
}
