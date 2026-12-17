package com.commando.app.ui.notifications

// AI assistance: OpenAI Codex; cancellation row (#401), replacement row (#656) and offer decision
// rows (#681): Claude Code.
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.commando.app.R
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.model.*
import com.commando.app.model.NotificationEventType.REPLACEMENT_PROPOSED
import com.commando.app.ui.theme.CommandoTheme
import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** French strings and every notification type, rendered by the production Compose screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w398dp-h1050dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotificationFrenchScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val notifications =
      NotificationEventType.entries.mapIndexed { index, type ->
        OrderNotification(
            OrderNotificationEvent(
                "CMD-${2048 + index}",
                "alice",
                type,
                Instant.parse("2026-11-01T09:42:00Z").minusSeconds(index * 3600L),
                itemKey = REPLACEMENT_ITEM_KEY.takeIf { type == REPLACEMENT_PROPOSED },
            ),
            isRead = index == 2,
        )
      }

  @Test
  fun inboxShowsFrenchEventLabelsAndReadActions() {
    compose.setContent {
      CommandoTheme {
        Surface {
          NotificationInboxScreen(
              NotificationPageState.Content(notifications),
              {},
              {},
              {},
              {},
              {},
              {},
          )
        }
      }
    }
    org.junit.Assert.assertEquals(
        "fr",
        compose.activity.resources.configuration.locales[0].language,
    )
    compose
        .onNodeWithText(compose.activity.getString(R.string.notifications_placed))
        .assertIsDisplayed()
    capture("inbox-fr")
    val rejected = notifications.first { it.event.type == NotificationEventType.ORDER_REJECTED }
    compose.onNodeWithTag(NotificationTestTags.ROW + rejected.event.id).performScrollTo()
    compose
        .onNodeWithText(compose.activity.getString(R.string.notifications_rejected))
        .assertIsDisplayed()
    compose.onNodeWithTag(NotificationTestTags.READ + rejected.event.id).assertDoesNotExist()
    compose
        .onNodeWithTag(NotificationTestTags.LIST)
        .performScrollToKey(
            notifications.first { it.event.type == NotificationEventType.ORDER_CANCELLED }.event.id
        )
    compose
        .onNodeWithText(compose.activity.getString(R.string.notifications_cancelled))
        .assertIsDisplayed()
  }

  @Test
  fun finalAmountShowsFrenchWording() =
      showEvent(
          NotificationEventType.ORDER_FINAL_AMOUNT,
          R.string.notification_final_amount,
          R.string.notification_final_amount_body,
      )

  @Test
  fun partialRefundShowsFrenchWording() =
      showEvent(
          NotificationEventType.ORDER_PARTIAL_REFUND,
          R.string.notification_partial_refund,
          R.string.notification_partial_refund_body,
      )

  @Test
  fun handoffShowsFrenchReadyWording() =
      showEvent(
          NotificationEventType.ORDER_READY_FOR_HANDOFF,
          R.string.notifications_ready,
          R.string.notifications_ready_body,
      )

  @Test
  fun arrivalShowsFrenchMessage() =
      showEvent(
          NotificationEventType.COMMANDO_ARRIVED,
          R.string.delivery_arrived,
          R.string.delivery_arrival_body,
      )

  @Test
  fun historicalWordingAndNamedControlsRemainReachableWithLargeFonts() {
    val ready = notifications.single {
      it.event.type == NotificationEventType.ORDER_READY_FOR_HANDOFF
    }
    showLargeInbox({ NotificationPageState.Content(listOf(ready)) })
    val messages =
        listOf(
            R.string.notifications_history,
            R.string.notifications_ready_body,
        )
    for (resource in messages) {
      compose
          .onNodeWithText(compose.activity.getString(resource))
          .performScrollTo()
          .assertIsDisplayed()
    }
    // The whole row opens the order, so it is named by its click label rather than a text.
    val viewOrder = compose.activity.getString(R.string.notifications_view_order)
    compose
        .onNodeWithTag(NotificationTestTags.ORDER + ready.event.id)
        .performScrollTo()
        .assertIsDisplayed()
        .assert(
            SemanticsMatcher("click label is $viewOrder") {
              it.config[SemanticsActions.OnClick].label == viewOrder
            }
        )
        .assertIsEnabled()
    val controls =
        listOf(
            NotificationTestTags.READ + ready.event.id to R.string.notifications_mark_read,
            NotificationTestTags.REFRESH to R.string.notifications_refresh,
        )
    for ((tag, label) in controls) {
      compose
          .onNodeWithTag(tag)
          .performScrollTo()
          .assertIsDisplayed()
          .assertTextEquals(compose.activity.getString(label))
          .assertHasClickAction()
          .assertIsEnabled()
    }
  }

  @Test
  fun scrolledFrenchSaveRecoveryUsesRetrySavingAtLargeFont() {
    recoveryAtLargeFont(OrderError.NotFound, R.string.notifications_retry_save)
  }

  @Test
  fun scrolledFrenchRefreshRecoveryUsesRefreshAtLargeFont() {
    recoveryAtLargeFont(null, R.string.notifications_refresh)
  }

  private fun recoveryAtLargeFont(saveError: OrderError?, label: Int) {
    var state by mutableStateOf(NotificationPageState.Content(notifications))
    var retries = 0
    showLargeInbox({ state }, { retries++ })
    compose
        .onNodeWithTag(NotificationTestTags.LIST)
        .performScrollToKey(notifications.last().event.id)
    compose.runOnIdle {
      state = state.copy(saveError = saveError, refreshError = OrderError.Unknown)
    }
    val message =
        if (saveError != null) R.string.notifications_save_error
        else R.string.notifications_refresh_error
    compose.onNodeWithText(compose.activity.getString(message)).assertIsDisplayed()
    compose
        .onNodeWithTag(NotificationTestTags.SAVE_RETRY)
        .performScrollTo()
        .assertTextEquals(compose.activity.getString(label))
        .assertIsDisplayed()
        .assertHasClickAction()
        .assertIsEnabled()
        .performClick()
    org.junit.Assert.assertEquals(1, retries)
  }

  private fun showLargeInbox(
      state: () -> NotificationPageState<List<OrderNotification>>,
      onRetry: () -> Unit = {},
  ) {
    compose.setContent { Inbox(state(), onRetry = onRetry, fontScale = 2f) }
  }

  @Test
  fun cancellationShowsNeutralFrenchWording() {
    showEvent(
        NotificationEventType.ORDER_CANCELLED,
        R.string.notifications_cancelled,
        R.string.notifications_cancelled_body,
    )
    org.junit.Assert.assertEquals(
        "Cette commande a été annulée.",
        compose.activity.getString(R.string.notifications_cancelled_body),
    )
  }

  @Test
  fun problemNotificationShowsItsExplanationInFrench() {
    showEvent(
        NotificationEventType.ORDER_PROBLEM,
        R.string.problem_title,
        R.string.problem_notification,
    )
  }

  @Test
  fun replacementNotificationShowsItsExplanationInFrench() {
    showEvent(
        REPLACEMENT_PROPOSED,
        R.string.notifications_replacement,
        R.string.notifications_replacement_body,
    )
    assertEquals(
        "Remplacement proposé",
        compose.activity.getString(R.string.notifications_replacement),
    )
  }

  // A decision notifies whoever proposed the decided offer, which can be the Commando (#681).
  @Test
  fun acceptedOfferRowSuitsEitherParticipantInFrench() {
    showEvent(
        NotificationEventType.ORDER_ACCEPTED,
        R.string.notifications_accepted,
        R.string.notifications_accepted_body,
    )
    compose.onNodeWithText("Votre offre pour cette commande a été acceptée.").assertIsDisplayed()
  }

  @Test
  fun rejectedOfferRowSuitsEitherParticipantInFrench() {
    showEvent(
        NotificationEventType.ORDER_REJECTED,
        R.string.notifications_rejected,
        R.string.notifications_rejected_body,
    )
    compose
        .onNodeWithText("Votre offre a été refusée. Cette commande est fermée.")
        .assertIsDisplayed()
  }

  @Test
  fun payoutNotificationShowsItsExplanationInFrench() {
    showEvent(
        NotificationEventType.PAYOUT_SENT,
        R.string.earnings_notification_title,
        R.string.earnings_notification_body,
    )
  }

  private fun showEvent(type: NotificationEventType, title: Int, body: Int) {
    val notification = notifications.single { it.event.type == type }
    compose.setContent {
      CommandoTheme {
        NotificationInboxScreen(
            NotificationPageState.Content(listOf(notification)),
            {},
            {},
            {},
            {},
            {},
            {},
        )
      }
    }
    compose.onNodeWithText(compose.activity.getString(title)).assertIsDisplayed()
    compose.onNodeWithText(compose.activity.getString(body)).assertIsDisplayed()
  }

  @Test
  fun preferencesExposeBothSupportedCategoriesInFrench() {
    compose.setContent {
      CommandoTheme {
        Surface {
          NotificationPreferencesScreen(
              NotificationPageState.Content(NotificationPreferences()),
              {},
              {},
              {},
              {},
          )
        }
      }
    }
    compose.onNodeWithTag(NotificationTestTags.NEW_ORDERS).assertIsOn()
    compose
        .onNodeWithText(compose.activity.getString(R.string.notifications_decisions))
        .assertIsDisplayed()
    capture("preferences-fr")
  }

  private fun capture(name: String) {
    val file = File("build/reports/notifications/$name.png").apply { parentFile!!.mkdirs() }
    file.outputStream().use {
      compose
          .onRoot()
          .captureToImage()
          .asAndroidBitmap()
          .compress(Bitmap.CompressFormat.PNG, 100, it)
    }
  }
}
