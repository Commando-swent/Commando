package com.commando.app.ui.notifications

// AI assistance: OpenAI Codex; cancellation row test (#401), replacement row test (#656) and
// grouped feed tests, offer decision wording (#681): Claude Code.
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.data.repository.*
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.model.*
import com.commando.app.ui.navigation.*
import com.commando.app.ui.theme.CommandoTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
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

  private fun unreadCount(count: Int) =
      compose.onNodeWithText(
          compose.activity.resources.getQuantityString(R.plurals.notifications_unread, count, count)
      )

  private val scrollEntries =
      NotificationEventType.entries.map { type ->
        notice.copy(event = notice.event.ofType(type).copy(orderId = type.name))
      }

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
      CommandoTheme {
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
    message(R.string.notifications_rejected_body).assertIsDisplayed()
    // The proposer of the decided offer receives it, so the text must suit the Commando too (#681).
    assertEquals(
        "Your offer was declined. This order is closed.",
        compose.activity.getString(R.string.notifications_rejected_body),
    )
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
    node(NotificationTestTags.ORDER + read.event.id)
        .performScrollTo()
        .assertIsEnabled()
        .performClick()
    compose.runOnIdle { assertEquals(read.event.id, opened) }
  }

  @Test
  fun cancellationUsesNeutralWordingForEitherParticipant() {
    val cancelled =
        notice.copy(event = notice.event.copy(type = NotificationEventType.ORDER_CANCELLED))
    compose.setContent {
      CommandoTheme {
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
      CommandoTheme {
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
  fun replacementProposalShowsItsLabelAndOpensTheOrderByItsItemId() {
    val proposed =
        notice.copy(event = notice.event.ofType(NotificationEventType.REPLACEMENT_PROPOSED))
    var opened = ""
    compose.setContent {
      CommandoTheme {
        NotificationInboxScreen(
            NotificationPageState.Content(listOf(notice, proposed)),
            {},
            {},
            {},
            {},
            {},
            { opened = it },
        )
      }
    }
    message(R.string.notifications_replacement).assertIsDisplayed()
    message(R.string.notifications_replacement_body).assertIsDisplayed()
    node(NotificationTestTags.ORDER + proposed.event.id).performClick()
    compose.runOnIdle { assertEquals(proposed.event.id, opened) }
    assertNotEquals(notice.event.id, proposed.event.id)
  }

  @Test
  fun loadingEmptyErrorRetryAndSessionEndNeverShowStaleRows() {
    var state by
        mutableStateOf<NotificationPageState<List<OrderNotification>>>(
            NotificationPageState.Loading
        )
    var retries = 0
    var saveRetries = 0
    compose.setContent {
      CommandoTheme {
        Box(Modifier.height(320.dp)) {
          NotificationInboxScreen(state, {}, {}, { retries++ }, {}, { saveRetries++ }, {})
        }
      }
    }
    node(NotificationTestTags.LOADING).assertIsDisplayed()
    unreadCount(0).assertDoesNotExist()
    compose.runOnIdle { state = NotificationPageState.Content(emptyList()) }
    unreadCount(0).performScrollTo().assertIsDisplayed()
    node(NotificationTestTags.REFRESH)
        .performScrollTo()
        .assertTextEquals(compose.activity.getString(R.string.notifications_refresh))
        .performClick()
    node(NotificationTestTags.RETRY).assertDoesNotExist()
    compose.runOnIdle { state = NotificationPageState.Error(OrderError.Unknown) }
    unreadCount(0).assertDoesNotExist()
    node(NotificationTestTags.RETRY)
        .assertTextEquals(compose.activity.getString(R.string.notifications_retry))
        .performClick()
    node(NotificationTestTags.REFRESH).assertDoesNotExist()
    compose.runOnIdle {
      state = NotificationPageState.Content(listOf(notice), saveError = OrderError.Unknown)
    }
    node(NotificationTestTags.LIST).performScrollToKey(notice.event.id)
    node(NotificationTestTags.SAVE_RETRY)
        .performScrollTo()
        .assertTextEquals(compose.activity.getString(R.string.notifications_retry_save))
        .assertIsDisplayed()
        .assertIsEnabled()
        .performClick()
    compose.runOnIdle {
      assertEquals(1, saveRetries)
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
    var recoveries = 0
    compose.setContent { Inbox(state, onRefresh = { refreshes++ }, onRetry = { recoveries++ }) }
    unreadCount(1).assertIsDisplayed()
    compose.onAllNodes(hasScrollAction()).assertCountEquals(1)
    node(NotificationTestTags.REFRESH).performClick()
    compose.runOnIdle {
      assertEquals(1, refreshes)
      state = state.copy(isRefreshing = true)
    }
    node(NotificationTestTags.LOADING).assertIsDisplayed()
    compose.runOnIdle {
      state = state.copy(isRefreshing = false, refreshError = OrderError.Unknown)
    }
    unreadCount(1).assertIsDisplayed()
    node(NotificationTestTags.ROW + notice.event.id).performScrollTo().assertIsDisplayed()
    message(R.string.notifications_refresh_error).performScrollTo().assertIsDisplayed()
    node(NotificationTestTags.SAVE_RETRY)
        .performScrollTo()
        .assertTextEquals(compose.activity.getString(R.string.notifications_refresh))
        .performClick()
    compose.runOnIdle {
      assertEquals(1, recoveries)
      assertEquals(1, refreshes)
    }
  }

  @Test
  fun initialSavingFeedbackIsVisibleOnTheFirstRenderedFrame() {
    compose.mainClock.autoAdvance = false
    try {
      compose.setContent { Inbox(NotificationPageState.Content(listOf(notice), isSaving = true)) }
      compose.mainClock.advanceTimeByFrame()
      message(R.string.notifications_read_pending).assertIsDisplayed()
    } finally {
      compose.mainClock.autoAdvance = true
    }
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

  // The proposer of the decided offer receives it, which can be the Commando (#681).
  @Test
  fun acceptedOfferRowSuitsEitherParticipant() {
    compose.setContent { Inbox(NotificationPageState.Content(listOf(notice))) }
    message(R.string.notifications_accepted).assertIsDisplayed()
    compose.onNodeWithText("Your offer for this order was accepted.").assertIsDisplayed()
  }

  private fun message(resource: Int) = compose.onNodeWithText(compose.activity.getString(resource))

  private fun readState(resource: Int) =
      SemanticsMatcher.expectValue(
          SemanticsProperties.StateDescription,
          compose.activity.getString(resource),
      )

  @Test
  fun todayAndEarlierGroupsExposeEachRowReadState() {
    val recent =
        notice.copy(event = notice.event.copy(orderId = "recent", occurredAt = Instant.now()))
    val old = notice.copy(event = notice.event.copy(orderId = "old"), isRead = true)
    compose.setContent { Inbox(NotificationPageState.Content(listOf(old, recent))) }
    message(R.string.notifications_today).assertIsDisplayed()
    node(NotificationTestTags.ORDER + recent.event.id)
        .assert(readState(R.string.notifications_unread))
    node(NotificationTestTags.READ + recent.event.id).assertIsDisplayed()
    message(R.string.notifications_earlier).performScrollTo().assertIsDisplayed()
    node(NotificationTestTags.ORDER + old.event.id)
        .performScrollTo()
        .assert(readState(R.string.notifications_read))
    node(NotificationTestTags.READ + old.event.id).assertDoesNotExist()
  }

  @Test
  fun eventsAreGroupedByTheirLocalDay() {
    val zurich = ZoneId.of("Europe/Zurich")
    // 23:30 UTC is already the next day in Zurich.
    val lateEvening = notice.event.copy(occurredAt = Instant.parse("2026-12-16T23:30:00Z"))
    assertTrue(lateEvening.isOn(LocalDate.of(2026, 12, 17), zurich))
    assertFalse(lateEvening.isOn(LocalDate.of(2026, 12, 16), zurich))
    assertTrue(lateEvening.isOn(LocalDate.of(2026, 12, 16), ZoneOffset.UTC))
  }

  @Test
  fun scrolledSimultaneousErrorsKeepSaveRetryReachableAtLargeFont() {
    var state by mutableStateOf(NotificationPageState.Content(scrollEntries))
    var retries = 0
    compose.setContent { Inbox(state, onRetry = { retries++ }, fontScale = 2f) }
    node(NotificationTestTags.LIST).performScrollToKey(scrollEntries.last().event.id)
    compose.runOnIdle {
      state = state.copy(saveError = OrderError.NotFound, refreshError = OrderError.Unknown)
    }
    message(R.string.notifications_save_error).assertIsDisplayed()
    message(R.string.notifications_refresh_error).performScrollTo().assertIsDisplayed()
    node(NotificationTestTags.SAVE_RETRY)
        .performScrollTo()
        .assertTextEquals(compose.activity.getString(R.string.notifications_retry_save))
        .assertIsEnabled()
        .performClick()
    node(NotificationTestTags.ROW + scrollEntries.last().event.id).assertIsDisplayed()
    compose.runOnIdle { assertEquals(1, retries) }
  }

  @Test
  fun scrolledSavingFeedbackRemainsReachableAtLargeFont() {
    var state by mutableStateOf(NotificationPageState.Content(scrollEntries))
    compose.setContent { Inbox(state, fontScale = 2f) }
    node(NotificationTestTags.LIST).performScrollToKey(scrollEntries.last().event.id)
    compose.runOnIdle { state = state.copy(isSaving = true) }
    message(R.string.notifications_read_pending).assertIsDisplayed()
    node(NotificationTestTags.READ + scrollEntries.last().event.id)
        .performScrollTo()
        .assertIsNotEnabled()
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
      CommandoTheme {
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

/** Shared renderer for notification screen tests, including French and enlarged-font scenarios. */
@Composable
internal fun Inbox(
    state: NotificationPageState<List<OrderNotification>>,
    onRefresh: () -> Unit = {},
    onRetry: () -> Unit = {},
    fontScale: Float = LocalDensity.current.fontScale,
) {
  val density = LocalDensity.current
  CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
    CommandoTheme { NotificationInboxScreen(state, {}, {}, onRefresh, {}, onRetry, {}) }
  }
}

/** Item key of the replacement fixtures: a lowercase hex SHA-256, as stored. */
internal val REPLACEMENT_ITEM_KEY = "0".repeat(64)

/** This event as [type], with the item key that only a REPLACEMENT_PROPOSED event carries. */
internal fun OrderNotificationEvent.ofType(type: NotificationEventType) =
    copy(
        type = type,
        itemKey =
            REPLACEMENT_ITEM_KEY.takeIf { type == NotificationEventType.REPLACEMENT_PROPOSED },
    )
