package com.commando.app.ui.orders

// AI assistance: Claude Code (#419).
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.model.OrderItem
import com.commando.app.model.PaymentMethod
import com.commando.app.model.PaymentStatus
import com.commando.app.ui.orders.OrderPaymentFixture.order
import com.commando.app.ui.orders.OrderPaymentFixture.payment
import com.commando.app.ui.orders.OrderPaymentFixture.trip
import com.commando.app.ui.theme.CommandoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp")
class CheckoutScreenTest {
  @get:Rule val compose = createComposeRule()
  private val events = mutableListOf<String>()

  private fun show(state: CheckoutUiState) = show(mutableStateOf(state))

  private fun show(current: androidx.compose.runtime.State<CheckoutUiState>) {
    compose.setContent {
      CommandoTheme {
        CheckoutScreen(
            current.value,
            onBack = { events += "back" },
            onSelectMethod = { events += it.name },
            onPay = { events += "pay" },
            onRefresh = { events += "refresh" },
            onCancelAttempt = { events += "cancel" },
        )
      }
    }
  }

  private fun showUnpaid() = show(CheckoutUiState.Content(order, trip, null))

  @Test
  fun unpaidOrderShowsThePersistedPriceBreakdown() {
    showUnpaid()
    compose.onNodeWithText("Pay your commando").assertIsDisplayed()
    compose.onNodeWithText("Products · 3 items").assertIsDisplayed()
    compose.onNodeWithText("CHF 6.90").assertIsDisplayed()
    compose.onNodeWithText("CHF 1.50").assertIsDisplayed()
    compose.onNodeWithTag(CheckoutTestTags.TOTAL).assert(hasText("CHF 8.40", substring = true))
  }

  @Test
  fun twintIsTheDefaultRadioChoiceAndExplainsAppConfirmation() {
    showUnpaid()
    compose
        .onNodeWithTag(CheckoutTestTags.METHOD_TWINT)
        .assertIsSelected()
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
    compose.onNodeWithTag(CheckoutTestTags.METHOD_CARD).assertIsNotSelected()
    compose.onNodeWithText("You’ll confirm the payment in your TWINT app.").assertExists()
  }

  @Test
  fun sandboxPendingCardCanResumeRefreshOrReleaseItsAttempt() {
    show(
        CheckoutUiState.Content(
            order,
            trip,
            payment(PaymentStatus.PENDING, PaymentMethod.CARD),
            providerMethods = setOf(PaymentMethod.CARD),
            providerFailed = true,
        )
    )
    compose.onNodeWithText("3 × Milk").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("Check payment status").performScrollTo().performClick()
    compose.onNodeWithTag(CheckoutTestTags.METHOD_TWINT).assertDoesNotExist()
    compose.onNodeWithText("Cancel payment attempt").performClick()
    compose
        .onNodeWithTag(CheckoutTestTags.PRIMARY)
        .assertTextEquals("Resume payment")
        .performClick()
    assertEquals(listOf("refresh", "cancel", "pay"), events)
  }

  @Test
  fun recoveringProviderOnlyOffersAStatusRead() {
    show(
        CheckoutUiState.Content(
            order,
            trip,
            payment(PaymentStatus.PENDING, PaymentMethod.CARD),
            providerMethods = setOf(PaymentMethod.CARD),
            providerNeedsRefresh = true,
        )
    )
    compose.onNodeWithText("Cancel payment attempt").assertDoesNotExist()
    compose
        .onNodeWithTag(CheckoutTestTags.PRIMARY)
        .assertTextEquals("Check payment status")
        .performClick()
    assertEquals(listOf("refresh"), events)
  }

  @Test
  fun providerAttemptCannotBeReleasedWhileItIsStarting() {
    show(
        CheckoutUiState.Content(
            order,
            trip,
            payment(PaymentStatus.PENDING, PaymentMethod.CARD),
            providerMethods = setOf(PaymentMethod.CARD),
            processing = true,
        )
    )
    compose.onNodeWithText("Cancel payment attempt").assertIsNotEnabled()
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).assertIsNotEnabled()
  }

  @Test
  fun unavailableSandboxMethodsLeaveCheckoutDisabled() {
    show(
        CheckoutUiState.Content(order, trip, null, PaymentMethod.CARD, providerMethods = emptySet())
    )
    compose
        .onNodeWithText("No payment method is available in this sandbox.")
        .performScrollTo()
        .assertExists()
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).assertIsNotEnabled()
  }

  @Test
  fun selectingCardReportsTheChosenMethod() {
    showUnpaid()
    compose.onNodeWithTag(CheckoutTestTags.METHOD_CARD).performClick()
    assertEquals(listOf("CARD"), events)
  }

  @Test
  fun payButtonShowsTheTotalAndSubmitsThePayment() {
    showUnpaid()
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).assertTextEquals("Pay CHF 8.40").performClick()
    assertEquals(listOf("pay"), events)
  }

  @Test
  fun backLeavesCheckout() {
    showUnpaid()
    compose.onNodeWithTag(CheckoutTestTags.BACK).performClick()
    assertEquals(listOf("back"), events)
  }

  @Test
  fun cardSelectionExplainsThatNoCardDetailsAreRequested() {
    show(CheckoutUiState.Content(order, trip, null, PaymentMethod.CARD))
    compose.onNodeWithTag(CheckoutTestTags.METHOD_CARD).assertIsSelected()
    compose
        .onNodeWithText("Simulated card payment: no card details are requested or stored.")
        .assertExists()
  }

  @Test
  fun processingDisablesEverySubmission() {
    show(CheckoutUiState.Content(order, trip, null, processing = true))
    compose.onNodeWithTag(CheckoutTestTags.PROCESSING).assertExists()
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).assertIsNotEnabled()
    compose.onNodeWithTag(CheckoutTestTags.METHOD_CARD).assertIsNotEnabled()
  }

  @Test
  fun confirmedPaymentShowsReceiptAndReturnsToTheOrder() {
    show(CheckoutUiState.Content(order, trip, payment(PaymentStatus.CONFIRMED)))
    compose.onNodeWithTag(CheckoutTestTags.CONFIRMED).assert(hasText("Payment confirmed", true))
    compose.onNodeWithText("Total paid").assertExists()
    compose.onNodeWithText("TWINT").assertExists()
    compose.onNodeWithTag(CheckoutTestTags.METHOD_TWINT).assertDoesNotExist()
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).assertTextEquals("View my order").performClick()
    assertEquals(listOf("back"), events)
  }

  @Test
  fun confirmedCardReceiptIgnoresTheSelectedTwintMethod() {
    show(
        CheckoutUiState.Content(
            order,
            trip,
            payment(PaymentStatus.CONFIRMED, PaymentMethod.CARD),
            selectedMethod = PaymentMethod.TWINT,
        )
    )
    compose.onNodeWithText("Debit or credit card").assertExists()
    compose.onNodeWithText("TWINT").assertDoesNotExist()
  }

  @Test
  fun confirmedTwintReceiptIgnoresTheSelectedCardMethod() {
    show(
        CheckoutUiState.Content(
            order,
            trip,
            payment(PaymentStatus.CONFIRMED, PaymentMethod.TWINT),
            selectedMethod = PaymentMethod.CARD,
        )
    )
    compose.onNodeWithText("TWINT").assertExists()
    compose.onNodeWithText("Debit or credit card").assertDoesNotExist()
  }

  @Test
  fun paymentBreakdownUsesProductTotalAndAppliesItsModifier() {
    val zeroCommission =
        order.copy(
            items = listOf(OrderItem("milk", "Milk", 125, 2), OrderItem("bread", "Bread", 340, 1)),
            commissionCents = 0,
        )
    compose.setContent {
      CommandoTheme {
        PaymentBreakdown(
            zeroCommission,
            paid = false,
            modifier = Modifier.testTag("breakdown"),
        )
      }
    }
    compose.onNodeWithTag("breakdown").assertExists()
    compose.onNodeWithText("Products · 3 items").assert(hasText("CHF 5.90", substring = true))
    compose.onNodeWithTag(CheckoutTestTags.TOTAL).assert(hasText("CHF 5.90", substring = true))
  }

  @Test
  fun legacyReceiptShowsTheTripHandoffLocation() {
    show(CheckoutUiState.Content(order, trip, payment(PaymentStatus.CONFIRMED)))
    compose.onNodeWithText("Migros EPFL · Rolex Learning Center").assertExists()
  }

  @Test
  fun receiptShowsTheAgreedLocationInsteadOfTheTripOne() {
    val terms = NegotiationFixture.terms.copy(location = "Esplanade")
    show(
        CheckoutUiState.Content(
            order,
            trip,
            payment(PaymentStatus.CONFIRMED),
            agreedTerms = terms,
        )
    )
    compose.onNodeWithText("Migros EPFL · Esplanade").assertExists()
    compose.onNodeWithText("Rolex Learning Center", substring = true).assertDoesNotExist()
  }

  @Test
  fun unverifiedNegotiatedReceiptOmitsTheOriginalLocation() {
    show(
        CheckoutUiState.Content(
            order,
            trip,
            payment(PaymentStatus.CONFIRMED),
            handoffUnverified = true,
        )
    )
    compose.onNodeWithTag(CheckoutTestTags.CONFIRMED).assertExists()
    compose.onNodeWithText("Migros EPFL").assertExists()
    compose.onNodeWithText("Rolex Learning Center", substring = true).assertDoesNotExist()
  }

  @Test
  fun failedPaymentOffersRetryAndAnotherMethod() {
    show(CheckoutUiState.Content(order, trip, payment(PaymentStatus.FAILED)))
    compose
        .onNodeWithTag(CheckoutTestTags.NOTICE)
        .assert(hasText("Payment couldn’t be completed", true))
    compose.onNodeWithTag(CheckoutTestTags.METHOD_CARD).assertIsEnabled()
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).assertTextEquals("Try again").performClick()
    assertEquals(listOf("pay"), events)
  }

  @Test
  fun uncertainPaymentReconcilesWithTheLockedMethod() {
    show(CheckoutUiState.Content(order, trip, payment(PaymentStatus.UNCERTAIN, PaymentMethod.CARD)))
    compose
        .onNodeWithTag(CheckoutTestTags.NOTICE)
        .assert(hasText("Payment not confirmed yet", true))
    compose.onNodeWithTag(CheckoutTestTags.METHOD_CARD).assertIsSelected().assertIsNotEnabled()
    compose.onNodeWithText("Payment confirmed").assertDoesNotExist()
    compose
        .onNodeWithTag(CheckoutTestTags.PRIMARY)
        .assertTextEquals("Check payment status")
        .performClick()
    assertEquals(listOf("refresh"), events)
  }

  @Test
  fun pendingPaymentIsShownAsInProgressAndOnlyChecksItsStatus() {
    val pending = CheckoutUiState.Content(order, trip, payment(PaymentStatus.PENDING))
    val current = mutableStateOf(pending)
    show(current)
    val notice = compose.onNodeWithTag(CheckoutTestTags.NOTICE)
    notice.assert(hasText("Payment in progress", true))
    compose
        .onNodeWithTag(CheckoutTestTags.PRIMARY)
        .assertTextEquals("Check payment status")
        .performClick()
    assertEquals(listOf("refresh"), events)
    current.value = pending.copy(deadlineElapsed = true)
    notice.assert(hasText("Payment in progress", true))
    current.value = current.value.copy(payment = payment(PaymentStatus.UNCERTAIN))
    notice.assert(hasText("Payment not confirmed yet", true))
    current.value = current.value.copy(payment = null)
    notice.assert(hasText("Payment deadline passed", true))
    notice.assert(
        SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
    )
    compose.onNodeWithTag(CheckoutTestTags.METHOD_CARD).assertIsNotEnabled()
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).assertTextEquals("Check payment status")
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).performClick()
    assertEquals(listOf("refresh", "refresh"), events)
  }

  @Test
  fun lostResponseReadsTheStatusInsteadOfPayingAgain() {
    show(CheckoutUiState.Content(order, trip, null, error = PaymentError.UNKNOWN))
    compose
        .onNodeWithText(
            "We couldn’t reach the payment service. Check the payment status before trying again."
        )
        .assertExists()
    compose
        .onNodeWithTag(CheckoutTestTags.PRIMARY)
        .assertTextEquals("Check payment status")
        .performClick()
    assertEquals(listOf("refresh"), events)
  }

  @Test
  fun rejectedRequestShowsAnErrorAndAllowsRetry() {
    show(CheckoutUiState.Content(order, trip, null, error = PaymentError.INVALID_DATA))
    compose.onNodeWithText("This payment couldn’t be processed. Try again later.").assertExists()
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).assertTextEquals("Try again").assertIsEnabled()
  }

  @Test
  fun stripePreconditionsExplainWhatPreventsCheckout() {
    val content = CheckoutUiState.Content(order, trip, null)
    val state = mutableStateOf<CheckoutUiState>(content)
    show(state)
    for ((error, message) in
        mapOf(
            PaymentError.CHECKOUT_UNAVAILABLE to "Stripe checkout is currently unavailable.",
            PaymentError.PAYOUT_SETUP_REQUIRED to
                "The Commando must finish setting up payouts before you can pay.",
            PaymentError.PAYMENT_METHOD_LIMIT to
                "The total is outside the limits of this payment method. Choose another method if available.",
        )) {
      compose.runOnIdle { state.value = content.copy(error = error) }
      compose.onNodeWithText(message).assertExists()
      val card = compose.onNodeWithTag(CheckoutTestTags.METHOD_CARD)
      if (error == PaymentError.PAYMENT_METHOD_LIMIT) card.assertIsEnabled()
      else card.assertIsNotEnabled()
    }
  }

  @Test
  fun nonRetryableRejectionDoesNotOfferAnotherAttempt() {
    show(CheckoutUiState.Content(order, trip, null, error = PaymentError.INELIGIBLE))
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).assertIsNotEnabled()
    compose.onNodeWithTag(CheckoutTestTags.METHOD_CARD).assertIsNotEnabled()
  }

  @Test
  fun loadingIsAnnouncedToAccessibilityServices() {
    show(CheckoutUiState.Loading)
    compose.onNodeWithContentDescription("Loading payment…").assertExists()
  }

  @Test
  fun loadFailureOffersARetryThatRefreshes() {
    show(CheckoutUiState.LoadFailed)
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).performClick()
    assertEquals(listOf("refresh"), events)
  }

  @Test
  fun missingOrderExplainsItIsNoLongerAvailableWithoutAction() {
    show(CheckoutUiState.NotFound)
    compose
        .onNodeWithTag(CheckoutTestTags.MESSAGE)
        .assertTextEquals("This order is no longer available.")
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).assertDoesNotExist()
  }

  @Test
  fun ineligibleOrderExplainsWhoCanPayWithoutAction() {
    show(CheckoutUiState.Ineligible)
    compose
        .onNodeWithTag(CheckoutTestTags.MESSAGE)
        .assertTextEquals(
            "This order can’t be paid. Only an accepted order can be paid by its requester."
        )
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).assertDoesNotExist()
  }

  @Test
  fun endedSessionAsksToReopenTheOrderWithoutAction() {
    show(CheckoutUiState.SessionEnded)
    compose
        .onNodeWithTag(CheckoutTestTags.MESSAGE)
        .assertTextEquals("Your session changed. Open the order again to continue.")
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).assertDoesNotExist()
  }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w412dp-h917dp")
class CheckoutScreenFrenchTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun checkoutIsLocalizedInFrench() {
    // One item keeps the French singular plural form covered.
    val single = order.copy(items = listOf(OrderItem("milk", "Milk", 100, 1)), commissionCents = 50)
    compose.setContent {
      CommandoTheme { CheckoutScreen(CheckoutUiState.Content(single, trip, null), {}, {}, {}, {}) }
    }
    compose.onNodeWithText("Payez votre commando").assertExists()
    compose.onNodeWithText("Produits · 1 article").assertExists()
    compose.onNodeWithTag(CheckoutTestTags.PRIMARY).assertTextEquals("Payer CHF 1.50")
  }
}
