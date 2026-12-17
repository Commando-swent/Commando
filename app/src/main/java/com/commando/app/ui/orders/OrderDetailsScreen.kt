package com.commando.app.ui.orders

// AI assistance: OpenAI Codex (#407 refund feedback).

// AI assistance: Claude Code (#147, Commando cancellation #402, per-state presentation); OpenAI
// Codex (cancellation dialog
// and KDoc).
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.commando.app.R
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.data.repository.payments.PaymentResult
import com.commando.app.data.repository.ratings.RatingError
import com.commando.app.model.COMMANDO_CANCELLATION_GRACE
import com.commando.app.model.Location
import com.commando.app.model.Order
import com.commando.app.model.OrderDecision
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.Payment
import com.commando.app.model.PaymentStatus
import com.commando.app.model.Product
import com.commando.app.model.Rating
import com.commando.app.model.RefundStatus
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.model.sharesHandoffDetails
import com.commando.app.model.totalCents
import com.commando.app.ui.catalogue.ProductImage
import com.commando.app.ui.chat.OrderChatEntry
import com.commando.app.ui.components.DetailsHandoffMap
import com.commando.app.ui.components.ExpandableRow
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.theme.RatingAmber
import com.commando.app.ui.trips.formatTripDeparture
import com.commando.app.ui.trips.localizedPlaceName
import java.time.Instant

/** Stable action selectors, independent of the presentation language. */
object OrderDetailsTestTags {
  const val ITEM_PHOTO_FALLBACK = "order_item_photo_fallback"
  const val ITEMS = "order_details_items"
  const val CHAT = "order_details_chat"
  const val TRACK = "order_details_track"
  const val ACCEPT = "order_details_accept"
  const val REJECT = "order_details_reject"
  const val CANCEL = "order_details_cancel"
  const val EDIT = "order_details_edit"
  const val CONFIRM_CANCEL = "order_details_confirm_cancel"
  const val KEEP_ORDER = "order_details_keep_order"
  const val MARK_READY_FOR_HANDOFF = "order_details_mark_ready_for_handoff"
  const val HANDOFF_PAYMENT_REFRESH = "order_details_handoff_payment_refresh"
  const val CONFIRM_RECEIPT = "order_details_confirm_receipt"
  const val SUBMITTED_RATING = "order_details_submitted_rating"
  const val RATING_SCORE = "order_details_rating_score"
  const val RATING_COMMENT = "order_details_rating_comment"
  const val PAYMENT_STATUS = "order_details_payment_status"
  const val PAY = "order_details_pay"
  const val COPY_ACTIONS = "order_details_copy_actions"
}

/**
 * Displays an authorized order and the status actions eligible in [state].
 *
 * The caller owns loading, authorization, persistence and navigation. All mutation actions are
 * disabled while saving; the displayed status always comes from the supplied persisted order.
 * Cancellation first opens a confirmation dialog, and dismissing it performs no mutation. Delivered
 * requester content may include read-only submitted feedback independently of the dialog.
 *
 * @param state Loading, error or confirmed content supplied by the shared ViewModel.
 * @param onBack Returns to the existing caller-owned destination.
 * @param onRetry Reloads content after a recoverable loading failure.
 * @param modifier Layout modifier applied to the screen root.
 * @param onDecision Requests an eligible owner's Accept/Reject decision.
 * @param onMarkReadyForHandoff Requests an eligible owner's handoff-readiness transition.
 * @param onEdit Opens the requester editing flow when the persisted order and trip are eligible.
 * @param onCancel Requests cancellation only after the requester (pending order) or the trip owner
 *   (accepted order) confirms the dialog.
 * @param notice Optional contextual feedback rendered below the safe header in the scroll area.
 * @param onConfirmReceipt Requests receipt confirmation for the eligible requester.
 * @param onChat Opens the selected conversation; the button floats while chat is available.
 * @param onTrack Opens the selected active order's commando map for its requester.
 * @param ratingState Transient receipt rating input and submission feedback.
 * @param onRatingScore Selects stars; [onRatingComment] edits the optional comment.
 * @param onRatingSubmit Submits or retries; [onRatingDismiss] closes idle feedback.
 * @param onPay Opens checkout for an eligible requester; null hides the entry point.
 * @param onRefundRefresh Reconciles persisted refund status without submitting a refund.
 * @param onPaymentRefresh Reconciles a provider payment from either participant’s screen.
 * @param onExpire Requests server-validated closure for nonpayment.
 * @param replacements The requester's replacement answers (#657); null hides them.
 */
@Composable
fun OrderDetailsScreen(
    state: OrderDetailsUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onDecision: (OrderDecision) -> Unit = {},
    onMarkReadyForHandoff: () -> Unit = {},
    onCancel: () -> Unit = {},
    onEdit: (() -> Unit)? = null,
    notice: String? = null,
    onConfirmReceipt: () -> Unit = {},
    onTrack: () -> Unit = {},
    onChat: (() -> Unit)? = null,
    ratingState: RatingDialogState = RatingDialogState(),
    onRatingScore: (Int) -> Unit = {},
    onRatingComment: (String) -> Unit = {},
    onRatingSubmit: () -> Unit = {},
    onRatingDismiss: () -> Unit = {},
    onPay: (() -> Unit)? = null,
    onRefundRefresh: () -> Unit = {},
    negotiation: (@Composable () -> Unit)? = null,
    delivery: (@Composable () -> Unit)? = null,
    problem: (@Composable () -> Unit)? = null,
    onPaymentRefresh: (() -> Unit)? = null,
    receipt: (@Composable () -> Unit)? = null,
    handoff: (@Composable () -> Unit)? = null,
    onExpire: () -> Unit = {},
    replacements: (@Composable () -> Unit)? = null,
    agreedNegotiation: Boolean = false,
    productPhotos: Map<String, Product> = emptyMap(),
    onLoadProductPhotos: () -> Unit = {},
) {
  val compact = state is OrderDetailsUiState.Content && state.showsLiveOffer(negotiation != null)
  val colors = MaterialTheme.colorScheme
  Column(modifier.fillMaxSize().background(colors.background).safeDrawingPadding()) {
    // Back stays outside the viewport, including while loading or displaying an error.
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.size(48.dp).background(colors.secondaryContainer, CircleShape),
        ) {
          Icon(
              painterResource(R.drawable.ic_trip_arrow_left),
              stringResource(R.string.nav_back),
              Modifier.size(24.dp),
              tint = colors.onSurfaceVariant,
          )
        }
        Text(
            stringResource(
                if (compact) R.string.negotiation_order else R.string.order_details_title
            ),
            Modifier.weight(1f)
                .then(if (compact) Modifier.testTag(OrderStageTestTags.TITLE) else Modifier)
                .semantics { heading() },
            color = colors.onSurface,
            style =
                if (compact) MaterialTheme.typography.titleMedium
                else
                    MaterialTheme.typography.titleMedium.copy(
                        fontSize = 21.sp,
                        lineHeight = 28.sp,
                    ),
        )
        if (compact) OrderStatusBadge(OrderStatus.PENDING, false)
        if (onChat != null && state is OrderDetailsUiState.Content && state.canOpenChat) {
          OrderChatEntry(state, onChat)
        }
      }
      // The compact offer header keeps the pending status alongside the title.
      when (state) {
        is OrderDetailsUiState.Content ->
            if (!compact) OrderStatusBadge(state.order.status, state.order.expiredUnpaid)
        OrderDetailsUiState.Loading -> OrderDetailsPlaceholder(Modifier.width(92.dp).height(30.dp))
        else -> Unit
      }
    }
    Column(
        Modifier.weight(1f)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = 16.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      notice?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodyMedium) }
      when (state) {
        is OrderDetailsUiState.Content ->
            OrderDetailsContent(
                state,
                onDecision,
                onMarkReadyForHandoff,
                onCancel,
                onEdit,
                onConfirmReceipt,
                onTrack,
                ratingState,
                onPay,
                onRefundRefresh,
                negotiation,
                delivery,
                problem,
                onPaymentRefresh,
                receipt,
                handoff,
                onExpire,
                replacements,
                agreedNegotiation,
                productPhotos,
                onLoadProductPhotos,
            )
        OrderDetailsUiState.OfflineUnavailable ->
            OrderDetailsMessage(true, onRetry, R.string.offline_no_copy)
        OrderDetailsUiState.Loading -> OrderDetailsSkeleton()
        OrderDetailsUiState.NotFound -> OrderDetailsMessage(false, onRetry)
        OrderDetailsUiState.SessionEnded ->
            OrderDetailsMessage(
                true,
                onRetry,
                R.string.order_details_session_ended,
                canRetry = false,
            )
        is OrderDetailsUiState.Error -> {
          val orderError = (state as? OrderDetailsUiState.Error.OrderFailure)?.error
          val message =
              when (orderError) {
                OrderError.NotAuthenticated -> R.string.order_details_authentication_required
                OrderError.PermissionDenied -> R.string.order_details_permission_denied
                else -> R.string.order_details_error
              }
          OrderDetailsMessage(
              true,
              onRetry,
              message,
              canRetry = orderError != OrderError.NotAuthenticated,
          )
        }
      }
    }
  }
  if (state is OrderDetailsUiState.Content && ratingState.visible)
      RatingDialog(ratingState, onRatingScore, onRatingComment, onRatingSubmit, onRatingDismiss)
}

/** Stage header and the stage's sections; split out to keep each composable readable. */
@Composable
private fun OrderDetailsContent(
    state: OrderDetailsUiState.Content,
    onDecision: (OrderDecision) -> Unit,
    onMarkReadyForHandoff: () -> Unit,
    onCancel: () -> Unit,
    onEdit: (() -> Unit)?,
    onConfirmReceipt: () -> Unit,
    onTrack: () -> Unit,
    ratingState: RatingDialogState,
    onPay: (() -> Unit)?,
    onRefundRefresh: () -> Unit,
    negotiation: (@Composable () -> Unit)?,
    delivery: (@Composable () -> Unit)?,
    problem: (@Composable () -> Unit)?,
    onPaymentRefresh: (() -> Unit)?,
    receipt: (@Composable () -> Unit)?,
    handoff: (@Composable () -> Unit)?,
    onExpire: () -> Unit,
    replacements: (@Composable () -> Unit)?,
    agreedNegotiation: Boolean,
    productPhotos: Map<String, Product>,
    onLoadProductPhotos: () -> Unit,
) {
  val stage = state.stage()
  state.cachedAt?.let { com.commando.app.ui.components.CachedDataLabel(it) }
  // A saved copy disables every server action (#621); say why before the stage header.
  if (!state.live) {
    Text(
        stringResource(R.string.order_details_copy_actions),
        Modifier.testTag(OrderDetailsTestTags.COPY_ACTIONS).semantics {
          liveRegion = LiveRegionMode.Polite
        },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
  }
  val termsInNegotiation = negotiation != null
  val compact = state.showsLiveOffer(termsInNegotiation)
  if (!compact) OrderStageHero(state, stage)
  // Keys keep drafts, dialogs and camera results when a stage change reorders sections.
  orderSections(stage).forEach { section ->
    key(section) {
      when (section) {
        OrderSection.TRACK -> if (!compact && state.canTrack) OrderTrackButton(onTrack)
        // Payment information precedes the negotiation entry whenever a deadline exists.
        OrderSection.TERMS ->
            OrderTermsSection(
                state,
                stage,
                compact,
                agreedNegotiation,
                negotiation,
                onPay,
                onPaymentRefresh,
                onExpire,
                onRefundRefresh,
            )
        OrderSection.ITEMS ->
            OrderDetailsCard(contentPadding = 12.dp, spacing = 8.dp) {
              val track = onTrack.takeIf { compact && state.canTrack }
              if (agreedNegotiation && negotiation != null) {
                if (track != null) TripTrackingHeader(track)
                negotiation()
              } else OrderTripSummary(state.trip, track)
              if (handoff != null && state.order.status.sharesHandoffDetails) {
                handoff()
              }
              HorizontalDivider()
              OrderItems(state.order, termsInNegotiation, productPhotos, onLoadProductPhotos)
            }
        OrderSection.MAP -> if (!termsInNegotiation) OrderHandoffMap(state)
        OrderSection.DELIVERY -> delivery?.invoke()
        OrderSection.REPLACEMENTS -> replacements?.invoke()
        OrderSection.PROBLEM -> problem?.invoke()
        OrderSection.RECEIPT -> receipt?.invoke()
        OrderSection.RATING -> OrderRatingFeedback(state, ratingState)
        // A requester edit advances the order revision and supersedes any open offer.
        OrderSection.EDIT -> if (state.canEdit && onEdit != null) OrderEditButton(state, onEdit)
        OrderSection.ACTIONS ->
            OrderStatusActions(
                state,
                onDecision,
                onMarkReadyForHandoff,
                onCancel,
                onConfirmReceipt,
                decisionsManaged = negotiation != null,
            )
      }
    }
  }
}

/** Keeps the deadline and payment controls ahead of the negotiation entry when both are present. */
@Composable
private fun OrderTermsSection(
    state: OrderDetailsUiState.Content,
    stage: OrderStage,
    compact: Boolean,
    agreedNegotiation: Boolean,
    negotiation: (@Composable () -> Unit)?,
    onPay: (() -> Unit)?,
    onPaymentRefresh: (() -> Unit)?,
    onExpire: () -> Unit,
    onRefundRefresh: () -> Unit,
) {
  val hasDeadline = state.order.paymentDueAt != null
  if (compact) {
    Column(Modifier.testTag(OrderStageTestTags.stage(stage.name))) { negotiation?.invoke() }
  } else if (!agreedNegotiation && !hasDeadline) {
    negotiation?.invoke()
  }
  OrderPaymentSection(
      state,
      onPay.takeIf { negotiation == null },
      onPaymentRefresh,
      onExpire,
      onRefundRefresh,
  )
  if (!agreedNegotiation && hasDeadline) negotiation?.invoke()
}

@Composable
private fun OrderTrackButton(onTrack: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  FilledTonalButton(
      onClick = onTrack,
      modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(OrderDetailsTestTags.TRACK),
      shape = RoundedCornerShape(26.dp),
      colors =
          ButtonDefaults.filledTonalButtonColors(
              containerColor = colors.primaryContainer,
              contentColor = colors.onPrimaryContainer,
          ),
  ) {
    Icon(painterResource(R.drawable.ic_campus_map), null, Modifier.size(19.dp))
    Spacer(Modifier.width(8.dp))
    Text(stringResource(R.string.order_tracking_title))
  }
}

@Composable
private fun OrderHandoffMap(state: OrderDetailsUiState.Content) {
  DetailsHandoffMap(
      state.trip.handoffLocation,
      stringResource(R.string.order_details_handoff),
      localizedPlaceName(state.trip.handoffLocation),
  )
}

@Composable
private fun OrderEditButton(state: OrderDetailsUiState.Content, onEdit: () -> Unit) {
  OutlinedButton(
      onClick = onEdit,
      enabled = !state.isSaving,
      modifier = Modifier.fillMaxWidth().testTag(OrderDetailsTestTags.EDIT),
  ) {
    Text(stringResource(R.string.order_edit))
  }
}

@Composable
private fun OrderRatingFeedback(
    state: OrderDetailsUiState.Content,
    ratingState: RatingDialogState,
) {
  if (state.canRate) state.submittedRating?.let { SubmittedOrderRating(it) }
  if (ratingState.submitted || ratingState.error == RatingError.AlreadyRated) {
    Text(
        stringResource(
            if (ratingState.submitted) R.string.rating_success else R.string.rating_already
        ),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
  }
}

@Composable
private fun OrderStatusActions(
    state: OrderDetailsUiState.Content,
    onDecision: (OrderDecision) -> Unit,
    onMarkReadyForHandoff: () -> Unit,
    onCancel: () -> Unit,
    onConfirmReceipt: () -> Unit,
    decisionsManaged: Boolean,
) {
  val canCancel = state.canCancel || state.canCancelAccepted
  var confirmCancellation by
      rememberSaveable(state.order.id, state.viewerId, canCancel) { mutableStateOf(false) }
  val message =
      when (val mutation = state.mutation) {
        OrderMutationState.Saved -> R.string.order_decision_saved
        is OrderMutationState.Failed ->
            when (mutation.error) {
              is OrderError.AlreadyDecided -> R.string.order_status_conflict
              OrderError.TripFull -> R.string.order_trip_full
              OrderError.ExpiryUnavailable -> R.string.payment_expiry_refresh
              OrderError.PaymentNotConfirmed -> R.string.order_handoff_payment_rejected
              OrderError.HandoffReplacementPending -> R.string.handoff_replacement_pending
              OrderError.HandoffRefundPending -> R.string.handoff_refund_pending
              OrderError.HandoffRefundFailed -> R.string.handoff_refund_failed
              else -> R.string.order_status_error
            }
        else -> null
      }
  if (message != null)
      Text(stringResource(message), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
  if (state.canDecide && !decisionsManaged) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      OutlinedButton(
          onClick = { onDecision(OrderDecision.REJECT) },
          enabled = !state.isSaving,
          modifier = Modifier.weight(1f).testTag(OrderDetailsTestTags.REJECT),
      ) {
        Text(stringResource(R.string.order_decision_reject))
      }
      Button(
          onClick = { onDecision(OrderDecision.ACCEPT) },
          enabled = !state.isSaving,
          modifier = Modifier.weight(1f).testTag(OrderDetailsTestTags.ACCEPT),
      ) {
        Text(stringResource(R.string.order_decision_accept))
      }
    }
  }
  if (canCancel) {
    OutlinedButton(
        onClick = { confirmCancellation = true },
        enabled = !state.isSaving,
        modifier = Modifier.fillMaxWidth().testTag(OrderDetailsTestTags.CANCEL),
        colors =
            ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
    ) {
      Text(stringResource(R.string.order_cancel_action))
    }
  }
  if (state.canMarkReadyForHandoff || state.awaitsHandoffPayment) {
    Button(
        onClick = onMarkReadyForHandoff,
        enabled = state.canMarkReadyForHandoff && !state.isSaving,
        modifier = Modifier.fillMaxWidth().testTag(OrderDetailsTestTags.MARK_READY_FOR_HANDOFF),
    ) {
      Text(stringResource(R.string.order_mark_ready_for_handoff))
    }
  }
  if (state.canConfirmReceipt) {
    Button(
        onClick = onConfirmReceipt,
        enabled = !state.isSaving,
        modifier = Modifier.fillMaxWidth().testTag(OrderDetailsTestTags.CONFIRM_RECEIPT),
    ) {
      Text(stringResource(R.string.order_confirm_receipt))
    }
  }
  if (state.isSaving) {
    LinearProgressIndicator(Modifier.fillMaxWidth())
    Text(
        stringResource(R.string.order_status_saving),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
  }
  // The rememberSaveable key resets confirmCancellation whenever canCancel changes.
  if (confirmCancellation && !state.isSaving) {
    val dialogMessage =
        if (state.canCancelAccepted)
            COMMANDO_CANCELLATION_GRACE.toMinutes().toInt().let { minutes ->
              pluralStringResource(R.plurals.order_cancel_accepted_dialog_message, minutes, minutes)
            }
        else stringResource(R.string.order_cancel_dialog_message)
    AlertDialog(
        onDismissRequest = { confirmCancellation = false },
        title = { Text(stringResource(R.string.order_cancel_dialog_title)) },
        text = { Text(dialogMessage) },
        confirmButton = {
          Button(
              onClick = {
                confirmCancellation = false
                onCancel()
              },
              modifier = Modifier.testTag(OrderDetailsTestTags.CONFIRM_CANCEL),
          ) {
            Text(stringResource(R.string.order_cancel_confirm))
          }
        },
        dismissButton = {
          TextButton(
              onClick = { confirmCancellation = false },
              modifier = Modifier.testTag(OrderDetailsTestTags.KEEP_ORDER),
          ) {
            Text(stringResource(R.string.order_cancel_keep))
          }
        },
    )
  }
}

private fun OrderDetailsUiState.Content.showsLiveOffer(enabled: Boolean) =
    enabled && live && order.status == OrderStatus.PENDING && order.paymentDueAt == null

@Composable
private fun TripTrackingHeader(onTrackTrip: () -> Unit) {
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    OrderDetailsSection(stringResource(R.string.order_details_trip))

    Spacer(Modifier.weight(1f))
    val trackingLabel = stringResource(R.string.order_tracking_title)
    Box(
        Modifier.testTag(OrderDetailsTestTags.TRACK)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onTrackTrip)
            .semantics { contentDescription = trackingLabel }
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
      Row(
          Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow, CircleShape)
              .padding(horizontal = 12.dp, vertical = 7.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(7.dp),
      ) {
        Icon(
            painterResource(R.drawable.ic_campus_map),
            null,
            Modifier.size(17.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            stringResource(R.string.negotiation_track),
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge,
        )
      }
    }
  }
}

/** Store and shopping time in the order summary. */
@Composable
private fun OrderTripSummary(trip: Trip, onTrackTrip: (() -> Unit)?) {
  val locale = LocalConfiguration.current.locales[0]
  val colors = MaterialTheme.colorScheme
  if (onTrackTrip != null) TripTrackingHeader(onTrackTrip)
  Row(
      Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Icon(
        painterResource(R.drawable.ic_catalogue_store),
        null,
        Modifier.size(22.dp),
        tint = colors.primary,
    )
    Column(Modifier.weight(1f)) {
      Text(trip.store.name, style = MaterialTheme.typography.titleSmall)
      Text(
          formatTripDeparture(trip.scheduledAt, locale),
          style = MaterialTheme.typography.bodySmall,
          color = colors.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun OrderItems(
    order: Order,
    termsInNegotiation: Boolean,
    productPhotos: Map<String, Product>,
    onLoadProductPhotos: () -> Unit,
) {
  var expanded by rememberSaveable(order.id) { mutableStateOf(false) }
  val count = order.items.size
  ExpandableRow(
      title = pluralStringResource(R.plurals.order_details_item_options, count, count),
      expanded = expanded,
      onToggle = { expanded = !expanded },
      modifier = Modifier.testTag(OrderDetailsTestTags.ITEMS),
  )
  if (expanded) {
    LaunchedEffect(order.id, order.items) { onLoadProductPhotos() }
    order.items.forEachIndexed { index, item ->
      if (index > 0) OrderTicketDivider()
      Row(
          Modifier.fillMaxWidth().heightIn(min = 48.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        val product = productPhotos[item.productId]
        if (product != null && !product.imageUrl.isNullOrBlank())
            ProductImage(product, Modifier.size(48.dp))
        else
            Icon(
                painterResource(R.drawable.ic_catalogue_cart),
                null,
                Modifier.testTag(OrderDetailsTestTags.ITEM_PHOTO_FALLBACK)
                    .padding(10.dp)
                    .size(20.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        Text(
            stringResource(
                R.string.order_details_item,
                item.quantity,
                orderProductLabel(item.name, item.sizeText),
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
      }
    }
  }
  if (!termsInNegotiation) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(
          stringResource(R.string.order_details_commission),
          Modifier.weight(1f),
          style = MaterialTheme.typography.labelMedium,
      )
      Text(money(order.commissionCents), style = MaterialTheme.typography.labelLarge)
    }
  }
}

@Composable
private fun OrderPaymentSection(
    state: OrderDetailsUiState.Content,
    onPay: (() -> Unit)?,
    onPaymentRefresh: (() -> Unit)?,
    onExpire: () -> Unit,
    onRefundRefresh: () -> Unit,
) {
  if (state.payment != null || state.order.paymentDueAt != null || state.awaitsHandoffPayment) {
    val refresh = onPaymentRefresh ?: onRefundRefresh.takeIf { state.awaitsHandoffPayment }
    OrderPaymentStatus(state, state.payment, onPay, refresh, onExpire)
  }
  OrderRefundStatus(state.refund, onRefundRefresh)
}

@Composable
private fun OrderPaymentStatus(
    state: OrderDetailsUiState.Content,
    payment: PaymentResult<Payment?>?,
    onPay: (() -> Unit)?,
    onPaymentRefresh: (() -> Unit)?,
    onExpire: () -> Unit,
) {
  val stored = (payment as? RepositoryResult.Success)?.data
  OrderDetailsCard(contentPadding = 12.dp, spacing = 6.dp) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
          // Same validated state as the stage header: an untrusted confirmation is never "Paid".
          if (state.hasUnverifiedConfirmation()) stringResource(R.string.payment_status_unverified)
          else paymentStatusText(stored, readFailed = payment !is RepositoryResult.Success),
          Modifier.weight(1f).testTag(OrderDetailsTestTags.PAYMENT_STATUS).semantics {
            liveRegion = LiveRegionMode.Polite
          },
          style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
      )
      Text(
          money(state.order.totalCents),
          style = MaterialTheme.typography.titleMedium,
      )
    }
    OrderPaymentDeadline(state, stored)
    stored?.let { OrderPaymentSettlement(it, state.viewerId == state.order.requesterId) }
    if (state.paymentRefreshError != null) {
      Text(
          stringResource(R.string.settlement_refresh_failed),
          Modifier.semantics { liveRegion = LiveRegionMode.Polite },
          color = MaterialTheme.colorScheme.error,
      )
    }
    if (!state.deadlinePassed && state.paymentUnresolved && state.awaitsHandoffPayment) {
      Text(
          stringResource(R.string.payment_cancellation_wait),
          Modifier.semantics { liveRegion = LiveRegionMode.Polite },
      )
    }
    val canRefresh =
        onPaymentRefresh != null &&
            (state.awaitsHandoffPayment ||
                (state.live &&
                    state.order.status == OrderStatus.ACCEPTED &&
                    (stored?.status != PaymentStatus.CONFIRMED ||
                        state.hasMismatchedConfirmation() ||
                        stored.settlement?.status?.let { it != RefundStatus.CONFIRMED } == true)))
    if (canRefresh || state.canExpire) {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (canRefresh)
            TextButton(
                onClick = onPaymentRefresh,
                modifier =
                    if (state.awaitsHandoffPayment)
                        Modifier.testTag(OrderDetailsTestTags.HANDOFF_PAYMENT_REFRESH)
                    else Modifier,
                enabled = !state.isSaving,
            ) {
              Text(
                  stringResource(
                      if (state.awaitsHandoffPayment) R.string.order_handoff_payment_refresh
                      else R.string.payment_check_status
                  )
              )
            }
        if (state.canExpire) {
          FilledTonalButton(onExpire, enabled = !state.isSaving) {
            Text(stringResource(R.string.payment_close_expired))
          }
        }
      }
    }
    if (state.canPay && onPay != null) {
      Button(
          onClick = onPay,
          enabled = !state.isSaving,
          modifier = Modifier.fillMaxWidth().testTag(OrderDetailsTestTags.PAY),
      ) {
        Text(
            if (stored == null || stored.status == PaymentStatus.FAILED)
                stringResource(R.string.payment_open_checkout, money(state.order.totalCents))
            else stringResource(R.string.payment_open_status)
        )
      }
    }
  }
}

@Composable
private fun OrderPaymentDeadline(state: OrderDetailsUiState.Content, stored: Payment?) {
  state.order.paymentDueAt?.let { deadline ->
    if (
        state.order.expiredUnpaid ||
            (state.order.status == OrderStatus.ACCEPTED && state.stage() != OrderStage.CONFIRMED)
    ) {
      val date = formatTripDeparture(deadline, LocalConfiguration.current.locales[0])
      val message =
          when {
            state.order.expiredUnpaid && state.viewerId == state.trip.ownerId ->
                R.string.payment_expired_owner
            state.order.expiredUnpaid -> R.string.payment_expired_requester
            state.canExpire -> R.string.payment_expiry_eligible
            state.deadlinePassed && state.paymentUnresolved -> R.string.payment_expiry_wait
            state.deadlinePassed && stored?.status != PaymentStatus.CONFIRMED ->
                R.string.payment_expiry_refresh
            else -> null
          }
      Text(
          stringResource(R.string.payment_deadline_at, date),
          style = MaterialTheme.typography.labelLarge,
          color =
              if (state.deadlinePassed && stored?.status != PaymentStatus.CONFIRMED)
                  MaterialTheme.colorScheme.error
              else MaterialTheme.colorScheme.onSurfaceVariant,
      )
      if (message != null) {
        Text(stringResource(message), style = MaterialTheme.typography.bodySmall)
      }
    }
  }
}

@Composable
private fun OrderPaymentSettlement(paid: Payment, requester: Boolean) {
  if (paid.settlement != null) {
    val settlement = paid.settlement
    Text(stringResource(R.string.payment_final_total, money(settlement.finalAmountCents)))
    if (settlement.refundedCents > 0)
        Text(stringResource(R.string.payment_partial_refunded, money(settlement.refundedCents)))
    val pendingLabel = settlementHint(settlement.status, requester)
    pendingLabel?.let {
      Text(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
  } else
      paid.finalAmountCents
          ?.takeIf { it < paid.amountCents }
          ?.let { final ->
            Text(stringResource(R.string.payment_final_total, money(final)))
            Text(
                stringResource(
                    R.string.payment_partial_refunded,
                    money(paid.amountCents - final),
                )
            )
          }
}

/** Owners observe the status; requester recovery and owner preparation are distinct actions. */
private fun settlementHint(status: RefundStatus, requester: Boolean): Int? =
    when (status) {
      RefundStatus.PENDING -> R.string.settlement_pending
      RefundStatus.FAILED -> R.string.settlement_failed
      RefundStatus.UNCERTAIN ->
          if (requester) R.string.settlement_uncertain else R.string.settlement_uncertain_owner
      RefundStatus.CONFIRMED -> null
    }

/** Selectors shared by refund UI and its tests. */
object OrderRefundTestTags {
  const val STATUS = "order_refund_status"
  const val REFRESH = "order_refund_refresh"
  const val PROGRESS = "order_refund_progress"
}

@Composable
private fun OrderRefundStatus(
    state: RefundUiState,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
  if (state == RefundUiState.Hidden) return
  val content = state as? RefundUiState.Content
  val error = (state as? RefundUiState.Unavailable)?.error ?: content?.error
  val busy = state == RefundUiState.Loading || content?.processing == true
  val message =
      when {
        busy -> R.string.refund_processing
        error != null && error != PaymentError.UNKNOWN -> R.string.refund_ineligible
        content == null || error != null -> R.string.refund_unavailable
        content.payment.status != com.commando.app.model.PaymentStatus.CONFIRMED ->
            R.string.refund_payment_unconfirmed
        content.refund == null -> R.string.refund_required
        else ->
            when (content.refund.status) {
              RefundStatus.CONFIRMED -> R.string.refund_confirmed
              RefundStatus.PENDING -> R.string.refund_pending
              RefundStatus.FAILED -> R.string.refund_failed
              RefundStatus.UNCERTAIN -> R.string.refund_uncertain
            }
      }
  OrderDetailsCard(modifier.testTag(OrderRefundTestTags.STATUS)) {
    OrderDetailsSection(stringResource(R.string.refund_title))
    content?.let {
      Text(money(it.refund?.amountCents ?: it.payment.finalAmountCents ?: it.payment.amountCents))
    }
    Text(stringResource(message), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().testTag(OrderRefundTestTags.PROGRESS))
    TextButton(
        onRefresh,
        enabled = !busy,
        modifier = Modifier.testTag(OrderRefundTestTags.REFRESH),
    ) {
      Text(stringResource(R.string.refund_refresh))
    }
  }
}

@Composable
private fun SubmittedOrderRating(rating: Rating) {
  OrderDetailsCard(Modifier.testTag(OrderDetailsTestTags.SUBMITTED_RATING)) {
    OrderDetailsSection(stringResource(R.string.order_details_submitted_rating))
    val description = stringResource(R.string.rating_star, rating.score, RATING_SCORE_RANGE.last)
    Row(
        Modifier.testTag(OrderDetailsTestTags.RATING_SCORE).clearAndSetSemantics {
          contentDescription = description
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(
          RATING_SCORE_RANGE.joinToString("") { if (it <= rating.score) "★" else "☆" },
          color = RatingAmber,
          fontSize = 28.sp,
      )
      Text(stringResource(R.string.rating_value, rating.score, RATING_SCORE_RANGE.last))
    }
    rating.comment?.takeUnless(String::isBlank)?.let {
      Text(
          it,
          Modifier.testTag(OrderDetailsTestTags.RATING_COMMENT),
          style = MaterialTheme.typography.bodyLarge,
      )
    }
  }
}

@Composable
internal fun OrderDetailsCard(
    modifier: Modifier = Modifier,
    embedded: Boolean = false,
    contentPadding: Dp = 18.dp,
    spacing: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
  if (embedded) {
    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = content,
    )
    return
  }
  Card(
      modifier = modifier.fillMaxWidth(),
      shape = RoundedCornerShape(24.dp),
      colors =
          CardDefaults.cardColors(
              containerColor = MaterialTheme.colorScheme.surfaceContainer,
              contentColor = MaterialTheme.colorScheme.onSurface,
          ),
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
  ) {
    Column(
        Modifier.fillMaxWidth().padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
  }
}

/** Accessible section heading; [label] is localized by the caller. */
@Composable
internal fun OrderDetailsSection(label: String) {
  Text(
      label,
      Modifier.semantics { heading() },
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
  )
}

/** String resource for the persisted [status], shared by all order screens. */
@StringRes
/** Unpaid expiry is a cancellation shown as expired on every screen (#712). */
internal fun orderStatusLabel(status: OrderStatus, expiredUnpaid: Boolean = false): Int =
    if (expiredUnpaid) R.string.payment_order_expired
    else
        when (status) {
          OrderStatus.PENDING -> R.string.order_details_pending
          OrderStatus.ACCEPTED -> R.string.order_details_accepted
          OrderStatus.REJECTED -> R.string.order_details_rejected
          OrderStatus.READY_FOR_HANDOFF -> R.string.order_details_ready_for_handoff
          OrderStatus.CANCELLED -> R.string.order_details_cancelled
          OrderStatus.DELIVERED -> R.string.order_details_delivered
        }

/** Localized order [status] with status-based colors; shared with incoming orders. */
@Composable
internal fun OrderStatusBadge(status: OrderStatus, expiredUnpaid: Boolean = false) {
  val label = orderStatusLabel(status, expiredUnpaid)
  val colors = MaterialTheme.colorScheme
  val (container, foreground) =
      when (status) {
        OrderStatus.PENDING -> colors.secondaryContainer to colors.onSecondaryContainer
        OrderStatus.ACCEPTED -> colors.primaryContainer to colors.onPrimaryContainer
        OrderStatus.REJECTED -> colors.errorContainer to colors.onErrorContainer
        OrderStatus.READY_FOR_HANDOFF -> colors.tertiaryContainer to colors.onTertiaryContainer
        OrderStatus.CANCELLED -> colors.surfaceVariant to colors.onSurfaceVariant
        OrderStatus.DELIVERED -> colors.primaryContainer to colors.onPrimaryContainer
      }
  Surface(
      shape = CircleShape,
      color = container,
      contentColor = foreground,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
  ) {
    Text(
        stringResource(label),
        Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
        style = MaterialTheme.typography.labelSmall,
    )
  }
}

@Composable
private fun OrderTicketDivider() {
  val color = MaterialTheme.colorScheme.outlineVariant
  androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(1.dp)) {
    drawLine(
        color,
        androidx.compose.ui.geometry.Offset.Zero,
        androidx.compose.ui.geometry.Offset(size.width, 0f),
        strokeWidth = 1.dp.toPx(),
        pathEffect =
            androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                floatArrayOf(5.dp.toPx(), 5.dp.toPx())
            ),
    )
  }
}

@Composable
private fun OrderDetailsDivider() =
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun OrderDetailsMessage(
    isError: Boolean,
    onRetry: () -> Unit,
    message: Int = if (isError) R.string.order_details_error else R.string.order_details_not_found,
    canRetry: Boolean = isError,
) {
  OrderDetailsCard {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 324.dp).padding(horizontal = 6.dp, vertical = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
    ) {
      Box(
          Modifier.size(88.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
          contentAlignment = Alignment.Center,
      ) {
        Icon(
            painterResource(
                if (isError) R.drawable.ic_trip_alert_circle else R.drawable.ic_trip_shopping_bag
            ),
            null,
            Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.onPrimary,
        )
      }
      Text(
          stringResource(message),
          Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
          textAlign = TextAlign.Center,
          style = MaterialTheme.typography.titleMedium.copy(fontSize = 24.sp, lineHeight = 32.sp),
      )
      if (canRetry) {
        Button(
            onClick = onRetry,
            modifier =
                Modifier.fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .shadow(
                        elevation = 12.dp,
                        shape = RoundedCornerShape(28.dp),
                        ambientColor = MaterialTheme.colorScheme.primary,
                        spotColor = MaterialTheme.colorScheme.primary,
                    ),
            shape = RoundedCornerShape(28.dp),
        ) {
          Text(stringResource(R.string.trips_retry), textAlign = TextAlign.Center)
        }
      }
    }
  }
}

@Composable
private fun OrderDetailsPlaceholder(modifier: Modifier) {
  Box(
      modifier
          .background(
              MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f),
              RoundedCornerShape(8.dp),
          )
          .clearAndSetSemantics {}
  )
}

@Composable
private fun OrderDetailsSkeleton() {
  val loading = stringResource(R.string.order_details_loading)
  Column(
      Modifier.fillMaxWidth().clearAndSetSemantics {
        contentDescription = loading
        liveRegion = LiveRegionMode.Polite
        progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
      },
      verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    OrderDetailsCard {
      OrderDetailsPlaceholder(Modifier.width(42.dp).height(17.dp))
      repeat(3) { index ->
        if (index > 0) OrderDetailsDivider()
        Row(
            modifier = Modifier.heightIn(min = 47.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
          OrderDetailsPlaceholder(Modifier.size(40.dp))
          Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            OrderDetailsPlaceholder(Modifier.fillMaxWidth(0.35f).height(14.dp))
            OrderDetailsPlaceholder(Modifier.fillMaxWidth(0.8f).height(22.dp))
          }
        }
      }
    }
    OrderDetailsCard {
      OrderDetailsPlaceholder(Modifier.width(50.dp).height(17.dp))
      repeat(3) { index ->
        if (index > 0) OrderDetailsDivider()
        Box(Modifier.height(32.dp), contentAlignment = Alignment.CenterStart) {
          OrderDetailsPlaceholder(
              Modifier.fillMaxWidth(if (index == 2) 0.47f else 0.36f).height(22.dp)
          )
        }
      }
    }
    OrderDetailsCard {
      OrderDetailsPlaceholder(Modifier.width(104.dp).height(17.dp))
      OrderDetailsPlaceholder(Modifier.width(140.dp).height(35.dp))
    }
  }
}

@Preview(name = "Order details · Content", widthDp = 412, heightDp = 917)
@Composable
private fun OrderDetailsContentPreview(
    status: OrderStatus = OrderStatus.PENDING,
    requester: Boolean = false,
) {
  val time = Instant.parse("2026-10-13T16:30:00Z")
  val trip =
      Trip(
          id = "preview-trip",
          ownerId = "commando",
          store = Location("Migros EPFL", 46.52, 6.57),
          scheduledAt = time,
          handoffLocation = Location("Rolex Learning Center", 46.52, 6.57),
          status = TripStatus.PUBLISHED,
          createdAt = time,
          updatedAt = time,
      )
  val items =
      listOf(
          OrderItem("milk", "Milk", 220, 2),
          OrderItem("bread", "Bread", 180, 1),
          OrderItem("bananas", "Bananas", 60, 3),
      )
  val order = Order("preview-order", trip.id, "requester", items, 450, status, time)
  val viewerId = order.requesterId.takeIf { requester }
  OrderDetailsPreview(OrderDetailsUiState.Content(order, trip, viewerId))
}

/** Local preview; confirm the real dialog to update only the fixture. */
@Preview(name = "Cancellation · Pending requester", widthDp = 412, heightDp = 917)
@Composable
internal fun OrderCancellationPendingPreview() = OrderDetailsContentPreview(requester = true)

@Preview(name = "Cancellation · Cancelled requester", widthDp = 412, heightDp = 917)
@Composable
internal fun OrderCancellationConfirmedPreview() =
    OrderDetailsContentPreview(OrderStatus.CANCELLED, requester = true)

@Preview(name = "Order details · Loading", widthDp = 412, heightDp = 917)
@Composable
private fun OrderDetailsLoadingPreview() = OrderDetailsPreview(OrderDetailsUiState.Loading)

@Preview(name = "Order details · Not found", widthDp = 412, heightDp = 917)
@Composable
private fun OrderDetailsNotFoundPreview() = OrderDetailsPreview(OrderDetailsUiState.NotFound)

@Preview(name = "Order details · Error", widthDp = 412, heightDp = 917)
@Composable
private fun OrderDetailsErrorPreview() =
    OrderDetailsPreview(OrderDetailsUiState.Error.OrderFailure(OrderError.Unknown))

@Composable
private fun OrderDetailsPreview(state: OrderDetailsUiState) {
  var current by remember(state) { mutableStateOf(state) }
  CommandoTheme {
    OrderDetailsScreen(
        state = current,
        onBack = {},
        onRetry = {},
        onCancel = {
          (current as? OrderDetailsUiState.Content)?.let {
            current =
                it.copy(
                    order = it.order.copy(status = OrderStatus.CANCELLED),
                    mutation = OrderMutationState.Saved,
                )
          }
        },
    )
  }
}
