package com.commando.app.ui.notifications

// AI assistance: OpenAI Codex. Layout: Notifications proposal, Figma #190/#202.
// AI assistance: Claude Code for the order cancellation event (#401) and the replacement
// proposal event (#656), and the grouped feed restyle.
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.commando.app.R
import com.commando.app.model.*
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Stable UI/navigation tags; IDs preserve the repository's opaque event identity. */
object NotificationTestTags {
  const val LIST = "notification_list"
  const val INBOX = "notification_inbox"
  const val PREFERENCES = "notification_preferences"
  const val LOADING = "notification_loading"
  const val REFRESH = "notification_refresh"
  const val RETRY = "notification_retry"
  const val SAVE_RETRY = "notification_save_retry"
  const val SETTINGS = "notification_settings"
  const val BACK = "notification_back"
  const val NEW_ORDERS = "notification_new_orders"
  const val DECISIONS = "notification_decisions"
  const val ROW = "notification_row_"
  const val READ = "notification_read_"
  const val ORDER = "notification_order_"
}

// Spacing and corner radius from the editable notification proposal.
private val PAGE_PADDING = 20.dp
private val SECTION_GAP = 12.dp
private val CARD_PADDING = 16.dp
private val CARD_RADIUS = 20.dp
private val LINE_GAP = 8.dp
private val MIN_TOUCH_HEIGHT = 48.dp
private val TITLE_SIZE = 26.sp
private val TITLE_LINE_HEIGHT = 35.sp
private val HEADER_BUTTON_SIZE = 48.dp
private val HEADER_ICON_SIZE = 24.dp
private val ICON_BADGE_SIZE = 36.dp
private val ICON_SIZE = 20.dp
private val UNREAD_DOT_SIZE = 8.dp
// Aligns dividers and "Mark as read" with the row text, after the icon badge.
private val TEXT_INSET = CARD_PADDING + ICON_BADGE_SIZE + SECTION_GAP
private val TEXT_BUTTON_PADDING = 12.dp
private const val ICON_BADGE_ALPHA = 0.16f
private const val DISABLED_ALPHA = 0.38f
private const val REFERENCE_SUFFIX_LENGTH = 8

/**
 * Scrollable inbox; callers own loading and confirmed read-state updates. The authenticated host
 * must leave this destination when the session ends.
 *
 * @param onMarkRead receives the full event ID; writes are disabled while the page is saving.
 * @param onOrder receives the full notification ID for immediate opening and asynchronous reading.
 * @param onRetrySave retries the last failed read-state update.
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
fun NotificationInboxScreen(
    state: NotificationPageState<List<OrderNotification>>,
    onBack: () -> Unit,
    onPreferences: () -> Unit,
    onRefresh: () -> Unit,
    onMarkRead: (String) -> Unit,
    onRetrySave: () -> Unit,
    onOrder: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
  val listState = rememberLazyListState()
  // Cap feedback at half the viewport; use the window until the list has been measured.
  val feedbackHeightPx by remember {
    derivedStateOf { listState.layoutInfo.viewportSize.height / 2 }
  }
  val windowHeightPx = LocalWindowInfo.current.containerSize.height
  val feedbackHeight =
      with(LocalDensity.current) { feedbackHeightPx.toDp() }.takeIf { feedbackHeightPx > 0 }
          ?: with(LocalDensity.current) { windowHeightPx.toDp() } / 2
  NotificationPage(
      R.string.notifications_title,
      onBack,
      modifier.testTag(NotificationTestTags.INBOX),
      action = {
        HeaderIconButton(
            onPreferences,
            R.drawable.profile_notification_preferences,
            R.string.notifications_preferences,
            NotificationTestTags.SETTINGS,
        )
      },
  ) {
    LazyColumn(
        Modifier.weight(1f).testTag(NotificationTestTags.LIST),
        contentPadding = PaddingValues(bottom = PAGE_PADDING),
        state = listState,
    ) {
      if (state is NotificationPageState.Content) {
        item {
          Column(
              Modifier.padding(bottom = SECTION_GAP),
              verticalArrangement = Arrangement.spacedBy(LINE_GAP),
          ) {
            InboxSummary(state.value.count { !it.isRead }, onRefresh)
            Text(
                stringResource(R.string.notifications_history),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            if (state.isRefreshing) {
              CircularProgressIndicator(Modifier.testTag(NotificationTestTags.LOADING))
              Text(stringResource(R.string.notifications_loading))
            }
            if (state.value.isEmpty() && state.refreshError == null)
                Text(stringResource(R.string.notifications_empty))
          }
        }
        if (state.isSaving || state.saveError != null || state.refreshError != null) {
          stickyHeader {
            Column(
                Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .heightIn(max = feedbackHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = SECTION_GAP)
            ) {
              SaveFeedback(
                  state.isSaving,
                  state.saveError != null,
                  onRetrySave,
                  state.refreshError != null,
                  savingLabel = R.string.notifications_read_pending,
              )
            }
          }
        }
        val zone = ZoneId.systemDefault()
        // shortcut: "today" is re-read only when the state changes, so rows stay under Today
        // past midnight until the next refresh; observe the date if screens stay open overnight.
        val (today, earlier) = state.value.partition { it.event.isOn(LocalDate.now(zone), zone) }
        val enabled = !state.isSaving
        notificationGroup(R.string.notifications_today, today, true, enabled, onMarkRead, onOrder)
        notificationGroup(
            R.string.notifications_earlier,
            earlier,
            false,
            enabled,
            onMarkRead,
            onOrder,
        )
      } else item { PageState(state, onRefresh) {} }
    }
  }
}

/**
 * Confirmed account preferences; a failed change keeps the saved values and offers a retry. The
 * authenticated host must leave this destination when the session ends.
 *
 * @param onChange receives the requested settings; the caller persists only changed toggles.
 * @param onRetrySave retries the failed preference update without an optimistic UI change.
 */
@Composable
fun NotificationPreferencesScreen(
    state: NotificationPageState<NotificationPreferences>,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onChange: (NotificationPreferences) -> Unit,
    onRetrySave: () -> Unit,
    modifier: Modifier = Modifier,
) {
  NotificationPage(
      R.string.notifications_preferences,
      onBack,
      modifier.testTag(NotificationTestTags.PREFERENCES),
      scrollable = true,
  ) {
    PageState(state, onRefresh) { content ->
      Text(
          stringResource(R.string.notifications_choose),
          style = MaterialTheme.typography.titleMedium,
      )
      Text(stringResource(R.string.notifications_settings_description))
      Card(shape = RoundedCornerShape(CARD_RADIUS), colors = notificationCardColors()) {
        Column(Modifier.padding(CARD_PADDING)) {
          PreferenceRow(
              R.string.notifications_new_orders,
              R.string.notifications_new_orders_help,
              content.value.newOrders,
              !content.isSaving,
              NotificationTestTags.NEW_ORDERS,
          ) {
            onChange(content.value.copy(newOrders = it))
          }
          HorizontalDivider()
          PreferenceRow(
              R.string.notifications_decisions,
              R.string.notifications_decisions_help,
              content.value.orderDecisions,
              !content.isSaving,
              NotificationTestTags.DECISIONS,
          ) {
            onChange(content.value.copy(orderDecisions = it))
          }
        }
      }
      SaveFeedback(
          content.isSaving,
          content.saveError != null,
          onRetrySave,
          content.refreshError != null,
      )
      Text(
          stringResource(R.string.notifications_preferences_scope),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          style = MaterialTheme.typography.bodyMedium,
      )
      Card(shape = RoundedCornerShape(CARD_RADIUS), colors = notificationCardColors()) {
        Text(stringResource(R.string.notifications_in_app), Modifier.padding(CARD_PADDING))
      }
    }
  }
}

@Composable
private fun NotificationPage(
    @StringRes title: Int,
    onBack: () -> Unit,
    modifier: Modifier,
    scrollable: Boolean = false,
    action: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
  Column(
      modifier
          .fillMaxSize()
          .background(MaterialTheme.colorScheme.background)
          .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
          .padding(PAGE_PADDING),
      verticalArrangement = Arrangement.spacedBy(SECTION_GAP),
  ) {
    // Same header as Order Details: round Back, large title, optional round action.
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SECTION_GAP),
    ) {
      HeaderIconButton(
          onBack,
          R.drawable.ic_trip_arrow_left,
          R.string.nav_back,
          NotificationTestTags.BACK,
      )
      Text(
          stringResource(title),
          Modifier.weight(1f).semantics { heading() },
          style =
              MaterialTheme.typography.titleMedium.copy(
                  fontSize = TITLE_SIZE,
                  lineHeight = TITLE_LINE_HEIGHT,
              ),
      )
      action()
    }
    content()
  }
}

@Composable
private fun HeaderIconButton(
    onClick: () -> Unit,
    @DrawableRes icon: Int,
    @StringRes label: Int,
    tag: String,
) {
  IconButton(
      onClick = onClick,
      modifier =
          Modifier.size(HEADER_BUTTON_SIZE)
              .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
              .testTag(tag),
  ) {
    Icon(
        painterResource(icon),
        stringResource(label),
        Modifier.size(HEADER_ICON_SIZE),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

@Composable
private fun InboxSummary(unread: Int, onRefresh: () -> Unit) {
  // Refresh wraps under the count instead of squeezing it at large font sizes.
  FlowRow(
      Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      itemVerticalAlignment = Alignment.CenterVertically,
  ) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LINE_GAP),
    ) {
      if (unread > 0) UnreadDot()
      Text(
          pluralStringResource(R.plurals.notifications_unread, unread, unread),
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          style = MaterialTheme.typography.titleSmall,
      )
    }
    PageActionButton(onRefresh, NotificationTestTags.REFRESH, R.string.notifications_refresh)
  }
}

@Composable
private fun UnreadDot(modifier: Modifier = Modifier) {
  Box(modifier.size(UNREAD_DOT_SIZE).background(MaterialTheme.colorScheme.primary, CircleShape))
}

@Composable
private fun <T> PageState(
    state: NotificationPageState<T>,
    onRefresh: () -> Unit,
    content: @Composable (NotificationPageState.Content<T>) -> Unit,
) {
  when (state) {
    NotificationPageState.Loading -> {
      CircularProgressIndicator(Modifier.testTag(NotificationTestTags.LOADING))
      Text(stringResource(R.string.notifications_loading))
    }
    is NotificationPageState.Error -> {
      Text(
          stringResource(R.string.notifications_load_error),
          color = MaterialTheme.colorScheme.error,
      )
      PageActionButton(onRefresh)
    }
    is NotificationPageState.Content -> content(state)
    // Hide private content immediately; the authenticated host owns the redirect.
    NotificationPageState.SessionEnded -> Unit
  }
}

/** Today's or earlier events in one rounded block; each row draws its own slice of the block. */
private fun LazyListScope.notificationGroup(
    @StringRes label: Int,
    rows: List<OrderNotification>,
    timeOnly: Boolean,
    enabled: Boolean,
    onMarkRead: (String) -> Unit,
    onOrder: (String) -> Unit,
) {
  if (rows.isEmpty()) return
  item(key = "group_$label") {
    Text(
        stringResource(label),
        Modifier.padding(start = CARD_PADDING, top = LINE_GAP, bottom = LINE_GAP).semantics {
          heading()
        },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelLarge,
    )
  }
  itemsIndexed(rows, key = { _, it -> it.event.id }) { index, notification ->
    NotificationRow(
        notification,
        first = index == 0,
        last = index == rows.lastIndex,
        timeOnly = timeOnly,
        enabled = enabled,
        onMarkRead = onMarkRead,
        onOrder = onOrder,
    )
  }
  item(key = "group_end_$label") { Spacer(Modifier.height(SECTION_GAP)) }
}

/** Whether this event happened on [day] in [zone]. */
internal fun OrderNotificationEvent.isOn(day: LocalDate, zone: ZoneId): Boolean =
    occurredAt.atZone(zone).toLocalDate() == day

@Composable
private fun NotificationRow(
    notification: OrderNotification,
    first: Boolean,
    last: Boolean,
    timeOnly: Boolean,
    enabled: Boolean,
    onMarkRead: (String) -> Unit,
    onOrder: (String) -> Unit,
) {
  val event = notification.event
  val style = NotificationStyle.of(event.type)
  val colors = MaterialTheme.colorScheme
  val locale = LocalConfiguration.current.locales[0]
  val zone = ZoneId.systemDefault()
  val date =
      remember(event.occurredAt, locale, zone, timeOnly) {
        val formatter =
            if (timeOnly) DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
            else DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        formatter.withLocale(locale).withZone(zone).format(event.occurredAt)
      }
  val top = if (first) CARD_RADIUS else 0.dp
  val bottom = if (last) CARD_RADIUS else 0.dp
  val readState =
      stringResource(
          if (notification.isRead) R.string.notifications_read else R.string.notifications_unread
      )
  Column(
      Modifier.fillMaxWidth()
          .clip(RoundedCornerShape(top, top, bottom, bottom))
          .background(colors.surfaceContainer)
          .testTag(NotificationTestTags.ROW + event.id)
  ) {
    if (!first)
        HorizontalDivider(Modifier.padding(start = TEXT_INSET), color = colors.outlineVariant)
    Row(
        Modifier.fillMaxWidth()
            .clickable(
                enabled = enabled || notification.isRead,
                onClickLabel = stringResource(R.string.notifications_view_order),
                role = Role.Button,
            ) {
              onOrder(event.id)
            }
            .semantics { stateDescription = readState }
            .testTag(NotificationTestTags.ORDER + event.id)
            .alpha(if (enabled || notification.isRead) 1f else DISABLED_ALPHA)
            // "Mark as read" below brings its own touch-target spacing.
            .padding(
                start = CARD_PADDING,
                top = CARD_PADDING,
                end = CARD_PADDING,
                bottom = if (notification.isRead) CARD_PADDING else 0.dp,
            ),
        horizontalArrangement = Arrangement.spacedBy(SECTION_GAP),
    ) {
      NotificationIcon(style, notification.isRead)
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LINE_GAP / 2)) {
        Text(
            stringResource(style.title),
            color = if (notification.isRead) colors.onSurfaceVariant else colors.onSurface,
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            stringResource(style.message),
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        // Date shares the reference line so a long date never squeezes the title.
        Text(
            date +
                " · " +
                stringResource(
                    R.string.notifications_order_reference,
                    if (event.orderId.length > REFERENCE_SUFFIX_LENGTH)
                        "…" + event.orderId.takeLast(REFERENCE_SUFFIX_LENGTH)
                    else event.orderId,
                ),
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
      }
      if (!notification.isRead) UnreadDot(Modifier.padding(top = LINE_GAP))
    }
    if (!notification.isRead)
        TextButton(
            { onMarkRead(event.id) },
            Modifier.padding(start = TEXT_INSET - TEXT_BUTTON_PADDING)
                .testTag(NotificationTestTags.READ + event.id),
            enabled = enabled,
        ) {
          Text(stringResource(R.string.notifications_mark_read))
        }
  }
}

/** Round type badge; read rows keep the glyph color on a neutral background. */
@Composable
private fun NotificationIcon(style: NotificationStyle, read: Boolean) {
  val colors = MaterialTheme.colorScheme
  val tint = if (style.negative) colors.error else colors.primary
  Box(
      Modifier.size(ICON_BADGE_SIZE)
          .background(
              if (read) colors.secondaryContainer else tint.copy(alpha = ICON_BADGE_ALPHA),
              CircleShape,
          ),
      contentAlignment = Alignment.Center,
  ) {
    Icon(painterResource(style.icon), null, Modifier.size(ICON_SIZE), tint = tint)
  }
}

/** Title, message and icon of one event type; [negative] marks a problem or an end. */
private data class NotificationStyle(
    @param:StringRes val title: Int,
    @param:StringRes val message: Int,
    @param:DrawableRes val icon: Int,
    val negative: Boolean = false,
) {
  companion object {
    fun of(type: NotificationEventType): NotificationStyle =
        when (type) {
          NotificationEventType.ORDER_PLACED ->
              NotificationStyle(
                  R.string.notifications_placed,
                  R.string.notifications_placed_body,
                  R.drawable.ic_catalogue_cart,
              )
          NotificationEventType.ORDER_ACCEPTED ->
              NotificationStyle(
                  R.string.notifications_accepted,
                  R.string.notifications_accepted_body,
                  R.drawable.order_check,
              )
          NotificationEventType.ORDER_REJECTED ->
              NotificationStyle(
                  R.string.notifications_rejected,
                  R.string.notifications_rejected_body,
                  R.drawable.ic_catalogue_close,
                  negative = true,
              )
          NotificationEventType.ORDER_READY_FOR_HANDOFF ->
              NotificationStyle(
                  R.string.notifications_ready,
                  R.string.notifications_ready_body,
                  R.drawable.ic_trip_shopping_bag,
              )
          NotificationEventType.ORDER_PROBLEM ->
              NotificationStyle(
                  R.string.problem_title,
                  R.string.problem_notification,
                  R.drawable.ic_trip_alert_circle,
                  negative = true,
              )
          NotificationEventType.ORDER_FINAL_AMOUNT ->
              NotificationStyle(
                  R.string.notification_final_amount,
                  R.string.notification_final_amount_body,
                  R.drawable.ic_notification_money,
              )
          NotificationEventType.ORDER_PARTIAL_REFUND ->
              NotificationStyle(
                  R.string.notification_partial_refund,
                  R.string.notification_partial_refund_body,
                  R.drawable.ic_notification_money,
              )
          NotificationEventType.PAYOUT_SENT ->
              NotificationStyle(
                  R.string.earnings_notification_title,
                  R.string.earnings_notification_body,
                  R.drawable.ic_notification_money,
              )
          NotificationEventType.COMMANDO_ARRIVED ->
              NotificationStyle(
                  R.string.delivery_arrived,
                  R.string.delivery_arrival_body,
                  R.drawable.ic_trip_map_pin,
              )
          NotificationEventType.ORDER_CANCELLED ->
              NotificationStyle(
                  R.string.notifications_cancelled,
                  R.string.notifications_cancelled_body,
                  R.drawable.ic_catalogue_close,
                  negative = true,
              )
          NotificationEventType.ORDER_EXPIRED ->
              NotificationStyle(
                  R.string.payment_order_expired,
                  R.string.payment_expired_requester,
                  R.drawable.ic_trip_clock,
                  negative = true,
              )
          NotificationEventType.REPLACEMENT_PROPOSED ->
              NotificationStyle(
                  R.string.notifications_replacement,
                  R.string.notifications_replacement_body,
                  R.drawable.ic_map_refresh,
              )
        }
  }
}

@Composable
private fun PreferenceRow(
    @StringRes title: Int,
    @StringRes help: Int,
    checked: Boolean,
    enabled: Boolean,
    tag: String,
    onChange: (Boolean) -> Unit,
) {
  Row(
      Modifier.fillMaxWidth()
          .heightIn(min = MIN_TOUCH_HEIGHT)
          .testTag(tag)
          .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
          .padding(vertical = SECTION_GAP),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(LINE_GAP),
  ) {
    Column(Modifier.weight(1f)) {
      Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
      Text(
          stringResource(help),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Switch(checked, onCheckedChange = null, enabled = enabled)
  }
}

@Composable
private fun SaveFeedback(
    saving: Boolean,
    failed: Boolean,
    onRetry: () -> Unit,
    refreshFailed: Boolean,
    @StringRes savingLabel: Int = R.string.notifications_saving,
) {
  val retryLabel = if (failed) R.string.notifications_retry_save else R.string.notifications_refresh
  if (saving || failed || refreshFailed) {
    Text(
        stringResource(
            when {
              saving -> savingLabel
              failed -> R.string.notifications_save_error
              else -> R.string.notifications_refresh_error
            }
        ),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color =
            if (failed || refreshFailed) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (failed && refreshFailed) {
      Text(
          stringResource(R.string.notifications_refresh_error),
          Modifier.semantics { liveRegion = LiveRegionMode.Polite },
          color = MaterialTheme.colorScheme.error,
      )
    }
    if (failed || refreshFailed)
        PageActionButton(
            onRetry,
            NotificationTestTags.SAVE_RETRY,
            retryLabel,
        )
  }
}

@Composable
private fun PageActionButton(
    onAction: () -> Unit,
    tag: String = NotificationTestTags.RETRY,
    @StringRes label: Int = R.string.notifications_retry,
) {
  TextButton(onAction, Modifier.testTag(tag)) { Text(stringResource(label)) }
}

@Composable
private fun notificationCardColors() =
    CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
