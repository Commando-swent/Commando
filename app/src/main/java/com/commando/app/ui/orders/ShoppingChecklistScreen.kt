package com.commando.app.ui.orders

// AI assistance: OpenAI Codex (#768).
// AI assistance: Claude Code; offline copy and syncing changes (#621); unavailable items and
// proposed replacements (#655).
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.ShoppingChecklistProposal
import com.commando.app.ui.components.CachedDataLabel
import com.commando.app.ui.components.SkeletonCard
import com.commando.app.ui.components.StateCard
import com.commando.app.ui.theme.RatingAmber
import java.text.NumberFormat
import java.util.Locale

/** Test tags of the shopping checklist screen. */
object ShoppingChecklistTestTags {
  const val LOADING = "shopping_checklist_loading"
  const val EMPTY = "shopping_checklist_empty"
  const val REFRESH = "shopping_checklist_refresh"
  const val ERROR = "shopping_checklist_error"
  const val RETRY = "shopping_checklist_retry"
  const val PROGRESS = "shopping_checklist_progress"
  const val SAVE_ERROR = "shopping_checklist_save_error"
  const val ITEM_PREFIX = "shopping_checklist_item_"
  const val STORE_PREFIX = "shopping_checklist_store_"
  const val STORE_PROGRESS_PREFIX = "shopping_checklist_store_progress_"
  const val TOTAL = "shopping_checklist_total"
  const val OFFLINE = "shopping_checklist_offline"
  const val OVERRIDDEN = "shopping_checklist_overridden"
  const val UNAVAILABLE_PREFIX = "shopping_checklist_unavailable_"
  const val PROPOSAL_PREFIX = "shopping_checklist_proposal_"

  const val SKIP_PREFIX = "shopping_checklist_skip_"

  /** Status line of order [orderId]'s replacement under the row [itemKey]. */
  fun proposal(itemKey: String, orderId: String) = "$PROPOSAL_PREFIX${itemKey}_$orderId"

  /** Status line of order [orderId]'s confirmed skip under the row [itemKey]. */
  fun skip(itemKey: String, orderId: String) = "$SKIP_PREFIX${itemKey}_$orderId"
}

// Same spacing as the Incoming Orders list.
private val SCREEN_PADDING = 20.dp
private val SECTION_SPACING = 14.dp
private val HEADER_START_PADDING = 4.dp
private val HEADER_TOP_PADDING = 16.dp
private val ITEM_PADDING = 12.dp
private const val LOADING_PLACEHOLDER_COUNT = 3

// The action shares a row with the product and quantity, so stack it before hiding
// the artwork in the roomier summary.
private val MIN_INLINE_ACTION_WIDTH = 320.dp
private const val MAX_INLINE_ACTION_FONT_SCALE = 1.15f
private const val MAX_ARTWORK_FONT_SCALE = 1.3f

/** Shopping checklist of one trip, loaded and saved through [viewModel]. */
@Composable
fun ShoppingChecklistScreen(
    viewModel: ShoppingChecklistViewModel,
    modifier: Modifier = Modifier,
    onItemUnavailable: ((ShoppingChecklistItem) -> Unit)? = null,
) {
  val state by viewModel.uiState.collectAsState()
  ShoppingChecklistScreen(
      state,
      viewModel::refresh,
      viewModel::setPurchased,
      modifier,
      onItemUnavailable,
  )
}

/**
 * Stateless shopping checklist: purchase progress and one checkable row per product, plus the
 * loading, empty and error states. [onRefresh] reloads from the empty and error states;
 * [onPurchasedChange] receives the toggled item and its new purchased value; [onItemUnavailable],
 * when given, adds an "Unavailable?" action to each row.
 */
@Composable
fun ShoppingChecklistScreen(
    state: ShoppingChecklistUiState,
    onRefresh: () -> Unit,
    onPurchasedChange: (ShoppingChecklistItem, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onItemUnavailable: ((ShoppingChecklistItem) -> Unit)? = null,
) {
  val colors = MaterialTheme.colorScheme
  Column(
      modifier.fillMaxSize().background(colors.background).padding(horizontal = SCREEN_PADDING),
      verticalArrangement = Arrangement.spacedBy(SECTION_SPACING),
  ) {
    Text(
        stringResource(R.string.shopping_checklist_title),
        modifier = Modifier.padding(start = HEADER_START_PADDING, top = HEADER_TOP_PADDING),
        color = colors.onBackground,
        style = MaterialTheme.typography.headlineMedium,
    )
    when (state) {
      ShoppingChecklistUiState.Loading -> {
        val loading = stringResource(R.string.shopping_checklist_loading)
        Column(
            Modifier.testTag(ShoppingChecklistTestTags.LOADING).semantics {
              contentDescription = loading
            },
            verticalArrangement = Arrangement.spacedBy(SECTION_SPACING),
        ) {
          repeat(LOADING_PLACEHOLDER_COUNT) { SkeletonCard() }
        }
      }
      is ShoppingChecklistUiState.Content ->
          ChecklistContent(state, onRefresh, onPurchasedChange, onItemUnavailable)
      ShoppingChecklistUiState.Empty -> EmptyChecklist(onRefresh)
      ShoppingChecklistUiState.OfflineUnavailable ->
          Text(
              stringResource(R.string.offline_no_copy),
              Modifier.testTag(ShoppingChecklistTestTags.OFFLINE),
              color = colors.onSurfaceVariant,
          )
      is ShoppingChecklistUiState.Error ->
          StateCard(
              tag = ShoppingChecklistTestTags.ERROR,
              icon = R.drawable.ic_trip_alert_circle,
              message = stringResource(R.string.shopping_checklist_error),
              action = stringResource(R.string.shopping_checklist_retry),
              actionTag = ShoppingChecklistTestTags.RETRY,
              onAction = onRefresh,
          )
    }
  }
}

@Composable
private fun EmptyChecklist(onRefresh: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Column(
      Modifier.fillMaxSize()
          .testTag(ShoppingChecklistTestTags.EMPTY)
          .verticalScroll(rememberScrollState())
          .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
  ) {
    Image(painterResource(R.drawable.home_groceries), null, Modifier.size(174.dp))
    Text(
        stringResource(R.string.shopping_checklist_empty),
        style = MaterialTheme.typography.titleMedium,
        color = colors.onBackground,
        textAlign = TextAlign.Center,
    )
    Text(
        stringResource(R.string.shopping_checklist_empty_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    Button(
        onRefresh,
        Modifier.testTag(ShoppingChecklistTestTags.REFRESH)
            .widthIn(min = 180.dp)
            .heightIn(min = 52.dp),
    ) {
      Text(stringResource(R.string.shopping_checklist_refresh))
    }
  }
}

/** Keep offline and save warnings visible while the summary and products scroll together. */
@Composable
private fun ChecklistContent(
    state: ShoppingChecklistUiState.Content,
    onRefresh: () -> Unit,
    onPurchasedChange: (ShoppingChecklistItem, Boolean) -> Unit,
    onItemUnavailable: ((ShoppingChecklistItem) -> Unit)?,
) {
  val colors = MaterialTheme.colorScheme
  // A saved copy is never shown as current.
  state.confirmedAt?.let { CachedDataLabel(it) }
  if (state.overridden.isNotEmpty()) {
    Text(
        stringResource(R.string.shopping_checklist_overridden),
        modifier = Modifier.testTag(ShoppingChecklistTestTags.OVERRIDDEN),
        color = colors.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
  }
  if (state.items.isEmpty()) return EmptyChecklist(onRefresh)
  if (state.saveError != null) {
    Text(
        stringResource(R.string.shopping_checklist_save_error),
        modifier = Modifier.testTag(ShoppingChecklistTestTags.SAVE_ERROR),
        color = colors.error,
        style = MaterialTheme.typography.bodyMedium,
    )
  }
  LazyColumn(contentPadding = PaddingValues(bottom = SCREEN_PADDING)) {
    item { ShoppingSummary(state) }
    state.items
        .groupBy { it.storeId }
        .forEach { (storeId, storeItems) ->
          item(key = "store:$storeId") { StoreHeading(storeId, storeItems) }
          itemsIndexed(storeItems, key = { _, item -> item.key }) { index, item ->
            val top = if (index == 0) 22.dp else 0.dp
            val bottom = if (index == storeItems.lastIndex) 22.dp else 0.dp
            Column(
                Modifier.fillMaxWidth()
                    .background(
                        colors.surfaceContainer,
                        RoundedCornerShape(top, top, bottom, bottom),
                    )
            ) {
              if (index > 0)
                  HorizontalDivider(
                      Modifier.padding(horizontal = 16.dp),
                      color = colors.outlineVariant,
                  )
              ChecklistRow(
                  item,
                  syncing = item.key in state.syncing,
                  // Only products still in the basket can be marked unavailable.
                  onUnavailable =
                      onItemUnavailable?.takeIf { item.lines.isNotEmpty() }?.let { { it(item) } },
              ) { purchased ->
                onPurchasedChange(item, purchased)
              }
            }
          }
        }
  }
}

/** Only products with eligible lines contribute to either the trip or store counter. */
private class ProductProgress(items: List<ShoppingChecklistItem>) {
  val total = items.count { it.lines.isNotEmpty() }
  val bought = items.count { it.purchased }
}

@Composable
private fun ShoppingSummary(state: ShoppingChecklistUiState.Content) {
  val colors = MaterialTheme.colorScheme
  val progress = ProductProgress(state.items)
  Column(
      Modifier.fillMaxWidth()
          .background(colors.secondaryContainer, RoundedCornerShape(28.dp))
          .padding(18.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (progress.total > 0) {
          Text(
              stringResource(R.string.shopping_checklist_products),
              style = MaterialTheme.typography.labelSmall,
              color = colors.primary,
          )
          FlowRow(
              itemVerticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
                stringResource(R.string.shopping_checklist_count, progress.bought, progress.total),
                Modifier.testTag(ShoppingChecklistTestTags.PROGRESS),
                style = MaterialTheme.typography.headlineLarge,
                color = colors.onSurface,
            )
            Text(
                NumberFormat.getPercentInstance()
                    .format(progress.bought.toDouble() / progress.total),
                style = MaterialTheme.typography.labelLarge,
                color = colors.primary,
            )
          }
        }
        Text(
            stringResource(R.string.shopping_checklist_paid_total, money(state.totalAmountCents)),
            Modifier.testTag(ShoppingChecklistTestTags.TOTAL),
            color = colors.onSurface,
            style = MaterialTheme.typography.labelMedium,
        )
      }
      if (LocalDensity.current.fontScale <= MAX_ARTWORK_FONT_SCALE)
          Image(painterResource(R.drawable.home_groceries), null, Modifier.size(88.dp))
    }
    if (progress.total > 0)
        LinearProgressIndicator(
            progress = { progress.bought.toFloat() / progress.total },
            modifier = Modifier.fillMaxWidth().height(8.dp),
            trackColor = colors.outlineVariant,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
  }
}

@Composable
private fun StoreHeading(storeId: String, items: List<ShoppingChecklistItem>) {
  val colors = MaterialTheme.colorScheme
  val progress = ProductProgress(items)
  FlowRow(
      Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 16.dp, bottom = 8.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      itemVerticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
        storeId.replaceFirstChar { it.titlecase(Locale.ROOT) },
        Modifier.testTag(ShoppingChecklistTestTags.STORE_PREFIX + storeId).semantics { heading() },
        color = colors.onBackground,
        style = MaterialTheme.typography.titleMedium,
    )
    if (progress.total > 0)
        Text(
            pluralStringResource(
                R.plurals.shopping_checklist_progress,
                progress.bought,
                progress.bought,
                progress.total,
            ),
            Modifier.testTag(ShoppingChecklistTestTags.STORE_PROGRESS_PREFIX + storeId),
            color = colors.primary,
            style = MaterialTheme.typography.labelMedium,
        )
  }
}

/**
 * One product: a checkbox, its name, "Syncing" while a change waits, quantity and price, an
 * "Unavailable?" action when [onUnavailable] is given, then the status of each proposed
 * replacement. A row whose lines all have a proposal has nothing to buy, so it cannot be checked.
 */
@Composable
private fun ChecklistRow(
    item: ShoppingChecklistItem,
    syncing: Boolean,
    onUnavailable: (() -> Unit)?,
    onPurchasedChange: (Boolean) -> Unit,
) {
  val syncingText = stringResource(R.string.shopping_checklist_syncing)
  // The status is part of the row's description, so screen readers announce it with the item.
  // A row with only proposals has nothing to buy: its proposals say what to do.
  val productLabel = orderProductLabel(item.name, item.sizeText)
  val itemDescription =
      if (item.lines.isEmpty()) productLabel
      else
          pluralStringResource(
              R.plurals.shopping_checklist_item_description,
              item.purchasedQuantity.toInt(),
              productLabel,
              item.requiredQuantity,
              money(item.unitPriceCents),
              item.purchasedQuantity,
          )
  val description = itemDescription + if (syncing) ", $syncingText" else ""
  Column {
    ChecklistRowContent(item, description, syncing, onUnavailable, onPurchasedChange)
    item.proposals.forEach { ProposalStatus(item.key, it) }
    item.skipped.forEach {
      NotBoughtStatus(
          pluralStringResource(R.plurals.replacement_status_skipped, it.quantity, it.quantity),
          ShoppingChecklistTestTags.skip(item.key, it.orderId),
      )
    }
  }
}

@Composable
private fun ChecklistRowContent(
    item: ShoppingChecklistItem,
    description: String,
    syncing: Boolean,
    onUnavailable: (() -> Unit)?,
    onPurchasedChange: (Boolean) -> Unit,
) {
  val checkable = item.lines.isNotEmpty()
  val row =
      Modifier.fillMaxWidth().testTag(ShoppingChecklistTestTags.ITEM_PREFIX + item.key).semantics {
        contentDescription = description
      }
  val clickable =
      if (checkable)
          row.toggleable(
              value = item.purchased,
              role = Role.Checkbox,
              onValueChange = onPurchasedChange,
          )
      else row
  BoxWithConstraints(clickable.padding(horizontal = ITEM_PADDING, vertical = 14.dp)) {
    val stacked =
        maxWidth < MIN_INLINE_ACTION_WIDTH ||
            LocalDensity.current.fontScale > MAX_INLINE_ACTION_FONT_SCALE
    Column {
      Row(verticalAlignment = Alignment.CenterVertically) {
        if (checkable) Checkbox(checked = item.purchased, onCheckedChange = null)
        ProductDetails(item, syncing, Modifier.weight(1f))
        if (checkable) QuantityBadge(item)
        if (!stacked && onUnavailable != null) UnavailableAction(item, onUnavailable)
      }
      if (stacked && onUnavailable != null) UnavailableAction(item, onUnavailable)
    }
  }
}

@Composable
private fun ProductDetails(item: ShoppingChecklistItem, syncing: Boolean, modifier: Modifier) {
  val colors = MaterialTheme.colorScheme
  Column(modifier.padding(horizontal = 8.dp)) {
    Text(
        item.name,
        color = if (item.purchased) colors.onSurfaceVariant else colors.onSurface,
        style = MaterialTheme.typography.labelLarge,
        textDecoration = if (item.purchased) TextDecoration.LineThrough else null,
    )
    item.sizeText?.let {
      Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
    if (item.lines.isNotEmpty()) {
      Text(
          stringResource(R.string.shopping_checklist_price, money(item.unitPriceCents)),
          color = colors.onSurfaceVariant,
          style = MaterialTheme.typography.bodySmall,
      )
      if (item.purchasedQuantity > 0 && !item.purchased)
          Text(
              pluralStringResource(
                  R.plurals.shopping_checklist_progress,
                  item.purchasedQuantity.toInt(),
                  item.purchasedQuantity,
                  item.requiredQuantity,
              ),
              color = colors.primary,
              style = MaterialTheme.typography.labelMedium,
          )
    }
    if (syncing)
        Text(
            stringResource(R.string.shopping_checklist_syncing),
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
  }
}

@Composable
private fun QuantityBadge(item: ShoppingChecklistItem) {
  val colors = MaterialTheme.colorScheme
  Text(
      stringResource(R.string.shopping_checklist_quantity, item.requiredQuantity),
      Modifier.background(
              if (item.purchased) colors.secondaryContainer else colors.primary,
              RoundedCornerShape(10.dp),
          )
          .padding(horizontal = 10.dp, vertical = 5.dp),
      color = if (item.purchased) colors.onSecondaryContainer else colors.onPrimary,
      style = MaterialTheme.typography.labelLarge,
  )
}

@Composable
private fun UnavailableAction(item: ShoppingChecklistItem, onUnavailable: () -> Unit) {
  val unavailable =
      stringResource(
          R.string.replacement_unavailable_description,
          orderProductLabel(item.name, item.sizeText),
      )
  TextButton(
      onUnavailable,
      Modifier.testTag(ShoppingChecklistTestTags.UNAVAILABLE_PREFIX + item.key).semantics {
        contentDescription = unavailable
      },
  ) {
    Text(
        stringResource(R.string.replacement_unavailable_action),
        style = MaterialTheme.typography.labelSmall,
    )
  }
}

/** Status of one order's replacement under its row; the line is not bought. */
@Composable
private fun ProposalStatus(itemKey: String, line: ShoppingChecklistProposal) {
  NotBoughtStatus(
      pluralStringResource(
          when (line.status) {
            ReplacementStatus.DECLINED -> R.plurals.replacement_status_declined
            ReplacementStatus.EXPIRED -> R.plurals.replacement_status_expired
            // Accepted lines are rows of their own, never proposals.
            else -> R.plurals.replacement_status_pending
          },
          line.quantity,
          line.proposal.name,
          money(line.proposal.unitPriceCents),
          line.quantity,
      ),
      ShoppingChecklistTestTags.proposal(itemKey, line.orderId),
      pending = line.status == ReplacementStatus.PENDING,
  )
}

/** One line under a row that is not bought, e.g. a proposal or a confirmed skip. */
@Composable
private fun NotBoughtStatus(text: String, tag: String, pending: Boolean = false) {
  val colors = MaterialTheme.colorScheme
  Text(
      text,
      Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
          .fillMaxWidth()
          .background(
              if (pending) RatingAmber.copy(alpha = 0.14f) else colors.surfaceContainerHigh,
              RoundedCornerShape(14.dp),
          )
          .padding(12.dp)
          .testTag(tag),
      color = if (pending) colors.onSurface else colors.onSurfaceVariant,
      style = MaterialTheme.typography.bodySmall,
  )
}
