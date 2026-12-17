package com.commando.app.ui.orders

// AI assistance: Claude Code (per-state Order Details presentation).
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.commando.app.R
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.model.OrderStatus
import com.commando.app.model.Payment
import com.commando.app.model.PaymentStatus
import com.commando.app.model.authorizesHandoff
import com.commando.app.model.totalCents

/**
 * Presentation-only step of an order, derived from persisted status and the payment read already
 * supplied to Order Details. It never changes a status, a price or an authorization gate.
 */
internal enum class OrderStage {
  /** PENDING: both participants can still answer or counter. */
  NEGOTIATING,
  /** ACCEPTED, payment read confirmed absent or failed, deadline open. */
  PAYMENT_DUE,
  /** ACCEPTED with the deadline passed and no confirmed payment; not an acted expiry. */
  PAYMENT_OVERDUE,
  /** ACCEPTED while the payment read is missing, failing, unresolved or does not match. */
  PAYMENT_CHECKING,
  /** ACCEPTED shown from a saved copy, which carries no payment read and cannot refresh one. */
  PAYMENT_OFFLINE,
  /** ACCEPTED with a confirmed payment matching this order's identity, amount and provider. */
  CONFIRMED,
  /** ACCEPTED where this order uses no payment step (no deadline and no payment read). */
  ACCEPTED,
  HANDOFF,
  DELIVERED,
  CANCELLED,
  REJECTED,
  /** CANCELLED with persisted `expiredUnpaid`. */
  EXPIRED;

  val closed: Boolean
    get() = this == CANCELLED || this == REJECTED || this == EXPIRED
}

/** Sections of Order Details; keys preserve each section's state when the order changes stage. */
internal enum class OrderSection {
  TRACK,
  TERMS,
  ITEMS,
  TRIP,
  HANDOFF,
  MAP,
  DELIVERY,
  REPLACEMENTS,
  PROBLEM,
  RECEIPT,
  CHAT,
  RATING,
  EDIT,
  ACTIONS,
}

internal fun OrderDetailsUiState.Content.stage(): OrderStage =
    when (order.status) {
      OrderStatus.PENDING -> OrderStage.NEGOTIATING
      OrderStatus.READY_FOR_HANDOFF -> OrderStage.HANDOFF
      OrderStatus.DELIVERED -> OrderStage.DELIVERED
      OrderStatus.REJECTED -> OrderStage.REJECTED
      OrderStatus.CANCELLED -> if (order.expiredUnpaid) OrderStage.EXPIRED else OrderStage.CANCELLED
      OrderStatus.ACCEPTED -> acceptedStage()
    }

private fun OrderDetailsUiState.Content.acceptedStage(): OrderStage {
  val read = payment
  if (read == null)
      return when {
        order.paymentDueAt == null && !providerCheckout -> OrderStage.ACCEPTED
        !live -> OrderStage.PAYMENT_OFFLINE
        else -> OrderStage.PAYMENT_CHECKING
      }
  // A failed read or a retained copy after a failed refresh is never shown as a success.
  if (read !is RepositoryResult.Success || paymentRefreshError != null)
      return OrderStage.PAYMENT_CHECKING
  val stored = read.data
  return when (stored?.status) {
    null,
    PaymentStatus.FAILED ->
        if (deadlinePassed) OrderStage.PAYMENT_OVERDUE else OrderStage.PAYMENT_DUE
    PaymentStatus.PENDING,
    PaymentStatus.UNCERTAIN -> OrderStage.PAYMENT_CHECKING
    PaymentStatus.CONFIRMED ->
        if (matchesOrder(stored)) OrderStage.CONFIRMED else OrderStage.PAYMENT_CHECKING
  }
}

/** A confirmed payment counts only for this order's identity, amount and expected provider. */
private fun OrderDetailsUiState.Content.matchesOrder(payment: Payment): Boolean =
    payment.authorizesHandoff(order) && (!providerCheckout || payment.provider == "stripe")

/**
 * True when the latest read itself returned a confirmation that fails [matchesOrder]. Unlike a
 * verified confirmation retained after a failed refresh, the requester can only resolve it by
 * checking the status again; Pay stays unavailable because the stored status is CONFIRMED.
 */
internal fun OrderDetailsUiState.Content.hasMismatchedConfirmation(): Boolean {
  val stored = (payment as? RepositoryResult.Success)?.data ?: return false
  return stored.status == PaymentStatus.CONFIRMED && !matchesOrder(stored)
}

/**
 * True when the payment read holds a confirmation that [stage] does not trust: it is retained after
 * a failed refresh or fails the order, amount or provider check. The payment card then labels it as
 * unverified so it never contradicts the header.
 */
internal fun OrderDetailsUiState.Content.hasUnverifiedConfirmation(): Boolean =
    (payment as? RepositoryResult.Success)?.data?.status == PaymentStatus.CONFIRMED &&
        stage() == OrderStage.PAYMENT_CHECKING

/**
 * Section order for [stage]. Payment information always stays before the negotiation entry when a
 * payment deadline exists, because the TERMS group renders both in that fixed order.
 */
internal fun orderSections(stage: OrderStage): List<OrderSection> {
  val primary =
      when (stage) {
        OrderStage.NEGOTIATING ->
            listOf(
                OrderSection.TERMS,
                OrderSection.ITEMS,
                OrderSection.TRIP,
                OrderSection.HANDOFF,
                OrderSection.EDIT,
                OrderSection.ACTIONS,
                OrderSection.TRACK,
            )
        OrderStage.PAYMENT_DUE,
        OrderStage.PAYMENT_OVERDUE,
        OrderStage.PAYMENT_CHECKING,
        OrderStage.PAYMENT_OFFLINE ->
            listOf(
                OrderSection.TERMS,
                OrderSection.ACTIONS,
                OrderSection.ITEMS,
                OrderSection.TRIP,
                OrderSection.MAP,
            )
        OrderStage.CONFIRMED,
        OrderStage.ACCEPTED ->
            listOf(
                OrderSection.TRACK,
                OrderSection.DELIVERY,
                OrderSection.REPLACEMENTS,
                OrderSection.ACTIONS,
                OrderSection.CHAT,
                OrderSection.TRIP,
                OrderSection.MAP,
                OrderSection.HANDOFF,
                OrderSection.ITEMS,
            )
        OrderStage.HANDOFF ->
            listOf(
                OrderSection.HANDOFF,
                OrderSection.MAP,
                OrderSection.ACTIONS,
                OrderSection.CHAT,
                OrderSection.TRACK,
                OrderSection.REPLACEMENTS,
                OrderSection.DELIVERY,
            )
        OrderStage.DELIVERED ->
            listOf(
                OrderSection.RATING,
                OrderSection.RECEIPT,
                OrderSection.TERMS,
                OrderSection.ITEMS,
                OrderSection.CHAT,
            )
        OrderStage.CANCELLED,
        OrderStage.REJECTED,
        OrderStage.EXPIRED ->
            listOf(OrderSection.ACTIONS, OrderSection.TRIP, OrderSection.TERMS, OrderSection.ITEMS)
      }
  // Every remaining module keeps rendering after the primary ones, so nothing is lost by stage.
  return primary + OrderSection.entries.filterNot { it in primary }
}

private data class StageCopy(
    @StringRes val title: Int,
    @StringRes val requesterBody: Int,
    @StringRes val ownerBody: Int,
    @DrawableRes val illustration: Int,
)

private fun OrderStage.copy(): StageCopy =
    when (this) {
      OrderStage.NEGOTIATING ->
          StageCopy(
              R.string.order_stage_negotiating_title,
              R.string.order_stage_negotiating_requester,
              R.string.order_stage_negotiating_owner,
              R.drawable.home_groceries,
          )
      OrderStage.PAYMENT_DUE ->
          StageCopy(
              R.string.order_stage_payment_due_title,
              R.string.order_stage_payment_due_requester,
              R.string.order_stage_payment_due_owner,
              R.drawable.order_bag,
          )
      OrderStage.PAYMENT_OVERDUE ->
          StageCopy(
              R.string.order_stage_payment_overdue_title,
              R.string.order_stage_payment_overdue_requester,
              R.string.order_stage_payment_overdue_owner,
              R.drawable.order_bag,
          )
      OrderStage.PAYMENT_CHECKING ->
          StageCopy(
              R.string.order_stage_payment_checking_title,
              R.string.order_stage_payment_checking_requester,
              R.string.order_stage_payment_checking_owner,
              R.drawable.order_spinner,
          )
      OrderStage.PAYMENT_OFFLINE ->
          StageCopy(
              R.string.order_stage_payment_offline_title,
              R.string.order_stage_payment_offline_body,
              R.string.order_stage_payment_offline_body,
              R.drawable.order_bag,
          )
      OrderStage.CONFIRMED ->
          StageCopy(
              R.string.order_stage_confirmed_title,
              R.string.order_stage_confirmed_requester,
              R.string.order_stage_confirmed_owner,
              R.drawable.home_scooter,
          )
      OrderStage.ACCEPTED ->
          StageCopy(
              R.string.order_stage_accepted_title,
              R.string.order_stage_accepted_requester,
              R.string.order_stage_accepted_owner,
              R.drawable.home_scooter,
          )
      OrderStage.HANDOFF ->
          StageCopy(
              R.string.order_stage_handoff_title,
              R.string.order_stage_handoff_requester,
              R.string.order_stage_handoff_owner,
              R.drawable.home_scooter,
          )
      OrderStage.DELIVERED ->
          StageCopy(
              R.string.order_stage_delivered_title,
              R.string.order_stage_delivered_requester,
              R.string.order_stage_delivered_owner,
              R.drawable.order_check,
          )
      OrderStage.CANCELLED ->
          StageCopy(
              R.string.order_stage_cancelled_title,
              R.string.order_stage_cancelled_body,
              R.string.order_stage_cancelled_body,
              R.drawable.order_back,
          )
      OrderStage.REJECTED ->
          StageCopy(
              R.string.order_stage_rejected_title,
              R.string.order_stage_rejected_body,
              R.string.order_stage_rejected_body,
              R.drawable.order_back,
          )
      OrderStage.EXPIRED ->
          StageCopy(
              R.string.order_stage_expired_title,
              R.string.order_stage_expired_requester,
              R.string.order_stage_expired_owner,
              R.drawable.order_spinner,
          )
    }

/** Above this font scale the hero stacks its artwork above the headline. */
private const val STACKED_HERO_FONT_SCALE = 1.3f

/** Journey steps shown by the tracker; delivery completes all of them. */
private val STEP_LABELS =
    listOf(
        R.string.order_stage_step_terms,
        R.string.order_stage_step_payment,
        R.string.order_stage_step_preparation,
        R.string.order_stage_step_handoff,
    )

private fun OrderStage.stepIndex(): Int? =
    when (this) {
      OrderStage.NEGOTIATING -> 0
      OrderStage.PAYMENT_DUE,
      OrderStage.PAYMENT_OVERDUE,
      OrderStage.PAYMENT_CHECKING,
      OrderStage.PAYMENT_OFFLINE -> 1
      OrderStage.CONFIRMED,
      OrderStage.ACCEPTED -> 2
      OrderStage.HANDOFF -> 3
      OrderStage.DELIVERED -> STEP_LABELS.size
      else -> null
    }

/** Selectors for the stage header, independent of the presentation language. */
object OrderStageTestTags {
  const val HERO = "order_stage_hero"
  const val TITLE = "order_stage_title"
  const val STEP = "order_stage_step"
  const val AMOUNT = "order_stage_amount"

  fun stage(name: String) = "order_stage_$name"
}

/**
 * Stage header: a large state-specific headline, a role-aware explanation, the decorative house
 * illustration and a journey tracker. Highlight colors mark moments where the viewer acts in
 * person.
 */
@Composable
internal fun OrderStageHero(state: OrderDetailsUiState.Content, stage: OrderStage) {
  val colors = MaterialTheme.colorScheme
  val copy = stage.copy()
  val owner = state.viewerId != null && state.viewerId == state.trip.ownerId
  val highlight = stage == OrderStage.HANDOFF || stage == OrderStage.DELIVERED
  val container = if (highlight) colors.primary else colors.surfaceContainer
  val content = if (highlight) colors.onPrimary else colors.onSurface
  val muted = if (highlight) colors.onPrimary.copy(alpha = .72f) else colors.onSurfaceVariant
  Surface(
      Modifier.fillMaxWidth().testTag(OrderStageTestTags.HERO),
      shape = RoundedCornerShape(32.dp),
      color = container,
      contentColor = content,
  ) {
    Box(Modifier.fillMaxWidth().clipToBounds()) {
      Canvas(Modifier.matchParentSize()) {
        if (!highlight && !stage.closed)
            drawRect(Brush.linearGradient(listOf(colors.primaryContainer, container)))
        val center = Offset(size.width * .94f, size.height * .08f)
        for (radius in listOf(.32f, .52f, .74f)) {
          drawCircle(
              content.copy(alpha = if (highlight) .14f else .08f),
              size.width * radius,
              center,
              style = Stroke(1.dp.toPx()),
          )
        }
      }
      Column(
          Modifier.fillMaxWidth().testTag(OrderStageTestTags.stage(stage.name)).padding(22.dp),
          verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        val title: @Composable (Modifier) -> Unit = { modifier ->
          Text(
              stringResource(copy.title),
              modifier.testTag(OrderStageTestTags.TITLE).semantics { heading() },
              style =
                  MaterialTheme.typography.headlineMedium.copy(
                      fontSize = 32.sp,
                      lineHeight = 38.sp,
                      letterSpacing = (-1).sp,
                      fontWeight = FontWeight.ExtraBold,
                  ),
          )
        }
        // Large text stacks the artwork above the headline so words are never split.
        if (LocalDensity.current.fontScale > STACKED_HERO_FONT_SCALE) {
          StageIllustration(copy.illustration, stage, highlight)
          title(Modifier.fillMaxWidth())
        } else {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            title(Modifier.weight(1f))
            StageIllustration(copy.illustration, stage, highlight)
          }
        }
        Text(
            stringResource(if (owner) copy.ownerBody else copy.requesterBody),
            color = muted,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (stage.showsAmount()) StageAmount(state, muted)
        StageTracker(stage, content, muted)
      }
    }
  }
}

private fun OrderStage.showsAmount(): Boolean =
    this == OrderStage.PAYMENT_DUE ||
        this == OrderStage.PAYMENT_OVERDUE ||
        this == OrderStage.PAYMENT_CHECKING ||
        this == OrderStage.PAYMENT_OFFLINE

/** The order's stored total; payment status is described separately and never implied here. */
@Composable
private fun StageAmount(state: OrderDetailsUiState.Content, muted: Color) {
  Column(
      Modifier.testTag(OrderStageTestTags.AMOUNT).semantics(mergeDescendants = true) {},
      verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    Text(
        stringResource(R.string.order_stage_amount_label),
        color = muted,
        style = MaterialTheme.typography.labelMedium,
    )
    Text(
        money(state.order.totalCents),
        style =
            MaterialTheme.typography.headlineLarge.copy(
                fontSize = 44.sp,
                lineHeight = 50.sp,
                letterSpacing = (-1.2).sp,
                fontWeight = FontWeight.ExtraBold,
            ),
    )
  }
}

@Composable
private fun StageIllustration(
    @DrawableRes illustration: Int,
    stage: OrderStage,
    highlight: Boolean,
) {
  val colors = MaterialTheme.colorScheme
  val framed = illustration != R.drawable.home_groceries && illustration != R.drawable.home_scooter
  if (!framed) {
    Image(painterResource(illustration), null, Modifier.size(if (stage.closed) 88.dp else 112.dp))
    return
  }
  // Icon-style artwork sits in a medallion so it carries the same weight as the scenes.
  Box(
      Modifier.padding(start = 8.dp)
          .size(84.dp)
          .background(
              when {
                highlight -> colors.onPrimary
                stage.closed -> colors.surfaceContainerHighest
                else -> colors.primaryContainer
              },
              CircleShape,
          ),
      contentAlignment = Alignment.Center,
  ) {
    Image(painterResource(illustration), null, Modifier.size(48.dp))
  }
}

/**
 * Segmented journey tracker. Completed steps are filled, the current one breathes, and closed
 * orders show a single muted bar. The visual bars are hidden from accessibility; the label is read.
 */
@Composable
private fun StageTracker(stage: OrderStage, content: Color, muted: Color) {
  val step = stage.stepIndex()
  val total = STEP_LABELS.size
  val label =
      when {
        step == null -> stringResource(R.string.order_stage_closed)
        step >= total -> stringResource(R.string.order_stage_all_done)
        else ->
            stringResource(
                R.string.order_stage_step,
                step + 1,
                total,
                stringResource(STEP_LABELS[step]),
            )
      }
  val pulse by
      rememberInfiniteTransition(label = "stage")
          .animateFloat(
              initialValue = .25f,
              targetValue = 1f,
              animationSpec =
                  infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Reverse),
              label = "stagePulse",
          )
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Canvas(Modifier.fillMaxWidth().height(6.dp).clearAndSetSemantics {}) {
      val gap = 6.dp.toPx()
      val radius = CornerRadius(size.height / 2)
      val track = content.copy(alpha = .16f)
      if (step == null) {
        drawRoundRect(track, size = size, cornerRadius = radius)
        return@Canvas
      }
      val width = (size.width - gap * (total - 1)) / total
      for (index in 0 until total) {
        val origin = Offset(index * (width + gap), 0f)
        drawRoundRect(track, origin, Size(width, size.height), radius)
        val fill =
            when {
              index < step -> 1f
              index == step -> pulse
              else -> 0f
            }
        if (fill > 0f) drawRoundRect(content, origin, Size(width * fill, size.height), radius)
      }
    }
    Text(
        label,
        Modifier.testTag(OrderStageTestTags.STEP),
        color = muted,
        style = MaterialTheme.typography.labelMedium,
    )
  }
}
