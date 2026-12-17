package com.commando.app.ui.orders

// AI assistance: OpenAI Codex extracted focused review sections without changing the order flow.
// AI assistance: Claude Code for the item and confirmation slots (#490).
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.commando.app.R
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.model.MAX_ORDER_PRODUCTS
import com.commando.app.model.OrderItem
import com.commando.app.model.Product
import com.commando.app.model.Trip
import com.commando.app.ui.catalogue.ProductImage
import com.commando.app.ui.catalogue.chainName
import com.commando.app.ui.common.runUiOperation
import com.commando.app.ui.trips.localizedPlaceName
import com.commando.app.ui.trips.tripStoreNames

/** Gap between an item and its details (#490), below the 8dp gap between items. */
private val ITEM_DETAILS_SPACING = 4.dp

object ReviewOrderTags {
  const val COMMISSION = "order_commission"
  const val SUBMIT = "order_submit"
  const val ERROR = "order_error"
  const val TOTAL = "order_total"
  const val BROWSE = "order_browse_trips"
  const val HELP = "order_help"
}

/**
 * Connects the shared review ViewModel to its trip and navigation callbacks. [itemDetails] is shown
 * under each item, with whether the form is editable; [confirmationDetails] in the "order sent"
 * panel.
 */
@Composable
fun ReviewOrderRoute(
    viewModel: ReviewOrderViewModel,
    trip: Trip,
    onBack: () -> Unit,
    onAddProducts: () -> Unit,
    onViewOrders: (String) -> Unit,
    tripSubtitle: String? = null,
    isDemo: Boolean = false,
    onBrowseTrips: () -> Unit = onBack,
    itemDetails: @Composable (item: OrderItem, enabled: Boolean) -> Unit = { _, _ -> },
    confirmationDetails: @Composable () -> Unit = {},
    previewProduct: (String) -> Product? = { null },
    loadProducts: suspend (List<String>) -> List<Product> = { emptyList() },
) {
  val observed by viewModel.uiState.collectAsState()
  val state = observed.copy(tripMatches = observed.tripMatches && trip.id == observed.draft.tripId)
  val c = MaterialTheme.colorScheme
  BackHandler { if (!state.saving) onBack() }
  Column(
      Modifier.fillMaxSize()
          .background(c.background)
          .statusBarsPadding()
          .navigationBarsPadding()
          .imePadding()
  ) {
    ReviewHeader(state, onBack)
    val scroll = rememberScrollState()
    val errorMessage = visibleReviewError(state)
    var lastError by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(errorMessage) {
      if (errorMessage != null && errorMessage != lastError) scroll.scrollTo(0)
      lastError = errorMessage
    }
    Column(
        Modifier.weight(1f)
            .verticalScroll(scroll)
            .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      if (errorMessage != null) ReviewError(errorMessage)
      if (trip.id == state.draft.tripId) ReviewTrip(trip, tripSubtitle)
      ReviewItems(
          state,
          viewModel::changeQuantity,
          viewModel::updateCommission,
          onAddProducts,
          itemDetails,
          confirmationDetails,
          previewProduct,
          loadProducts,
      )
      if (state.draft.items.isNotEmpty()) ReviewTotals(state)
    }
    ReviewFooter(state, isDemo, onAddProducts, onViewOrders, viewModel::submit, onBrowseTrips)
  }
}

/** Keeps the title and Back action consistent with saving and successful submission. */
@Composable
private fun ReviewHeader(state: ReviewOrderState, onBack: () -> Unit) {
  val c = MaterialTheme.colorScheme
  Row(
      Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 24.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    IconButton(
        onBack,
        enabled = !state.saving,
        modifier = Modifier.size(40.dp).background(c.surfaceContainer, CircleShape),
    ) {
      OrderIcon(R.drawable.order_back, 24, stringResource(R.string.nav_back))
    }
    Label(if (state.order != null) R.string.order_confirmation else R.string.order_review, 20, true)
  }
}

/** Selects the error message resource, prioritizing the product limit over repository errors. */
@StringRes
private fun visibleReviewError(state: ReviewOrderState): Int? =
    when {
      state.order != null || state.uncertain -> null
      !state.tripMatches -> R.string.order_invalid_error
      state.hasTooManyProducts -> R.string.order_product_limit
      state.error != null -> reviewErrorMessage(state)
      else -> null
    }

@Composable
private fun ReviewError(@StringRes message: Int) {
  Text(
      if (message == R.string.order_product_limit) stringResource(message, MAX_ORDER_PRODUCTS)
      else stringResource(message),
      Modifier.testTag(ReviewOrderTags.ERROR).semantics { liveRegion = LiveRegionMode.Polite },
      color = MaterialTheme.colorScheme.error,
  )
}

/** Maps review failures to the existing localized creation and editing messages. */
@StringRes
private fun reviewErrorMessage(state: ReviewOrderState): Int {
  val failure = state.error
  return when (failure) {
    OrderError.OwnTrip -> R.string.order_own_trip_error
    OrderError.NotAuthenticated -> R.string.order_session_error
    is OrderError.AlreadyDecided -> R.string.order_edit_conflict
    OrderError.TripUnavailable -> R.string.order_trip_unavailable
    OrderError.PermissionDenied ->
        if (state.editing) R.string.order_edit_unavailable else R.string.order_access_denied
    OrderError.InvalidData ->
        if (state.editing) R.string.order_edit_unavailable else R.string.order_failure_help
    else -> R.string.order_failure_help
  }
}

/** Shows the selected trip using its existing subtitle and handoff presentation. */
@Composable
private fun ReviewTrip(trip: Trip, subtitle: String?) {
  val c = MaterialTheme.colorScheme
  Panel(c.primaryContainer) {
    Label(tripStoreNames(trip), 16, true, c.onPrimaryContainer)
    Label(subtitle ?: trip.scheduledAt.toString(), 12, color = c.onPrimaryContainer)
    Label(
        stringResource(R.string.order_handoff, localizedPlaceName(trip.handoffLocation)),
        12,
        color = c.onPrimaryContainer,
    )
  }
}

/** Shows confirmation, an empty basket, or the editable items and commission. */
@Composable
private fun ReviewItems(
    state: ReviewOrderState,
    onQuantity: (String, Int) -> Unit,
    onCommission: (String) -> Unit,
    onAddProducts: () -> Unit,
    itemDetails: @Composable (item: OrderItem, enabled: Boolean) -> Unit,
    confirmationDetails: @Composable () -> Unit,
    previewProduct: (String) -> Product?,
    loadProducts: suspend (List<String>) -> List<Product>,
) {
  val success = state.order != null
  val c = MaterialTheme.colorScheme
  if (state.draft.items.isEmpty() || success) {
    Panel(c.primaryContainer) {
      OrderIcon(
          if (success) R.drawable.order_check else R.drawable.order_bag,
          if (success) 36 else 32,
      )
      Label(
          when {
            !success -> R.string.order_empty
            state.editing -> R.string.order_updated
            else -> R.string.order_sent
          },
          24,
          true,
      )
      if (success) confirmationDetails()
    }
  } else {
    Label(R.string.order_items, 11, color = c.onSurfaceVariant)
    // Each row names its chain once the basket spans several stores of a multi-store trip.
    val missing = state.draft.items.map { it.productId }.filter { previewProduct(it) == null }
    val restored by
        produceState(emptyMap<String, Product>(), state.draft.tripId, missing) {
          if (missing.isNotEmpty())
              value =
                  runUiOperation(onFailure = { emptyMap() }) {
                    loadProducts(missing).associateBy(Product::id)
                  }
        }
    val multiStore = state.draft.items.distinctBy { productStoreId(it.productId) }.size > 1
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      state.draft.items.forEach { item ->
        key(item.productId) {
          // Item and its details form one group, closer than two items are to each other.
          Column(verticalArrangement = Arrangement.spacedBy(ITEM_DETAILS_SPACING)) {
            val store = if (multiStore) chainName(productStoreId(item.productId)) else null
            ProductRow(
                item,
                previewProduct(item.productId) ?: restored[item.productId],
                store,
                state.editable,
                onQuantity,
            )
            itemDetails(item, state.editable)
          }
        }
      }
    }
    CommissionField(state, onCommission)
    if (state.editing)
        TextButton(onClick = onAddProducts, enabled = state.editable) {
          Text(stringResource(R.string.order_add))
        }
  }
}

/** Reuses the checked totals and warns when the full amount cannot be represented. */
@Composable
private fun ReviewTotals(state: ReviewOrderState) {
  val c = MaterialTheme.colorScheme
  Panel(c.surfaceContainerLow) {
    TotalRow(R.string.order_products_total, state.productsCents)
    TotalRow(R.string.order_fee, state.commissionCents)
    TotalRow(R.string.order_total, state.totalCents, true)
  }
  if (state.order == null && state.commissionCents != null && state.totalCents == null)
      Label(R.string.order_total_invalid, 11, color = c.error)
  Label(R.string.order_estimate, 11, color = c.onSurfaceVariant)
}

/** Resolves the primary action label, giving persisted conflict recovery priority. */
@StringRes
private fun reviewActionTitle(state: ReviewOrderState): Int {
  val failure = state.error
  return when (failure) {
    OrderError.OwnTrip,
    OrderError.TripUnavailable -> R.string.my_orders_browse_trips
    is OrderError.AlreadyDecided -> R.string.order_view_saved
    else ->
        when {
          state.order != null && state.editing -> R.string.order_view_saved
          state.order != null -> R.string.order_view
          state.draft.items.isEmpty() -> R.string.order_add
          state.saving -> R.string.order_saving
          failure == null ->
              if (state.editing) R.string.order_save_changes else R.string.order_submit
          else -> R.string.order_retry
        }
  }
}

/** Submits the draft or opens the persisted order, keeping the existing action enablement. */
@Composable
private fun ReviewFooter(
    state: ReviewOrderState,
    isDemo: Boolean,
    onAddProducts: () -> Unit,
    onViewOrders: (String) -> Unit,
    onSubmit: () -> Unit,
    onBrowseTrips: () -> Unit,
) {
  val c = MaterialTheme.colorScheme
  val order = state.order
  val error = state.error
  val browse = error == OrderError.OwnTrip || error == OrderError.TripUnavailable
  val empty = state.draft.items.isEmpty()
  val enabled =
      browse ||
          order != null ||
          error is OrderError.AlreadyDecided ||
          (state.editable && empty) ||
          (!state.offline && (state.canRetryIntent || (state.editable && state.canSubmit)))
  Column(
      Modifier.fillMaxWidth()
          .background(c.surfaceContainerLowest)
          .padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Button(
        onClick = {
          when {
            browse -> onBrowseTrips()
            error is OrderError.AlreadyDecided -> onViewOrders(error.persistedOrder.id)
            order != null -> onViewOrders(order.id)
            empty -> onAddProducts()
            else -> onSubmit()
          }
        },
        enabled = enabled,
        modifier =
            Modifier.fillMaxWidth()
                .height(56.dp)
                .testTag(if (browse) ReviewOrderTags.BROWSE else ReviewOrderTags.SUBMIT),
        shape = RoundedCornerShape(28.dp),
        colors =
            ButtonDefaults.buttonColors(
                disabledContainerColor =
                    if (state.saving) c.primaryContainer else c.surfaceContainerHigh,
                disabledContentColor =
                    if (state.saving) c.onPrimaryContainer else c.onSurfaceVariant,
            ),
    ) {
      if (state.saving) ReviewSavingIndicator()
      Text(stringResource(reviewActionTitle(state)), style = MaterialTheme.typography.labelLarge)
    }
    Text(
        stringResource(
            when {
              order != null || empty -> null
              state.uncertain -> R.string.order_uncertain_help
              state.offline -> R.string.order_offline_help
              else -> null
            } ?: if (isDemo) R.string.order_submit_help else R.string.order_persistent_help
        ),
        Modifier.testTag(ReviewOrderTags.HELP).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 15.4.sp),
        color = c.onSurfaceVariant,
    )
  }
}

/** Preserves the saving animation while keeping the primary action focused on submission. */
@Composable
private fun ReviewSavingIndicator() {
  val rotation by
      rememberInfiniteTransition(label = "saving")
          .animateFloat(
              0f,
              360f,
              infiniteRepeatable(tween(900, easing = LinearEasing)),
              label = "spinner",
          )
  Image(painterResource(R.drawable.order_spinner), null, Modifier.size(24.dp).rotate(rotation))
  Spacer(Modifier.width(10.dp))
}

@Composable
private fun ProductRow(
    item: OrderItem,
    product: Product?,
    store: String?,
    enabled: Boolean,
    onQuantity: (String, Int) -> Unit,
) {
  val c = MaterialTheme.colorScheme
  Row(
      Modifier.fillMaxWidth()
          .background(c.surfaceContainerLow, RoundedCornerShape(16.dp))
          .padding(14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    if (product?.imageUrl.isNullOrBlank()) OrderIcon(R.drawable.order_bag, 24)
    else ProductImage(product, Modifier.size(40.dp))
    Column(Modifier.weight(1f)) {
      Label(orderProductLabel(item.name, item.sizeText), 15, true)
      store?.let { Label(it, 12, color = c.onSurfaceVariant) }
      Label(stringResource(R.string.order_each, money(item.unitPriceCents)), 12, true, c.primary)
    }
    Row(
        Modifier.background(c.surfaceContainerHighest, CircleShape).padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      QuantityButton(item, -1, enabled, onQuantity)
      Label(item.quantity.toString(), 15, true)
      QuantityButton(item, 1, enabled && item.quantity < Int.MAX_VALUE, onQuantity)
    }
  }
}

@Composable
private fun QuantityButton(
    item: OrderItem,
    delta: Int,
    enabled: Boolean,
    onQuantity: (String, Int) -> Unit,
) {
  val c = MaterialTheme.colorScheme
  val action = if (delta < 0) "decrease" else "increase"
  val label =
      stringResource(
          if (delta < 0) R.string.order_decrease else R.string.order_increase,
          orderProductLabel(item.name, item.sizeText),
      )
  IconButton(
      { onQuantity(item.productId, delta) },
      enabled = enabled,
      modifier =
          Modifier.size(30.dp, 32.dp).testTag("${action}_${item.productId}").semantics {
            contentDescription = label
          },
  ) {
    Text(
        if (delta < 0) "−" else "+",
        color = if (delta < 0) c.onSurface else c.primary,
        fontSize = 20.sp,
    )
  }
}

@Composable
private fun CommissionField(state: ReviewOrderState, onChange: (String) -> Unit) {
  val c = MaterialTheme.colorScheme
  val invalid = state.commissionCents == null
  Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
    Label(R.string.order_commission, 13, true)
    OutlinedTextField(
        state.commission,
        onChange,
        enabled = state.editable,
        singleLine = true,
        isError = invalid,
        prefix = { Text("CHF") },
        shape = RoundedCornerShape(12.dp),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        textStyle = MaterialTheme.typography.labelMedium.copy(textAlign = TextAlign.End),
        colors =
            OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = c.surfaceContainer,
                unfocusedBorderColor = c.outlineVariant,
            ),
        modifier = Modifier.fillMaxWidth().testTag(ReviewOrderTags.COMMISSION),
    )
    if (invalid) Label(R.string.order_commission_invalid, 11, color = c.error)
  }
}

@Composable
private fun Panel(color: Color, content: @Composable ColumnScope.() -> Unit) {
  Column(
      Modifier.fillMaxWidth().background(color, RoundedCornerShape(16.dp)).padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
      content = content,
  )
}

@Composable
private fun TotalRow(label: Int, cents: Int?, total: Boolean = false) {
  Row(
      Modifier.fillMaxWidth()
          .then(if (total) Modifier.testTag(ReviewOrderTags.TOTAL) else Modifier)
          .semantics(mergeDescendants = true) {},
      horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Label(stringResource(label), if (total) 16 else 13, total)
    Label(
        money(cents),
        if (total) 16 else 13,
        true,
        if (total) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
    )
  }
}

@Composable
private fun Label(
    text: String,
    size: Int,
    bold: Boolean = false,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
  Text(
      text,
      style =
          MaterialTheme.typography.bodySmall.copy(
              fontSize = size.sp,
              lineHeight = (size * 1.4).sp,
              fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
          ),
      color = color,
  )
}

@Composable
private fun Label(
    id: Int,
    size: Int,
    bold: Boolean = false,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
  Label(stringResource(id), size, bold, color)
}

@Composable
private fun OrderIcon(id: Int, size: Int, description: String? = null) {
  Image(painterResource(id), description, Modifier.size(size.dp))
}
