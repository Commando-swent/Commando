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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.commando.app.model.*
import com.commando.app.ui.theme.SampleAppTheme
import java.io.File
import java.time.Clock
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

  private fun show(override: OrderNegotiationState? = null) = compose.setContent {
    SampleAppTheme {
      Column(
          Modifier.fillMaxSize()
              .background(MaterialTheme.colorScheme.background)
              .verticalScroll(rememberScrollState())
              .padding(16.dp)
      ) {
        OrderNegotiationPanel(
            override ?: state.value,
            proposals::add,
            decisions::add,
            {},
            onCheckout = { order, _ -> checkout += order },
            clock = Clock.fixed(NegotiationFixture.now, ZoneOffset.UTC),
        )
      }
    }
  }

  @Test
  fun ownerCanAcceptTheOriginalFeeWithoutACounteroffer() {
    show()
    tag(NegotiationTestTags.ACCEPT).performScrollTo().performClick()
    assertEquals(listOf(OrderDecision.ACCEPT), decisions)
    compose.onNodeWithText("CHF 3.00").assertExists()
    capture("panel-owner-en")
  }

  @Test
  fun requesterCanAnswerTheCommandosCounteroffer() {
    state.value = state.value.copy(snapshot = counter, viewerId = original.order.requesterId)
    show()
    tag(NegotiationTestTags.DECLINE).performScrollTo().performClick()
    assertEquals(listOf(OrderDecision.REJECT), decisions)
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
  fun offlineActionsAreDisabledAndExplainThatNothingWasSent() {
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
    val accepted = agreed(400)
    state.value = state.value.copy(snapshot = accepted, viewerId = accepted.order.requesterId)
    show()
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
    tag(NegotiationTestTags.LOCATION).performTextReplacement("Esplanade")
    tag(NegotiationTestTags.SEND).performScrollTo().performClick()
    val expected = original.offer.terms.copy(feeCents = 450, location = "Esplanade")
    assertEquals(listOf(expected), proposals)
  }

  @Test
  fun editorRejectsInvalidCentsWithoutSubmitting() {
    show()
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    tag(NegotiationTestTags.FEE).performTextReplacement("1.005")
    tag(NegotiationTestTags.SEND).assertIsNotEnabled()
    assertTrue(proposals.isEmpty())
  }

  @Test
  @Config(qualifiers = "fr-rFR-w320dp-h917dp")
  fun frenchTermsRemainReadableAtNarrowWidth() {
    show()
    compose.onNodeWithText("Frais de livraison").assertExists()
    tag(NegotiationTestTags.SUGGEST).performScrollTo().assertIsDisplayed()
    capture("panel-owner-fr")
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
    compose.onNodeWithText("Date").performClick()
    compose.onNodeWithText("OK").performClick()
    tag(NegotiationTestTags.SEND).performScrollTo().performClick()
    assertEquals(listOf(original.offer.terms), proposals)
  }

  @Test
  fun unchangedTimeSelectionPreservesTheHandoffInstant() {
    show()
    tag(NegotiationTestTags.SUGGEST).performScrollTo().performClick()
    compose.onNode(hasText("Meeting time") and hasClickAction()).performClick()
    compose.onNodeWithText("OK").performClick()
    tag(NegotiationTestTags.SEND).performScrollTo().performClick()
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
  fun checkoutStaysDisabledDuringUncertainBusyOrOfflineState() {
    val accepted = agreed()
    state.value =
        state.value.copy(
            snapshot = accepted,
            viewerId = original.order.requesterId,
            notice = NegotiationNotice.UNCERTAIN,
        )
    show()
    tag(NegotiationTestTags.CHECKOUT).assertIsNotEnabled()
    state.value = state.value.copy(notice = null, busy = true)
    tag(NegotiationTestTags.CHECKOUT).assertIsNotEnabled()
    state.value = state.value.copy(busy = false, online = false)
    tag(NegotiationTestTags.CHECKOUT).assertIsNotEnabled()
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
      SampleAppTheme {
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
