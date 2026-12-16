package com.commando.app.ui.map

// AI assistance: OpenAI Codex. Layout: Figma 424:2112, 424:2408 and 424:3648–424:3917.
// Claude Code (search feedback states).
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
import com.commando.app.model.canIdentifyNearbyTrips
import com.commando.app.model.distanceMeters
import com.commando.app.model.distanceTo
import com.commando.app.model.hasValidCoordinates
import com.commando.app.model.nearbyTrips
import com.commando.app.ui.components.formatTripTime
import com.commando.app.ui.trips.localizedPlaceName
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Geographic extent shared by the bundled drawing and the marker projection. */
internal val CAMPUS_MAP_PROJECTION = CampusMapProjection(46.516, 46.526, 6.559, 6.573)

private val DEVICE_POSITION_DIAMETER = 24.dp
private val DEVICE_POSITION_INSET = 5.dp
private const val DEVICE_POSITION_HALO_ALPHA = 0.25f
private const val TRACKING_FEEDBACK_INTERVAL_MILLIS = 1_000L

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
) {
  val liveContent = liveState as? LiveMapState.Content
  val discoveryPeople =
      liveContent
          ?.takeIf { it.mode == LiveMapMode.DISCOVERY && it.criteriaProblem == null }
          ?.commandos
          .orEmpty()
  var discoverySelection by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
  val selectedDiscovery = discoveryPeople.filter { it.ownerId in discoverySelection }
  LaunchedEffect(discoveryPeople) {
    if (selectedDiscovery.isEmpty()) discoverySelection = arrayListOf()
  }
  var selectedOwner by rememberSaveable(liveContent?.mode) { mutableStateOf<String?>(null) }
  LaunchedEffect(liveContent?.commandos) {
    if (liveContent?.commandos?.none { it.ownerId == selectedOwner } != false) selectedOwner = null
  }
  val trackingPresentation = rememberTrackingPresentation(tracking)
  val trackedFix = trackingPresentation?.fix
  val content = state as? TripMapUiState.Content
  val groups = remember(content?.trips) { content?.markerGroups.orEmpty() }
  val snackbar = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val locationMessage = stringResource(R.string.trip_map_location_unavailable)
  val resolvedLocation = locationState as? MapLocationUiState.Resolved
  val fix = (resolvedLocation?.result as? DeviceLocationResult.Available)?.location
  BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
    var camera by
        rememberSaveable(stateSaver = MapCamera.Saver) {
          mutableStateOf(
              if (mapSurface != null) MapCamera()
              else MapCamera.centeredAt(MapPosition(.5, .5), INITIAL_CAMPUS_ZOOM)
          )
        }
    var showRelief by rememberSaveable { mutableStateOf(false) }
    var heading by rememberSaveable { mutableStateOf(0f) }
    var tilt by rememberSaveable { mutableStateOf(DEFAULT_CAMPUS_TILT) }
    val viewport =
        screenViewport(
            camera,
            maxWidth.value.toDouble() / maxHeight.value,
            mapSurface == null,
            showRelief,
            heading,
            tilt,
        )
    val centerTracking = { point: MapPosition ->
      camera = viewport.centeredAt(point, LOCATION_CAMERA_ZOOM)
    }
    CenterTrackingPosition(trackedFix, centerTracking)
    CenterDevicePosition(fix, resolvedLocation?.recenter == true) { point ->
      camera = viewport.centeredAt(point, camera.zoom)
    }
    val nearby =
        remember(content?.trips, fix) {
          fix?.let { nearbyTrips(content?.trips.orEmpty(), it) }.orEmpty()
        }
    val feedback = mapLocationFeedback(locationState)
    LaunchedEffect(feedback) { if (feedback != null) snackbar.showSnackbar(feedback) }
    val uri = LocalUriHandler.current
    val density = LocalDensity.current
    var viewportBounds by remember { mutableStateOf(Rect.Zero) }
    var controlsBounds by remember { mutableStateOf(Rect.Zero) }
    var selectorBounds by
        remember(groups, viewportBounds, controlsBounds, camera) { mutableStateOf(Rect.Zero) }
    val markerBounds = remember(groups, camera) { mutableStateMapOf<String, Rect>() }
    val showLocateWithCard = maxHeight >= 400.dp
    val controlsHeight = with(density) { controlsBounds.height.toDp() }
    val cardLimit = (maxHeight - controlsHeight - 32.dp).coerceAtLeast(0.dp)
    val locate: @Composable () -> Unit = {
      MapRoundAction(
          R.drawable.map_locate,
          R.string.trip_map_locate,
          onLocate
              ?: {
                scope.launch { snackbar.showSnackbar(locationMessage) }
                Unit
              },
          Modifier.testTag(TripMapTestTags.LOCATE),
      )
    }
    MapTripCanvas(
        groups,
        content?.selectedTripId,
        selectedPoint,
        onSelectTrip,
        mapSurface,
        fix,
        viewport,
        { from, to, zoom, rotation, tiltChange ->
          val next =
              viewport.copy(
                  heading = if (showRelief) (heading + rotation + 540f) % 360f - 180f else heading,
                  tilt = (tilt + tiltChange).coerceIn(0f, MAX_CAMPUS_TILT),
              )
          val current = viewport.copy(camera = camera, heading = heading, tilt = tilt)
          camera = current.gesture(from, to, zoom, next)
          heading = next.heading
          tilt = next.tilt
        },
        relief = showRelief,
        onViewportBounds = { viewportBounds = it },
        labelOcclusions = markerLabelOcclusions(markerBounds.values, viewportBounds),
        trackedPosition = trackedFix,
        liveCommandos = liveContent?.commandos.orEmpty(),
        onSelectCommando = { owners ->
          if (liveContent?.mode == LiveMapMode.DISCOVERY) discoverySelection = ArrayList(owners)
          else selectedOwner = owners.firstOrNull()
        },
        showHandoffMarkers = liveContent?.mode == LiveMapMode.DISCOVERY,
    ) { id, bounds ->
      markerBounds[id] = bounds
    }
    Box(
        Modifier.fillMaxWidth()
            .height(186.dp)
            .background(
                Brush.verticalGradient(
                    listOf(
                        MaterialTheme.colorScheme.background.copy(alpha = .92f),
                        Color.Transparent,
                    )
                )
            )
    )
    TripMapHeader(
        state,
        liveState,
        liveContent?.mode,
        tracking != null,
        trackingPresentation,
        fix,
        nearby.size,
        selectedPoint,
        onClearPoint,
        onBack,
        onRefresh,
        showControls = mapSurface == null,
        zoom = camera.zoom,
        relief = showRelief,
        onZoom = { factor ->
          val center = MapPosition(.5, .5)
          camera = viewport.gesture(center, center, factor)
        },
        onToggleRelief = {
          showRelief = !showRelief
          if (!showRelief) {
            heading = 0f
            tilt = DEFAULT_CAMPUS_TILT
          }
        },
        modifier =
            Modifier.fillMaxWidth().padding(16.dp).onGloballyPositioned {
              controlsBounds = it.boundsInRoot()
            },
    )
    if (
        state == TripMapUiState.Empty ||
            state is TripMapUiState.NoMatches ||
            state is TripMapUiState.InvalidCriteria ||
            state is TripMapUiState.Error ||
            state == TripMapUiState.SessionEnded
    ) {
      Box(
          Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background.copy(alpha = .32f))
      )
    }
    when (state) {
      TripMapUiState.Loading -> {
        MapMarkerSkeletons(Modifier.matchParentSize())
        MapLoadingPill(
            Modifier.align(Alignment.TopCenter).padding(top = 128.dp.coerceAtMost(maxHeight / 3))
        )
      }
      is TripMapUiState.Content -> {
        OffMapTripSelector(
            groups,
            state.selectedTrip != null,
            viewport,
            markerBounds,
            viewportBounds,
            controlsBounds,
            selectorBounds,
            onSelectTrip,
            { selectorBounds = it },
            Modifier.align(Alignment.BottomCenter).padding(16.dp, 60.dp).heightIn(max = cardLimit),
        )
        val trip = state.selectedTrip
        if (trip != null) {
          Column(
              Modifier.align(Alignment.BottomCenter)
                  .padding(16.dp)
                  .fillMaxWidth()
                  .heightIn(max = cardLimit),
              horizontalAlignment = Alignment.End,
              verticalArrangement = Arrangement.spacedBy(16.dp),
          ) {
            if (showLocateWithCard) locate()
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
      }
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
    if (content?.selectedTrip == null) {
      TextButton(
          { uri.openUri("https://www.openstreetmap.org/copyright") },
          Modifier.align(Alignment.BottomStart),
      ) {
        Text(
            stringResource(R.string.trip_map_attribution),
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    when {
      trackingPresentation != null -> {
        OrderTrackingStatusCard(
            trackingPresentation,
            onRecenter = { trackedFix?.let(::trackingPoint)?.let(centerTracking) },
            onRetry = onRefresh,
            modifier =
                Modifier.align(Alignment.BottomCenter)
                    .padding(start = 16.dp, end = 16.dp, bottom = 40.dp)
                    .heightIn(max = (maxHeight - controlsHeight - 56.dp).coerceAtLeast(0.dp)),
        )
      }
      liveState != null && discoveryPeople.isEmpty() -> {
        Column(
            Modifier.align(Alignment.BottomCenter)
                .padding(start = 16.dp, end = 16.dp, bottom = 48.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          if (showLocateWithCard) locate()
          LiveMapSummary(
              liveState,
              selectedOwner,
              { selectedOwner = null },
              onTripDetails,
              onOrderDetails,
              onRefresh,
              Modifier.fillMaxWidth().heightIn(max = (cardLimit - 96.dp).coerceAtLeast(0.dp)),
          )
        }
      }
      content?.selectedTrip == null -> {
        Box(Modifier.align(Alignment.BottomEnd).padding(16.dp)) { locate() }
      }
    }
    if (selectedDiscovery.isNotEmpty()) {
      val first = selectedDiscovery.first()
      DiscoveryTripsDialog(
          if (selectedDiscovery.size == 1)
              stringResource(R.string.live_map_commando, discoveryPeople.indexOf(first) + 1)
          else stringResource(R.string.live_map_discovery),
          selectedDiscovery.flatMap { it.trips }.sortedBy { it.scheduledAt },
          { discoverySelection = arrayListOf() },
          { id ->
            discoverySelection = arrayListOf()
            onTripDetails(id)
          },
      )
    }
    SnackbarHost(
        snackbar,
        Modifier.align(Alignment.TopCenter).padding(top = controlsHeight + 16.dp),
    )
  }
}

@Composable
private fun TripMapHeader(
    state: TripMapUiState,
    liveState: LiveMapState?,
    liveMode: LiveMapMode?,
    isTracking: Boolean,
    trackingPresentation: OrderTrackingPresentation?,
    fix: DeviceLocation?,
    nearbyCount: Int,
    selectedPoint: Location?,
    onClearPoint: () -> Unit,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    showControls: Boolean,
    zoom: Float,
    relief: Boolean,
    onZoom: (Float) -> Unit,
    onToggleRelief: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val subtitle =
      liveState?.let { stringResource(R.string.live_map_context) }
          ?: trackingPresentation?.let { stringResource(R.string.order_tracking_context) }
          ?: mapSubtitle(state, fix, nearbyCount)
  Column(modifier) {
    MapDiscoveryHeader(
        subtitle,
        onBack,
        onRefresh,
        state != TripMapUiState.Loading &&
            state != TripMapUiState.SessionEnded &&
            liveState != LiveMapState.Loading,
        Modifier.fillMaxWidth(),
        tracking = isTracking || liveMode == LiveMapMode.TRACKING,
        titleRes = liveState?.let { liveMapTitle(liveMode) },
        showRefresh = trackingPresentation?.canRetry != true,
    )
    if (showControls) {
      MapCameraControls(
          zoom,
          relief,
          onZoom = onZoom,
          onToggleRelief = onToggleRelief,
          modifier = Modifier.align(Alignment.End),
      )
    }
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
  }
}

/** Chooses the full campus projection only when the measured viewport can support it. */
internal fun screenViewport(
    camera: MapCamera,
    aspect: Double,
    useCampusMap: Boolean,
    relief: Boolean,
    heading: Float,
    tilt: Float,
): CampusMapViewport =
    if (useCampusMap && aspect > 0 && aspect < Double.POSITIVE_INFINITY)
        CampusMapViewport(camera, relief, aspect, heading, tilt)
    else CampusMapViewport(camera, false)

private fun trackingPoint(fix: CommandoPosition): MapPosition? =
    CAMPUS_MAP_PROJECTION.project(Location("", fix.latitude, fix.longitude))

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
private fun MapCameraControls(
    zoom: Float,
    relief: Boolean,
    onZoom: (Float) -> Unit,
    onToggleRelief: () -> Unit,
    modifier: Modifier = Modifier,
) {
  Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    TextButton(onClick = { onZoom(1 / 1.5f) }, enabled = zoom > MIN_CAMERA_ZOOM) {
      Text(stringResource(R.string.trip_map_zoom_out))
    }
    TextButton(
        onClick = { onZoom(1.5f) },
        enabled = zoom < MAX_CAMERA_ZOOM,
        modifier = Modifier.testTag(TripMapTestTags.ZOOM_IN),
    ) {
      Text(stringResource(R.string.trip_map_zoom_in))
    }
    val viewMode = stringResource(if (relief) R.string.trip_map_3d else R.string.trip_map_2d)
    TextButton(
        onClick = onToggleRelief,
        modifier = Modifier.semantics { stateDescription = viewMode },
    ) {
      Text(viewMode)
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

private fun liveMapTitle(mode: LiveMapMode?): Int =
    when (mode) {
      LiveMapMode.DISCOVERY -> R.string.live_map_discovery
      LiveMapMode.TRACKING -> R.string.live_map_tracking
      null -> R.string.live_map_context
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

/** Tick only while tracking is composed; the original fix expires without another event. */
@Composable
private fun rememberTrackingPresentation(state: OrderTrackingState?): OrderTrackingPresentation? {
  if (state == null) return null
  val now by
      produceState(Instant.now(), state) {
        while (true) {
          value = Instant.now()
          delay(TRACKING_FEEDBACK_INTERVAL_MILLIS)
        }
      }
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

/** Draws the campus plan for preview callers. */
@Composable
internal fun CampusMapBackground(modifier: Modifier = Modifier) {
  CampusVectorMap(CampusMapViewport(MapCamera(), false), modifier)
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
    relief: Boolean,
    onViewportBounds: (Rect) -> Unit,
    modifier: Modifier = Modifier,
    trackedPosition: CommandoPosition? = null,
    liveCommandos: List<LiveCommando> = emptyList(),
    onSelectCommando: (List<String>) -> Unit = {},
    showHandoffMarkers: Boolean = false,
    labelOcclusions: List<Rect> = emptyList(),
    onMarkerBounds: (String, Rect) -> Unit,
) {
  val camera = viewport.camera
  val updateCamera by rememberUpdatedState(onCameraChange)
  BoxWithConstraints(
      modifier
          .fillMaxSize()
          .clipToBounds()
          .testTag(TripMapTestTags.SURFACE)
          .pointerInput(Unit) {
            detectTapGestures(
                onDoubleTap = { point ->
                  val anchor =
                      MapPosition(point.x.toDouble() / size.width, point.y.toDouble() / size.height)
                  updateCamera(anchor, anchor, 1.5f, 0f, 0f)
                }
            )
          }
          .pointerInput(relief) {
            detectCampusMapGestures(relief) { from, to, zoom, rotation, tilt ->
              updateCamera(from, to, zoom, rotation, tilt)
            }
          }
          .onGloballyPositioned { onViewportBounds(it.boundsInRoot()) }
  ) {
    if (mapSurface == null)
        CampusVectorMap(
            viewport,
            Modifier.matchParentSize(),
            listOfNotNull(
                devicePosition?.campusPosition(),
                trackedPosition?.let {
                  CAMPUS_MAP_PROJECTION.project(Location("", it.latitude, it.longitude))
                },
            ) +
                liveCommandos.mapNotNull { person ->
                  person.position?.let {
                    CAMPUS_MAP_PROJECTION.project(Location("", it.latitude, it.longitude))
                  }
                },
            labelOcclusions = labelOcclusions,
        )
    else
        mapSurface(
            Modifier.matchParentSize().graphicsLayer {
              scaleX = camera.zoom
              scaleY = camera.zoom
              translationX = ((.5 - camera.center.x) * camera.zoom * size.width).toFloat()
              translationY = ((.5 - camera.center.y) * camera.zoom * size.height).toFloat()
            }
        )
    LiveCommandoMarkers(liveCommandos, viewport, onSelectCommando, showHandoffMarkers)
    trackedPosition?.let { fix ->
      CAMPUS_MAP_PROJECTION.project(Location("", fix.latitude, fix.longitude))?.let { point ->
        val projected = viewport.project(point)
        if (projected.inViewport) {
          Icon(
              painterResource(R.drawable.ic_live_commando),
              stringResource(R.string.order_tracking_live),
              Modifier.offset(
                      maxWidth * projected.x.toFloat() - DEVICE_POSITION_DIAMETER / 2,
                      maxHeight * projected.y.toFloat() - DEVICE_POSITION_DIAMETER / 2,
                  )
                  .size(DEVICE_POSITION_DIAMETER)
                  .testTag(OrderTrackingTestTags.MARKER),
              tint = MaterialTheme.colorScheme.tertiary,
          )
        }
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
