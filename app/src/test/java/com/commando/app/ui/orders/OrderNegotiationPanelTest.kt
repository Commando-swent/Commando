package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.commando.app.model.*
import com.commando.app.ui.theme.CommandoTheme
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OrderNegotiationPanelTest {
  @get:Rule val compose = createComposeRule()
  private val original = NegotiationFixture.snapshot
  private val counter =
      original.copy(
          offer =
              original.offer.copy(
                  revision = 1,
                  proposerId = original.trip.ownerId,
              )
      )
  private val state = mutableStateOf(OrderNegotiationState.Content(original, original.trip.ownerId))
  private val decisions = mutableListOf<OrderDecision>()
  private val proposals = mutableListOf<OrderTerms>()
  private val checkout = mutableListOf<Order>()

  @Test
  fun startedTripDoesNotPromptTheOwnerToRespond() {
    state.value =
        state.value.copy(
            snapshot = original.copy(trip = original.trip.copy(status = TripStatus.IN_PROGRESS))
        )
    show()
    compose.onNodeWithText("Trip started · offers closed").assertIsDisplayed()
    compose.onNodeWithText("Initial offer").assertDoesNotExist()
    compose.onNodeWithText("From the requester").assertDoesNotExist()
    tag(NegotiationTestTags.REFRESH).assertDoesNotExist()
    compose.onNodeWithText(money(original.offer.terms.feeCents)).assertExists()
    state.value =
        state.value.copy(
            snapshot = counter.copy(trip = counter.trip.copy(status = TripStatus.IN_PROGRESS)),
            viewerId = counter.order.requesterId,
        )
    compose.onNodeWithText("Counteroffer").assertDoesNotExist()
    tag(NegotiationTestTags.SUGGEST).assertDoesNotExist()
    state.value = state.value.copy(viewerId = original.trip.ownerId)
    compose.onNodeWithText("Your turn").assertDoesNotExist()
    tag(NegotiationTestTags.ACCEPT).assertDoesNotExist()
    state.value = state.value.copy(snapshot = original)
    compose.onNodeWithText("Your turn").assertIsDisplayed()
    tag(NegotiationTestTags.ACCEPT).assertIsEnabled()
  }

  private fun show(
      override: OrderNegotiationState? = null,
      clock: Clock = Clock.fixed(NegotiationFixture.now, ZoneOffset.UTC),
      restoration: StateRestorationTester? = null,
      current: () -> OrderNegotiationState = { override ?: state.value },
  ) {
    val content: @Composable () -> Unit = {
      CommandoTheme {
        Column(
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
          OrderNegotiationPanel(
              current(),
              proposals::add,
              decisions::add,
              {},
              onCheckout = { order, _ -> checkout += order },
              clock = clock,
          )
        }
      }
    }
    if (restoration == null) compose.setContent(content) else restoration.setContent(content)
  }

  @Test
  fun ownerCanAcceptTheOriginalFeeWithoutACounteroffer() {
    show()
    tag(NegotiationTestTags.ACCEPT).performScrollTo().performClick()
    assertEquals(listOf(OrderDecision.ACCEPT), decisions)
    compose.onNodeWithText("Initial offer").assertExists()
    compose.onNodeWithText("CHF 3.00").assertExists()
    capture("panel-owner-en")
  }

  @Test
  fun requesterCanAnswerTheCommandosCounteroffer() {
    val newOffer = counter.offer.copy(terms = counter.offer.terms.copy(feeCents = 350))
    state.value =
        state.value.copy(
            snapshot = counter.copy(offer = newOffer),
            viewerId = original.order.requesterId,
        )
    show()
    compose.onNodeWithText("Counteroffer received").assertExists()
    compose.onNodeWithText("10.40 CHF").assertExists()
    compose.onNodeWithText("CHF 3.50").assertExists()
    compose.onNodeWithText("+0.50 CHF vs. initial offer").assertExists()
    compose.onNodeWithText("From the Commando").assertExists()
    tag(NegotiationTestTags.DECLINE).performScrollTo().performClick()
    assertTrue(decisions.isEmpty())
    tag(NegotiationTestTags.CONFIRM_DECLINE).performClick()
    assertEquals(listOf(OrderDecision.REJECT), decisions)
  }

  @Test
  fun newerRevisionDismissesPendingDecline() {
    show()
    tag(NegotiationTestTags.DECLINE).performScrollTo().performClick()
    tag(NegotiationTestTags.CONFIRM_DECLINE).assertExists()
    compose.runOnIdle {
      state.value =
          state.value.copy(snapshot = original.copy(offer = original.offer.copy(revision = 2)))
    }
    tag(NegotiationTestTags.CONFIRM_DECLINE).assertDoesNotExist()
    assertTrue(decisions.isEmpty())
  }

  @Test
  fun proposerWaitsAndCannotAcceptTheirOwnOffer() {
    state.value = state.value.copy(viewerId = original.order.requesterId)
    show()
    tag(NegotiationTestTags.ACCEPT).assertDoesNotExist()
    compose.onNodeWithText("Waiting for the Commando").assertExists()
    assertFalse(state.value.canAct)
  }

  @Test
  fun unrelatedAccountCannotSeePrivateTerms() {
    state.value = state.value.copy(viewerId = "unrelated")
    show()
    tag(NegotiationTestTags.CARD).assertDoesNotExist()
  }

  @Test
  fun offlineActionsAreDisabledAndExplainReconnection() {
    state.value = state.value.copy(online = false)
    show()
    tag(NegotiationTestTags.ACCEPT).assertIsNotEnabled()
    tag(NegotiationTestTags.SUGGEST).assertIsNotEnabled()
    tag(NegotiationTestTags.NOTICE).assertExists()
    assertTrue(decisions.isEmpty())
  }

  @Test
  fun uncertainOutcomeRequiresReconciliationBeforeANewDecision() {
    state.value = state.value.copy(notice = NegotiationNotice.UNCERTAIN)
    show()
    tag(NegotiationTestTags.ACCEPT).assertIsNotEnabled()
    tag(NegotiationTestTags.RETRY).assertExists()
  }

  @Test
  fun acceptedFeeReachesCheckoutUsingTheConfirmedOrder() {
    val accepted = agreed(400).let { it.copy(offer = it.offer.copy(revision = 1)) }
    state.value = state.value.copy(snapshot = accepted, viewerId = accepted.order.requesterId)
    show()
    compose.onNodeWithText("Agreed terms").assertIsDisplayed()
    compose.onNodeWithText("CHF 4.00").assertIsDisplayed()
    compose.onNodeWithText("Counteroffer").assertDoesNotExist()
    tag(NegotiationTestTags.CHECKOUT)
        .assertTextEquals("Continue to payment · CHF 10.90")
        .performScrollTo()
        .performClick()
    assertEquals(listOf(accepted.order), checkout)
    tag(NegotiationTestTags.SUGGEST).assertDoesNotExist()
  }

  @Test
  fun editorParsesCommaDecimalsAndKeepsHandoffTerms() {
    show()
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    tag(NegotiationTestTags.FEE).performTextReplacement("4,50")
    tag(NegotiationTestTags.EDIT_HANDOFF).performScrollTo().performClick()
    tag(NegotiationTestTags.LOCATION).performTextReplacement("Esplanade")
    tag(NegotiationTestTags.SEND).performClick()
    val expected = original.offer.terms.copy(feeCents = 450, location = "Esplanade")
    assertEquals(listOf(expected), proposals)
  }

  @Test
  fun feeStepperChangesOnlyTheDraftUntilTheCounterofferIsSent() {
    show()
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    tag(NegotiationTestTags.FEE_UP).performClick()
    tag(NegotiationTestTags.FEE_UP).performClick()
    tag(NegotiationTestTags.FEE_DOWN).performClick()
    tag(NegotiationTestTags.FEE).assertTextContains("3.50")
    assertTrue(proposals.isEmpty())
    tag(NegotiationTestTags.FEE).assertWidthIsAtLeast(90.dp)
    capture("counteroffer-editor-en")
    tag(NegotiationTestTags.SEND).performClick()
    assertEquals(listOf(original.offer.terms.copy(feeCents = 350)), proposals)
  }

  @Test
  fun feeStepperStopsAtTheRepresentableAmountBounds() {
    show()
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    tag(NegotiationTestTags.FEE_DOWN).assertIsNotEnabled()
    tag(NegotiationTestTags.FEE).performTextReplacement("2.99")
    tag(NegotiationTestTags.SEND).assertIsNotEnabled()
    tag(NegotiationTestTags.FEE_DOWN).assertIsNotEnabled()
    tag(NegotiationTestTags.FEE).performTextReplacement("3.20")
    tag(NegotiationTestTags.FEE_DOWN).performClick()
    tag(NegotiationTestTags.FEE).assertTextContains("3.00")
    tag(NegotiationTestTags.FEE_DOWN).assertIsNotEnabled()
    tag(NegotiationTestTags.FEE).performTextReplacement("21474836.47")
    tag(NegotiationTestTags.FEE_UP).assertIsNotEnabled()
    assertTrue(proposals.isEmpty())
  }

  @Test
  fun editorRejectsInvalidCentsWithoutSubmitting() {
    show()
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    tag(NegotiationTestTags.FEE).performTextReplacement("1.005")
    tag(NegotiationTestTags.SEND).assertIsNotEnabled()
    compose.onNodeWithText("Enter a valid CHF amount with up to two decimal places.").assertExists()
    assertTrue(proposals.isEmpty())
  }

  @Test
  @Config(qualifiers = "fr-rFR-w320dp-h917dp")
  fun frenchTermsRemainReadableAtNarrowWidth() {
    show()
    compose.onNodeWithText("Frais de livraison").assertExists()
    tag(NegotiationTestTags.SUGGEST).performScrollTo().assertIsDisplayed()
    capture("panel-owner-fr")
    tag(NegotiationTestTags.SUGGEST).performClick()
    tag(NegotiationTestTags.SEND).assertIsDisplayed()
    capture("counteroffer-editor-fr")
  }

  @Test
  @Config(qualifiers = "fr-rFR-w320dp-h640dp-mdpi")
  fun largeTextKeepsCurrencyAndSendReachable() {
    compose.setContent {
      CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
        CommandoTheme {
          OrderOfferSheet(
              original,
              original.trip.ownerId,
              {},
              {},
              Clock.fixed(NegotiationFixture.now, ZoneOffset.UTC),
          )
        }
      }
    }
    compose.onNodeWithText("CHF").performScrollTo().assertIsDisplayed()
    tag(NegotiationTestTags.FEE_UP).performScrollTo().performClick()
    tag(NegotiationTestTags.SEND).assertIsDisplayed()
    tag(NegotiationTestTags.FEE).assertTextContains("3,50")
  }

  @Test
  fun unavailableTermsProvideRetryWithoutShowingActions() {
    show(OrderNegotiationState.Unavailable)
    tag(NegotiationTestTags.RETRY).assertExists()
    tag(NegotiationTestTags.ACCEPT).assertDoesNotExist()
  }

  @Test
  fun endedSessionRemovesPrivateTermsAndActions() {
    show(OrderNegotiationState.SessionEnded)
    tag(NegotiationTestTags.CARD).assertDoesNotExist()
    tag(NegotiationTestTags.RETRY).assertDoesNotExist()
  }

  @Test
  fun loadingDoesNotExposeThePreviousOffer() {
    show(OrderNegotiationState.Loading)
    tag(NegotiationTestTags.CARD).assertDoesNotExist()
    tag(NegotiationTestTags.ACCEPT).assertDoesNotExist()
  }

  @Test
  fun proposerOfCounterofferWaitsForTheRequester() {
    state.value = state.value.copy(snapshot = counter)
    show()
    compose.onNodeWithText("Waiting for the requester").assertExists()
    tag(NegotiationTestTags.ACCEPT).assertDoesNotExist()
  }

  @Test
  fun declinedOfferHasNoCheckoutOrNewActions() {
    state.value = state.value.copy(snapshot = original.copy(status = OfferStatus.DECLINED))
    show()
    tag(NegotiationTestTags.CHECKOUT).assertDoesNotExist()
    tag(NegotiationTestTags.ACCEPT).assertDoesNotExist()
  }

  @Test
  fun staleTermsNoticeAsksForTheLatestRevision() {
    state.value = state.value.copy(notice = NegotiationNotice.SUPERSEDED)
    show()
    tag(NegotiationTestTags.NOTICE).assertExists()
  }

  @Test
  fun fullTripNoticeSaysTheOrderWasNotAccepted() {
    state.value = state.value.copy(notice = NegotiationNotice.TRIP_FULL)
    show()
    tag(NegotiationTestTags.NOTICE)
        .assertTextEquals(
            org.robolectric.RuntimeEnvironment.getApplication()
                .getString(com.commando.app.R.string.order_trip_full)
        )
    tag(NegotiationTestTags.RETRY).assertDoesNotExist()
  }

  @Test
  fun failedUpdateKeepsTermsAndOffersRetry() {
    state.value = state.value.copy(notice = NegotiationNotice.FAILED)
    show()
    tag(NegotiationTestTags.NOTICE).assertExists()
    tag(NegotiationTestTags.RETRY).performScrollTo().assertIsEnabled()
  }

  @Test
  fun busyUpdatePreventsAnotherSubmission() {
    state.value = state.value.copy(busy = true)
    show()
    tag(NegotiationTestTags.ACCEPT).assertIsNotEnabled()
    tag(NegotiationTestTags.REFRESH).assertIsNotEnabled()
  }

  @Test
  fun unchangedDateSelectionPreservesTheHandoffInstant() {
    show()
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    tag(NegotiationTestTags.EDIT_HANDOFF).performScrollTo().performClick()
    tag(NegotiationTestTags.DATE).performClick()
    compose.onNodeWithText("OK").performClick()
    tag(NegotiationTestTags.SEND).performClick()
    assertEquals(listOf(original.offer.terms), proposals)
  }

  @Test
  fun unchangedTimeSelectionPreservesTheHandoffInstant() {
    show()
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    tag(NegotiationTestTags.EDIT_HANDOFF).performScrollTo().performClick()
    tag(NegotiationTestTags.TIME).performClick()
    compose.onNodeWithText("OK").performClick()
    tag(NegotiationTestTags.SEND).performClick()
    assertEquals(listOf(original.offer.terms), proposals)
  }

  @Test
  fun expiredTermsCanBeDeclinedButCannotBeAccepted() {
    val expired =
        original.offer.copy(terms = original.offer.terms.copy(at = NegotiationFixture.now))
    state.value = state.value.copy(snapshot = original.copy(offer = expired))
    show()
    tag(NegotiationTestTags.ACCEPT).assertIsNotEnabled()
    tag(NegotiationTestTags.DECLINE).assertIsEnabled()
  }

  @Test
  fun checkoutStaysDisabledDuringUncertainState() =
      disabledCheckout(notice = NegotiationNotice.UNCERTAIN)

  @Test fun checkoutStaysDisabledDuringBusyState() = disabledCheckout(busy = true)

  @Test fun checkoutStaysDisabledOffline() = disabledCheckout(online = false)

  private fun disabledCheckout(
      notice: NegotiationNotice? = null,
      busy: Boolean = false,
      online: Boolean = true,
  ) {
    state.value =
        state.value.copy(
            snapshot = agreed(),
            viewerId = original.order.requesterId,
            notice = notice,
            busy = busy,
            online = online,
        )
    show()
    tag(NegotiationTestTags.CHECKOUT).assertIsNotEnabled()
  }

  @Test
  fun uncertainResponseRemainsUncertainAfterConnectivityLoss() {
    state.value = state.value.copy(notice = NegotiationNotice.UNCERTAIN)
    show()
    state.value = state.value.copy(online = false)
    tag(NegotiationTestTags.NOTICE)
        .assertTextEquals(
            org.robolectric.RuntimeEnvironment.getApplication()
                .getString(com.commando.app.R.string.negotiation_uncertain)
        )
    tag(NegotiationTestTags.RETRY).assertIsNotEnabled()
  }

  @Test
  fun savedResponseThenOfflineShowsNeutralConnectivityMessage() =
      savedThenOffline("Reconnect to propose or respond.")

  @Test
  @Config(qualifiers = "fr-rFR-w320dp-h917dp")
  fun frenchSavedResponseThenOfflineShowsNeutralConnectivityMessage() =
      savedThenOffline("Reconnectez-vous pour proposer ou répondre.")

  private fun savedThenOffline(expectedNotice: String) {
    state.value = state.value.copy(notice = NegotiationNotice.SAVED)
    show()
    state.value = state.value.copy(online = false)
    tag(NegotiationTestTags.NOTICE).assertTextEquals(expectedNotice)
    // The banner describes connectivity; the confirmed submission outcome remains saved.
    assertEquals(NegotiationNotice.SAVED, state.value.notice)
    tag(NegotiationTestTags.ACCEPT).assertIsNotEnabled()
  }

  @Test
  fun editorDismissesOfflineAndDoesNotReopenOnReconnect() {
    show()
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    tag(NegotiationTestTags.FEE).performTextReplacement("4.50")
    state.value = state.value.copy(online = false)
    tag(NegotiationTestTags.FEE).assertDoesNotExist()
    state.value = state.value.copy(online = true)
    tag(NegotiationTestTags.FEE).assertDoesNotExist()
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    tag(NegotiationTestTags.FEE).assertTextContains("3.00")
    assertTrue(proposals.isEmpty())
  }

  @Test
  fun offerExpiresWithoutAnyRepositoryUpdate() {
    val clock = MutableClock()
    show(clock = clock)
    tag(NegotiationTestTags.ACCEPT).assertIsEnabled()
    compose.runOnIdle { clock.time = original.offer.terms.at }
    compose.mainClock.advanceTimeBy(1100)
    tag(NegotiationTestTags.ACCEPT).assertIsNotEnabled()
    tag(NegotiationTestTags.DECLINE).assertIsEnabled()
  }

  @Test
  fun acceptRechecksExpiryBeforeTheNextTimerTick() {
    val clock = MutableClock()
    show(clock = clock)
    tag(NegotiationTestTags.ACCEPT).performScrollTo()
    compose.runOnIdle { clock.time = original.offer.terms.at }
    tag(NegotiationTestTags.ACCEPT).performClick()
    assertTrue(decisions.isEmpty())
  }

  @Test
  fun confirmedHandoffUsesTheInjectedTimeZone() {
    val zone = ZoneId.of("Asia/Tokyo")
    show(clock = Clock.fixed(NegotiationFixture.now, zone))
    val expected =
        com.commando.app.ui.trips.formatTripDeparture(
            original.offer.terms.at,
            java.util.Locale.US,
            zone,
        )
    compose.onNodeWithText(expected).assertExists()
  }

  @Test
  fun sameRevisionDraftSurvivesRestoration() {
    restoreEditor { it }
    tag(NegotiationTestTags.FEE).assertTextContains("4.50")
    tag(NegotiationTestTags.LOCATION).assertTextContains("Draft location")
  }

  @Test
  fun supersedingRevisionDiscardsRestoredDraft() {
    restoreEditor { it.copy(snapshot = counter) }
    assertInitialDraft()
  }

  @Test
  fun differentOrderDiscardsRestoredDraft() {
    restoreEditor {
      it.copy(snapshot = original.copy(order = original.order.copy(id = "another-order")))
    }
    assertInitialDraft()
  }

  @Test
  fun differentAccountDiscardsRestoredDraft() {
    restoreEditor { it.copy(viewerId = original.order.requesterId) }
    assertInitialDraft()
  }

  private fun assertInitialDraft() {
    tag(NegotiationTestTags.FEE).assertTextContains("3.00")
    tag(NegotiationTestTags.LOCATION).assertTextContains(original.offer.terms.location)
  }

  private fun restoreEditor(
      change: (OrderNegotiationState.Content) -> OrderNegotiationState.Content
  ) {
    var content = state.value
    val restoration = StateRestorationTester(compose)
    restoration.setContent {
      CommandoTheme {
        OrderOfferSheet(
            content.snapshot,
            content.viewerId,
            {},
            proposals::add,
            Clock.fixed(NegotiationFixture.now, ZoneOffset.UTC),
        )
      }
    }
    tag(NegotiationTestTags.FEE).performTextReplacement("4.50")
    tag(NegotiationTestTags.EDIT_HANDOFF).performScrollTo().performClick()
    tag(NegotiationTestTags.LOCATION).performTextReplacement("Draft location")
    content = change(content)
    restoration.emulateSavedInstanceStateRestore()
  }

  @Test
  fun sameRevisionRestoresOpenEditor() {
    val restoration = StateRestorationTester(compose)
    show(restoration = restoration)
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    tag(NegotiationTestTags.FEE).performTextReplacement("4.50")
    restoration.emulateSavedInstanceStateRestore()
    tag(NegotiationTestTags.FEE).assertTextContains("4.50")
  }

  @Test
  fun supersedingRevisionDoesNotRestoreOpenEditor() {
    var content = state.value
    val restoration = StateRestorationTester(compose)
    show(restoration = restoration, current = { content })
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    content = content.copy(snapshot = counter, viewerId = original.order.requesterId)
    restoration.emulateSavedInstanceStateRestore()
    tag(NegotiationTestTags.FEE).assertDoesNotExist()
  }

  @Test
  fun closedEditorStaysClosedAfterRestoration() {
    val restoration = StateRestorationTester(compose)
    show(restoration = restoration)
    restoration.emulateSavedInstanceStateRestore()
    tag(NegotiationTestTags.FEE).assertDoesNotExist()
    tag(NegotiationTestTags.SUGGEST).assertIsEnabled()
  }

  @Test
  fun editorSendRechecksExpiryBeforeTheNextTimerTick() {
    val clock = MutableClock()
    show(clock = clock)
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    compose.runOnIdle { clock.time = original.offer.terms.at }
    tag(NegotiationTestTags.SEND).performClick()
    assertTrue(proposals.isEmpty())
  }

  @Test
  fun editorSendDisablesWhenTheDraftHandoffExpires() {
    val clock = MutableClock()
    show(clock = clock)
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    tag(NegotiationTestTags.SEND).assertIsEnabled()
    compose.runOnIdle { clock.time = original.offer.terms.at }
    compose.mainClock.advanceTimeBy(1100)
    tag(NegotiationTestTags.SEND).assertIsNotEnabled()
  }

  @Test
  fun busyRetryCannotStartAnotherReconciliation() {
    state.value = state.value.copy(notice = NegotiationNotice.FAILED, busy = true)
    show()
    tag(NegotiationTestTags.RETRY).assertIsNotEnabled()
  }

  private class MutableClock(var time: Instant = NegotiationFixture.now) : Clock() {
    override fun instant(): Instant = time

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = Clock.fixed(time, zone)
  }

  private fun capture(name: String) {
    val output = File("build/reports/order-negotiation/$name.png")
    output.parentFile?.mkdirs()
    val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
    output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  @Test
  fun successfulUpdateIsAcknowledgedWithoutOfferingAnotherRetry() {
    state.value = state.value.copy(notice = NegotiationNotice.SAVED)
    show()
    tag(NegotiationTestTags.NOTICE).assertExists()
    tag(NegotiationTestTags.REFRESH).assertIsEnabled()
    tag(NegotiationTestTags.RETRY).assertDoesNotExist()
  }

  @Test
  fun ownerCannotPayAnAgreedRequestersOrder() {
    state.value = state.value.copy(snapshot = agreed())
    show()
    tag(NegotiationTestTags.CHECKOUT).assertDoesNotExist()
  }

  @Test
  fun noCheckoutIntegrationKeepsThePayActionHidden() {
    val accepted = agreed()
    compose.setContent {
      CommandoTheme {
        OrderNegotiationPanel(
            OrderNegotiationState.Content(accepted, original.order.requesterId),
            {},
            {},
            {},
            modifier = Modifier.fillMaxSize(),
        )
      }
    }
    tag(NegotiationTestTags.CARD).assertExists()
    tag(NegotiationTestTags.CHECKOUT).assertDoesNotExist()
  }

  @Test
  fun blankMeetingLocationCannotBeSubmitted() {
    show()
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    tag(NegotiationTestTags.EDIT_HANDOFF).performScrollTo().performClick()
    tag(NegotiationTestTags.LOCATION).performTextReplacement(" ")
    tag(NegotiationTestTags.SEND).assertIsNotEnabled()
  }

  private fun tag(value: String) = compose.onNodeWithTag(value)

  private fun agreed(feeCents: Int = original.order.commissionCents) =
      original.copy(
          status = OfferStatus.AGREED,
          order = original.order.copy(status = OrderStatus.ACCEPTED, commissionCents = feeCents),
          offer = original.offer.copy(terms = original.offer.terms.copy(feeCents = feeCents)),
      )
}
