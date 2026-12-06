package com.commando.app.ui.map

// AI assistance: OpenAI Codex; Claude Code for the network-loss retries (#463).
import androidx.lifecycle.ViewModelStore
import com.commando.app.MainDispatcherRule
import com.commando.app.data.location.*
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.CommandoPositionRepository
import com.commando.app.data.repository.location.PositionUnavailableException
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Consent, original fix age, lifecycle shutdown and uncertain-write cleanup. */
@OptIn(ExperimentalCoroutinesApi::class)
class PositionSharingViewModelTest {
  @get:Rule val main = MainDispatcherRule()
  private val store = ViewModelStore()
  private val now = Instant.parse("2026-11-10T10:00:00Z")
  private val trip =
      Trip(
          "trip",
          "owner",
          TripLocations.stores.first(),
          now.plusSeconds(3600),
          TripLocations.handoffPoints.first(),
          TripStatus.PUBLISHED,
          now,
          now,
      )
  private val identity = MutableStateFlow<String?>("owner")
  private val owned =
      MutableStateFlow<TripResult<List<Trip>>>(RepositoryResult.Success(listOf(trip)))
  private val positions = RecordingPositions()
  private var reads = 0
  private var result: DeviceLocationResult =
      DeviceLocationResult.Available(DeviceLocation(46.52, 6.56, 100f, 1000))
  private val trips =
      object : TripRepository by FakeTripRepository("owner") {
        override suspend fun getMyTrips() = owned.value
      }

  private fun model(
      source: DeviceLocationProvider = DeviceLocationProvider {
        reads++
        result
      },
      clock: Clock = Clock.fixed(now, ZoneOffset.UTC),
  ): PositionSharingViewModel =
      PositionSharingViewModel(
              { positions },
              trips,
              source,
              { identity.value },
              identity,
              clock,
              { 1500L },
          )
          .also { store.put("sharing", it) }

  private fun modelTest(block: suspend TestScope.() -> Unit) = runTest {
    try {
      block()
    } finally {
      store.clear()
      runCurrent()
    }
  }

  @After
  fun clear() {
    store.clear()
  }

  @Test
  fun nothingIsReadOrUploadedUntilPermissionAndOptIn() = modelTest {
    val model = model()
    runCurrent()
    assertEquals(0, reads)
    model.start(false)
    runCurrent()
    assertEquals(PositionSharingState.Failed(SharingFailureReason.PERMISSION), model.uiState.value)
    assertTrue(positions.writes.isEmpty())
    assertEquals(0, reads)
  }

  @Test
  fun originalCaptureAgeIsConvertedToUtcAndStopDeletesBeforeReturning() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    assertEquals(PositionSharingState.Live, model.uiState.value)
    assertEquals(now.minusMillis(500), positions.writes.single().capturedAt)
    assertEquals("trip", positions.tripId)
    assertTrue(model.stop().await())
    assertNull(positions.current)
    advanceTimeBy(PositionSharingViewModel.PUBLICATION_INTERVAL_MILLIS * 2)
    runCurrent()
    assertEquals(1, reads)
    assertEquals(PositionSharingState.Off, model.uiState.value)
  }

  @Test
  fun lifecycleStopRequestDeletesTheActivePosition() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    model.requestStop()
    runCurrent()
    assertNull(positions.current)
    assertEquals(PositionSharingState.Off, model.uiState.value)
  }

  @Test
  fun revokedPermissionStopsPublicationAndDeletesTheLastFix() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    result = DeviceLocationResult.PermissionDenied
    advanceTimeBy(PositionSharingViewModel.PUBLICATION_INTERVAL_MILLIS)
    runCurrent()
    assertEquals(PositionSharingState.Failed(SharingFailureReason.PERMISSION), model.uiState.value)
    assertNull(positions.current)
    assertEquals(1, positions.writes.size)
  }

  @Test
  fun deletionFailurePreventsSignOutAndCanBeRetried() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    positions.failDelete = true
    assertFalse(model.stop().await())
    assertNotNull(positions.current)
    assertEquals(PositionSharingState.Failed(SharingFailureReason.STOP), model.uiState.value)
    positions.failDelete = false
    assertTrue(model.stop().await())
    assertNull(positions.current)
  }

  @Test
  fun lateProviderReplyAfterStopCannotBeUploaded() = modelTest {
    val reply = CompletableDeferred<DeviceLocationResult>()
    val model = model(DeviceLocationProvider { withContext(NonCancellable) { reply.await() } })
    model.start(true)
    runCurrent()
    val stopping = async { model.stop().await() }
    runCurrent()
    reply.complete(result)
    runCurrent()
    assertTrue(stopping.await())
    assertTrue(positions.writes.isEmpty())
  }

  @Test
  fun sessionEndAndCompletionStopSharingWithoutAnotherUserAction() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    owned.value = RepositoryResult.Success(listOf(trip.copy(status = TripStatus.COMPLETED)))
    advanceTimeBy(PositionSharingViewModel.PUBLICATION_INTERVAL_MILLIS)
    runCurrent()
    assertNull(positions.current)
    assertEquals(PositionSharingState.Failed(SharingFailureReason.NO_TRIP), model.uiState.value)
    owned.value = RepositoryResult.Success(listOf(trip))
    model.start(true)
    runCurrent()
    identity.value = null
    runCurrent()
    assertNull(positions.current)
    val count = positions.writes.size
    identity.value = "owner"
    model.start(true)
    runCurrent()
    assertEquals(count, positions.writes.size)
  }

  @Test
  fun tripFetchFailureStopsSharingAndExplicitRetryRecovers() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    owned.value = RepositoryResult.Error(TripError.PermissionDenied)
    advanceTimeBy(PositionSharingViewModel.PUBLICATION_INTERVAL_MILLIS)
    runCurrent()
    assertNull(positions.current)
    assertEquals(PositionSharingState.Failed(SharingFailureReason.PUBLISH), model.uiState.value)
    owned.value = RepositoryResult.Success(listOf(trip))
    model.start(true)
    runCurrent()
    assertEquals(PositionSharingState.Live, model.uiState.value)
  }

  @Test
  fun tripFetchNetworkErrorSkipsOneCycleAndSharingContinues() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    owned.value = RepositoryResult.Error(TripError.NetworkError)
    advanceTimeBy(PositionSharingViewModel.PUBLICATION_INTERVAL_MILLIS)
    runCurrent()
    assertEquals(PositionSharingState.Live, model.uiState.value)
    owned.value = RepositoryResult.Success(listOf(trip))
    advanceTimeBy(PositionSharingViewModel.PUBLICATION_INTERVAL_MILLIS)
    runCurrent()
    assertEquals(2, positions.writes.size)
    assertEquals(0, positions.stops)
    assertEquals(PositionSharingState.Live, model.uiState.value)
  }

  @Test
  fun offlinePublishSkipsOneCycleAndTheNextCyclePublishes() = modelTest {
    positions.offlineOnce = true
    val model = model()
    model.start(true)
    runCurrent()
    assertEquals(PositionSharingState.Starting, model.uiState.value)
    advanceTimeBy(PositionSharingViewModel.PUBLICATION_INTERVAL_MILLIS)
    runCurrent()
    assertEquals(1, positions.writes.size)
    assertEquals(0, positions.stops)
    assertEquals(PositionSharingState.Live, model.uiState.value)
  }

  @Test
  fun inProgressTripIsPreferredOverAFuturePublishedTrip() = modelTest {
    owned.value =
        RepositoryResult.Success(
            listOf(trip, trip.copy(id = "active", status = TripStatus.IN_PROGRESS))
        )
    val model = model()
    model.start(true)
    runCurrent()
    assertEquals("active", positions.tripId)
  }

  @Test
  fun accountSwitchStopsAndCannotRestartTheOldSession() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    identity.value = "another"
    runCurrent()
    assertNull(positions.current)
    val writes = positions.writes.size
    model.start(true)
    runCurrent()
    assertEquals(writes, positions.writes.size)
  }

  @Test
  fun uncertainPublicationIsDeletedBeforeReportingFailure() = modelTest {
    positions.failPublish = true
    val model = model()
    model.start(true)
    runCurrent()
    assertEquals(PositionSharingState.Failed(SharingFailureReason.PUBLISH), model.uiState.value)
    assertNull(positions.current)
  }

  @Test
  fun expiredFixCannotBePublished() = modelTest {
    result =
        DeviceLocationResult.Available(
            DeviceLocation(46.52, 6.56, 100f, -DeviceLocation.MAX_AGE_MILLIS)
        )
    val model = model()
    model.start(true)
    runCurrent()
    assertEquals(PositionSharingState.Failed(SharingFailureReason.LOCATION), model.uiState.value)
    assertTrue(positions.writes.isEmpty())
  }

  @Test
  fun aProviderThatNeverRepliesTimesOutWithoutPublishing() = modelTest {
    val model = model(DeviceLocationProvider { awaitCancellation() })
    model.start(true)
    runCurrent()
    advanceTimeBy(MapLocationViewModel.REQUEST_TIMEOUT_MILLIS)
    runCurrent()
    assertEquals(PositionSharingState.Failed(SharingFailureReason.LOCATION), model.uiState.value)
    assertTrue(positions.writes.isEmpty())
  }

  @Test
  fun discoveryRequiresSeparateConsentAndStoppingNeverRestoresIt() = modelTest {
    val vm = model()
    vm.setDiscoveryEnabled(true)
    runCurrent()
    assertTrue(positions.writes.isEmpty())
    vm.start(true)
    runCurrent()
    assertEquals(DiscoverySharingState.PRIVATE, vm.discoveryState.value)
    assertEquals(0, positions.discoveryWrites)
    vm.setDiscoveryEnabled(true)
    runCurrent()
    assertEquals(DiscoverySharingState.DISCOVERABLE, vm.discoveryState.value)
    assertEquals(1, positions.discoveryWrites)
    vm.setDiscoveryEnabled(false)
    runCurrent()
    assertEquals(DiscoverySharingState.PRIVATE, vm.discoveryState.value)
    assertEquals(1, positions.discoveryWrites)
    vm.setDiscoveryEnabled(true)
    runCurrent()
    positions.failDelete = true
    vm.setDiscoveryEnabled(false)
    runCurrent()
    assertEquals(DiscoverySharingState.DISCOVERABLE, vm.discoveryState.value)
    assertEquals(PositionSharingState.Failed(SharingFailureReason.STOP), vm.uiState.value)
    positions.failDelete = false
    vm.stop().await()
    assertEquals(DiscoverySharingState.UNAVAILABLE, vm.discoveryState.value)
    vm.start(true)
    runCurrent()
    assertEquals(DiscoverySharingState.PRIVATE, vm.discoveryState.value)
    assertEquals(2, positions.discoveryWrites)
  }

  @Test
  fun departureRevokesConsentAndUncertainWritesKeepTheStopWarning() = modelTest {
    val vm = model()
    vm.start(true)
    runCurrent()
    vm.setDiscoveryEnabled(true)
    runCurrent()
    owned.value = RepositoryResult.Success(listOf(trip.copy(status = TripStatus.IN_PROGRESS)))
    advanceTimeBy(PositionSharingViewModel.PUBLICATION_INTERVAL_MILLIS)
    runCurrent()
    assertEquals(DiscoverySharingState.UNAVAILABLE, vm.discoveryState.value)
    assertEquals(1, positions.discoveryWrites)
    vm.setDiscoveryEnabled(true)
    runCurrent()
    assertEquals(1, positions.discoveryWrites)
    owned.value = RepositoryResult.Success(listOf(trip))
    advanceTimeBy(PositionSharingViewModel.PUBLICATION_INTERVAL_MILLIS)
    runCurrent()
    positions.failDiscovery = true
    vm.setDiscoveryEnabled(true)
    runCurrent()
    assertEquals(PositionSharingState.Failed(SharingFailureReason.STOP), vm.uiState.value)
    assertEquals(DiscoverySharingState.DISCOVERABLE, vm.discoveryState.value)
    assertEquals(2, positions.discoveryWrites)
  }

  @Test
  fun departureWithAnotherUpcomingTripRequiresRenewedDiscoveryConsent() = modelTest {
    val later = trip.copy(id = "later", scheduledAt = trip.scheduledAt.plusSeconds(3600))
    owned.value = RepositoryResult.Success(listOf(trip, later))
    val advancingClock =
        object : Clock() {
          override fun getZone() = ZoneOffset.UTC

          override fun withZone(zone: java.time.ZoneId): Clock = this

          override fun instant() = now.plusMillis(testScheduler.currentTime)
        }
    val vm = model(clock = advancingClock)
    vm.start(true)
    runCurrent()
    vm.setDiscoveryEnabled(true)
    runCurrent()
    assertEquals(DiscoverySharingState.DISCOVERABLE, vm.discoveryState.value)
    advanceTimeBy(3600_000)
    runCurrent()
    assertEquals("later", positions.tripId)
    assertEquals(PositionSharingState.Live, vm.uiState.value)
    assertEquals(DiscoverySharingState.PRIVATE, vm.discoveryState.value)
    val discoveries = positions.discoveryWrites
    advanceTimeBy(PositionSharingViewModel.PUBLICATION_INTERVAL_MILLIS)
    runCurrent()
    assertEquals(discoveries, positions.discoveryWrites)
    vm.setDiscoveryEnabled(true)
    runCurrent()
    assertEquals(DiscoverySharingState.DISCOVERABLE, vm.discoveryState.value)
    assertEquals(discoveries + 1, positions.discoveryWrites)
  }

  @Test
  fun switchingUpcomingTripsRevokesConsentEvenWhenTheOriginalTripReturns() = modelTest {
    val vm = model()
    vm.start(true)
    runCurrent()
    vm.setDiscoveryEnabled(true)
    runCurrent()
    owned.value = RepositoryResult.Success(listOf(trip.copy(id = "replacement")))
    advanceTimeBy(PositionSharingViewModel.PUBLICATION_INTERVAL_MILLIS)
    runCurrent()
    assertEquals("replacement", positions.tripId)
    assertEquals(DiscoverySharingState.PRIVATE, vm.discoveryState.value)
    assertEquals(1, positions.discoveryWrites)
    owned.value = RepositoryResult.Success(listOf(trip))
    advanceTimeBy(PositionSharingViewModel.PUBLICATION_INTERVAL_MILLIS)
    runCurrent()
    assertEquals("trip", positions.tripId)
    assertEquals(DiscoverySharingState.PRIVATE, vm.discoveryState.value)
    assertEquals(1, positions.discoveryWrites)
  }

  private class RecordingPositions : CommandoPositionRepository {
    val writes = mutableListOf<CommandoPosition>()
    var discoveryWrites = 0
    var failDiscovery = false

    override suspend fun publishForDiscovery(tripId: String, position: CommandoPosition) {
      discoveryWrites++
      publish(tripId, position)
      if (failDiscovery) failDelete = true
      check(!failDiscovery)
    }

    var current: CommandoPosition? = null
    var tripId: String? = null
    var failDelete = false
    var failPublish = false
    var offlineOnce = false
    var stops = 0

    override suspend fun publish(tripId: String, position: CommandoPosition) {
      if (offlineOnce) throw PositionUnavailableException().also { offlineOnce = false }
      this.tripId = tripId
      current = position
      writes += position
      check(!failPublish)
    }

    override suspend fun stopSharing() {
      stops++
      check(!failDelete)
      current = null
    }

    override fun observe(ownerId: String, orderId: String?): Flow<CommandoPosition?> =
        flowOf(current)
  }
}
