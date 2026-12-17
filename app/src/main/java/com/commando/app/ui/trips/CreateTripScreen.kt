package com.commando.app.ui.trips

// AI assistance: Claude Code. Layout from the Command'o Figma "Publish a trip" frames; uncertain
// publication lock (#394); uncertain and offline banners (#429).
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.data.repository.trips.TripError
import com.commando.app.model.Location
import com.commando.app.model.Trip
import com.commando.app.ui.components.isCompactHeight
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Lets a commando publish a delivery run. [onTripPublished] is called once per published trip,
 * after the confirmation has been shown, and the back action is unavailable while publishing.
 */
@Composable
fun CreateTripScreen(
    viewModel: CreateTripViewModel,
    onBack: () -> Unit,
    onTripPublished: (Trip) -> Unit,
    modifier: Modifier = Modifier,
) {
  val state by viewModel.uiState.collectAsState()
  val snackbarHostState = remember { SnackbarHostState() }
  val publishedMessage = stringResource(R.string.create_trip_published)
  val currentOnTripPublished by rememberUpdatedState(onTripPublished)
  var handledTripId by rememberSaveable { mutableStateOf<String?>(null) }
  val publishedTrip = state.publishedTrip

  LaunchedEffect(publishedTrip) {
    if (publishedTrip != null && publishedTrip.id != handledTripId) {
      // Confirm first: the callback may leave this screen, which would dismiss the snackbar.
      snackbarHostState.showSnackbar(publishedMessage)
      handledTripId = publishedTrip.id
      currentOnTripPublished(publishedTrip)
    }
  }
  // Leaving would cancel the publication, so system back is ignored while it runs.
  BackHandler(enabled = state.isPublishing) {}

  CreateTripContent(
      state = state,
      onBack = onBack,
      onStoreSelected = viewModel::toggleStore,
      onDateSelected = viewModel::setDate,
      onTimeSelected = viewModel::setTime,
      onHandoffLocationSelected = viewModel::setHandoffLocation,
      onPublish = viewModel::publish,
      onReturnTimeSelected = viewModel::setReturnTime,
      onCapacityChanged = viewModel::setCapacity,
      modifier = modifier,
      snackbarHostState = snackbarHostState,
  )
  if (state.showOverlapWarning) {
    OverlapWarningDialog(
        onPublishAnyway = viewModel::publishAnyway,
        onGoBack = viewModel::dismissOverlapWarning,
    )
  }
}

/** Warns that the trip overlaps another published one; the user may still publish it. */
@Composable
internal fun OverlapWarningDialog(
    onPublishAnyway: () -> Unit,
    onGoBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
  AlertDialog(
      onDismissRequest = onGoBack,
      modifier = modifier,
      title = { Text(stringResource(R.string.create_trip_overlap_title)) },
      text = { Text(stringResource(R.string.create_trip_overlap_message)) },
      confirmButton = {
        TextButton(
            onClick = onPublishAnyway,
            modifier = Modifier.testTag(CreateTripScreenTestTags.OVERLAP_PUBLISH_ANYWAY),
        ) {
          Text(stringResource(R.string.create_trip_overlap_publish_anyway))
        }
      },
      dismissButton = {
        TextButton(
            onClick = onGoBack,
            modifier = Modifier.testTag(CreateTripScreenTestTags.OVERLAP_GO_BACK),
        ) {
          Text(stringResource(R.string.create_trip_overlap_go_back))
        }
      },
  )
}

@Composable
fun CreateTripContent(
    state: CreateTripUiState,
    onBack: () -> Unit,
    onStoreSelected: (Location) -> Unit,
    onDateSelected: (LocalDate) -> Unit,
    onTimeSelected: (LocalTime) -> Unit,
    onHandoffLocationSelected: (Location) -> Unit,
    onPublish: () -> Unit,
    modifier: Modifier = Modifier,
    onReturnTimeSelected: (LocalTime) -> Unit = {},
    onCapacityChanged: (String) -> Unit = {},
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    today: LocalDate = LocalDate.now(),
) {
  val editable =
      !state.isPublishing && state.publishedTrip == null && !state.hasUncertainPublication
  var showDatePicker by rememberSaveable { mutableStateOf(false) }
  var showTimePicker by rememberSaveable { mutableStateOf(false) }
  var showReturnTimePicker by rememberSaveable { mutableStateOf(false) }

  Scaffold(
      modifier = modifier,
      containerColor = MaterialTheme.colorScheme.background,
      contentWindowInsets = WindowInsets(0),
      topBar = { CreateTripTopBar(backEnabled = !state.isPublishing, onBack = onBack) },
      bottomBar = { PublishBar(state, tripSummary(state, today), onPublish) },
      snackbarHost = { SnackbarHost(snackbarHostState) },
  ) { padding ->
    Column(
        modifier =
            Modifier.fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(if (isCompactHeight()) 12.dp else 16.dp),
    ) {
      Text(
          text = stringResource(R.string.create_trip_intro),
          style = tripTextStyle(14, 20),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      // One banner: the last tap's offline refusal, else the outcome. An uncertain attempt may have
      // created the trip, so it is never shown as a failure.
      when {
        state.isOffline ->
            PublishBanner(
                R.string.create_trip_offline_title,
                R.string.create_trip_offline_body,
                CreateTripScreenTestTags.OFFLINE_BANNER,
                MaterialTheme.colorScheme.secondaryContainer,
                MaterialTheme.colorScheme.onSecondaryContainer,
                R.drawable.ic_connectivity_offline,
            )
        state.hasUncertainPublication ->
            PublishBanner(
                R.string.create_trip_publish_uncertain_title,
                R.string.create_trip_publish_uncertain_body,
                CreateTripScreenTestTags.UNCERTAIN_BANNER,
                MaterialTheme.colorScheme.secondaryContainer,
                MaterialTheme.colorScheme.onSecondaryContainer,
                R.drawable.ic_trip_alert_circle,
            )
        else -> state.publishError?.let { PublishErrorBanner(it) }
      }
      FormSection(R.string.create_trip_store_label, R.drawable.ic_trip_shopping_bag) {
        StoreCards(state.stores, editable, onStoreSelected)
        FieldMessage(
            R.string.create_trip_store_helper,
            state.storeError,
            CreateTripScreenTestTags.STORE_ERROR,
        )
      }
      FormSection(R.string.create_trip_when_title, R.drawable.ic_trip_calendar) {
        DayChips(state.date, today, editable, onDateSelected) { showDatePicker = true }
        state.dateError?.let { FieldMessage(null, it, CreateTripScreenTestTags.DATE_ERROR) }
        TimeRange(
            state = state,
            enabled = editable,
            onPickTime = { showTimePicker = true },
            onPickReturnTime = { showReturnTimePicker = true },
        )
      }
      FormSection(R.string.create_trip_handoff_label, R.drawable.ic_trip_map_pin) {
        HandoffChips(state.handoffLocation, editable, onHandoffLocationSelected)
        FieldMessage(
            R.string.create_trip_handoff_helper,
            state.handoffLocationError,
            CreateTripScreenTestTags.HANDOFF_LOCATION_ERROR,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        CapacityStepper(state.capacity, state.capacityError, editable, onCapacityChanged)
      }
    }
  }

  if (showDatePicker) {
    TripDatePickerDialog(state.date, today, onDismiss = { showDatePicker = false }) {
      showDatePicker = false
      onDateSelected(it)
    }
  }
  if (showTimePicker) {
    TripTimePickerDialog(state.time, onDismiss = { showTimePicker = false }) {
      showTimePicker = false
      onTimeSelected(it)
    }
  }
  if (showReturnTimePicker) {
    TripTimePickerDialog(state.returnTime, onDismiss = { showReturnTimePicker = false }) {
      showReturnTimePicker = false
      onReturnTimeSelected(it)
    }
  }
}

internal val TimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val DayMonthFormatter = DateTimeFormatter.ofPattern("d MMM")
private val WeekdayDayMonthFormatter = DateTimeFormatter.ofPattern("EEE, d MMM")

@Composable
internal fun formatDate(date: LocalDate, today: LocalDate): String =
    when (date) {
      today -> stringResource(R.string.create_trip_date_today, date.format(DayMonthFormatter))
      today.plusDays(1) ->
          stringResource(R.string.create_trip_date_tomorrow, date.format(DayMonthFormatter))
      else -> date.format(WeekdayDayMonthFormatter)
    }

/** One line recapping the trip above the publish button, once every part of it is chosen. */
@Composable
private fun tripSummary(state: CreateTripUiState, today: LocalDate): String? {
  val date = state.date ?: return null
  val time = state.time ?: return null
  val returnTime = state.returnTime ?: return null
  val handoff = state.handoffLocation ?: return null
  if (state.stores.isEmpty()) return null
  return stringResource(
      R.string.create_trip_summary,
      state.stores.joinToString(stringResource(R.string.create_trip_summary_store_separator)) {
        it.name
      },
      formatDate(date, today),
      time.format(TimeFormatter),
      returnTime.format(TimeFormatter),
      localizedPlaceName(handoff),
  )
}

@Composable
private fun CreateTripTopBar(backEnabled: Boolean, onBack: () -> Unit) {
  Row(
      modifier =
          // AppScaffold already pads for the status bar; adding it here doubled the gap.
          Modifier.fillMaxWidth().padding(start = 16.dp, end = 24.dp, top = 12.dp, bottom = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Surface(
        onClick = onBack,
        enabled = backEnabled,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier.size(40.dp)
                .alpha(if (backEnabled) 1f else 0.5f)
                .testTag(CreateTripScreenTestTags.BACK_BUTTON),
    ) {
      Box(contentAlignment = Alignment.Center) {
        Icon(
            painter = painterResource(R.drawable.ic_trip_arrow_left),
            contentDescription = stringResource(R.string.create_trip_back),
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(24.dp),
        )
      }
    }
    Text(
        text = stringResource(R.string.create_trip_title),
        style = tripTextStyle(20, 28, FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurface,
    )
  }
}

/** Shown after a failed publication; the inputs are kept so the user can try again. */
@Composable
internal fun PublishErrorBanner(error: TripError) {
  val message =
      when (error) {
        TripError.NetworkError -> R.string.create_trip_publish_failed_network
        TripError.PermissionDenied -> R.string.create_trip_publish_failed_permission
        TripError.InvalidData -> R.string.create_trip_publish_failed_invalid
        TripError.NotFound,
        TripError.InvalidTransition,
        TripError.OrdersStillOpen,
        TripError.DuplicateName,
        TripError.Unknown -> R.string.create_trip_publish_failed_unknown
      }
  PublishBanner(
      R.string.create_trip_publish_failed_title,
      message,
      CreateTripScreenTestTags.ERROR_BANNER,
      MaterialTheme.colorScheme.errorContainer,
      MaterialTheme.colorScheme.onErrorContainer,
      R.drawable.ic_trip_alert_circle,
  )
}

/** A publication outcome, announced politely; only a definitive failure uses error colours. */
@Composable
private fun PublishBanner(
    @StringRes title: Int,
    @StringRes message: Int,
    tag: String,
    container: Color,
    content: Color,
    @DrawableRes icon: Int,
) {
  Row(
      modifier =
          Modifier.fillMaxWidth()
              .background(container, FieldShape)
              .padding(16.dp)
              .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
              .testTag(tag),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Icon(
        painter = painterResource(icon),
        contentDescription = null,
        tint = content,
        modifier = Modifier.size(24.dp),
    )
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
          text = stringResource(title),
          style = tripTextStyle(14, 20, FontWeight.Bold),
          color = content,
      )
      Text(
          text = stringResource(message),
          style = tripTextStyle(13, 18),
          color = content,
      )
    }
  }
}

/**
 * The bottom bar: the trip [summary] when complete, then "Publish trip", a spinner while
 * publishing, and "Try again" after a failure.
 */
@Composable
internal fun PublishBar(state: CreateTripUiState, summary: String? = null, onPublish: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val compact = isCompactHeight()
  val publishing = state.isPublishing
  Column(
      // AppScaffold already pads for the navigation bar; compact phones also trim the margins.
      Modifier.fillMaxWidth()
          .background(colors.background)
          .padding(
              start = 24.dp,
              end = 24.dp,
              top = if (compact) 8.dp else 12.dp,
              bottom = if (compact) 12.dp else 28.dp,
          ),
      verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    summary?.let {
      Text(
          it,
          style = tripTextStyle(12, 16, FontWeight.Medium),
          color = colors.onSurfaceVariant,
          textAlign = TextAlign.Center,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.fillMaxWidth().testTag(CreateTripScreenTestTags.PUBLISH_SUMMARY),
      )
    }
    Button(
        onClick = onPublish,
        enabled = state.canPublish,
        shape = CircleShape,
        elevation = null,
        contentPadding = PaddingValues(horizontal = 24.dp),
        colors =
            ButtonDefaults.buttonColors(
                containerColor = colors.primary,
                contentColor = colors.onPrimary,
                disabledContainerColor =
                    if (publishing) colors.primaryContainer else colors.surfaceContainerHigh,
                disabledContentColor =
                    if (publishing) colors.onPrimaryContainer else colors.onSurfaceVariant,
            ),
        modifier =
            Modifier.fillMaxWidth()
                .height(56.dp)
                .shadow(
                    elevation = if (state.canPublish) 12.dp else 0.dp,
                    shape = CircleShape,
                    ambientColor = colors.primary,
                    spotColor = colors.primary,
                )
                .testTag(CreateTripScreenTestTags.PUBLISH_BUTTON),
    ) {
      if (publishing) {
        CircularProgressIndicator(
            color = colors.onPrimaryContainer,
            strokeWidth = 2.dp,
            modifier = Modifier.size(24.dp).testTag(CreateTripScreenTestTags.PUBLISH_PROGRESS),
        )
        Spacer(Modifier.width(10.dp))
      }
      val label =
          when {
            publishing -> R.string.create_trip_publishing
            state.publishError != null || state.hasUncertainPublication || state.isOffline ->
                R.string.create_trip_retry
            else -> R.string.create_trip_publish
          }
      Text(stringResource(label), style = tripTextStyle(16, 24, FontWeight.Bold))
    }
  }
}
