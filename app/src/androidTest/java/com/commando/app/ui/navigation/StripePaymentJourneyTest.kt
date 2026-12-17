package com.commando.app.ui.navigation

// AI assistance: Claude Code; production checkout default (#765).
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.commando.app.R
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FirebaseNegotiationSource
import com.commando.app.data.repository.orders.OrderNegotiationRepositoryFirestore
import com.commando.app.data.repository.orders.OrderRepositoryFirestore
import com.commando.app.data.repository.payments.FirebasePayoutOnboardingRepository
import com.commando.app.data.repository.payments.FirebaseStripeRefundCall
import com.commando.app.data.repository.payments.PaymentRepositoryFirestore
import com.commando.app.data.repository.payments.StripeCheckoutPaymentRepository
import com.commando.app.data.repository.payments.StripeRefundPaymentRepository
import com.commando.app.data.repository.ratings.RatingRepositoryFirestore
import com.commando.app.data.repository.trips.TripRepositoryFirestore
import com.commando.app.model.Order
import com.commando.app.model.OrderStatus
import com.commando.app.model.PaymentMethod
import com.commando.app.model.PaymentStatus
import com.commando.app.model.authentication.AuthRepositoryFirebase
import com.commando.app.ui.orders.CheckoutTestTags
import com.commando.app.ui.orders.CheckoutViewModel
import com.commando.app.ui.orders.IncomingOrdersTestTags
import com.commando.app.ui.orders.MyOrdersTestTags
import com.commando.app.ui.orders.NegotiationTestTags
import com.commando.app.ui.orders.OrderDetailsTestTags
import com.commando.app.ui.orders.OrderNegotiationIntegration
import com.commando.app.ui.orders.RatingDialogTestTags
import com.commando.app.ui.orders.orderStatusLabel
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.MyTripsTestTags
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Two emulator accounts agree on an order, pay it through the production callables and webhook,
 * then hand it off. Only Stripe's servers are replaced, by the Functions emulator's stand-in and
 * [EmulatorStripe]; CI opts in with the `stripeWebhookSecret` instrumentation argument.
 */
@RunWith(AndroidJUnit4::class)
class StripePaymentJourneyTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val context
    get() = InstrumentationRegistry.getInstrumentation().targetContext

  private var previousApp: ViewModelStoreOwner? = null

  @Test
  fun stripeConfirmationUnlocksTheHandoffAndTheOrderIsDelivered() = runBlocking {
    val arguments = InstrumentationRegistry.getArguments()
    val host = arguments.getString("firebaseEmulatorHost")
    val webhookSecret = arguments.getString("stripeWebhookSecret")
    assumeTrue(
        "Requires the Auth, Firestore and Functions emulators with the Stripe stand-in",
        !host.isNullOrBlank() && !webhookSecret.isNullOrBlank(),
    )
    val stripe = EmulatorStripe(host!!, webhookSecret!!)
    // Runs under the production default: no legacy checkout window, Stripe is required.
    withOfflineOrderAccounts(legacyCheckout = false) { accounts ->
      val ownerFunctions = accounts.owner.emulatorFunctions(host)
      val requesterFunctions = accounts.requester.emulatorFunctions(host)
      val ownerId = checkNotNull(accounts.owner.auth.currentUser).uid
      val setup =
          FirebasePayoutOnboardingRepository(ownerId, accounts.owner.auth, ownerFunctions)
              .startOrResume()
      assertNull("The stand-in's accounts are already onboarded", setup.onboardingUrl)
      val order = accounts.placeOrder()
      try {
        // The Commando accepts the requester's terms, which freezes the total to pay.
        show(accounts.owner, ownerFunctions, stripe)
        openIncomingOrder(order)
        click(hasTestTag(NegotiationTestTags.ACCEPT))
        waitFor(status(OrderStatus.ACCEPTED))
        waitFor(hasTestTag(OrderDetailsTestTags.HANDOFF_PAYMENT_REFRESH))

        show(accounts.requester, requesterFunctions, stripe)
        openRequesterOrder(order)
        click(hasTestTag(NegotiationTestTags.CHECKOUT))
        click(hasTestTag(CheckoutTestTags.method(PaymentMethod.CARD)))
        click(hasTestTag(CheckoutTestTags.PRIMARY) and isEnabled())
        waitFor(hasTestTag(CheckoutTestTags.CONFIRMED))
        val payment =
            PaymentRepositoryFirestore(
                    { accounts.requester.auth.currentUser?.uid },
                    accounts.requester.firestore,
                )
                .getPayment(order.id)
        assertEquals(
            PaymentStatus.CONFIRMED,
            (payment as RepositoryResult.Success).data?.status,
        )

        show(accounts.owner, ownerFunctions, stripe)
        openIncomingOrder(order)
        click(hasTestTag(OrderDetailsTestTags.MARK_READY_FOR_HANDOFF) and isEnabled())
        waitFor(status(OrderStatus.READY_FOR_HANDOFF))

        show(accounts.requester, requesterFunctions, stripe)
        openRequesterOrder(order)
        click(hasTestTag(OrderDetailsTestTags.CONFIRM_RECEIPT) and isEnabled())
        click(hasTestTag(RatingDialogTestTags.CANCEL))
        waitFor(status(OrderStatus.DELIVERED))
        val delivered = accounts.ownerOrders.getOrderById(order.id)
        assertEquals(OrderStatus.DELIVERED, (delivered as RepositoryResult.Success).data.status)
      } finally {
        compose.runOnIdle {
          compose.activity.setContent {}
          previousApp?.viewModelStore?.clear()
        }
      }
    }
  }

  /** Each account gets its own app, wired like MainActivity but bound to its emulator client. */
  private fun show(
      client: OrderJourneyFirebaseClient,
      functions: FirebaseFunctions,
      stripe: EmulatorStripe,
  ) {
    val auth = AuthRepositoryFirebase(client.auth)
    val firestore = client.firestore
    // Like a separate install, each account gets its own ViewModels: CommandoApp's activity-scoped
    // session and app state would otherwise stay bound to the previous account.
    val app =
        object : ViewModelStoreOwner {
          override val viewModelStore = ViewModelStore()
        }
    compose.runOnIdle {
      compose.activity.setContent {}
      previousApp?.viewModelStore?.clear()
      previousApp = app
    }
    compose.activity.setContent {
      CommandoTheme {
        CompositionLocalProvider(
            LocalViewModelStoreOwner provides app,
            LocalCheckoutProviderPresenter provides { model -> PayWithStripe(model, stripe) },
        ) {
          CommandoApp(
              auth,
              TripRepositoryFirestore(auth, firestore),
              orderRepositoryFactory = { OrderRepositoryFirestore(it, firestore) },
              ratingRepositoryFactory = { RatingRepositoryFirestore(it, firestore) },
              paymentRepositoryFactory = { identity ->
                StripeCheckoutPaymentRepository(
                    identity,
                    StripeRefundPaymentRepository(
                        PaymentRepositoryFirestore(identity, firestore),
                        identity,
                        FirebaseStripeRefundCall(functions),
                    ),
                    functions,
                    firestore,
                )
              },
              // The emulator's network is not always validated, which the real monitor reads as
              // offline: Incoming Orders would then never query the server.
              connectivityMonitor = FakeConnectivityMonitor(),
              negotiation =
                  OrderNegotiationIntegration { identity ->
                    OrderNegotiationRepositoryFirestore(
                        identity,
                        FirebaseNegotiationSource(firestore, functions),
                    )
                  },
          )
        }
      }
    }
    waitFor(hasTestTag(NavigationTestTags.HOME_SCREEN))
  }

  private fun openRequesterOrder(order: Order) {
    click(hasTestTag(AppTestTags.REQUESTER_MODE))
    click(hasTestTag(AppTestTags.ORDERS_BUTTON))
    click(hasTestTag(MyOrdersTestTags.ORDER_CARD_PREFIX + order.id))
  }

  private fun openIncomingOrder(order: Order) {
    click(hasTestTag(AppTestTags.COMMANDO_MODE))
    click(hasTestTag(AppTestTags.TRIPS_BUTTON))
    click(hasTestTag(MyTripsTestTags.TRIP_CARD_PREFIX + order.tripId))
    click(hasText(context.getString(R.string.trip_details_view_orders)))
    click(hasTestTag(IncomingOrdersTestTags.ORDER_CARD_PREFIX + order.id))
  }

  private fun status(value: OrderStatus) = hasText(context.getString(orderStatusLabel(value)))

  private fun waitFor(matcher: SemanticsMatcher) {
    compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
      compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }
  }

  private fun click(matcher: SemanticsMatcher) {
    waitFor(matcher)
    // Trip Details' "View orders" can sit below the fold, where a click does nothing.
    val node = compose.onNode(matcher)
    if (!node.isDisplayed()) node.performScrollTo()
    node.performClick()
  }
}

/** Stands in for PaymentSheet: the requester completes the payment and returns to checkout. */
@Composable
private fun PayWithStripe(model: CheckoutViewModel, stripe: EmulatorStripe) {
  LaunchedEffect(model) {
    model.providerPresentations.collect { presentation ->
      if (model.canPresentProvider()) {
        withContext(Dispatchers.IO) { stripe.completePayment(presentation.clientSecret) }
        model.providerReturned(failed = false, completed = true)
      }
    }
  }
}
