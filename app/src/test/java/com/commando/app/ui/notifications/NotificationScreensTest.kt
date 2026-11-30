package com.commando.app.ui.notifications

// AI assistance: OpenAI Codex; cancellation row test (#401): Claude Code.
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.data.repository.*
import com.commando.app.data.repository.OrderError
import com.commando.app.model.*
import com.commando.app.ui.navigation.*
import com.commando.app.ui.theme.SampleAppTheme
import java.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Screen actions, confirmed values and retry feedback with a short viewport. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w398dp-h844dp-mdpi")
class NotificationScreensTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val notice =
      OrderNotification(
          OrderNotificationEvent(
              "order / % 雪",
              "alice",
              NotificationEventType.ORDER_ACCEPTED,
              Instant.EPOCH,
          )
      )

  private fun node(tag: String) = compose.onNodeWithTag(tag)

  @Test
  fun rowsPassNotificationIdsAndDisableActionsWhileSaving() {
    val read =
        notice.copy(
            event =
                notice.event.copy(orderId = "read", type = NotificationEventType.ORDER_REJECTED),
            isRead = true,
        )
    val placed =
        notice.copy(
            event = notice.event.copy(orderId = "placed", type = NotificationEventType.ORDER_PLACED)
        )
    var opened = ""
    var marked = ""
    var state by mutableStateOf(NotificationPageState.Content(listOf(notice, read, placed)))
    compose.setContent {
      SampleAppTheme {
        NotificationInboxScreen(
            state,
            {},
            {},
            {},
            { marked = it },
            {},
            { opened = it },
        )
      }
    }
    node(NotificationTestTags.ORDER + notice.event.id).performScrollTo().performClick()
    node(NotificationTestTags.READ + notice.event.id).performClick()
    node(NotificationTestTags.LIST).performScrollToKey(read.event.id)
    compose.onNodeWithText("The commando rejected your order.").assertIsDisplayed()
    node(NotificationTestTags.READ + read.event.id).assertDoesNotExist()
    node(NotificationTestTags.LIST).performScrollToKey(placed.event.id)
    node(NotificationTestTags.ROW + placed.event.id).assertIsDisplayed()
    compose.runOnIdle { state = state.copy(isSaving = true) }
    node(NotificationTestTags.LIST).performScrollToKey(notice.event.id)
    node(NotificationTestTags.READ + notice.event.id).assertIsNotEnabled()
    node(NotificationTestTags.ORDER + notice.event.id).assertIsNotEnabled()
    compose.runOnIdle {
      assertEquals(notice.event.id, opened)
      assertEquals(notice.event.id, marked)
    }
  }

  @Test
  fun cancellationUsesNeutralWordingForEitherParticipant() {
    val cancelled =
        notice.copy(event = notice.event.copy(type = NotificationEventType.ORDER_CANCELLED))
    compose.setContent {
      SampleAppTheme {
        NotificationInboxScreen(
            NotificationPageState.Content(listOf(cancelled)),
            {},
            {},
            {},
            {},
            {},
            {},
        )
      }
    }
    compose
        .onNodeWithText(compose.activity.getString(R.string.notifications_cancelled))
        .assertIsDisplayed()
    compose
        .onNodeWithText(compose.activity.getString(R.string.notifications_cancelled_body))
        .assertIsDisplayed()
    assertEquals(
        "This order has been cancelled.",
        compose.activity.getString(R.string.notifications_cancelled_body),
    )
    assertTrue(NotificationPreferences(orderDecisions = true).allows(cancelled.event.type))
    assertFalse(NotificationPreferences(orderDecisions = false).allows(cancelled.event.type))
  }

  @Test
  fun handoffShowsReadyLabelAndOpensTheOrder() {
    val ready =
        notice.copy(event = notice.event.copy(type = NotificationEventType.ORDER_READY_FOR_HANDOFF))
    var opened = ""
    compose.setContent {
      SampleAppTheme {
        NotificationInboxScreen(
            NotificationPageState.Content(listOf(ready)),
            {},
            {},
            {},
            {},
            {},
            { opened = it },
        )
      }
    }
    compose
        .onNodeWithText(compose.activity.getString(R.string.notifications_ready))
        .assertIsDisplayed()
    compose
        .onNodeWithText(compose.activity.getString(R.string.notifications_ready_body))
        .assertIsDisplayed()
    node(NotificationTestTags.ORDER + ready.event.id).performClick()
    compose.runOnIdle { assertEquals(ready.event.id, opened) }
  }

  @Test
  fun loadingEmptyErrorRetryAndSessionEndNeverShowStaleRows() {
    var state by
        mutableStateOf<NotificationPageState<List<OrderNotification>>>(
            NotificationPageState.Loading
        )
    var retries = 0
    compose.setContent {
      SampleAppTheme {
        Box(Modifier.height(320.dp)) {
          NotificationInboxScreen(state, {}, {}, { retries++ }, {}, {}, {})
        }
      }
    }
    node(NotificationTestTags.LOADING).assertIsDisplayed()
    compose.onNodeWithText("0 unread updates").assertDoesNotExist()
    compose.runOnIdle { state = NotificationPageState.Content(emptyList()) }
    compose.onNodeWithText("0 unread updates").performScrollTo().assertIsDisplayed()
    node(NotificationTestTags.REFRESH).performScrollTo().assertTextEquals("Refresh").performClick()
    node(NotificationTestTags.RETRY).assertDoesNotExist()
    compose.runOnIdle { state = NotificationPageState.Error(OrderError.Unknown) }
    compose.onNodeWithText("0 unread updates").assertDoesNotExist()
    node(NotificationTestTags.RETRY).assertTextEquals("Retry").performClick()
    node(NotificationTestTags.REFRESH).assertDoesNotExist()
    compose.runOnIdle {
      state = NotificationPageState.Content(listOf(notice), saveError = OrderError.Unknown)
    }
    node(NotificationTestTags.SAVE_RETRY).performScrollTo().assertIsDisplayed()
    compose.runOnIdle {
      state = NotificationPageState.SessionEnded
      assertEquals(2, retries)
    }
    node(NotificationTestTags.ROW + notice.event.id).assertDoesNotExist()
    node(NotificationTestTags.REFRESH).assertDoesNotExist()
    node(NotificationTestTags.RETRY).assertDoesNotExist()
  }

  @Test
  fun populatedInboxKeepsConfirmedCountAndContentAfterRefreshFailure() {
    var state by mutableStateOf(NotificationPageState.Content(listOf(notice)))
    var refreshes = 0
    compose.setContent { Inbox(state, onRefresh = { refreshes++ }) }
    compose.onNodeWithText("1 unread update").assertIsDisplayed()
    node(NotificationTestTags.REFRESH).performClick()
    compose.runOnIdle {
      assertEquals(1, refreshes)
      state = state.copy(isRefreshing = true)
    }
    node(NotificationTestTags.LOADING).assertIsDisplayed()
    compose.runOnIdle {
      state = state.copy(isRefreshing = false, refreshError = OrderError.Unknown)
    }
    compose.onNodeWithText("1 unread update").assertIsDisplayed()
    node(NotificationTestTags.ROW + notice.event.id).performScrollTo().assertIsDisplayed()
    message(R.string.notifications_refresh_error).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun rejectedOrderHistoryDoesNotPresentItsPlacedEventAsPending() {
    val placed = notice.copy(event = notice.event.copy(type = NotificationEventType.ORDER_PLACED))
    val rejected =
        notice.copy(event = notice.event.copy(type = NotificationEventType.ORDER_REJECTED))
    compose.setContent { Inbox(NotificationPageState.Content(listOf(rejected, placed))) }
    message(R.string.notifications_history).assertIsDisplayed()
    node(NotificationTestTags.LIST).performScrollToKey(placed.event.id)
    message(R.string.notifications_placed_body).assertIsDisplayed()
    message(R.string.order_details_pending).assertDoesNotExist()
  }

  private fun message(resource: Int) = compose.onNodeWithText(compose.activity.getString(resource))

  @Composable
  private fun Inbox(
      state: NotificationPageState<List<OrderNotification>>,
      onRefresh: () -> Unit = {},
      onRetry: () -> Unit = {},
  ) {
    SampleAppTheme { NotificationInboxScreen(state, {}, {}, onRefresh, {}, onRetry, {}) }
  }

  @Test
  fun simultaneousSaveAndRefreshFailuresShowBothErrorsAndOfferRetry() {
    val state =
        NotificationPageState.Content(
            listOf(notice),
            saveError = OrderError.NotFound,
            refreshError = OrderError.Unknown,
        )
    var retries = 0
    compose.setContent { Inbox(state, onRetry = { retries++ }) }
    for (resource in
        listOf(R.string.notifications_save_error, R.string.notifications_refresh_error)) {
      message(resource).performScrollTo().assertIsDisplayed()
    }
    node(NotificationTestTags.SAVE_RETRY).performScrollTo().assertIsEnabled().performClick()
    node(NotificationTestTags.ROW + notice.event.id).performScrollTo().assertIsDisplayed()
    compose.runOnIdle { assertEquals(1, retries) }
  }

  @Test
  fun preferencesKeepConfirmedSwitchesAndOfferASaveRetryOnAShortScreen() {
    var state by
        mutableStateOf<NotificationPageState<NotificationPreferences>>(
            NotificationPageState.Content(NotificationPreferences())
        )
    var changed: NotificationPreferences? = null
    var retries = 0
    compose.setContent {
      SampleAppTheme {
        Box(Modifier.height(320.dp)) {
          NotificationPreferencesScreen(state, {}, {}, { changed = it }, { retries++ })
        }
      }
    }
    node(NotificationTestTags.NEW_ORDERS).performScrollTo().assertIsOn().performClick()
    compose.runOnIdle {
      assertEquals(NotificationPreferences(false, true), changed)
      state =
          NotificationPageState.Content(NotificationPreferences(), saveError = OrderError.Unknown)
    }
    node(NotificationTestTags.NEW_ORDERS).assertIsOn()
    node(NotificationTestTags.SAVE_RETRY).performScrollTo().performClick()
    compose.runOnIdle {
      assertEquals(1, retries)
      state = NotificationPageState.Content(NotificationPreferences(), isSaving = true)
    }
    node(NotificationTestTags.DECISIONS).performScrollTo().assertIsNotEnabled()
    compose.runOnIdle {
      state =
          NotificationPageState.Content(
              NotificationPreferences(),
              refreshError = OrderError.Unknown,
          )
    }
    node(NotificationTestTags.DECISIONS).assertIsEnabled()
    compose
        .onNodeWithText(
            compose.activity.getString(com.commando.app.R.string.notifications_refresh_error)
        )
        .performScrollTo()
        .assertIsDisplayed()
    node(NotificationTestTags.SAVE_RETRY).performScrollTo().performClick()
    compose.runOnIdle { assertEquals(2, retries) }
  }
}
