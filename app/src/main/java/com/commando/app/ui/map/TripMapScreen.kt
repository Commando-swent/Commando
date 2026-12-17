package com.commando.app.ui.map

// AI assistance: OpenAI Codex. Layout: Figma 424:2112, 424:2408 and 424:3648–424:3917.
// Claude Code (search feedback states).
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.commando.app.R
import com.commando.app.data.location.DeviceLocationResult
import com.commando.app.model.CommandoPosition
import com.commando.app.model.DeviceLocation
import com.commando.app.model.HANDOFF_RADIUS_METERS
import com.commando.app.model.Location
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.model.canIdentifyNearbyTrips
import com.commando.app.model.distanceMeters
import com.commando.app.model.distanceTo
import com.commando.app.model.hasValidCoordinates
import com.commando.app.model.nearbyTrips
import com.commando.app.ui.components.formatTripTime
import com.commando.app.ui.home.HomeOrderUpdate
import com.commando.app.ui.trips.localizedPlaceName
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Geographic extent shared by the bundled drawing and the marker projection. */
internal val CAMPUS_MAP_PROJECTION = CampusMapProjection(46.516, 46.526, 6.559, 6.573)

private const val ZOOM_STEP = 1.5f
private val MAP_VIEWPORT_CENTER = MapPosition(.5, .5)

/** Full-viewport map with the Figma header, list/map switch and floating trip/state cards. */
@Composable
fun TripMapScreen(
    state: TripMapUiState,
    onRefresh: () -> Unit,
    onSelectTrip: (String) -> Unit,
    onClearSelection: () -> Unit,
    onTripDetails: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    selectedPoint: Location? = null,
    onClearPoint: () -> Unit = {},
    locationState: MapLocationUiState = MapLocationUiState.Idle,
    onLocate: (() -> Unit)? = null,
    tracking: OrderTrackingState? = null,
    liveState: LiveMapState? = null,
    onOrderDetails: (String) -> Unit = {},
    mapSurface: (@Composable (Modifier) -> Unit)? = null,
    mapMode: LiveMapMode? = null,
    onMapModeChange: ((LiveMapMode) -> Unit)? = null,
    focusedOrderId: String? = null,
    orderUpdates: Map<String, HomeOrderUpdate> = emptyMap(),
    ownerTrip: Trip? = null,
    ownerDestination: Location? = null,
    ownerHeader: (@Composable () -> Unit)? = null,
    ownerControls: (@Composable () -> Unit)? = null,
) {
  val liveContent = liveState as? LiveMapState.Content
  val mainMap = onMapModeChange != null || ownerControls != null
  var focusRequested by rememberSaveable(focusedOrderId) { mutableStateOf(focusedOrderId != null) }
  var focusCentered by rememberSaveable(focusedOrderId) { mutableStateOf(false) }
  var selectedOwner by rememberSaveable { mutableStateOf<String?>(null) }
  var discoverySelection by rememberSaveable { mutableStateOf<List<String>>(arrayListOf()) }
  val selection =
      mapPeopleSelection(
          liveContent,
          discoverySelection,
          selectedOwner,
          focusedOrderId.takeIf { focusRequested },
      )
  val discoveryPeople = selection.discoveryPeople
  val selectedDiscovery = selection.selectedDiscovery
  val focusedPerson = selection.focusedPerson
  val selectedPerson = selection.selectedPerson
  val showLiveSummary = discoveryPeople.isEmpty()
  val visibleSelection = selectedDiscovery.firstOrNull()?.ownerId ?: selectedPerson?.ownerId
  ClearMissingPeopleSelection(
      liveContent,
      selectedOwner,
      selectedDiscovery.isEmpty(),
      discoverySelection.isEmpty(),
      clearOwner = { selectedOwner = null },
      clearDiscovery = { discoverySelection = arrayListOf() },
  )
  val trackingPresentation = rememberTrackingPresentation(tracking)
  val trackedFix = trackingPresentation?.fix
  val content = state as? TripMapUiState.Content
  val groups = remember(content?.trips) { content?.markerGroups.orEmpty() }
  val snackbar = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val locationMessage = stringResource(R.string.trip_map_location_unavailable)
  val resolvedLocation = locationState as? MapLocationUiState.Resolved
  val fix = (resolvedLocation?.result as? DeviceLocationResult.Available)?.location
  val endpoints =
      mapRouteEndpoints(
          ownerTrip,
          ownerDestination,
          fix,
          liveContent,
          selectedPerson,
          focusedOrderId.takeIf { focusRequested },
      )
  val route = rememberCampusRoute(endpoints.start, endpoints.end)
  BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
    var camera by
        rememberSaveable(stateSaver = MapCamera.Saver) {
          val initial =
              if (mapSurface == null) MapCamera.centeredAt(MapPosition(.5, .5), INITIAL_CAMPUS_ZOOM)
              else MapCamera()
          mutableStateOf(initial)
        }
    var showRelief by rememberSaveable { mutableStateOf(false) }
    var heading by rememberSaveable { mutableFloatStateOf(0f) }
    var tilt by rememberSaveable { mutableFloatStateOf(DEFAULT_CAMPUS_TILT) }
    val viewport =
        screenViewport(
            camera,
            maxWidth.value.toDouble() / maxHeight.value,
            mapSurface == null,
            showRelief,
            heading,
            tilt,
        )
    fun moveCamera(
        start: MapPosition,
        end: MapPosition,
        zoom: Float,
        nextHeading: Float,
        nextTilt: Float,
    ) {
      val current = viewport.copy(camera = camera, heading = heading, tilt = tilt)
      val next = current.copy(heading = nextHeading, tilt = nextTilt)
      camera = current.gesture(start, end, zoom, next)
      heading = nextHeading
      tilt = nextTilt
    }
    val focusPoint = focusedPerson?.position?.campusPosition()
    LaunchedEffect(focusPoint, focusRequested) {
      if (focusRequested && !focusCentered && focusPoint != null) {
        camera = viewport.centeredAt(focusPoint, camera.zoom)
        focusCentered = true
      }
    }
    CenterTrackingPosition(trackedFix) { camera = viewport.centeredAt(it, LOCATION_CAMERA_ZOOM) }
    CenterDevicePosition(fix, resolvedLocation?.recenter == true) { point ->
      camera = viewport.centeredAt(point, camera.zoom)
    }
    val nearby =
        remember(content?.trips, fix) {
          fix?.let { nearbyTrips(content?.trips.orEmpty(), it) }.orEmpty()
        }
    MapLocationFeedbackEffect(locationState, mainMap, resolvedLocation?.recenter == true, snackbar)
    val uri = LocalUriHandler.current
    val density = LocalDensity.current
    var viewportBounds by remember { mutableStateOf(Rect.Zero) }
    var controlsBounds by remember { mutableStateOf(Rect.Zero) }
    var railBounds by remember(mainMap) { mutableStateOf(Rect.Zero) }
    var summaryBounds by remember(tracking != null, liveState != null) { mutableStateOf(Rect.Zero) }
    LaunchedEffect(showLiveSummary) { if (!showLiveSummary) summaryBounds = Rect.Zero }
    var attributionBounds by remember(content?.selectedTrip) { mutableStateOf(Rect.Zero) }
    var selectorBounds by
        remember(groups, viewportBounds, controlsBounds, viewport) { mutableStateOf(Rect.Zero) }
    val markerBounds = remember(groups, viewport) { mutableStateMapOf<String, Rect>() }

    val showLocateWithCard = maxHeight >= 400.dp
    val controlsHeight = with(density) { controlsBounds.height.toDp() }
    val cardLimit = (maxHeight - controlsHeight - 32.dp).coerceAtLeast(0.dp)
    val liveCardLimit = (maxHeight * .34f).coerceAtMost(cardLimit)
    val onLocationUnavailable: () -> Unit = {
      scope.launch { snackbar.showSnackbar(locationMessage) }
    }
    val locate: @Composable () -> Unit = {
      MapLocateAction(locationState, onLocate, onLocationUnavailable)
    }
    MapTripCanvas(
        groups,
        content?.selectedTripId,
        selectedPoint,
        onSelectTrip,
        mapSurface,
        fix,
        viewport,
        { start, end, zoom, rotation, tiltDelta ->
          val nextHeading = if (showRelief) ((heading + rotation + 540f) % 360f) - 180f else heading
          val nextTilt = (tilt + tiltDelta).coerceIn(0f, MAX_CAMPUS_TILT)
          moveCamera(start, end, zoom, nextHeading, nextTilt)
        },
        onViewportBounds = { viewportBounds = it },
        labelOcclusions =
            markerLabelOcclusions(
                (listOf(
                        controlsBounds,
                        railBounds,
                        summaryBounds,
                        attributionBounds,
                        selectorBounds,
                    ) + markerBounds.values)
                    .filterNot { it.isEmpty },
                viewportBounds,
            ),
        trackedPosition = trackedFix,
        route = route,
        liveCommandos = liveContent?.commandos.orEmpty(),
        showMarkerStatus = mainMap && liveContent?.mode == LiveMapMode.TRACKING,
        showHandoffMarkers = liveContent?.mode == LiveMapMode.DISCOVERY,
        onSelectCommando = { owners ->
          if (liveContent?.mode == LiveMapMode.DISCOVERY) {
            discoverySelection = ArrayList(owners)
          } else {
            focusRequested = false
            selectedOwner = owners.firstOrNull()
          }
        },
        selectedOwner = visibleSelection,
    ) { id, bounds ->
      markerBounds[id] = bounds
    }
    Box(
        Modifier.fillMaxWidth()
            .height(140.dp)
            .background(
                Brush.verticalGradient(
                    listOf(
                        MaterialTheme.colorScheme.background.copy(alpha = .56f),
                        Color.Transparent,
                    )
                )
            )
    )
    val visibleMode = mapMode ?: liveContent?.mode
    val zoomOut: @Composable () -> Unit = {
      MapZoomButton(
          R.drawable.ic_catalogue_minus,
          R.string.trip_map_zoom_out,
          camera.zoom > MIN_CAMERA_ZOOM,
          { camera = viewport.gesture(MAP_VIEWPORT_CENTER, MAP_VIEWPORT_CENTER, 1 / ZOOM_STEP) },
          Modifier.testTag(TripMapTestTags.ZOOM_OUT),
      )
    }
    val zoomIn: @Composable () -> Unit = {
      MapZoomButton(
          R.drawable.ic_catalogue_plus,
          R.string.trip_map_zoom_in,
          camera.zoom < MAX_CAMERA_ZOOM,
          { camera = viewport.gesture(MAP_VIEWPORT_CENTER, MAP_VIEWPORT_CENTER, ZOOM_STEP) },
          Modifier.testTag(TripMapTestTags.ZOOM_IN),
      )
    }
    val reliefToggle: @Composable () -> Unit = {
      MapReliefToggle(showRelief, compact = mainMap) { enabled ->
        showRelief = enabled
        if (!enabled) {
          heading = 0f
          tilt = DEFAULT_CAMPUS_TILT
        }
      }
    }
    if (ownerControls == null)
        MapScreenHeader(
            state,
            liveState,
            visibleMode,
            onMapModeChange?.let { changeMode ->
              { mode ->
                if (mode != visibleMode) {
                  focusRequested = false
                  selectedOwner = null
                  discoverySelection = arrayListOf()
                  changeMode(mode)
                }
              }
            },
            mapHeaderSubtitle(
                state,
                liveState,
                visibleMode,
                trackingPresentation,
                fix,
                nearby.size,
            ),
            onBack,
            onRefresh,
            tracking != null,
            trackingPresentation?.canRetry != true,
            fix,
            selectedPoint,
            onClearPoint,
            mapSurface == null,
            zoomOut,
            zoomIn,
            reliefToggle,
            Modifier.fillMaxWidth().padding(16.dp).onGloballyPositioned {
              controlsBounds = it.boundsInRoot()
            },
        )
    if (ownerControls != null) {
      OwnerMapOverlays(
          ownerControls,
          ownerHeader,
          route.isNotEmpty(),
          endpoints.preview,
          maxHeight,
      ) {
        summaryBounds = it
      }
    }
    if (mainMap) {
      MapActionRail(
          vertical = maxHeight >= 410.dp,
          showCampusControls = mapSurface == null,
          onLocate = onLocate ?: onLocationUnavailable,
          locationLoading = locationState == MapLocationUiState.Loading,
          selectedPosition =
              selectedPerson?.position?.campusPosition().takeIf {
                liveContent?.mode == LiveMapMode.TRACKING
              },
          onRecenter = { position -> camera = viewport.centeredAt(position, camera.zoom) },
          zoomOut = zoomOut,
          zoomIn = zoomIn,
          reliefToggle = reliefToggle,
          modifier =
              Modifier.align(Alignment.TopEnd)
                  .padding(end = 16.dp, top = controlsHeight + 32.dp)
                  .onGloballyPositioned { railBounds = it.boundsInRoot() },
      )
    }
    TripMapStateOverlay(state, maxHeight, onRefresh) { details ->
      OffMapTripSelector(
          groups,
          details.selectedTrip != null,
          viewport,
          markerBounds,
          viewportBounds,
          controlsBounds,
          selectorBounds,
          onSelectTrip,
          { selectorBounds = it },
          Modifier.align(Alignment.BottomCenter).padding(16.dp, 60.dp).heightIn(max = cardLimit),
      )
      SelectedTripPreview(
          details,
          selectedPoint,
          fix,
          onSelectTrip,
          onClearSelection,
          onTripDetails,
          showLocateWithCard,
          locate,
          Modifier.align(Alignment.BottomCenter)
              .padding(16.dp)
              .fillMaxWidth()
              .heightIn(max = cardLimit),
      )
    }
    if (content?.selectedTrip == null) {
      TextButton(
          { uri.openUri("https://www.openstreetmap.org/copyright") },
          Modifier.align(Alignment.BottomStart).onGloballyPositioned {
            attributionBounds = it.boundsInRoot()
          },
      ) {
        Text(
            stringResource(R.string.trip_map_attribution),
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    if (ownerControls == null)
        TripMapBottomOverlay(
            trackingPresentation,
            liveState,
            content?.selectedTrip != null,
            mainMap,
            onLocate != null,
            locate,
            onRecenter = {
              trackedFix?.campusPosition()?.let { camera = viewport.centeredAt(it, camera.zoom) }
            },
            onRefresh = onRefresh,
            onOrderDetails = onOrderDetails,
            orderUpdates = orderUpdates,
            trackingCardLimit = (maxHeight - controlsHeight - 56.dp).coerceAtLeast(0.dp),
            liveCardLimit = liveCardLimit,
            showLiveSummary = showLiveSummary,
            visibleSelection = visibleSelection,
            focusedOrderId = focusedOrderId.takeIf { focusRequested },
            onClearFocus = {
              focusRequested = false
              selectedOwner = null
            },
            onSummaryBounds = { summaryBounds = it },
        )
    SelectedDiscoveryDialog(
        selectedDiscovery,
        discoveryPeople,
        onDismiss = { discoverySelection = arrayListOf() },
        onTripDetails = { tripId ->
          discoverySelection = arrayListOf()
          onTripDetails(tripId)
        },
    )
    SnackbarHost(
        snackbar,
        Modifier.align(Alignment.TopCenter).padding(top = controlsHeight + 16.dp),
    )
  }
}

private data class MapPeopleSelection(
    val discoveryPeople: List<LiveCommando>,
    val selectedDiscovery: List<LiveCommando>,
    val focusedPerson: LiveCommando?,
    val selectedPerson: LiveCommando?,
)

private fun mapPeopleSelection(
    content: LiveMapState.Content?,
    selectedDiscoveryIds: List<String>,
    selectedOwner: String?,
    focusedOrderId: String?,
): MapPeopleSelection {
  val people = content?.commandos.orEmpty()
  val discovery =
      people
          .takeIf { content?.mode == LiveMapMode.DISCOVERY && content.criteriaProblem == null }
          .orEmpty()
  val focused = people.firstOrNull { person ->
    focusedOrderId != null && person.orders.any { it.id == focusedOrderId }
  }
  return MapPeopleSelection(
      discovery,
      discovery.filter { it.ownerId in selectedDiscoveryIds },
      focused,
      focused ?: people.firstOrNull { it.ownerId == selectedOwner },
  )
}

@Composable
private fun ClearMissingPeopleSelection(
    content: LiveMapState.Content?,
    selectedOwner: String?,
    discoveryMissing: Boolean,
    discoveryEmpty: Boolean,
    clearOwner: () -> Unit,
    clearDiscovery: () -> Unit,
) {
  LaunchedEffect(content) {
    if (content?.commandos?.none { it.ownerId == selectedOwner } == true) clearOwner()
    if (discoveryMissing && !discoveryEmpty) clearDiscovery()
  }
}

internal data class MapRouteEndpoints(
    val start: MapPosition?,
    val end: MapPosition?,
    val preview: Boolean = false,
)

/**
 * Uses the displayed trip as the route witness, including when coming from focused order details.
 */
internal fun mapRouteEndpoints(
    ownerTrip: Trip?,
    ownerDestination: Location?,
    fix: DeviceLocation?,
    live: LiveMapState.Content?,
    selectedPerson: LiveCommando?,
    focusedOrderId: String?,
): MapRouteEndpoints {
  val ownerFix = fix?.campusPosition()
  if (ownerTrip != null && ownerFix == null)
      return MapRouteEndpoints(
          CAMPUS_MAP_PROJECTION.project(ownerTrip.store),
          CAMPUS_MAP_PROJECTION.project(ownerTrip.handoffLocation),
          preview = true,
      )
  val courier = selectedPerson ?: live?.commandos?.singleOrNull()
  val trackedTrip =
      courier?.trips?.firstOrNull { trip ->
        trip.id == courier.positionTripId &&
            (focusedOrderId == null ||
                courier.orders.any { it.id == focusedOrderId && it.tripId == trip.id })
      }
  val destination =
      ownerDestination
          ?: ownerTrip?.let {
            if (it.status == TripStatus.PUBLISHED) it.store else it.handoffLocation
          }
          ?: trackedTrip?.handoffLocation
  val start =
      if (ownerTrip != null) ownerFix
      else courier?.position?.takeIf { live?.mode == LiveMapMode.TRACKING }?.campusPosition()
  return MapRouteEndpoints(start, destination?.let(CAMPUS_MAP_PROJECTION::project))
}

@Composable
private fun BoxScope.OwnerMapOverlays(
    controls: @Composable () -> Unit,
    header: (@Composable () -> Unit)?,
    hasRoute: Boolean,
    preview: Boolean,
    availableHeight: Dp,
    onBounds: (Rect) -> Unit,
) {
  val headerModifier = Modifier.align(Alignment.TopStart).padding(16.dp)
  if (header != null) Box(headerModifier) { header() }
  else
      MapFloatingSurface(headerModifier, cornerRadius = 14.dp) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
          Text(stringResource(R.string.home_your_trip), style = MaterialTheme.typography.titleSmall)
          if (hasRoute)
              Text(
                  stringResource(
                      if (preview) R.string.map_trip_route_preview
                      else R.string.map_walking_estimate
                  ),
                  style = MaterialTheme.typography.bodySmall,
              )
        }
      }
  Column(
      Modifier.align(Alignment.BottomCenter)
          .padding(start = 16.dp, end = 16.dp, bottom = 44.dp)
          .widthIn(max = 440.dp)
          .heightIn(max = availableHeight * .5f)
          .verticalScroll(rememberScrollState())
          .onGloballyPositioned { onBounds(it.boundsInRoot()) },
  ) {
    controls()
  }
}

@Composable
private fun MapLocationFeedbackEffect(
    location: MapLocationUiState,
    mainMap: Boolean,
    recenter: Boolean,
    snackbar: SnackbarHostState,
) {
  val feedback = mapLocationFeedback(location)
  val showFeedback = !mainMap || recenter
  LaunchedEffect(feedback, showFeedback) {
    if (feedback != null && showFeedback) snackbar.showSnackbar(feedback)
  }
}

@Composable
private fun MapLocateAction(
    state: MapLocationUiState,
    onLocate: (() -> Unit)?,
    onUnavailable: () -> Unit,
) {
  val modifier = Modifier.testTag(TripMapTestTags.LOCATE)
  if (onLocate != null) {
    LocateMapButton(onLocate, loading = state == MapLocationUiState.Loading, modifier = modifier)
  } else {
    MapRoundAction(R.drawable.map_locate, R.string.trip_map_locate, onUnavailable, modifier)
  }
}

@Composable
private fun mapHeaderSubtitle(
    state: TripMapUiState,
    liveState: LiveMapState?,
    visibleMode: LiveMapMode?,
    tracking: OrderTrackingPresentation?,
    fix: DeviceLocation?,
    nearbyCount: Int,
): String {
  if (liveState != null) {
    return stringResource(
        when (visibleMode) {
          LiveMapMode.TRACKING -> R.string.live_map_tracking_hint
          LiveMapMode.DISCOVERY -> R.string.live_map_discovery_hint
          null -> R.string.live_map_context
        }
    )
  }
  if (tracking != null) return stringResource(R.string.order_tracking_context)
  return mapSubtitle(state, fix, nearbyCount)
}

@Composable
private fun SelectedDiscoveryDialog(
    selected: List<LiveCommando>,
    discovery: List<LiveCommando>,
    onDismiss: () -> Unit,
    onTripDetails: (String) -> Unit,
) {
  if (selected.isEmpty()) return
  val title =
      if (selected.size == 1)
          stringResource(R.string.live_map_commando, discovery.indexOf(selected.single()) + 1)
      else stringResource(R.string.live_map_handoff_trips)
  DiscoveryTripsDialog(title, selected.flatMap { it.trips }, onDismiss, onTripDetails)
}

@Composable
private fun MapScreenHeader(
    state: TripMapUiState,
    liveState: LiveMapState?,
    visibleMode: LiveMapMode?,
    onMapModeChange: ((LiveMapMode) -> Unit)?,
    subtitle: String,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    isTracking: Boolean,
    showRefresh: Boolean,
    fix: DeviceLocation?,
    selectedPoint: Location?,
    onClearPoint: () -> Unit,
    showCampusControls: Boolean,
    zoomOut: @Composable () -> Unit,
    zoomIn: @Composable () -> Unit,
    reliefToggle: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
  val mainMap = onMapModeChange != null
  Column(modifier) {
    if (!mainMap)
        MapDiscoveryHeader(
            subtitle,
            onBack,
            onRefresh,
            state != TripMapUiState.Loading &&
                state != TripMapUiState.SessionEnded &&
                liveState != LiveMapState.Loading,
            Modifier.fillMaxWidth(),
            tracking = isTracking,
            titleRes = liveState?.let { R.string.trip_map_title },
            backToPrevious = isTracking,
            showRefresh = showRefresh,
        )
    if (onMapModeChange != null) {
      CampusMapModeSelector(
          visibleMode,
          onModeChange = onMapModeChange,
      )
    }
    if (!mainMap)
        fix?.let {
          Text(
              stringResource(R.string.map_location_position, it.accuracyMeters.roundToInt()),
              style = MaterialTheme.typography.labelSmall,
          )
        }
    selectedPoint?.let {
      TextButton(onClearPoint, Modifier.testTag(TripMapTestTags.CLEAR_FILTER)) {
        Text(
            stringResource(R.string.trip_map_clear_filter, localizedPlaceName(it)),
            fontSize = 12.sp,
        )
      }
    }
    if (showCampusControls && !mainMap) {
      Row(
          modifier = Modifier.align(Alignment.End).padding(top = 8.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        MapFloatingSurface(cornerRadius = 16.dp) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            zoomOut()
            zoomIn()
          }
        }
        reliefToggle()
      }
    }
  }
}

@Composable
private fun MapActionRail(
    vertical: Boolean,
    showCampusControls: Boolean,
    onLocate: () -> Unit,
    locationLoading: Boolean,
    selectedPosition: MapPosition?,
    onRecenter: (MapPosition) -> Unit,
    zoomOut: @Composable () -> Unit,
    zoomIn: @Composable () -> Unit,
    reliefToggle: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
  val locationAction: @Composable () -> Unit = {
    MapRoundAction(
        R.drawable.map_locate,
        R.string.trip_map_locate,
        onLocate,
        Modifier.testTag(TripMapTestTags.LOCATE),
        loading = locationLoading,
    )
  }
  val trackingRecenter: @Composable () -> Unit = {
    if (selectedPosition != null) {
      MapRoundAction(
          R.drawable.ic_trip_map_pin,
          R.string.order_tracking_recenter,
          { onRecenter(selectedPosition) },
          Modifier.testTag(TripMapTestTags.RECENTER_COMMANDO),
      )
    }
  }
  if (vertical) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
      if (showCampusControls) {
        reliefToggle()
        MapFloatingSurface(cornerRadius = 16.dp) {
          Column {
            zoomOut()
            zoomIn()
          }
        }
      }
      locationAction()
      trackingRecenter()
    }
  } else {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      if (showCampusControls) {
        reliefToggle()
        MapFloatingSurface(cornerRadius = 16.dp) {
          Row {
            zoomOut()
            zoomIn()
          }
        }
      }
      locationAction()
      trackingRecenter()
    }
  }
}

@Composable
private fun BoxScope.TripMapStateOverlay(
    state: TripMapUiState,
    maxHeight: Dp,
    onRefresh: () -> Unit,
    content: @Composable (TripMapUiState.Content) -> Unit,
) {
  if (
      state == TripMapUiState.Empty ||
          state is TripMapUiState.NoMatches ||
          state is TripMapUiState.InvalidCriteria ||
          state is TripMapUiState.Error ||
          state == TripMapUiState.SessionEnded
  ) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background.copy(alpha = .32f)))
  }
  when (state) {
    TripMapUiState.Loading -> {
      MapMarkerSkeletons(Modifier.matchParentSize())
      MapLoadingPill(
          Modifier.align(Alignment.TopCenter).padding(top = 128.dp.coerceAtMost(maxHeight / 3))
      )
    }
    is TripMapUiState.Content -> content(state)
    else ->
        MapFeedbackCard(
            state,
            onRefresh,
            Modifier.align(Alignment.Center)
                .padding(horizontal = 24.dp)
                .offset(y = mapFeedbackOffset(maxHeight, state))
                .heightIn(max = maxHeight - 16.dp),
        )
  }
}

@Composable
private fun SelectedTripPreview(
    state: TripMapUiState.Content,
    selectedPoint: Location?,
    fix: DeviceLocation?,
    onSelectTrip: (String) -> Unit,
    onClearSelection: () -> Unit,
    onTripDetails: (String) -> Unit,
    showLocate: Boolean,
    locate: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
  val trip = state.selectedTrip ?: return
  Column(
      modifier,
      horizontalAlignment = Alignment.End,
      verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    if (showLocate) locate()
    MapTripPreview(
        trip.mapSummary(selectedPoint = selectedPoint, devicePosition = fix),
        state.selectedGroup.map {
          it.mapSummary(selectedPoint = selectedPoint, devicePosition = fix)
        },
        onSelectTrip,
        onClearSelection,
        { onTripDetails(trip.id) },
        Modifier.fillMaxWidth().weight(1f, fill = false),
    )
  }
}

@Composable
private fun BoxScope.TripMapBottomOverlay(
    trackingPresentation: OrderTrackingPresentation?,
    liveState: LiveMapState?,
    tripSelected: Boolean,
    mainMap: Boolean,
    canLocate: Boolean,
    locate: @Composable () -> Unit,
    onRecenter: () -> Unit,
    onRefresh: () -> Unit,
    onOrderDetails: (String) -> Unit,
    orderUpdates: Map<String, HomeOrderUpdate>,
    trackingCardLimit: Dp,
    liveCardLimit: Dp,
    showLiveSummary: Boolean,
    visibleSelection: String?,
    focusedOrderId: String?,
    onClearFocus: () -> Unit,
    onSummaryBounds: (Rect) -> Unit,
) {
  when {
    trackingPresentation != null -> {
      Column(
          Modifier.align(Alignment.BottomCenter)
              .padding(start = 16.dp, end = 16.dp, bottom = 40.dp)
              .heightIn(max = trackingCardLimit)
              .onGloballyPositioned { onSummaryBounds(it.boundsInRoot()) },
          horizontalAlignment = Alignment.End,
          verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (canLocate) locate()
        OrderTrackingStatusCard(
            trackingPresentation,
            onRecenter = onRecenter,
            onRetry = onRefresh,
            recenterTag =
                if (canLocate) TripMapTestTags.RECENTER_COMMANDO else TripMapTestTags.LOCATE,
        )
      }
    }
    liveState != null -> {
      Column(
          Modifier.align(Alignment.BottomCenter)
              .padding(start = 16.dp, end = 16.dp, bottom = 48.dp)
              .fillMaxWidth()
              .onGloballyPositioned { onSummaryBounds(it.boundsInRoot()) },
          horizontalAlignment = Alignment.End,
          verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (!mainMap) locate()
        if (showLiveSummary) {
          LiveMapSummary(
              liveState,
              visibleSelection,
              onClearFocus,
              onOrderDetails,
              onRefresh,
              Modifier.fillMaxWidth().heightIn(max = liveCardLimit),
              orderUpdates = orderUpdates,
              compact = mainMap,
              focusedOrderId = focusedOrderId,
          )
        }
      }
    }
    !tripSelected -> {
      Box(Modifier.align(Alignment.BottomEnd).padding(16.dp)) { locate() }
    }
  }
}

@Composable
private fun MapZoomButton(
    icon: Int,
    description: Int,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
  IconButton(onClick = onClick, enabled = enabled, modifier = modifier.size(48.dp)) {
    Icon(painterResource(icon), stringResource(description), Modifier.size(18.dp))
  }
}

@Composable
private fun MapReliefToggle(
    checked: Boolean,
    compact: Boolean = false,
    onCheckedChange: (Boolean) -> Unit,
) {
  val mode = stringResource(if (checked) R.string.trip_map_3d else R.string.trip_map_2d)
  val description = stringResource(R.string.trip_map_view_mode)
  MapFloatingSurface(cornerRadius = 16.dp) {
    Row(
        Modifier.heightIn(min = 48.dp)
            .widthIn(min = if (compact) 48.dp else 0.dp)
            .testTag(TripMapTestTags.RELIEF)
            .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange)
            .semantics {
              contentDescription = description
              stateDescription = mode
            }
            .padding(horizontal = if (compact) 4.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (compact) Arrangement.Center else Arrangement.spacedBy(6.dp),
    ) {
      val tint =
          if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
      if (!compact)
          Icon(painterResource(R.drawable.ic_campus_layers), null, Modifier.size(18.dp), tint)
      Text(mode, style = MaterialTheme.typography.labelLarge, color = tint)
    }
  }
}

/**
 * Chooses the campus projection from the measured viewport and falls back while it is unmeasured.
 */
internal fun screenViewport(
    camera: MapCamera,
    aspect: Double,
    useCampusMap: Boolean,
    relief: Boolean,
    heading: Float,
    tilt: Float,
): CampusMapViewport =
    if (useCampusMap && aspect.isFinite() && aspect > 0)
        CampusMapViewport(camera, relief, aspect, heading, tilt)
    else if (useCampusMap) CampusMapViewport(camera, relief, heading = heading, tilt = tilt)
    else CampusMapViewport(camera, false)

@Composable
private fun CenterDevicePosition(
    fix: DeviceLocation?,
    recenter: Boolean,
    onCenter: (MapPosition) -> Unit,
) {
  var lastCenteredFixTimestamp by rememberSaveable { mutableStateOf<Long?>(null) }
  LaunchedEffect(fix, recenter) {
    if (fix == null) {
      lastCenteredFixTimestamp = null
    } else if (recenter && lastCenteredFixTimestamp != fix.elapsedRealtimeMillis) {
      fix.campusPosition()?.let(onCenter)
      lastCenteredFixTimestamp = fix.elapsedRealtimeMillis
    }
  }
}

@Composable
private fun OffMapTripSelector(
    groups: List<List<Trip>>,
    tripSelected: Boolean,
    viewport: CampusMapViewport,
    markerBounds: Map<String, Rect>,
    viewportBounds: Rect,
    controlsBounds: Rect,
    selectorBounds: Rect,
    onSelectTrip: (String) -> Unit,
    onBounds: (Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
  if (tripSelected) return
  val offMap =
      groups
          .map { it.first() }
          .filter { trip ->
            val point = CAMPUS_MAP_PROJECTION.project(trip.handoffLocation)
            val bounds = markerBounds[trip.id]
            point == null ||
                !viewport.project(point).inViewport ||
                bounds != null &&
                    (bounds.overlaps(controlsBounds) ||
                        bounds.overlaps(selectorBounds) ||
                        !viewportBounds.containsMarker(bounds))
          }
  if (offMap.isEmpty()) return
  Surface(
      modifier.onGloballyPositioned { onBounds(it.boundsInRoot()) },
      shape = RoundedCornerShape(24.dp),
      color = MaterialTheme.colorScheme.surfaceContainer,
  ) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
      offMap.forEach { trip ->
        TextButton(
            { onSelectTrip(trip.id) },
            Modifier.testTag(TripMapTestTags.OFF_MAP_PREFIX + trip.id),
        ) {
          Text(
              stringResource(
                  R.string.trip_map_off_map,
                  trip.store.name,
                  localizedPlaceName(trip.handoffLocation),
              )
          )
        }
      }
    }
  }
}

private fun Rect.containsMarker(bounds: Rect): Boolean =
    bounds.left >= left && bounds.top >= top && bounds.right <= right && bounds.bottom <= bottom

private fun mapFeedbackOffset(height: Dp, state: TripMapUiState): Dp =
    when {
      height <= 500.dp -> 0.dp
      state is TripMapUiState.Error -> (-50).dp
      else -> (-47).dp
    }

/** Centers only the first tracking fix; later updates preserve the user's camera. */
@Composable
private fun CenterTrackingPosition(fix: CommandoPosition?, onCenter: (MapPosition) -> Unit) {
  var centered by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(fix) {
    if (!centered && fix != null) {
      CAMPUS_MAP_PROJECTION.project(Location("", fix.latitude, fix.longitude))?.let {
        onCenter(it)
        centered = true
      }
    }
  }
}

/** The original fix can age or expire while the tracking screen is open. */
@Composable
private fun rememberTrackingPresentation(state: OrderTrackingState?): OrderTrackingPresentation? {
  if (state == null) return null
  val now by positionStatusTime((state as? OrderTrackingState.Position)?.fix)
  return orderTrackingPresentation(state, now)
}

/** Header subtitle shared by the loading, error and location-aware discovery states. */
@Composable
private fun mapSubtitle(
    state: TripMapUiState,
    fix: DeviceLocation?,
    nearbyCount: Int,
): String =
    when (state) {
      TripMapUiState.Loading -> stringResource(R.string.trip_map_loading_subtitle)
      is TripMapUiState.Error -> stringResource(R.string.trip_map_error_subtitle)
      else -> {
        val content = state as? TripMapUiState.Content
        if (fix?.canIdentifyNearbyTrips() == true && content != null)
            pluralStringResource(
                R.plurals.map_location_nearby_count,
                nearbyCount,
                nearbyCount,
                HANDOFF_RADIUS_METERS.toInt(),
            )
        else {
          val tripCount = content?.trips?.size ?: 0
          pluralStringResource(R.plurals.trip_map_count, tripCount, tripCount)
        }
      }
    }

/** A fixed-frame plan for preview callers that supply their own map surface. */
@Composable
internal fun CampusMapBackground(modifier: Modifier = Modifier) {
  CampusVectorMap(CampusMapViewport(MapCamera(), relief = false), modifier)
}

@Composable
private fun Trip.markerTime(): String {
  val locale = LocalConfiguration.current.locales[0]
  return remember(scheduledAt, locale) {
    DateTimeFormatter.ofPattern("HH:mm", locale)
        .withZone(ZoneId.systemDefault())
        .format(scheduledAt)
  }
}

/** Presentation only; distance calculation reuses the model's shared geodesic helper. */
@Composable
private fun Trip.mapSummary(
    position: MapPosition = MapPosition(0.0, 0.0),
    selectedPoint: Location? = null,
    devicePosition: DeviceLocation? = null,
): MapTripSummary {
  val locale = LocalConfiguration.current.locales[0]
  val departure =
      formatTripTime(
          scheduledAt,
          now = Instant.now(),
          zone = ZoneId.systemDefault(),
          locale = locale,
          today = stringResource(R.string.trip_today),
          tomorrow = stringResource(R.string.trip_tomorrow),
      )
  val meters =
      remember(selectedPoint, handoffLocation) {
        selectedPoint
            ?.takeIf { it.hasValidCoordinates() && handoffLocation.hasValidCoordinates() }
            ?.let { distanceMeters(it, handoffLocation).roundToInt() }
      }
  val deviceMeters = remember(devicePosition, handoffLocation) { devicePosition?.distanceTo(this) }
  val distance =
      if (deviceMeters != null)
          stringResource(
              if (
                  devicePosition?.canIdentifyNearbyTrips() == true &&
                      deviceMeters <= HANDOFF_RADIUS_METERS
              )
                  R.string.map_location_nearby_distance
              else R.string.map_location_distance,
              deviceMeters.roundToInt(),
          )
      else meters?.let { stringResource(R.string.trip_map_distance, it) }
  return MapTripSummary(
      id,
      store.name,
      departure,
      localizedPlaceName(handoffLocation),
      position.x.toFloat(),
      position.y.toFloat(),
      isSample = false,
      distanceLabel = distance,
  )
}

/** Draws only the geographic layer and real handoff markers, beneath the Figma overlays. */
@Composable
private fun MapTripCanvas(
    groups: List<List<Trip>>,
    selectedTripId: String?,
    selectedPoint: Location?,
    onSelectTrip: (String) -> Unit,
    mapSurface: (@Composable (Modifier) -> Unit)?,
    devicePosition: DeviceLocation?,
    viewport: CampusMapViewport,
    onCameraChange: (MapPosition, MapPosition, Float, Float, Float) -> Unit,
    onViewportBounds: (Rect) -> Unit,
    labelOcclusions: List<Rect>,
    modifier: Modifier = Modifier,
    trackedPosition: CommandoPosition? = null,
    route: List<MapPosition> = emptyList(),
    liveCommandos: List<LiveCommando> = emptyList(),
    showMarkerStatus: Boolean = false,
    showHandoffMarkers: Boolean = false,
    onSelectCommando: (List<String>) -> Unit = {},
    selectedOwner: String? = null,
    onMarkerBounds: (String, Rect) -> Unit,
) {
  val camera = viewport.camera
  val moveCamera by rememberUpdatedState(onCameraChange)
  BoxWithConstraints(
      modifier
          .fillMaxSize()
          .clipToBounds()
          .testTag(TripMapTestTags.SURFACE)
          .pointerInput(Unit) {
            detectTapGestures(
                onDoubleTap = { offset ->
                  val anchor =
                      MapPosition(
                          offset.x.toDouble() / size.width,
                          offset.y.toDouble() / size.height,
                      )
                  moveCamera(anchor, anchor, ZOOM_STEP, 0f, 0f)
                }
            )
          }
          .pointerInput(viewport.relief) {
            detectCampusMapGestures(viewport.relief) { start, end, zoom, rotation, tiltDelta ->
              moveCamera(start, end, zoom, rotation, tiltDelta)
            }
          }
          .onGloballyPositioned { onViewportBounds(it.boundsInRoot()) }
  ) {
    if (mapSurface == null) {
      val labelExclusions =
          remember(liveCommandos, trackedPosition, devicePosition, showHandoffMarkers) {
            liveCommandos.mapNotNull {
              it.position?.campusPosition()
                  ?: it.discoveryHandoffAnchor().takeIf { showHandoffMarkers }
            } + listOfNotNull(trackedPosition?.campusPosition(), devicePosition?.campusPosition())
          }
      CampusVectorMap(
          viewport,
          Modifier.matchParentSize(),
          markerAnchors = labelExclusions,
          labelOcclusions = labelOcclusions,
      )
    } else {
      mapSurface(
          Modifier.matchParentSize().graphicsLayer {
            scaleX = camera.zoom
            scaleY = camera.zoom
            translationX = ((.5 - camera.center.x) * camera.zoom * size.width).toFloat()
            translationY = ((.5 - camera.center.y) * camera.zoom * size.height).toFloat()
          }
      )
    }
    CampusRouteOverlay(route, viewport, Modifier.matchParentSize())
    route.lastOrNull()?.let { end ->
      val point = viewport.project(end)
      if (point.inViewport) {
        MapPositionPuck(
            stringResource(R.string.map_next_stop_label),
            Modifier.offset(
                maxWidth * point.x.toFloat() - MAP_POSITION_TARGET / 2,
                maxHeight * point.y.toFloat() - MAP_POSITION_TARGET / 2,
            ),
            style = MapPositionPuckStyle.HANDOFF,
        )
      }
    }
    LiveCommandoMarkers(
        liveCommandos,
        viewport,
        onSelectCommando,
        selectedOwner,
        showStatus = showMarkerStatus,
        showHandoffs = showHandoffMarkers,
    )
    trackedPosition?.campusPosition()?.let { point ->
      val animatedPoint by animatedCampusPosition(point)
      val projected = viewport.project(animatedPoint)
      if (projected.inViewport) {
        MapPositionPuck(
            stringResource(R.string.order_tracking_marker),
            Modifier.offset(
                    maxWidth * projected.x.toFloat() - MAP_POSITION_TARGET / 2,
                    maxHeight * projected.y.toFloat() - MAP_POSITION_TARGET / 2,
                )
                .testTag(OrderTrackingTestTags.MARKER),
            style = MapPositionPuckStyle.COMMANDO,
            selected = true,
        )
      }
    }
    devicePosition?.campusPosition()?.let { point ->
      val projected = viewport.project(point)
      if (!projected.inViewport) return@let
      MapPositionPuck(
          stringResource(
              R.string.map_location_position,
              devicePosition.accuracyMeters.roundToInt(),
          ),
          Modifier.offset(
                  maxWidth * projected.x.toFloat() - MAP_POSITION_TARGET / 2,
                  maxHeight * projected.y.toFloat() - MAP_POSITION_TARGET / 2,
              )
              .testTag(MapLocationTestTags.POSITION),
          style = MapPositionPuckStyle.DEVICE,
      )
    }
    groups.forEach { group ->
      val trip = group.firstOrNull { it.id == selectedTripId } ?: group.first()
      CAMPUS_MAP_PROJECTION.project(trip.handoffLocation)?.let { original ->
        val position = viewport.project(original)
        if (!position.inViewport) return@let
        val summary = trip.mapSummary(position, selectedPoint, devicePosition)
        val selected = trip.id == selectedTripId
        val x = maxWidth * summary.x
        val half =
            ((if (group.size > 1 && !selected) GROUP_MARKER_WIDTH else TRIP_MARKER_WIDTH) / 2)
                .coerceAtMost(maxWidth / 2)
        MapMarker(
            summary,
            selected,
            trip.markerTime(),
            group.size,
            { onSelectTrip(trip.id) },
            Modifier.offset(x, maxHeight * summary.y)
                .layout { measurable, constraints ->
                  val marker = measurable.measure(constraints)
                  layout(marker.width, marker.height) {
                    marker.place(-marker.width / 2, -marker.height)
                  }
                }
                .onGloballyPositioned {
                  onMarkerBounds(
                      group.first().id,
                      it.findRootCoordinates().localBoundingBoxOf(it, clipBounds = false),
                  )
                },
            labelShift = x.coerceIn(half, maxWidth - half) - x,
        )
      }
    }
  }
}
