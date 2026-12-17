package com.commando.app.ui.home

// AI assistance: OpenAI Codex.
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.CommandoPosition
import com.commando.app.model.OrderStatus
import com.commando.app.ui.components.CachedDataLabel
import com.commando.app.ui.navigation.NavigationTestTags
import com.commando.app.ui.orders.MyOrderRow
import com.commando.app.ui.orders.StatusBadge
import com.commando.app.ui.trips.localizedPlaceName
import java.time.Instant

private const val STEP_PULSE_MILLIS = 850
private val OrderProgressDotRadius = 4.dp
private val OrderProgressGlowRadius = 10.dp
private val OrderProgressHaloRadius = 7.dp
private val OrderProgressTrackWidth = 2.dp

/** A live map preview opens tracking for the selected active order. */
@Composable
internal fun HomeRequesterOrders(
    order: MyOrderRow,
    confirmedAt: Instant?,
    onViewOrder: (String) -> Unit,
    orderPosition: CommandoPosition?,
    update: HomeOrderUpdate? = null,
    showProgress: Boolean = true,
    modifier: Modifier = Modifier,
) {
  Column(
      modifier
          .fillMaxSize()
          .testTag(NavigationTestTags.HOME_SCREEN)
          .verticalScroll(rememberScrollState())
          .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Text(
        stringResource(R.string.home_current_order),
        modifier = Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineMedium,
    )
    confirmedAt?.let { CachedDataLabel(it) }
    RequesterOrderCard(
        order,
        orderPosition.takeIf { confirmedAt == null },
        showProgress,
        update,
        { onViewOrder(order.order.id) },
    )
  }
}

@Composable
private fun RequesterOrderCard(
    order: MyOrderRow,
    position: CommandoPosition?,
    showProgress: Boolean,
    update: HomeOrderUpdate?,
    onManage: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val trip = order.trip
  val shape = RoundedCornerShape(24.dp)
  Card(
      modifier = Modifier.fillMaxWidth().clip(shape),
      shape = shape,
      colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
      border = BorderStroke(1.dp, colors.outlineVariant),
  ) {
    HomeOrderMapPreview(trip?.handoffLocation, position, showArrow = false)
    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
      Row(
          Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
            trip?.store?.name ?: stringResource(R.string.my_orders_trip_unavailable),
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleLarge,
        )
        if (showProgress) StatusBadge(order.order.status, order.order.expiredUnpaid)
      }
      if (trip != null) {
        Row(
            Modifier.padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
              painterResource(R.drawable.ic_trip_map_pin),
              null,
              Modifier.size(16.dp),
              tint = colors.primary,
          )
          Text(
              stringResource(R.string.my_orders_handoff, localizedPlaceName(trip.handoffLocation)),
              color = colors.onSurfaceVariant,
              style = MaterialTheme.typography.bodyMedium,
          )
        }
      }
      if (showProgress) {
        HorizontalDivider(
            Modifier.padding(top = 12.dp, bottom = 6.dp),
            color = colors.outlineVariant,
        )
        OrderProgress(order.order.status)
      }
      HorizontalDivider(
          Modifier.padding(top = 12.dp, bottom = 10.dp),
          color = colors.outlineVariant,
      )
      update?.let {
        Text(
            stringResource(it.label),
            style = MaterialTheme.typography.labelLarge,
            color = if (it.action != null) colors.primary else colors.onSurfaceVariant,
        )
      }
      Button(onManage, Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Text(stringResource(R.string.home_manage_order))
      }
    }
  }
}

@Composable
private fun OrderProgress(status: OrderStatus) {
  val steps =
      listOf(
          R.string.home_order_step_confirmation,
          R.string.home_order_step_shopping,
          R.string.home_order_step_handoff,
      )
  val current =
      when (status) {
        OrderStatus.READY_FOR_HANDOFF -> 2
        OrderStatus.ACCEPTED -> 1
        else -> 0
      }
  val activeStep = stringResource(R.string.home_order_step_current)
  val completedStep = stringResource(R.string.home_order_step_complete)
  val colors = MaterialTheme.colorScheme
  // InfiniteTransition observes the system duration scale and holds still when it is zero.
  val pulse by
      rememberInfiniteTransition(label = "current order step")
          .animateFloat(
              initialValue = .18f,
              targetValue = .42f,
              animationSpec = infiniteRepeatable(tween(STEP_PULSE_MILLIS), RepeatMode.Reverse),
              label = "step glow",
          )
  Column {
    Canvas(Modifier.fillMaxWidth().height(24.dp)) {
      val stepWidth = size.width / steps.size
      val centerY = size.height / 2
      val firstX = stepWidth / 2
      val activeX = firstX + current * stepWidth
      drawLine(
          colors.outlineVariant,
          Offset(firstX, centerY),
          Offset(size.width - firstX, centerY),
          OrderProgressTrackWidth.toPx(),
      )
      if (current > 0) {
        drawLine(
            colors.primary,
            Offset(firstX, centerY),
            Offset(activeX, centerY),
            OrderProgressTrackWidth.toPx(),
        )
      }
      steps.indices.forEach { i ->
        val point = Offset(firstX + i * stepWidth, centerY)
        drawCircle(colors.surfaceContainer, OrderProgressHaloRadius.toPx(), point)
        if (i == current)
            drawCircle(colors.primary.copy(alpha = pulse), OrderProgressGlowRadius.toPx(), point)
        drawCircle(
            if (i <= current) colors.primary else colors.outline,
            OrderProgressDotRadius.toPx(),
            point,
        )
      }
    }
    Row(Modifier.fillMaxWidth()) {
      steps.forEachIndexed { i, step ->
        Text(
            stringResource(step),
            Modifier.weight(1f).semantics {
              if (i == current) stateDescription = activeStep
              else if (i < current) stateDescription = completedStep
            },
            color = if (i == current) colors.primary else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
        )
      }
    }
  }
}

@Composable
private fun FindTripButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  FilledTonalButton(
      onClick = onClick,
      modifier = modifier.heightIn(min = 48.dp).testTag(HomeTestTags.TRIP_ACTION),
      shape = CircleShape,
      colors =
          ButtonDefaults.filledTonalButtonColors(
              containerColor = colors.surfaceContainer,
              contentColor = colors.onSurface,
          ),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
  ) {
    Icon(
        painterResource(R.drawable.ic_catalogue_search),
        null,
        Modifier.size(18.dp),
        tint = colors.primary,
    )
    Spacer(Modifier.width(8.dp))
    Text(stringResource(R.string.home_find_another_trip), textAlign = TextAlign.Center)
  }
}
