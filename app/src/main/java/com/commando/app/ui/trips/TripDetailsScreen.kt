package com.commando.app.ui.trips

// AI assistance: Claude Code for the incoming-orders entry point (#147), the owner's close and
// complete actions (#233) and the owner's earnings (#301).
// AI assistance: OpenAI Codex for the trip details network error (#453).
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.data.repository.ratings.RatingResult
import com.commando.app.data.repository.trips.TripError
import com.commando.app.model.ReliabilitySummary
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.ui.components.CachedDataLabel
import com.commando.app.ui.navigation.AppTestTags

/**
 * Details of the trip loaded by [viewModel]. [onAddItems] opens the catalogue (disabled when null);
 * [onViewOrders] opens the trip's incoming orders and is shown only when not null.
 * [showOwnerActions] is true only for the trip's owner and adds the close and complete actions, and
 * the earnings of [earningsViewModel] when it is not null. [ratingState] enables the creator
 * section; [onRetryRating] retries only its summary. [commandoName] is the owner's known name, or
 * null to show the generic Commando label. [reliabilityState] loads independently (null means
 * loading); [onRetryReliability] retries only reliability.
 */
@Composable
fun TripDetailsScreen(
    viewModel: TripDetailsViewModel,
    onBack: () -> Unit,
    onAddItems: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    onViewOrders: ((String) -> Unit)? = null,
    showOwnerActions: Boolean = false,
    ratingState: TripRatingUiState? = null,
    onRetryRating: () -> Unit = {},
    commandoName: String? = null,
    earningsViewModel: TripEarningsViewModel? = null,
    reliabilityState: RatingResult<ReliabilitySummary>? = null,
    onRetryReliability: () -> Unit = {},
    allowOrdering: Boolean = true,
) {
  val state by viewModel.uiState.collectAsState()
  val earnings = earningsViewModel?.uiState?.collectAsState()?.value
  val ownerControls =
      if (showOwnerActions) {
        TripOwnerControls(
            onRequestTransition = viewModel::requestTransition,
            onConfirmTransition = viewModel::confirmTransition,
            onDismissTransition = viewModel::dismissTransition,
            earnings = earnings,
            onRetryEarnings = { earningsViewModel?.refresh() },
        )
      } else null
  TripDetailsScreen(
      state,
      viewModel::retry,
      onBack,
      onAddItems,
      modifier,
      onViewOrders,
      ownerControls,
      ratingState,
      onRetryRating,
      commandoName,
      reliabilityState,
      onRetryReliability,
      allowOrdering,
  )
}

/**
 * Stateless trip details for [state]. Both actions receive the trip ID: [onAddItems] opens the
 * catalogue when [allowOrdering] is true and the trip can accept orders. [onViewOrders] opens the
 * incoming orders (hidden when null). [ownerControls] shows the owner's section when not null. Back
 * and View orders are disabled while a close or complete is being written. Optional [ratingState]
 * is independent of trip actions; [onRetryRating] reloads only ratings. [commandoName] must belong
 * to the trip owner; null uses a generic label without exposing IDs. [reliabilityState] loads
 * independently (null means loading); [onRetryReliability] retries only reliability.
 */
@Composable
fun TripDetailsScreen(
    state: TripDetailsUiState,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onAddItems: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    onViewOrders: ((String) -> Unit)? = null,
    ownerControls: TripOwnerControls? = null,
    ratingState: TripRatingUiState? = null,
    onRetryRating: () -> Unit = {},
    commandoName: String? = null,
    reliabilityState: RatingResult<ReliabilitySummary>? = null,
    onRetryReliability: () -> Unit = {},
    allowOrdering: Boolean = true,
) {
  Column(
      modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
  ) {
    // Leaving before the write commits would let My Trips reload the old status.
    val writing = (state as? TripDetailsUiState.Content)?.transitionInProgress == true
    BackHandler(enabled = writing) {}
    // Keep Back outside the scrolling body and independent of the loading result.
    TextButton(
        onClick = onBack,
        enabled = !writing,
        modifier = Modifier.padding(horizontal = 12.dp).testTag(AppTestTags.BACK_BUTTON),
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
    ) {
      Text(stringResource(R.string.trip_details_back))
    }
    Column(
        modifier =
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
      when (state) {
        TripDetailsUiState.Loading -> TripDetailsLoading()
        is TripDetailsUiState.Content -> {
          state.cachedAt?.let {
            CachedDataLabel(it)
            TripStatusBadge(state.trip)
            if (state.canRetry) TripDetailsButton(stringResource(R.string.trips_retry), onRetry)
          }
          TripDetailsContent(state.trip) {
            if (ratingState != null || commandoName != null) {
              HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
              TripRatingSummary(
                  ratingState,
                  onRetryRating,
                  commandoName,
                  reliabilityState = reliabilityState,
                  onRetryReliability = onRetryReliability,
                  showReliability = state.cachedAt == null,
              )
            }
          }
          ownerControls?.let { TripOwnerSection(state, it) }
          if (onViewOrders != null) {
            TripDetailsButton(
                text = stringResource(R.string.trip_details_view_orders),
                onClick = { onViewOrders(state.trip.id) },
                enabled = !writing,
            )
          }
          if (allowOrdering) {
            val explanation =
                when {
                  state.trip.status != TripStatus.PUBLISHED -> R.string.trip_details_ordering_closed
                  state.trip.isFull -> R.string.trip_details_ordering_full
                  state.cachedAt != null || onAddItems == null ->
                      R.string.trip_details_ordering_offline
                  else -> null
                }
            TripDetailsButton(
                text = stringResource(R.string.trip_details_add_items),
                onClick = { onAddItems?.invoke(state.trip.id) },
                enabled = explanation == null,
            )
            explanation?.let {
              Text(stringResource(it), style = MaterialTheme.typography.bodyMedium)
            }
          }
        }
        is TripDetailsUiState.Error -> {
          val notFound = state.error == TripError.NotFound
          TripDetailsError(
              message =
                  stringResource(
                      if (state.offlineUnavailable) R.string.offline_no_copy
                      else
                          when (state.error) {
                            TripError.NotFound -> R.string.trip_details_not_found
                            TripError.NetworkError -> R.string.trip_details_error_network
                            else -> R.string.trip_details_error
                          }
                  ),
              onRetry = if (notFound) null else onRetry,
          )
        }
      }
    }
  }
}

@Composable
private fun TripDetailsContent(
    trip: Trip,
    creator: @Composable () -> Unit,
) {
  val locale = LocalConfiguration.current.locales[0]
  TripDetailsCard {
    Text(
        tripStoreNames(trip),
        modifier = Modifier.semantics { heading() },
        color = MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.headlineSmall,
    )
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    TripDetailsField(
        label = stringResource(R.string.trip_details_shopping_time),
        value = formatTripDeparture(trip.scheduledAt, locale),
    )
    trip.returnAt?.let {
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
      TripDetailsField(
          label = stringResource(R.string.trip_details_return),
          value = formatTripDeparture(it, locale),
      )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    TripDetailsField(
        label = stringResource(R.string.trip_details_handoff),
        value = localizedPlaceName(trip.handoffLocation),
    )
    tripAvailability(trip)?.let {
      HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
      TripDetailsField(label = stringResource(R.string.trip_details_availability), value = it)
    }
    creator()
  }
}

@Composable
private fun TripDetailsField(label: String, value: String) {
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(
        label,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        value,
        color = MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.titleMedium,
    )
  }
}

@Composable
private fun TripDetailsLoading() {
  TripDetailsCard {
    CircularProgressIndicator(
        modifier = Modifier.align(Alignment.CenterHorizontally),
        color = MaterialTheme.colorScheme.primary,
    )
    Text(
        stringResource(R.string.trip_details_loading),
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.titleMedium,
    )
  }
}

@Composable
private fun TripDetailsError(message: String, onRetry: (() -> Unit)?) {
  TripDetailsCard {
    Text(
        message,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.titleMedium,
    )
    if (onRetry != null) {
      TripDetailsButton(stringResource(R.string.trips_retry), onRetry)
    }
  }
}

/** Bordered card that groups one part of Trip Details. */
@Composable
internal fun TripDetailsCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
  Card(
      modifier = modifier.fillMaxWidth(),
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
  ) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        content = content,
    )
  }
}

/** Full-width primary action of Trip Details. */
@Composable
internal fun TripDetailsButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
  Button(
      onClick = onClick,
      enabled = enabled,
      modifier = modifier.fillMaxWidth(),
      colors =
          ButtonDefaults.buttonColors(
              containerColor = MaterialTheme.colorScheme.primary,
              contentColor = MaterialTheme.colorScheme.onPrimary,
          ),
  ) {
    Text(text, textAlign = TextAlign.Center)
  }
}
