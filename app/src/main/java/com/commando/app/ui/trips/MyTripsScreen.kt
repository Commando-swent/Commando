package com.commando.app.ui.trips

// AI assistance: Claude Code.
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.ui.components.SkeletonCard
import com.commando.app.ui.components.StateCard
import com.commando.app.ui.components.TripDepartureRow

object MyTripsTestTags {
  const val SCREEN = "my_trips_screen"
  const val LOADING = "my_trips_loading"
  const val EMPTY = "my_trips_empty"
  const val ERROR = "my_trips_error"
  const val RETRY = "my_trips_retry"
  const val PUBLISH_TRIP = "my_trips_publish_trip"
  const val TRIP_CARD_PREFIX = "my_trips_card_"
  const val STATUS_PREFIX = "my_trips_status_"
  const val PAST_HEADER = "my_trips_past_header"
}

@Composable
fun MyTripsScreen(
    viewModel: MyTripsViewModel,
    onTripSelected: (String) -> Unit,
    onPublishTrip: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val state by viewModel.uiState.collectAsState()
  MyTripsScreen(state, viewModel::retry, onTripSelected, onPublishTrip, modifier)
}

@Composable
fun MyTripsScreen(
    state: MyTripsUiState,
    onRetry: () -> Unit,
    onTripSelected: (String) -> Unit,
    onPublishTrip: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  Column(
      modifier
          .fillMaxSize()
          .background(colors.background)
          .testTag(MyTripsTestTags.SCREEN)
          .padding(horizontal = 20.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Column(Modifier.padding(start = 4.dp, top = 16.dp)) {
      Text(
          stringResource(R.string.my_trips_title),
          color = colors.onBackground,
          style = MaterialTheme.typography.headlineMedium,
      )
      Text(
          stringResource(R.string.my_trips_subtitle),
          color = colors.onSurfaceVariant,
          style = MaterialTheme.typography.bodySmall,
      )
    }
    when (state) {
      MyTripsUiState.Loading -> {
        val loading = stringResource(R.string.my_trips_loading)
        Column(
            Modifier.testTag(MyTripsTestTags.LOADING).semantics { contentDescription = loading },
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
          repeat(3) { SkeletonCard() }
        }
      }
      is MyTripsUiState.Content ->
          LazyColumn(
              modifier = Modifier.weight(1f).fillMaxWidth(),
              verticalArrangement = Arrangement.spacedBy(14.dp),
          ) {
            // The view model orders active trips first, so the history follows them.
            val (past, active) = state.trips.partition(state::isPast)
            items(active, key = Trip::id) { trip -> TripCard(trip) { onTripSelected(trip.id) } }
            if (past.isNotEmpty()) {
              item(key = MyTripsTestTags.PAST_HEADER) {
                Text(
                    stringResource(R.string.my_trips_past_title),
                    modifier =
                        Modifier.padding(start = 4.dp, top = 8.dp)
                            .testTag(MyTripsTestTags.PAST_HEADER)
                            .semantics { heading() },
                    color = colors.onBackground,
                    style = MaterialTheme.typography.titleMedium,
                )
              }
              items(past, key = Trip::id) { trip ->
                TripCard(trip, overdue = trip.id in state.overdueTripIds) {
                  onTripSelected(trip.id)
                }
              }
            }
          }
      MyTripsUiState.Empty ->
          StateCard(
              tag = MyTripsTestTags.EMPTY,
              icon = R.drawable.ic_trip_shopping_bag,
              message = stringResource(R.string.my_trips_empty),
              action = stringResource(R.string.my_trips_publish),
              actionTag = MyTripsTestTags.PUBLISH_TRIP,
              onAction = onPublishTrip,
          )
      is MyTripsUiState.Error ->
          StateCard(
              tag = MyTripsTestTags.ERROR,
              icon = R.drawable.ic_trip_alert_circle,
              message = stringResource(R.string.my_trips_error),
              action = stringResource(R.string.my_trips_retry),
              actionTag = MyTripsTestTags.RETRY,
              onAction = onRetry,
          )
    }
    if (state is MyTripsUiState.Content) {
      ExtendedFloatingActionButton(
          onClick = onPublishTrip,
          modifier =
              Modifier.align(Alignment.End)
                  .padding(bottom = 12.dp)
                  .testTag(MyTripsTestTags.PUBLISH_TRIP),
          containerColor = colors.primary,
          contentColor = colors.onPrimary,
      ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text("+", Modifier.clearAndSetSemantics {})
          Text(stringResource(R.string.my_trips_publish))
        }
      }
    }
  }
}

@Composable
private fun TripCard(trip: Trip, overdue: Boolean = false, onClick: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Card(
      onClick = onClick,
      modifier = Modifier.fillMaxWidth().testTag(MyTripsTestTags.TRIP_CARD_PREFIX + trip.id),
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
      border = BorderStroke(1.dp, colors.outlineVariant),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
            painterResource(R.drawable.ic_trip_shopping_bag),
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = colors.onSurfaceVariant,
        )
        Text(
            trip.store.name,
            modifier = Modifier.weight(1f),
            color = colors.onSurface,
            style = MaterialTheme.typography.titleMedium,
        )
        Text("›", Modifier.clearAndSetSemantics {}, color = colors.onSurfaceVariant)
      }
      TripStatusBadge(trip, overdue = overdue)
      TripDepartureRow(trip.scheduledAt)
      Text(
          stringResource(R.string.my_trips_handoff, localizedPlaceName(trip.handoffLocation)),
          color = colors.onSurfaceVariant,
          style = MaterialTheme.typography.bodySmall,
      )
    }
  }
}

/** Shows the stored status; closed trips use a muted style, as in the Figma. */
@Composable
internal fun TripStatusBadge(trip: Trip, overdue: Boolean = false) {
  val colors = MaterialTheme.colorScheme
  val (label, active) =
      when (trip.status) {
        TripStatus.PUBLISHED ->
            if (overdue) R.string.my_trips_status_window_ended to false
            else R.string.my_trips_status_published to true
        TripStatus.IN_PROGRESS -> R.string.my_trips_status_in_progress to true
        TripStatus.COMPLETED -> R.string.my_trips_status_completed to false
        TripStatus.CANCELLED -> R.string.my_trips_status_cancelled to false
      }
  Text(
      stringResource(label),
      Modifier.testTag(MyTripsTestTags.STATUS_PREFIX + trip.id)
          .background(
              if (active) colors.secondaryContainer else colors.surfaceContainerHigh,
              CircleShape,
          )
          .border(1.dp, colors.outline, CircleShape)
          .padding(horizontal = 10.dp, vertical = 2.dp),
      color = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant,
      style = MaterialTheme.typography.labelSmall,
  )
}
