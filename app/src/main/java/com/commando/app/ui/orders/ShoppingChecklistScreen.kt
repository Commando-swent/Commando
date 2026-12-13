package com.commando.app.ui.orders

// AI assistance: Claude Code; offline copy and syncing changes (#621); unavailable items and
// proposed replacements (#655).
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.ShoppingChecklistProposal
import com.commando.app.ui.components.CachedDataLabel
import com.commando.app.ui.components.SkeletonCard
import com.commando.app.ui.components.StateCard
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
// Lines up a proposal under the row's name, past the checkbox.
private val PROPOSAL_START_PADDING = 56.dp
private const val LOADING_PLACEHOLDER_COUNT = 3
private const val ITEM_NAME_MAX_LINES = 2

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
private fun EmptyChecklist(onRefresh: () -> Unit) =
    StateCard(
        tag = ShoppingChecklistTestTags.EMPTY,
        icon = R.drawable.ic_trip_shopping_bag,
        message = stringResource(R.string.shopping_checklist_empty),
        action = stringResource(R.string.shopping_checklist_refresh),
        actionTag = ShoppingChecklistTestTags.REFRESH,
        onAction = onRefresh,
    )

/** Saved-copy and overridden notes, progress, total, the save error, then rows by store. */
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
  // A row with only proposals has nothing to buy, so it is not counted.
  val toBuy = state.items.filter { it.lines.isNotEmpty() }
  val purchased = toBuy.count { it.purchased }
  Text(
      // The plural follows the purchased count, e.g. "1 sur 2 acheté" in French.
      pluralStringResource(
          R.plurals.shopping_checklist_progress,
          purchased,
          purchased,
          toBuy.size,
      ),
      modifier = Modifier.testTag(ShoppingChecklistTestTags.PROGRESS),
      color = colors.onBackground,
      style = MaterialTheme.typography.titleMedium,
  )
  Text(
      stringResource(R.string.shopping_checklist_paid_total, money(state.totalAmountCents)),
      modifier = Modifier.testTag(ShoppingChecklistTestTags.TOTAL),
      color = colors.onBackground,
      style = MaterialTheme.typography.bodyMedium,
  )
  if (state.saveError != null) {
    Text(
        stringResource(R.string.shopping_checklist_save_error),
        modifier = Modifier.testTag(ShoppingChecklistTestTags.SAVE_ERROR),
        color = colors.error,
        style = MaterialTheme.typography.bodyMedium,
    )
  }
  LazyColumn(contentPadding = PaddingValues(bottom = SCREEN_PADDING)) {
    state.items
        .groupBy { it.storeId }
        .forEach { (storeId, storeItems) ->
          item(key = "store:$storeId") {
            Text(
                storeId.replaceFirstChar { it.titlecase(Locale.ROOT) },
                modifier =
                    Modifier.testTag(ShoppingChecklistTestTags.STORE_PREFIX + storeId).semantics {
                      heading()
                    },
                color = colors.primary,
                style = MaterialTheme.typography.titleMedium,
            )
          }
          items(storeItems, key = { it.key }) { item ->
            ChecklistRow(
                item,
                syncing = item.key in state.syncing,
                // A proposal exists for every line of a row without lines.
                onUnavailable =
                    onItemUnavailable?.takeIf { item.lines.isNotEmpty() }?.let { { it(item) } },
            ) { purchased ->
              onPurchasedChange(item, purchased)
            }
          }
        }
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
  val colors = MaterialTheme.colorScheme
  val syncingText = stringResource(R.string.shopping_checklist_syncing)
  val checkable = item.lines.isNotEmpty()
  val row =
      Modifier.fillMaxWidth().testTag(ShoppingChecklistTestTags.ITEM_PREFIX + item.key).semantics {
        contentDescription = description
      }
  Row(
      (if (checkable)
              row.toggleable(
                  value = item.purchased,
                  role = Role.Checkbox,
                  onValueChange = onPurchasedChange,
              )
          else row)
          .padding(ITEM_PADDING),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    // The row handles clicks, so the checkbox only shows the state.
    Checkbox(checked = item.purchased, onCheckedChange = null, enabled = checkable)
    // Name, then quantity and price, so the row action leaves room for the name.
    Column(Modifier.weight(1f).padding(horizontal = ITEM_PADDING)) {
      Text(
          item.name,
          color = colors.onSurface,
          style = MaterialTheme.typography.bodyLarge,
          maxLines = ITEM_NAME_MAX_LINES,
          overflow = TextOverflow.Ellipsis,
      )
      item.sizeText?.let { sizeText ->
        Text(
            sizeText,
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
      }
      if (checkable) {
        Text(
            stringResource(
                R.string.shopping_checklist_quantity_and_price,
                item.requiredQuantity,
                money(item.unitPriceCents),
            ),
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
      }
      if (syncing) {
        Text(
            syncingText,
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
      }
    }
    onUnavailable?.let {
      val unavailable =
          stringResource(
              R.string.replacement_unavailable_description,
              orderProductLabel(item.name, item.sizeText),
          )
      TextButton(
          it,
          Modifier.testTag(ShoppingChecklistTestTags.UNAVAILABLE_PREFIX + item.key).semantics {
            contentDescription = unavailable
          },
      ) {
        Text(stringResource(R.string.replacement_unavailable_action))
      }
    }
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
  )
}

/** One line under a row that is not bought, e.g. a proposal or a confirmed skip. */
@Composable
private fun NotBoughtStatus(text: String, tag: String) {
  Text(
      text,
      Modifier.padding(start = PROPOSAL_START_PADDING, end = ITEM_PADDING).testTag(tag),
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      style = MaterialTheme.typography.bodySmall,
  )
}
