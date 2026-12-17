package com.commando.app.ui.home

// AI assistance: OpenAI Codex. Figma: 105:296, Commando — Trip published.
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.ui.components.TripItinerary
import com.commando.app.ui.navigation.NavigationTestTags
import com.commando.app.ui.trips.*
import com.commando.app.ui.trips.localizedPlaceName
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val TripPadding = 20.dp
private val TripGap = 18.dp

@Composable
internal fun HomeCurrentTrip(
    state: HomeTripUiState,
    onRetry: () -> Unit,
    onManageTrip: ((String) -> Unit)?,
    modifier: Modifier,
    progress: OwnerTripProgressState? = null,
    ordersMenu: @Composable () -> Unit = {},
) {
  if (state is HomeTripUiState.Loading || state is HomeTripUiState.Error) {
    Box(
        modifier.fillMaxSize().testTag(NavigationTestTags.HOME_SCREEN),
        contentAlignment = Alignment.Center,
    ) {
      Column(
          Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        if (state is HomeTripUiState.Loading) {
          CircularProgressIndicator(Modifier.size(48.dp).testTag(HomeTestTags.LOADING))
          Text(
              stringResource(R.string.home_trip_loading),
              textAlign = TextAlign.Center,
              style = MaterialTheme.typography.bodyMedium,
          )
        } else {
          Text(
              stringResource(R.string.home_trip_error),
              textAlign = TextAlign.Center,
              style = MaterialTheme.typography.bodyMedium,
          )
          Button(onClick = onRetry, modifier = Modifier.height(56.dp).testTag(HomeTestTags.RETRY)) {
            Text(stringResource(R.string.trips_retry))
          }
        }
      }
    }
    return
  }
  BoxWithConstraints(modifier.fillMaxSize().testTag(NavigationTestTags.HOME_SCREEN)) {
    val minimumHeight = maxHeight
    Column(
        Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .heightIn(min = minimumHeight)
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      when (state) {
        is HomeTripUiState.Content -> {
          val trip = state.trip
          Row(
              Modifier.fillMaxWidth().padding(horizontal = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
                stringResource(R.string.home_your_trip),
                Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
            )
            FilledTonalButton(
                onClick = { onManageTrip?.invoke(trip.id) },
                enabled = onManageTrip != null,
                modifier = Modifier.testTag(HomeTestTags.MANAGE_TRIP),
            ) {
              Text(stringResource(R.string.home_manage_trip))
            }
          }
          key(trip.id) { HomeTripCard(trip, progress, ordersMenu) }
        }
        HomeTripUiState.Empty -> Unit // HomeScreen renders the existing empty state.
        HomeTripUiState.Loading,
        is HomeTripUiState.Error -> Unit // Centered states render above.
      }
    }
  }
}

@Composable
private fun HomeTripCard(
    trip: Trip,
    progress: OwnerTripProgressState?,
    ordersMenu: @Composable () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val locale = LocalConfiguration.current.locales[0]
  val departure = trip.scheduledAt.atZone(ZoneId.systemDefault())
  val date =
      if (departure.toLocalDate() == LocalDate.now()) stringResource(R.string.home_trip_today)
      else
          departure.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
  Card(
      Modifier.fillMaxWidth().testTag(HomeTestTags.CURRENT_TRIP),
      shape = RoundedCornerShape(24.dp),
      colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
  ) {
    Column(
        Modifier.padding(TripPadding),
        verticalArrangement = Arrangement.spacedBy(TripGap),
    ) {
      Row(
          Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
            date,
            Modifier.weight(1f),
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium,
        )
        if (progress != null) TripStatusChip(progress.step, progress.delayed)
        else
            Surface(shape = RoundedCornerShape(16.dp), color = colors.primaryContainer) {
              Text(
                  stringResource(
                      if (trip.status == TripStatus.IN_PROGRESS) R.string.home_trip_shopping
                      else R.string.home_trip_open
                  ),
                  Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                  style = MaterialTheme.typography.labelMedium,
                  color = colors.onPrimaryContainer,
              )
            }
      }
      if (progress != null) TripProgressStepper(progress.step)
      TripItinerary(
          trip.store.name,
          localizedPlaceName(trip.handoffLocation),
          departure,
          trip.returnAt?.atZone(departure.zone),
          emphasizeStops = true,
      )
      ordersMenu()
    }
  }
}
