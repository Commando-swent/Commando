package com.commando.app.ui.orders

// AI assistance: Claude Code (#420; payment-read block before cancelling, #621).
// OpenAI Codex: provider refresh routing and partial-settlement recovery regressions (#711).
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.commando.app.R
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.payments.FakePaymentRepository
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.PaymentResult
import com.commando.app.data.repository.payments.ProviderCheckout
import com.commando.app.data.repository.payments.StripeCheckoutAttempt
import com.commando.app.data.repository.payments.StripeCheckoutOptions
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.FinalSettlement
import com.commando.app.model.OrderStatus
import com.commando.app.model.Payment
import com.commando.app.model.PaymentMethod
import com.commando.app.model.PaymentStatus
import com.commando.app.model.Refund
import com.commando.app.model.RefundStatus
import com.commando.app.ui.orders.OrderPaymentFixture.order
import com.commando.app.ui.orders.OrderPaymentFixture.payment
import com.commando.app.ui.orders.OrderPaymentFixture.trip
import com.commando.app.ui.theme.CommandoTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Commando's handoff action follows the persisted payment; the repository re-checks it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrderDetailsHandoffPaymentTest {
  /** Persisted payment, shared by Order Details and the order repository; tests change it. */
  private var stored: Payment? = null
  private val payments =
      object :
          PaymentRepository by FakePaymentRepository(
              { trip.ownerId },
              listOf(order),
              mapOf(trip.id to trip.ownerId),
          ) {
        override suspend fun getPayment(orderId: String) = RepositoryResult.Success(stored)
      }
  private val orders =
      FakeOrderRepository(
          { trip.ownerId },
          listOf(order),
          tripRepository = FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
          paymentRepository = payments,
      )

  @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

  @After fun tearDown() = Dispatchers.resetMain()

  private fun TestScope.viewModel(repository: PaymentRepository? = payments) =
      OrderDetailsViewModel(
              order.id,
              orders,
              FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
              { trip.ownerId },
              paymentRepositoryFactory = repository?.let { { _ -> it } },
          )
          .also { advanceUntilIdle() }

  private fun OrderDetailsViewModel.content() = uiState.value as OrderDetailsUiState.Content

  /**
   * Reuses the shared payment snapshot; settlement recovery never creates a cancellation refund.
   */
  private fun settlementProvider(events: MutableList<String>, recover: () -> Unit = {}) =
      object : PaymentRepository by payments, ProviderCheckout {
        override suspend fun options(): PaymentResult<StripeCheckoutOptions> = error("Unused")

        override suspend fun start(
            orderId: String,
            method: PaymentMethod,
        ): PaymentResult<StripeCheckoutAttempt> = error("Unused")

        override suspend fun getPayment(orderId: String): PaymentResult<Payment?> {
          events += "read-payment"
          return payments.getPayment(orderId)
        }

        override suspend fun getRefund(orderId: String): PaymentResult<Refund?> {
          events += "recover-settlement"
          recover()
          return RepositoryResult.Success(null)
        }

        override suspend fun prepareHandoff(orderId: String): OrderResult<Unit> {
          events += "prepare-handoff"
          return when (stored?.settlement?.status) {
            RefundStatus.CONFIRMED -> RepositoryResult.Success(Unit)
            RefundStatus.FAILED -> RepositoryResult.Error(OrderError.HandoffRefundFailed)
            else -> RepositoryResult.Error(OrderError.HandoffRefundPending)
          }
        }
      }

  @Test
  fun pendingHandoffResumesAfterAuthoritativeSettlementRefresh() = runTest {
    val pending = FinalSettlement(700, 0, RefundStatus.PENDING)
    stored = payment(PaymentStatus.CONFIRMED).copy(provider = "stripe", settlement = pending)
    val events = mutableListOf<String>()
    var recoveryEnabled = false
    val provider =
        settlementProvider(events) {
          if (recoveryEnabled) {
            stored =
                stored!!.copy(
                    settlement = pending.copy(refundedCents = 140, status = RefundStatus.CONFIRMED)
                )
          }
        }
    val vm = viewModel(provider)
    vm.markReadyForHandoff()
    advanceUntilIdle()
    assertEquals(
        OrderMutationState.Failed(OrderError.HandoffRefundPending),
        vm.content().mutation,
    )
    val cancellationRefund = vm.content().refund

    recoveryEnabled = true
    events.clear()
    vm.refreshProviderPayment()
    advanceUntilIdle()

    assertEquals(listOf("recover-settlement", "read-payment"), events)
    assertEquals(RepositoryResult.Success(stored), vm.content().payment)
    assertEquals(cancellationRefund, vm.content().refund)
    assertEquals(OrderMutationState.Idle, vm.content().mutation)
    assertNull(vm.content().paymentRefreshError)
    assertTrue(vm.content().canMarkReadyForHandoff)
    assertEquals(OrderStatus.ACCEPTED, vm.content().order.status)
    assertEquals(RepositoryResult.Success(order), orders.getOrderById(order.id))
    // Reconciliation alone does not hand over the order; preparation is still authoritative.
    events.clear()
    vm.markReadyForHandoff()
    advanceUntilIdle()
    // Successful handoff reloads payment/refund feedback only after provider preparation.
    assertEquals(listOf("prepare-handoff", "read-payment", "recover-settlement"), events)
    assertEquals(OrderMutationState.Saved, vm.content().mutation)
    assertEquals(OrderStatus.READY_FOR_HANDOFF, vm.content().order.status)
    assertEquals(RepositoryResult.Success(vm.content().order), orders.getOrderById(order.id))
  }

  @Test
  fun confirmedSettlementRefreshPreservesAnUnrelatedHandoffFailure() = runTest {
    stored =
        payment(PaymentStatus.CONFIRMED)
            .copy(
                provider = "stripe",
                settlement = FinalSettlement(700, 140, RefundStatus.CONFIRMED),
            )
    val provider = settlementProvider(mutableListOf())
    val blocked =
        object : PaymentRepository by provider, ProviderCheckout by provider {
          override suspend fun prepareHandoff(orderId: String): OrderResult<Unit> =
              RepositoryResult.Error(OrderError.HandoffReplacementPending)
        }
    val vm = viewModel(blocked)
    vm.markReadyForHandoff()
    advanceUntilIdle()
    val failure = OrderMutationState.Failed(OrderError.HandoffReplacementPending)
    assertEquals(failure, vm.content().mutation)

    vm.refreshProviderPayment()
    advanceUntilIdle()

    assertEquals(failure, vm.content().mutation)
    assertEquals(OrderStatus.ACCEPTED, vm.content().order.status)
  }

  @Test
  fun failedHandoffRefundFeedbackClearsAfterConfirmedRecovery() = runTest {
    val failed = FinalSettlement(700, 0, RefundStatus.FAILED)
    stored = payment(PaymentStatus.CONFIRMED).copy(provider = "stripe", settlement = failed)
    var recoveryEnabled = false
    val provider =
        settlementProvider(mutableListOf()) {
          if (recoveryEnabled) {
            stored =
                stored!!.copy(
                    settlement = failed.copy(refundedCents = 140, status = RefundStatus.CONFIRMED)
                )
          }
        }
    val vm = viewModel(provider)
    vm.markReadyForHandoff()
    advanceUntilIdle()
    assertEquals(OrderMutationState.Failed(OrderError.HandoffRefundFailed), vm.content().mutation)
    val cancellationRefund = vm.content().refund

    recoveryEnabled = true
    vm.refreshProviderPayment()
    advanceUntilIdle()

    assertEquals(RepositoryResult.Success(stored), vm.content().payment)
    assertEquals(RefundStatus.CONFIRMED, stored!!.settlement!!.status)
    assertEquals(OrderMutationState.Idle, vm.content().mutation)
    assertNull(vm.content().paymentRefreshError)
    assertEquals(cancellationRefund, vm.content().refund)
    assertTrue(vm.content().canMarkReadyForHandoff)
    assertEquals(OrderStatus.ACCEPTED, vm.content().order.status)
    assertEquals(RepositoryResult.Success(order), orders.getOrderById(order.id))
  }

  private suspend fun TestScope.assertSettlementRefreshStaysUnresolved(
      status: RefundStatus,
      preparationError: OrderError,
  ) {
    val settlement = FinalSettlement(700, 0, status)
    stored = payment(PaymentStatus.CONFIRMED).copy(provider = "stripe", settlement = settlement)
    val events = mutableListOf<String>()
    val vm = viewModel(settlementProvider(events))
    vm.markReadyForHandoff()
    advanceUntilIdle()
    assertEquals(OrderMutationState.Failed(preparationError), vm.content().mutation)

    events.clear()
    vm.refreshProviderPayment()
    advanceUntilIdle()

    assertEquals(listOf("recover-settlement", "read-payment"), events)
    assertEquals(RepositoryResult.Success(stored), vm.content().payment)
    assertEquals(settlement, stored!!.settlement)
    assertEquals(OrderMutationState.Failed(preparationError), vm.content().mutation)
    assertEquals(OrderStatus.ACCEPTED, vm.content().order.status)
    assertEquals(RepositoryResult.Success(order), orders.getOrderById(order.id))
  }

  @Test
  fun refreshDoesNotConfirmPendingSettlement() = runTest {
    assertSettlementRefreshStaysUnresolved(RefundStatus.PENDING, OrderError.HandoffRefundPending)
  }

  @Test
  fun refreshDoesNotConfirmUncertainSettlement() = runTest {
    assertSettlementRefreshStaysUnresolved(RefundStatus.UNCERTAIN, OrderError.HandoffRefundPending)
  }

  @Test
  fun refreshDoesNotConfirmFailedSettlement() = runTest {
    assertSettlementRefreshStaysUnresolved(RefundStatus.FAILED, OrderError.HandoffRefundFailed)
  }

  private fun TestScope.assertAwaitsPayment(vm: OrderDetailsViewModel) {
    assertFalse(vm.content().canMarkReadyForHandoff)
    assertTrue(vm.content().awaitsHandoffPayment)
    vm.markReadyForHandoff()
    advanceUntilIdle()
    assertEquals(OrderMutationState.Idle, vm.content().mutation)
    assertEquals(OrderStatus.ACCEPTED, vm.content().order.status)
  }

  @Test fun unpaidOrderAwaitsPayment() = runTest { assertAwaitsPayment(viewModel()) }

  @Test
  fun unconfirmedPaymentsAwaitConfirmation() = runTest {
    for (status in PaymentStatus.entries - PaymentStatus.CONFIRMED) {
      stored = payment(status)
      assertAwaitsPayment(viewModel())
    }
  }

  @Test
  fun unreadablePaymentAwaitsPayment() = runTest {
    val unreadable =
        object : PaymentRepository by payments {
          override suspend fun getPayment(orderId: String) =
              RepositoryResult.Error(PaymentError.UNKNOWN)
        }
    assertAwaitsPayment(viewModel(unreadable))
  }

  @Test fun unconfiguredPaymentsAwaitPayment() = runTest { assertAwaitsPayment(viewModel(null)) }

  @Test
  fun confirmedPaymentCompletesHandoff() = runTest {
    stored = payment(PaymentStatus.CONFIRMED)
    val vm = viewModel()
    assertTrue(vm.content().canMarkReadyForHandoff)
    assertFalse(vm.content().awaitsHandoffPayment)
    vm.markReadyForHandoff()
    advanceUntilIdle()
    assertEquals(OrderMutationState.Saved, vm.content().mutation)
    assertEquals(OrderStatus.READY_FOR_HANDOFF, vm.content().order.status)
  }

  @Test
  fun staleConfirmedStatusIsRejectedAndReloaded() = runTest {
    stored = payment(PaymentStatus.CONFIRMED)
    val vm = viewModel()
    stored = payment(PaymentStatus.UNCERTAIN)
    vm.markReadyForHandoff()
    advanceUntilIdle()
    val content = vm.content()
    assertEquals(OrderMutationState.Failed(OrderError.PaymentNotConfirmed), content.mutation)
    assertEquals(OrderStatus.ACCEPTED, content.order.status)
    assertEquals(RepositoryResult.Success(stored), content.payment)
    assertTrue(content.awaitsHandoffPayment)
    assertEquals(RepositoryResult.Success(order), orders.getOrderById(order.id))
  }

  @Test
  fun refreshingAfterThePaymentEnablesHandoff() = runTest {
    val vm = viewModel()
    stored = payment(PaymentStatus.CONFIRMED)
    vm.refreshRefund()
    advanceUntilIdle()
    assertTrue(vm.content().canMarkReadyForHandoff)
  }

  @Test
  fun requesterAndStrangersNeverAwaitPayment() {
    for (viewer in listOf(order.requesterId, "stranger")) {
      assertFalse(ownerAwaitingPayment.copy(viewerId = viewer).awaitsHandoffPayment)
    }
  }

  @Test
  fun onlyAcceptedOrdersAwaitPayment() {
    for (status in OrderStatus.entries - OrderStatus.ACCEPTED) {
      assertFalse(
          ownerAwaitingPayment.copy(order = order.copy(status = status)).awaitsHandoffPayment
      )
    }
  }

  @Test
  fun acceptedOrderCannotBeCancelledUntilItsProviderPaymentIsReadAndSettled() {
    val provider = ownerAwaitingPayment.copy(providerCheckout = true)
    // Not read yet (for example just after reconnecting) or unreadable: blocked.
    assertFalse(provider.copy(payment = null).canCancelAccepted)
    assertFalse(
        provider.copy(payment = RepositoryResult.Error(PaymentError.UNKNOWN)).canCancelAccepted
    )
    for (status in PaymentStatus.entries) {
      val unresolved = status == PaymentStatus.PENDING || status == PaymentStatus.UNCERTAIN
      val read = provider.copy(payment = RepositoryResult.Success(payment(status)))
      assertEquals(status.name, !unresolved, read.canCancelAccepted)
    }
    assertTrue(provider.canCancelAccepted)
    // Without provider checkout there is no attempt to wait for.
    assertTrue(ownerAwaitingPayment.copy(payment = null).canCancelAccepted)
  }

  @Test
  fun afterReconnectingCancelTurnsOnOnlyOnceThePaymentReadEnds() = runTest {
    stored = payment(PaymentStatus.CONFIRMED)
    var gate: CompletableDeferred<Unit>? = null
    val provider =
        object : PaymentRepository by payments, ProviderCheckout {
          override suspend fun getPayment(orderId: String): PaymentResult<Payment?> {
            gate?.await()
            return RepositoryResult.Success(stored)
          }

          override suspend fun options(): PaymentResult<StripeCheckoutOptions> =
              error("Order Details does not open checkout")

          override suspend fun start(
              orderId: String,
              method: PaymentMethod,
          ): PaymentResult<StripeCheckoutAttempt> = error("Order Details cannot start checkout")
        }
    val online = MutableStateFlow(true)
    val vm =
        OrderDetailsViewModel(
            order.id,
            orders,
            FakeTripRepository(trip.ownerId, initialTrips = listOf(trip)),
            { trip.ownerId },
            paymentRepositoryFactory = { _ -> provider },
            online = online,
        )
    advanceUntilIdle()
    assertTrue(vm.content().canCancelAccepted)

    online.value = false
    advanceUntilIdle()
    val read = CompletableDeferred<Unit>()
    gate = read
    online.value = true
    advanceUntilIdle()
    // The order is read again but its payment is not yet: cancelling stays off.
    assertFalse(vm.content().canCancelAccepted)
    read.complete(Unit)
    advanceUntilIdle()
    assertTrue(vm.content().canCancelAccepted)
  }

  @Test
  fun loadingRefundHidesTheHandoffAction() {
    assertFalse(ownerAwaitingPayment.copy(refund = RefundUiState.Loading).awaitsHandoffPayment)
  }
}

private const val NEGOTIATION = "test_negotiation_panel"

private val ownerAwaitingPayment =
    OrderDetailsUiState.Content(order, trip, trip.ownerId, payment = RepositoryResult.Success(null))

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp")
class OrderDetailsHandoffPaymentScreenTest {
  @get:Rule val compose = createComposeRule()
  private val events = mutableListOf<String>()

  private fun text(@StringRes id: Int) =
      ApplicationProvider.getApplicationContext<Context>().getString(id)

  private fun render(
      content: OrderDetailsUiState.Content,
      onPaymentRefresh: (() -> Unit)? = null,
      negotiation: (@Composable () -> Unit)? = null,
  ) = compose.setContent {
    CommandoTheme {
      OrderDetailsScreen(
          content,
          {},
          {},
          onMarkReadyForHandoff = { events += "ready" },
          onRefundRefresh = { events += "refresh" },
          onPaymentRefresh = onPaymentRefresh,
          negotiation = negotiation,
      )
    }
  }

  private fun ready() = compose.onNodeWithTag(OrderDetailsTestTags.MARK_READY_FOR_HANDOFF)

  private fun refresh() = compose.onNodeWithTag(OrderDetailsTestTags.HANDOFF_PAYMENT_REFRESH)

  @Test
  fun unpaidOrderShowsADisabledAction() {
    render(ownerAwaitingPayment)
    ready().performScrollTo().assertIsDisplayed().assertIsNotEnabled().performClick()
    assertTrue(events.isEmpty())
  }

  @Test
  fun unpaidOrderExplainsWhyHandoffWaits() {
    render(ownerAwaitingPayment)
    compose
        .onNodeWithTag(OrderDetailsTestTags.HANDOFF_AWAITS_PAYMENT)
        .assertTextEquals(text(R.string.order_handoff_awaits_payment))
  }

  @Test
  fun refreshRereadsThePaymentStatus() {
    render(ownerAwaitingPayment)
    refresh()
        .performScrollTo()
        .assertTextEquals(text(R.string.order_handoff_payment_refresh))
        .performClick()
    assertEquals(listOf("refresh"), events)
  }

  @Test
  fun handoffRefreshPrefersProviderWhenBothCallbacksAreAvailable() {
    render(
        ownerAwaitingPayment.copy(
            providerCheckout = true,
            payment =
                RepositoryResult.Success(payment(PaymentStatus.PENDING).copy(provider = "stripe")),
        ),
        onPaymentRefresh = { events += "provider-refresh" },
    )

    refresh().performScrollTo().performClick()

    assertEquals(listOf("provider-refresh"), events)
  }

  @Test
  fun cancellationRefundRefreshRemainsIndependentOfProviderRefresh() {
    val paid = payment(PaymentStatus.CONFIRMED).copy(provider = "stripe")
    val refund =
        Refund(
            "cancellation-refund",
            order.id,
            paid.id,
            order.requesterId,
            trip.ownerId,
            paid.amountCents,
            RefundStatus.PENDING,
        )
    render(
        ownerAwaitingPayment.copy(
            providerCheckout = true,
            payment = RepositoryResult.Success(paid),
            refund = RefundUiState.Content(paid, refund),
        ),
        onPaymentRefresh = { events += "provider-refresh" },
    )

    compose.onNodeWithTag(OrderRefundTestTags.REFRESH).performScrollTo().performClick()

    assertEquals(listOf("refresh"), events)
  }

  @Test
  fun confirmedSettlementRecoveryShowsRefundWithoutObsoletePendingFeedback() {
    assertRecoveredRefundFeedback(
        RefundStatus.PENDING,
        OrderError.HandoffRefundPending,
        R.string.handoff_refund_pending,
    )
  }

  @Test
  fun confirmedSettlementRecoveryShowsRefundWithoutObsoleteFailedFeedback() {
    assertRecoveredRefundFeedback(
        RefundStatus.FAILED,
        OrderError.HandoffRefundFailed,
        R.string.handoff_refund_failed,
    )
  }

  private fun assertRecoveredRefundFeedback(
      status: RefundStatus,
      error: OrderError,
      @StringRes message: Int,
  ) {
    val unresolved = FinalSettlement(700, 0, status)
    val paid = payment(PaymentStatus.CONFIRMED).copy(provider = "stripe", settlement = unresolved)
    val current =
        mutableStateOf(
            ownerAwaitingPayment.copy(
                providerCheckout = true,
                payment = RepositoryResult.Success(paid),
                mutation = OrderMutationState.Failed(error),
            )
        )
    compose.setContent { CommandoTheme { OrderDetailsScreen(current.value, {}, {}) } }
    compose.onNodeWithText(text(message)).performScrollTo().assertIsDisplayed()

    compose.runOnIdle {
      current.value =
          current.value.copy(
              payment =
                  RepositoryResult.Success(
                      paid.copy(
                          settlement =
                              unresolved.copy(refundedCents = 140, status = RefundStatus.CONFIRMED)
                      )
                  ),
              mutation = OrderMutationState.Idle,
          )
    }

    val context = ApplicationProvider.getApplicationContext<Context>()
    compose
        .onNodeWithText(context.getString(R.string.payment_partial_refunded, "CHF 1.40"))
        .performScrollTo()
        .assertIsDisplayed()
    compose.onNodeWithText(text(R.string.handoff_refund_pending)).assertDoesNotExist()
    compose.onNodeWithText(text(R.string.handoff_refund_failed)).assertDoesNotExist()
    compose.onNodeWithText(text(R.string.order_decision_saved)).assertDoesNotExist()
    ready().performScrollTo().assertIsEnabled()
  }

  @Test
  fun unreadablePaymentOffersOnlyARefresh() {
    render(ownerAwaitingPayment.copy(payment = RepositoryResult.Error(PaymentError.UNKNOWN)))
    ready().performScrollTo().assertIsNotEnabled()
    compose.onNodeWithTag(OrderDetailsTestTags.HANDOFF_AWAITS_PAYMENT).assertDoesNotExist()
    refresh().performScrollTo().assertIsEnabled()
  }

  @Test
  fun negotiationPanelKeepsThePaymentGate() {
    render(ownerAwaitingPayment) { Text("Negotiation", Modifier.testTag(NEGOTIATION)) }
    compose.onNodeWithTag(NEGOTIATION).assertExists()
    ready().performScrollTo().assertIsNotEnabled()
    compose
        .onNodeWithTag(OrderDetailsTestTags.HANDOFF_AWAITS_PAYMENT)
        .performScrollTo()
        .assertIsDisplayed()
    refresh().performScrollTo().assertIsEnabled()
  }

  @Test
  fun refreshIsDisabledWhileSaving() {
    render(ownerAwaitingPayment.copy(mutation = OrderMutationState.Saving))
    refresh().performScrollTo().assertIsNotEnabled()
  }

  @Test
  fun confirmedOrderEnablesTheActionWithoutExplanation() {
    render(
        ownerAwaitingPayment.copy(
            payment = RepositoryResult.Success(payment(PaymentStatus.CONFIRMED))
        )
    )
    ready().performScrollTo().assertIsEnabled().performClick()
    compose.onNodeWithTag(OrderDetailsTestTags.HANDOFF_AWAITS_PAYMENT).assertDoesNotExist()
    refresh().assertDoesNotExist()
    assertEquals(listOf("ready"), events)
  }

  @Test
  fun rejectedHandoffExplainsThePayment() {
    render(
        ownerAwaitingPayment.copy(
            mutation = OrderMutationState.Failed(OrderError.PaymentNotConfirmed)
        )
    )
    compose.onNodeWithText(text(R.string.order_handoff_payment_rejected)).assertExists()
  }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w412dp-h917dp")
class OrderDetailsHandoffPaymentFrenchTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun handoffPaymentFeedbackIsLocalizedInFrench() {
    compose.setContent {
      CommandoTheme {
        OrderDetailsScreen(
            ownerAwaitingPayment.copy(
                mutation = OrderMutationState.Failed(OrderError.PaymentNotConfirmed)
            ),
            {},
            {},
        )
      }
    }
    compose
        .onNodeWithText(
            "Vous pourrez marquer cette commande comme prête une fois le paiement du demandeur confirmé."
        )
        .assertExists()
    compose.onNodeWithText("Actualiser le statut du paiement").assertExists()
    compose
        .onNodeWithText(
            "Le paiement du demandeur n'est pas encore confirmé : la commande n'a pas été marquée comme prête."
        )
        .assertExists()
  }
}
