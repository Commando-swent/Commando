package com.commando.app.ui.trips

// AI assistance: Claude Code.
// AI assistance: OpenAI Codex for available-trip card hierarchy and theme-based store accents
// (#466).
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.CriteriaProblem
import com.commando.app.model.HANDOFF_RADIUS_METERS
import com.commando.app.model.Location
import com.commando.app.model.Trip
import com.commando.app.model.TripSearchCriteria
import com.commando.app.model.TripStatus
import com.commando.app.model.storeIdFor
import com.commando.app.ui.catalogue.chainName
import com.commando.app.ui.navigation.NavigationTestTags
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private val runsBackground = Color(0xFF161B12)
private val runsSurfaceContainer = Color(0xFF252E1D)
private val runsOutlineVariant = Color(0xFF3F4A33)
private val runsText = Color(0xFFF4F2E6)
private val runsMuted = Color(0xFFC3C9B2)
private val runsAccent = Color(0xFFB9E48A)
private val runsOnAccent = Color(0xFF17240A)

// Keep card content inset and separated while allowing rows and badges to grow with font size.
private val tripCardPadding = 16.dp
private val tripCardSpacing = 12.dp
private val tripCardInlineSpacing = 8.dp
private val tripCardIconSize = 20.dp
private val tripCardBadgeMinSize = 40.dp

object AvailableTripsScreenTestTags {
  const val LOCATION_FIELD = "availableTripsLocationField"
  const val CLEAR_LOCATION = "availableTripsClearLocation"
  const val NO_MATCHES = "availableTripsNoMatches"
  const val LOADING = "availableTripsLoading"
  const val EMPTY = "availableTripsEmpty"
  const val ERROR = "availableTripsError"
  const val RETRY = "availableTripsRetry"
  const val INVALID_CRITERIA = "availableTripsInvalidCriteria"

  fun tripCard(tripId: String) = "availableTripsTripCard_$tripId"
}

/** Displays discovery state from [viewModel] and reports the selected trip's exact ID. */
@Composable
fun AvailableTripsScreen(
    viewModel: AvailableTripsViewModel,
    onTripSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenMap: (() -> Unit)? = null,
    selectedPoint: Location? = null,
    points: List<Location> = emptyList(),
    onSelectPoint: (Location) -> Unit = {},
    onClearPoint: () -> Unit = {},
    criteria: TripSearchCriteria? = null,
    onCriteriaChange: (TripSearchCriteria) -> Unit = {},
    onClearCriteria: () -> Unit = {},
    presets: (@Composable () -> Unit)? = null,
) {
  val state by viewModel.uiState.collectAsState()
  AvailableTripsScreen(
      state,
      viewModel::retry,
      onTripSelected,
      modifier,
      onOpenMap,
      selectedPoint,
      points,
      onSelectPoint,
      onClearPoint,
      criteria,
      onCriteriaChange,
      onClearCriteria,
      presets = presets,
  )
}

/**
 * Stateless available-trips list. Search controls are shown only when [criteria] is non-null; the
 * owner keeps the criteria (session-scoped) and applies [onCriteriaChange] / [onClearCriteria].
 */
@Composable
fun AvailableTripsScreen(
    state: AvailableTripsUiState,
    onRetry: () -> Unit,
    onTripSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenMap: (() -> Unit)? = null,
    selectedPoint: Location? = null,
    points: List<Location> = emptyList(),
    onSelectPoint: (Location) -> Unit = {},
    onClearPoint: () -> Unit = {},
    criteria: TripSearchCriteria? = null,
    onCriteriaChange: (TripSearchCriteria) -> Unit = {},
    onClearCriteria: () -> Unit = {},
    presets: (@Composable () -> Unit)? = null,
    today: LocalDate = LocalDate.now(),
) {
  var mapButtonHeight by remember { mutableIntStateOf(0) }
  val mapClearance =
      if (onOpenMap == null) 0.dp
      else with(LocalDensity.current) { mapButtonHeight.toDp().coerceAtLeast(56.dp) + 20.dp }
  Box(modifier.fillMaxSize().background(runsBackground)) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding =
            PaddingValues(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 20.dp + mapClearance),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        Text(
            stringResource(R.string.trips_title),
            modifier = Modifier.semantics { heading() },
            color = runsText,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
      }
      if (points.isNotEmpty()) {
        item {
          LocationPickerField(
              label = R.string.trips_location_label,
              icon = R.drawable.ic_trip_map_pin,
              selected = selectedPoint,
              options = points,
              placeholder = R.string.trips_location_placeholder,
              helper = R.string.trips_location_helper,
              helperArgs =
                  if (selectedPoint == null) emptyList() else listOf(HANDOFF_RADIUS_METERS.toInt()),
              error = null,
              enabled = true,
              onSelected = onSelectPoint,
              tag = AvailableTripsScreenTestTags.LOCATION_FIELD,
              errorTag = "",
              compact = true,
          )
        }
        if (selectedPoint != null) {
          item {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
              TextButton(
                  onClick = onClearPoint,
                  modifier = Modifier.testTag(AvailableTripsScreenTestTags.CLEAR_LOCATION),
              ) {
                Text(stringResource(R.string.trips_location_clear), color = runsAccent)
              }
            }
          }
        }
      }
      criteria?.let {
        item {
          TripSearchControls(
              criteria = it,
              onCriteriaChange = onCriteriaChange,
              onClear = onClearCriteria,
              distanceAvailable = selectedPoint != null,
              today = today,
              labelColor = runsMuted,
              presets = presets,
          )
        }
      }
      when (state) {
        AvailableTripsUiState.Loading ->
            item {
              val loading = stringResource(R.string.trips_loading)
              Column(
                  Modifier.testTag(AvailableTripsScreenTestTags.LOADING).semantics {
                    contentDescription = loading
                  },
                  verticalArrangement = Arrangement.spacedBy(12.dp),
              ) {
                repeat(4) {
                  Card(
                      modifier = Modifier.fillMaxWidth().height(104.dp),
                      shape = RoundedCornerShape(16.dp),
                      colors = CardDefaults.cardColors(containerColor = runsSurfaceContainer),
                      border = BorderStroke(1.dp, runsOutlineVariant),
                  ) {}
                }
              }
            }
        is AvailableTripsUiState.Content ->
            items(state.trips, key = Trip::id) { trip ->
              TripCard(trip) { onTripSelected(trip.id) }
            }
        AvailableTripsUiState.Empty ->
            item {
              TripStatusCard(
                  stringResource(R.string.trips_empty),
                  Modifier.testTag(AvailableTripsScreenTestTags.EMPTY),
              )
            }
        is AvailableTripsUiState.NoMatches ->
            item {
              TripStatusCard(
                  noMatchesMessage(state.location),
                  modifier = Modifier.testTag(AvailableTripsScreenTestTags.NO_MATCHES),
              )
            }
        is AvailableTripsUiState.InvalidCriteria ->
            item {
              TripStatusCard(
                  criteriaProblemMessage(state.problem),
                  Modifier.testTag(AvailableTripsScreenTestTags.INVALID_CRITERIA),
              )
            }
        is AvailableTripsUiState.Error ->
            item {
              TripStatusCard(
                  stringResource(R.string.trips_error),
                  Modifier.testTag(AvailableTripsScreenTestTags.ERROR),
                  onRetry = onRetry,
              )
            }
      }
    }
    if (onOpenMap != null) {
      ExtendedFloatingActionButton(
          onClick = onOpenMap,
          icon = { Icon(painterResource(R.drawable.ic_campus_map), null, Modifier.size(20.dp)) },
          text = { Text(stringResource(R.string.nav_map)) },
          modifier =
              Modifier.align(Alignment.BottomEnd)
                  .padding(end = 20.dp, bottom = 20.dp)
                  .onSizeChanged { mapButtonHeight = it.height }
                  .testTag(NavigationTestTags.OPEN_MAP),
          shape = CircleShape,
          containerColor = MaterialTheme.colorScheme.primary,
          contentColor = MaterialTheme.colorScheme.onPrimary,
      )
    }
  }
}

@Composable
private fun TripCard(trip: Trip, onClick: () -> Unit) {
  val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
  val departure = formatTripDeparture(trip.scheduledAt, locale)
  val colors = MaterialTheme.colorScheme
  val storeId = storeIdFor(trip.store.name)
  // App palette accents, not official brand colors; unresolved names keep a neutral badge.
  val (badgeColor, badgeContentColor) =
      when (storeId) {
        "migros" -> colors.primary to colors.onPrimary
        "coop" -> colors.secondaryContainer to colors.onSecondaryContainer
        else -> colors.surfaceContainerHigh to colors.onSurfaceVariant
      }
  Card(
      onClick = onClick,
      modifier = Modifier.fillMaxWidth().testTag(AvailableTripsScreenTestTags.tripCard(trip.id)),
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
      border = BorderStroke(1.dp, colors.outlineVariant),
  ) {
    Column(
        Modifier.fillMaxWidth().padding(tripCardPadding),
        verticalArrangement = Arrangement.spacedBy(tripCardSpacing),
    ) {
      Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(tripCardInlineSpacing),
      ) {
        Box(
            Modifier.defaultMinSize(
                    minWidth = tripCardBadgeMinSize,
                    minHeight = tripCardBadgeMinSize,
                )
                .background(badgeColor, CircleShape)
                .padding(tripCardInlineSpacing)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
          when (storeId) {
            "migros",
            "coop" ->
                Text(
                    storeId.take(1).uppercase(Locale.ROOT),
                    color = badgeContentColor,
                    style = MaterialTheme.typography.labelLarge,
                )
            else ->
                Icon(
                    painterResource(R.drawable.ic_trip_shopping_bag),
                    contentDescription = null,
                    modifier = Modifier.size(tripCardIconSize),
                    tint = badgeContentColor,
                )
          }
        }
        Text(
            tripStoreNames(trip),
            modifier = Modifier.weight(1f),
            color = colors.onSurface,
            style = MaterialTheme.typography.titleMedium,
        )
      }
      TripCardDetail(
          icon = R.drawable.ic_trip_calendar,
          text = stringResource(R.string.trips_departure, departure),
          color = colors.primary,
          style = MaterialTheme.typography.labelLarge,
      )
      trip.returnAt?.let {
        TripCardDetail(
            icon = R.drawable.ic_trip_clock,
            text = stringResource(R.string.trips_return, formatTripDeparture(it, locale)),
            color = colors.onSurface,
            style = MaterialTheme.typography.bodyMedium,
        )
      }
      TripCardDetail(
          icon = R.drawable.ic_trip_map_pin,
          text = stringResource(R.string.trips_handoff, localizedPlaceName(trip.handoffLocation)),
          color = colors.onSurface,
          style = MaterialTheme.typography.bodyMedium,
      )
      tripAvailability(trip)?.let {
        TripCardDetail(
            icon = R.drawable.ic_trip_shopping_bag,
            text = it,
            color = if (trip.isFull) colors.error else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge,
        )
      }
    }
  }
}

/** The trip's named store, then each other chain it visits, as shown on cards and details. */
internal fun tripStoreNames(trip: Trip): String =
    (listOf(trip.store.name) + trip.storeIds.drop(1).map(::chainName)).joinToString(", ")

/**
 * Closed, full or places-left copy for [trip]; null for an open legacy trip, which has no limit.
 * Informational only: acceptance re-checks capacity in its own transaction.
 */
@Composable
internal fun tripAvailability(trip: Trip): String? {
  val remaining = trip.remainingCapacity
  return when {
    trip.status != TripStatus.PUBLISHED -> stringResource(R.string.trips_closed)
    remaining == 0 -> stringResource(R.string.trips_full)
    remaining != null -> pluralStringResource(R.plurals.trips_places_left, remaining, remaining)
    else -> null
  }
}

/** Keeps each distinguishing value beside its decorative icon without restricting text height. */
@Composable
private fun TripCardDetail(@DrawableRes icon: Int, text: String, color: Color, style: TextStyle) {
  Row(horizontalArrangement = Arrangement.spacedBy(tripCardInlineSpacing)) {
    Icon(
        painterResource(icon),
        contentDescription = null,
        modifier = Modifier.size(tripCardIconSize),
        tint = color,
    )
    Text(text, modifier = Modifier.weight(1f), color = color, style = style)
  }
}

@Composable
private fun TripStatusCard(
    message: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
) {
  Card(
      modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = runsSurfaceContainer),
      border = BorderStroke(1.dp, runsOutlineVariant),
  ) {
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(min = 280.dp).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
    ) {
      Box(
          Modifier.size(64.dp).background(runsAccent, CircleShape),
          contentAlignment = Alignment.Center,
      ) {
        if (onRetry != null) {
          Text(
              "!",
              modifier = Modifier.clearAndSetSemantics {},
              color = runsOnAccent,
              style = MaterialTheme.typography.headlineMedium,
          )
        } else {
          Canvas(Modifier.size(28.dp)) {
            val stroke = Stroke(width = 1.5.dp.toPx())
            drawRoundRect(
                runsOnAccent,
                topLeft = Offset(size.width * 0.15f, size.height * 0.3f),
                size = Size(size.width * 0.7f, size.height * 0.6f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()),
                style = stroke,
            )
            drawArc(
                runsOnAccent,
                180f,
                180f,
                false,
                topLeft = Offset(size.width * 0.3f, size.height * 0.1f),
                size = Size(size.width * 0.4f, size.height * 0.4f),
                style = stroke,
            )
          }
        }
      }
      Text(
          message,
          color = runsText,
          style = MaterialTheme.typography.titleMedium,
          textAlign = TextAlign.Center,
      )
      if (onRetry != null) {
        Button(
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth().testTag(AvailableTripsScreenTestTags.RETRY),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = runsAccent,
                    contentColor = runsOnAccent,
                ),
        ) {
          Text(stringResource(R.string.trips_retry))
        }
      }
    }
  }
}

/** Presents the same instant in the device zone; explicit inputs allow deterministic tests. */
internal fun formatTripDeparture(
    instant: Instant,
    locale: Locale = Locale.getDefault(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(locale)
        .withZone(zoneId)
        .format(instant)

/** No-match copy shared by list and map: names the point only when it alone filtered trips out. */
@Composable
internal fun noMatchesMessage(location: Location?): String =
    location?.let { stringResource(R.string.trips_no_matches, localizedPlaceName(it)) }
        ?: stringResource(R.string.trips_no_matches_filters)

/** Copy for search criteria that cannot match any upcoming trip, shared by list and map. */
@Composable
internal fun criteriaProblemMessage(problem: CriteriaProblem): String =
    stringResource(
        when (problem) {
          CriteriaProblem.INVALID_RANGE -> R.string.trips_range_invalid
          CriteriaProblem.EXPIRED_RANGE -> R.string.trips_range_expired
        }
    )
