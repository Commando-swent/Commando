package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex. Navigation integration with a scripted contract, not Firebase E2E.
import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.credentials.Credential
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.FakeCommandoPositionRepository
import com.commando.app.data.repository.orders.DeliveryProgressRepository
import com.commando.app.data.repository.orders.DeliveryStage
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderNegotiationRepository
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.payments.FakePaymentRepository
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.OfferStatus
import com.commando.app.model.Order
import com.commando.app.model.OrderDecision
import com.commando.app.model.OrderNegotiation
import com.commando.app.model.OrderOffer
import com.commando.app.model.OrderStatus
import com.commando.app.model.OrderTerms
import com.commando.app.model.Product
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.catalogue.CatalogueTestTags
import com.commando.app.ui.catalogue.StubProductRepository
import com.commando.app.ui.orders.CheckoutTestTags
import com.commando.app.ui.orders.MyOrdersTestTags
import com.commando.app.ui.orders.NegotiationFixture
import com.commando.app.ui.orders.NegotiationTestTags
import com.commando.app.ui.orders.OrderDetailsScreen
import com.commando.app.ui.orders.OrderDetailsTestTags
import com.commando.app.ui.orders.OrderDetailsUiState
import com.commando.app.ui.orders.OrderNegotiationIntegration
import com.commando.app.ui.orders.OrderNegotiationPanel
import com.commando.app.ui.orders.OrderNegotiationState
import com.commando.app.ui.orders.ReviewOrderTags
import com.commando.app.ui.theme.CommandoTheme
import java.io.File
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OrderNegotiationNavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val original = NegotiationFixture.snapshot
  private val terms =
      original.offer.terms.copy(
          feeCents = 450,
          location = "Esplanade",
          at = Instant.parse("2030-01-01T18:00:00Z"),
      )
  private val counter = original.copy(offer = OrderOffer(1, original.trip.ownerId, terms))
  private var stored = counter
  private val requester = original.order.requesterId
  private val auth = FakeAuthRepository(FakeAuthRepository.campusUser(requester, "Requester"))
  // Order edits compare the departure with the real clock, so the stored trip stays upcoming.
  private val trips =
      FakeTripRepository(
          requester,
          initialTrips =
              listOf(original.trip.copy(scheduledAt = Instant.now().plusSeconds(86_400))),
      )
  private val orders =
      FakeOrderRepository({ requester }, listOf(original.order), tripRepository = trips)
  private val changes = MutableStateFlow<OrderResult<Order>?>(null)
  private var reads = 0
  private var failReadsAfter: Int? = null
  private var latestPayments: FakePaymentRepository? = null
  private val negotiation =
      object : OrderNegotiationRepository {
        override suspend fun get(orderId: String): OrderResult<OrderNegotiation> {
          assertEquals(original.order.id, orderId)
          reads++
          if (failReadsAfter?.let { reads > it } == true)
              return RepositoryResult.Error(OrderError.Unknown)
          return RepositoryResult.Success(stored)
        }

        override suspend fun propose(
            orderId: String,
            operationId: String,
            expectedRevision: Int,
            terms: OrderTerms,
        ): OrderResult<OrderNegotiation> = error("Not used in this journey")

        override suspend fun respond(
            orderId: String,
            operationId: String,
            expectedRevision: Int,
            decision: OrderDecision,
        ): OrderResult<OrderNegotiation> {
          assertEquals(stored.offer.revision, expectedRevision)
          assertEquals(OrderDecision.ACCEPT, decision)
          stored =
              stored.copy(
                  status = OfferStatus.AGREED,
                  order =
                      stored.order.copy(
                          status = OrderStatus.ACCEPTED,
                          commissionCents = stored.offer.terms.feeCents,
                      ),
              )
          return RepositoryResult.Success(stored)
        }
      }

  private fun show(
      enabled: Boolean = true,
      payments: Boolean = true,
      delivery: DeliveryProgressRepository? = null,
  ) = compose.setContent {
    CommandoTheme {
      CommandoApp(
          auth,
          trips,
          googleCredentials =
              object : GoogleCredentialClient {
                override suspend fun request(context: Context): Credential? = null

                override suspend fun clearSession() {}
              },
          orderRepositoryFactory = {
            object : OrderRepository by orders {
              override suspend fun getOrderById(orderId: String) =
                  RepositoryResult.Success(stored.order)

              // Reopening the route observes the same scripted snapshot as its point read.
              override fun observeOrder(orderId: String) =
                  kotlinx.coroutines.flow.flow {
                    emit(getOrderById(orderId))
                    changes.collect { if (it != null) emit(it) }
                  }
            }
          },
          positionRepositoryFactory = {
            FakeCommandoPositionRepository(MutableStateFlow(requester))
          },
          connectivityMonitor = FakeConnectivityMonitor(),
          productRepository =
              StubProductRepository(
                  RepositoryResult.Success(listOf(Product("milk", "migros", "Milk", 230)))
              ),
          deliveryFactory = delivery?.let { repository -> { _ -> repository } },
          negotiation = if (!enabled) null else OrderNegotiationIntegration { negotiation },
          paymentRepositoryFactory =
              if (!payments) null
              else
                  { identity ->
                    val fake =
                        FakePaymentRepository(
                            identity,
                            listOf(stored.order),
                            mapOf(original.trip.id to original.trip.ownerId),
                        )
                    latestPayments = fake
                    // Each screen captures the current order; reads see the latest payment, so
                    // Order Details reads the payment confirmed in checkout.
                    object : PaymentRepository by fake {
                      override suspend fun getPayment(orderId: String) =
                          (latestPayments ?: fake).getPayment(orderId)
                    }
                  },
      )
    }
  }

  private fun openOrder() {
    compose.onNodeWithTag(AppTestTags.ORDERS_BUTTON).performClick()
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + original.order.id).performClick()
  }

  private fun tag(value: String) = compose.onNodeWithTag(value)

  private fun capture(name: String) {
    val output = File("build/reports/order-negotiation/$name.png")
    output.parentFile?.mkdirs()
    output.outputStream().use {
      compose
          .onRoot()
          .captureToImage()
          .asAndroidBitmap()
          .compress(Bitmap.CompressFormat.PNG, 100, it)
    }
  }

  @Test
  fun requesterAcceptsCounterofferAndCheckoutDisplaysThePersistedTotal() {
    show()
    openOrder()
    tag(NegotiationTestTags.ACCEPT).performScrollTo().assertIsEnabled()
    compose.onNodeWithText("Counteroffer received").assertExists()
    compose.onNodeWithText("+1.50 CHF vs. initial offer").assertExists()
    compose.onNodeWithText("CHF 4.50").assertExists()
    tag(NegotiationTestTags.CHECKOUT).assertDoesNotExist()
    tag(OrderDetailsTestTags.PAY).assertDoesNotExist()
    capture("requester-offer-en")
    tag(NegotiationTestTags.ACCEPT).performClick()
    tag(NegotiationTestTags.CHECKOUT).performScrollTo().performClick()
    tag(CheckoutTestTags.TOTAL).assertTextContains("CHF 11.40")
    compose.onNodeWithText("Esplanade", substring = true).assertExists()
    capture("agreed-checkout-en")
    assertEquals(450, stored.order.commissionCents)
    tag(CheckoutTestTags.PRIMARY).performClick()
    tag(CheckoutTestTags.CONFIRMED).assertExists()
    compose.onNodeWithText("Esplanade", substring = true).assertExists()
    tag(CheckoutTestTags.BACK).performClick()
    tag(NegotiationTestTags.CARD).assertExists()
    tag(OrderDetailsTestTags.PAYMENT_STATUS)
        .performScrollTo()
        .assertTextContains("Paid with", substring = true)
    tag(NegotiationTestTags.CHECKOUT).assertDoesNotExist()
  }

  @Test
  fun acceptedOrderWithoutAgreementHasNoPaymentEntry() {
    stored = counter.copy(order = counter.order.copy(status = OrderStatus.ACCEPTED))
    show()
    openOrder()
    tag(NegotiationTestTags.CARD).assertExists()
    tag(NegotiationTestTags.CHECKOUT).assertDoesNotExist()
    tag(OrderDetailsTestTags.PAY).assertDoesNotExist()
  }

  @Test
  fun missingPaymentAdapterHidesCheckoutEvenAfterAgreement() {
    stored =
        counter.copy(
            status = OfferStatus.AGREED,
            order =
                counter.order.copy(status = OrderStatus.ACCEPTED, commissionCents = terms.feeCents),
        )
    show(payments = false)
    openOrder()
    tag(NegotiationTestTags.CARD).assertExists()
    tag(NegotiationTestTags.CHECKOUT).assertDoesNotExist()
  }

  @Test
  fun agreementChangedBeforeCheckoutDoesNotNavigate() {
    stored =
        counter.copy(
            status = OfferStatus.AGREED,
            order =
                counter.order.copy(status = OrderStatus.ACCEPTED, commissionCents = terms.feeCents),
        )
    show()
    openOrder()
    tag(NegotiationTestTags.CHECKOUT).performScrollTo().assertIsEnabled()
    compose.runOnIdle { stored = stored.copy(status = OfferStatus.OPEN) }
    tag(NegotiationTestTags.CHECKOUT).performClick()
    tag(CheckoutTestTags.TOTAL).assertDoesNotExist()
    tag(NegotiationTestTags.NOTICE).assertExists()
    tag(NegotiationTestTags.CHECKOUT).assertDoesNotExist()
  }

  @Test
  fun failedAgreementAtCheckoutCanBeReloadedWithoutResubmittingAcceptance() {
    show()
    openOrder()
    tag(NegotiationTestTags.ACCEPT).performScrollTo().performClick()
    compose.runOnIdle { failReadsAfter = reads + 1 }
    tag(NegotiationTestTags.CHECKOUT).performScrollTo().performClick()
    tag(CheckoutTestTags.MESSAGE).assertExists()
    tag(CheckoutTestTags.TOTAL).assertDoesNotExist()
    compose.runOnIdle { failReadsAfter = null }
    tag(CheckoutTestTags.PRIMARY).performClick()
    tag(CheckoutTestTags.TOTAL).assertTextContains("CHF 11.40")
    compose.onNodeWithText("Esplanade", substring = true).assertExists()
  }

  @Test
  fun returningFromCheckoutDoesNotReplayNavigation() {
    show()
    openOrder()
    tag(NegotiationTestTags.ACCEPT).performScrollTo().performClick()
    tag(NegotiationTestTags.CHECKOUT).performScrollTo().performClick()
    tag(CheckoutTestTags.TOTAL).assertExists()
    tag(CheckoutTestTags.BACK).performClick()
    tag(NegotiationTestTags.CARD).assertExists()
    tag(CheckoutTestTags.TOTAL).assertDoesNotExist()
    tag(NegotiationTestTags.CHECKOUT).performScrollTo().assertIsEnabled()
  }

  @Test
  fun openOrderFollowsRemoteCounterofferAndAgreementWithoutReopening() {
    stored = original
    show()
    openOrder()
    tag(NegotiationTestTags.SUGGEST).assertDoesNotExist()
    compose.runOnIdle {
      stored = counter.copy(order = counter.order.copy(revision = 1))
      changes.value = RepositoryResult.Success(stored.order)
    }
    compose.onNodeWithText("Counteroffer received").assertExists()
    tag(NegotiationTestTags.SUGGEST).assertIsEnabled()
    compose.runOnIdle {
      stored =
          stored.copy(
              order =
                  stored.order.copy(
                      status = OrderStatus.ACCEPTED,
                      commissionCents = terms.feeCents,
                  ),
              status = OfferStatus.AGREED,
          )
      changes.value = RepositoryResult.Success(stored.order)
    }
    compose.onNodeWithText("Agreed terms").assertExists()
    tag(NegotiationTestTags.SUGGEST).assertDoesNotExist()
  }

  @Test
  fun reopeningDetailsReadsTheCompetingRevision() {
    show()
    openOrder()
    tag(NegotiationTestTags.ACCEPT).performScrollTo().assertExists()
    compose.onNodeWithContentDescription("Back").performClick()
    compose.runOnIdle {
      stored = counter.copy(offer = OrderOffer(2, requester, terms.copy(feeCents = 400)))
    }
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + original.order.id).performClick()
    compose.onNodeWithText("CHF 4.00").assertExists()
    tag(NegotiationTestTags.ACCEPT).assertDoesNotExist()
    assertTrue(reads >= 2)
  }

  @Test
  fun requesterEditDuringNegotiationSupersedesTheOpenOffer() {
    show()
    openOrder()
    tag(NegotiationTestTags.ACCEPT).performScrollTo().assertExists()
    tag(OrderDetailsTestTags.EDIT).performScrollTo().performClick()
    tag(CatalogueTestTags.CONTINUE).performClick()
    tag(ReviewOrderTags.COMMISSION).performScrollTo().performTextReplacement("2.00")
    tag(ReviewOrderTags.SUBMIT).performClick()
    val edited = runBlocking {
      (orders.getOrderById(original.order.id) as RepositoryResult.Success).data
    }
    assertEquals(original.order.revision + 1, edited.revision)
    // The server ignores the superseded counteroffer and reopens the edited order terms.
    compose.runOnIdle {
      stored =
          original.copy(
              order = edited,
              offer = OrderOffer(edited.revision, requester, terms.copy(feeCents = 200)),
          )
    }
    val before = reads
    tag(ReviewOrderTags.SUBMIT).assertTextContains("View saved order").performClick()
    compose.onNodeWithText("CHF 2.00").assertExists()
    tag(NegotiationTestTags.ACCEPT).assertDoesNotExist()
    assertTrue(reads > before)
  }

  @Test
  fun missingAdapterPreservesTheExistingDetailsFlow() {
    show(enabled = false)
    openOrder()
    tag(NegotiationTestTags.CARD).assertDoesNotExist()
    tag(OrderDetailsTestTags.EDIT).assertExists()
    assertEquals(0, reads)
  }

  @Test
  fun configuredNegotiationHidesTheLegacyOwnerDecisionButtons() {
    compose.setContent {
      CommandoTheme {
        OrderDetailsScreen(
            OrderDetailsUiState.Content(
                original.order,
                original.trip,
                original.trip.ownerId,
            ),
            {},
            {},
            negotiation = {
              OrderNegotiationPanel(
                  OrderNegotiationState.Content(original, original.trip.ownerId),
                  {},
                  {},
                  {},
              )
            },
        )
      }
    }
    tag(OrderDetailsTestTags.ACCEPT).assertDoesNotExist()
    tag(OrderDetailsTestTags.REJECT).assertDoesNotExist()
    tag(NegotiationTestTags.ACCEPT).assertExists()
  }

  @Test
  @Config(qualifiers = "fr-rFR-w320dp-h917dp-mdpi")
  fun requesterCounterofferActionsRemainReadableInFrench() {
    show()
    openOrder()
    tag(NegotiationTestTags.ACCEPT).performScrollTo().assertIsDisplayed()
    capture("requester-offer-fr")
  }

  @Test
  fun requesterReadsDeliveryProgressWithoutOwnerControls() {
    stored = counter.copy(order = counter.order.copy(status = OrderStatus.ACCEPTED))
    val delivery =
        object : DeliveryProgressRepository {
          override fun observe(orderId: String) =
              kotlinx.coroutines.flow.flowOf<OrderResult<DeliveryStage?>>(
                  RepositoryResult.Success(DeliveryStage.ON_THE_WAY)
              )

          override suspend fun update(orderId: String, state: DeliveryStage): OrderResult<Unit> =
              error("Requester must not write")
        }
    show(enabled = false, delivery = delivery)
    openOrder()
    compose.onNodeWithText("On the way").performScrollTo().assertIsDisplayed()
    compose
        .onNodeWithTag(
            com.commando.app.ui.orders.DeliveryProgressTestTags.stage(DeliveryStage.ARRIVED)
        )
        .assertDoesNotExist()
  }
}
