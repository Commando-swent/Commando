package com.commando.app.ui.map

// AI assistance: OpenAI Codex; Claude Code for the network-loss retries (#463).
// AI assistance: Claude Code (independent tests, #622).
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
  /** One-shot gate holding the next trip read open past cancellation, like an in-flight RPC. */
  private var tripGate: CompletableDeferred<Unit>? = null
  private val trips =
      object : TripRepository by FakeTripRepository("owner") {
        override suspend fun getMyTrips(): TripResult<List<Trip>> {
          val gate = tripGate.also { tripGate = null }
          gate?.let { withContext(NonCancellable) { it.await() } }
          return owned.value.also {
            positions.events +=
                if (it == RepositoryResult.Error(TripError.NetworkError)) NET else OK
          }
        }
      }

  private fun model(
      source: DeviceLocationProvider = DeviceLocationProvider {
        reads++
        result
      },
      clock: Clock = Clock.fixed(now, ZoneOffset.UTC),
      elapsedMillis: () -> Long = { 1500L },
  ): PositionSharingViewModel =
      PositionSharingViewModel(
              { positions },
              trips,
              source,
              { identity.value },
              identity,
              clock,
              elapsedMillis,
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
  fun fastForegroundUpdatesPublishTheLatestFixAfterTheMinimumSpacing() = modelTest {
    val updates = MutableSharedFlow<DeviceLocationResult>()
    val source =
        object : DeviceLocationProvider {
          override suspend fun currentLocation() = result

          override fun locationUpdates() = updates
        }
    val model = model(source, elapsedMillis = { 1500L + testScheduler.currentTime })
    model.start(true)
    runCurrent()
    val first = DeviceLocationResult.Available(DeviceLocation(46.523, 6.567, 12f, 1400L))
    val latest = DeviceLocationResult.Available(DeviceLocation(46.524, 6.568, 12f, 1490L))
    updates.emit(first)
    runCurrent()
    updates.emit(latest)
    runCurrent()
    advanceTimeBy(PositionSharingViewModel.MIN_PUBLICATION_SPACING_MILLIS - 1)
    runCurrent()
    assertEquals(listOf(46.52), positions.writes.map { it.latitude })
    assertEquals(1, positions.events.count { it == OK })

    advanceTimeBy(1)
    runCurrent()
    assertEquals(listOf(46.52, 46.524), positions.writes.map { it.latitude })
    assertTrue(model.stop().await())
    assertEquals(0, updates.subscriptionCount.value)
    assertNull(positions.current)
  }

  @Test
  fun duplicateAndOlderCallbacksNeverReplaceTheLastSharedFix() = modelTest {
    val updates = MutableSharedFlow<DeviceLocationResult>()
    val vm = model(streamingSource(updates), elapsedMillis = { 1500L + testScheduler.currentTime })
    vm.start(true)
    runCurrent()
    updates.emit(result)
    runCurrent()
    advanceTimeBy(PositionSharingViewModel.MIN_PUBLICATION_SPACING_MILLIS)
    runCurrent()
    updates.emit(DeviceLocationResult.Available(DeviceLocation(46.519, 6.566, 12f, 900L)))
    runCurrent()

    assertEquals(46.52, positions.writes.single().latitude, 0.0)
    owned.value = RepositoryResult.Success(listOf(trip.copy(id = "another-trip")))
    updates.emit(result)
    runCurrent()
    assertEquals("another-trip", positions.tripId)
    assertEquals(2, positions.writes.size)
  }

  @Test
  fun missingFixAfterAnOfflineWriteCanRecoverWithoutAnotherOptIn() = modelTest {
    val updates = MutableSharedFlow<DeviceLocationResult>()
    positions.offlineOnce = true
    val vm = model(streamingSource(updates))
    vm.start(true)
    runCurrent()
    updates.emit(DeviceLocationResult.NoFix)
    runCurrent()
    assertEquals(PositionSharingState.WaitingForLocation, vm.uiState.value)
    assertNull(positions.current)

    updates.emit(result)
    runCurrent()
    assertEquals(PositionSharingState.Live, vm.uiState.value)
    assertEquals(1, positions.writes.size)
  }

  private fun streamingSource(updates: MutableSharedFlow<DeviceLocationResult>) =
      object : DeviceLocationProvider {
        override suspend fun currentLocation() = result

        override fun locationUpdates() = updates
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
            listOf(
                trip,
                // Another owner's trip is never shared, even in progress.
                trip.copy(id = "theirs", ownerId = "someone", status = TripStatus.IN_PROGRESS),
                trip.copy(id = "active", status = TripStatus.IN_PROGRESS),
            )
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
    result = DeviceLocationResult.Available(DeviceLocation(46.52, 6.56, 100f, 1000L))
    val model = model(elapsedMillis = { 1000L + DeviceLocation.MAX_AGE_MILLIS })
    model.start(true)
    runCurrent()
    assertEquals(PositionSharingState.WaitingForLocation, model.uiState.value)
    assertTrue(positions.writes.isEmpty())
  }

  @Test
  fun disabledOrFailedProviderStopsWithALocationError() = modelTest {
    for (failure in
        listOf(
            DeviceLocationResult.ServicesDisabled,
            DeviceLocationResult.Unavailable,
            DeviceLocationResult.Failure,
        )) {
      result = failure
      val vm = model()
      vm.start(true)
      runCurrent()
      assertEquals(PositionSharingState.Failed(SharingFailureReason.LOCATION), vm.uiState.value)
      assertNull(positions.current)
    }
  }

  @Test
  fun switchingTripsWithoutAUsableFixClearsThePreviousPublication() = modelTest {
    val updates = MutableSharedFlow<DeviceLocationResult>()
    val source =
        object : DeviceLocationProvider {
          override suspend fun currentLocation() = result

          override fun locationUpdates() = updates
        }
    val vm = model(source)
    vm.start(true)
    runCurrent()
    assertEquals("trip", positions.tripId)

    owned.value = RepositoryResult.Success(listOf(trip.copy(id = "next-trip")))
    updates.emit(DeviceLocationResult.NoFix)
    runCurrent()

    assertEquals(PositionSharingState.Failed(SharingFailureReason.LOCATION), vm.uiState.value)
    assertNull(positions.current)
  }

  @Test
  fun aProviderThatNeverRepliesTimesOutWithoutPublishing() = modelTest {
    val model = model(DeviceLocationProvider { awaitCancellation() })
    model.start(true)
    runCurrent()
    advanceTimeBy(MapLocationViewModel.REQUEST_TIMEOUT_MILLIS)
    runCurrent()
    assertEquals(PositionSharingState.WaitingForLocation, model.uiState.value)
    assertTrue(positions.writes.isEmpty())
  }

  @Test
  fun aMissingFirstFixDoesNotCancelSharingAndTheNextLocationPublishes() = modelTest {
    val updates = MutableSharedFlow<DeviceLocationResult>()
    val source =
        object : DeviceLocationProvider {
          override suspend fun currentLocation() = DeviceLocationResult.NoFix

          override fun locationUpdates() = updates
        }
    val model = model(source)
    model.start(true)
    runCurrent()
    assertEquals(PositionSharingState.WaitingForLocation, model.uiState.value)
    assertTrue(positions.writes.isEmpty())
    updates.emit(result)
    runCurrent()
    assertEquals(PositionSharingState.Live, model.uiState.value)
    assertEquals(1, positions.writes.size)
  }

  @Test
  fun aStreamingFixPublishesWhileTheFirstRequestIsStillPending() = modelTest {
    val updates = MutableSharedFlow<DeviceLocationResult>()
    val source =
        object : DeviceLocationProvider {
          override suspend fun currentLocation(): DeviceLocationResult = awaitCancellation()

          override fun locationUpdates() = updates
        }
    val model = model(source)
    model.start(true)
    runCurrent()
    updates.emit(result)
    runCurrent()
    assertEquals(0L, testScheduler.currentTime)
    assertEquals(PositionSharingState.Live, model.uiState.value)
    assertEquals(1, positions.writes.size)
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
  fun discoveryCanBeRevokedWhileWaitingForAnotherFix() = modelTest {
    val updates = MutableSharedFlow<DeviceLocationResult>()
    val source =
        object : DeviceLocationProvider {
          override suspend fun currentLocation() = result

          override fun locationUpdates() = updates
        }
    val vm = model(source)
    vm.start(true)
    runCurrent()
    vm.setDiscoveryEnabled(true)
    runCurrent()
    assertEquals(DiscoverySharingState.DISCOVERABLE, vm.discoveryState.value)
    assertNotNull(positions.current)

    val nextFix = result
    result = DeviceLocationResult.NoFix
    updates.emit(result)
    runCurrent()
    assertEquals(PositionSharingState.WaitingForLocation, vm.uiState.value)
    assertNotNull(positions.current)
    val stopsBeforeWithdrawal = positions.stops

    vm.setDiscoveryEnabled(false)
    runCurrent()
    assertEquals(PositionSharingState.WaitingForLocation, vm.uiState.value)
    assertEquals(DiscoverySharingState.UNAVAILABLE, vm.discoveryState.value)
    assertEquals(stopsBeforeWithdrawal + 1, positions.stops)
    assertNull(positions.current)

    updates.emit(nextFix)
    runCurrent()
    assertEquals(PositionSharingState.Live, vm.uiState.value)
    assertEquals(DiscoverySharingState.PRIVATE, vm.discoveryState.value)
    assertEquals(1, positions.discoveryWrites)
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

  // #622: connection loss, then reconnection. Trip reads are the server-confirmed authorization.

  private fun TestScope.cycle(times: Int = 1) =
      repeat(times) {
        advanceTimeBy(INTERVAL)
        runCurrent()
      }

  private fun tripEndedDuringConnectionLossStopsWithoutPublishing(
      ended: Trip,
      vararg others: Trip,
  ) = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    assertEquals(PositionSharingState.Live, model.uiState.value)
    owned.value = RepositoryResult.Error(TripError.NetworkError)
    cycle(2)
    assertEquals(0, positions.stops)
    owned.value = RepositoryResult.Success(listOf(ended) + others)
    val fixes = reads
    cycle()
    assertEquals(PositionSharingState.Failed(SharingFailureReason.NO_TRIP), model.uiState.value)
    assertEquals(1, positions.stops)
    assertNull(positions.current)
    assertEquals(fixes, reads)
    assertEquals(listOf(OK, PUBLISH, NET, NET, OK), positions.events)
    owned.value = RepositoryResult.Success(listOf(trip))
    cycle(3)
    assertEquals(1, positions.attempts.size)
    assertEquals(PositionSharingState.Failed(SharingFailureReason.NO_TRIP), model.uiState.value)
  }

  @Test
  fun tripCompletedDuringConnectionLossStopsOnReconnectWithoutPublishing() =
      tripEndedDuringConnectionLossStopsWithoutPublishing(trip.copy(status = TripStatus.COMPLETED))

  @Test
  fun tripCancelledDuringConnectionLossStopsOnReconnectWithoutPublishing() =
      tripEndedDuringConnectionLossStopsWithoutPublishing(trip.copy(status = TripStatus.CANCELLED))

  @Test
  fun departurePassedDuringConnectionLossStopsOnReconnectWithoutPublishing() =
      tripEndedDuringConnectionLossStopsWithoutPublishing(trip.copy(scheduledAt = now))

  @Test
  fun aFailedOfflinePublishAlsoPreventsSwitchingTrips() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    positions.offlineOnce = true
    cycle()
    val later = trip.copy(id = "later", scheduledAt = trip.scheduledAt.plusSeconds(3600))
    owned.value = RepositoryResult.Success(listOf(trip.copy(status = TripStatus.COMPLETED), later))
    cycle()
    assertEquals(PositionSharingState.Failed(SharingFailureReason.NO_TRIP), model.uiState.value)
    assertEquals(2, positions.attempts.size)
    assertEquals("trip", positions.tripId)
  }

  @Test
  fun aFailedFirstPublishForAnotherTripDoesNotLetItResume() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    // The shared trip ends online; the first publication for the next trip fails offline.
    val later = trip.copy(id = "later", scheduledAt = trip.scheduledAt.plusSeconds(3600))
    owned.value = RepositoryResult.Success(listOf(trip.copy(status = TripStatus.COMPLETED), later))
    positions.offlineOnce = true
    cycle()
    cycle()
    assertEquals(PositionSharingState.Failed(SharingFailureReason.NO_TRIP), model.uiState.value)
    assertEquals(2, positions.attempts.size)
    assertEquals("trip", positions.tripId)
  }

  @Test
  fun theSharedTripResumesAfterConnectionLossEvenWhenAnotherTripNowRanksFirst() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    owned.value = RepositoryResult.Error(TripError.NetworkError)
    cycle(2)
    // Both trips are still eligible, but the new one departs earlier.
    val earlier = trip.copy(id = "earlier", scheduledAt = trip.scheduledAt.minusSeconds(1800))
    owned.value = RepositoryResult.Success(listOf(earlier, trip))
    // A first publication that fails offline keeps the same trip pinned.
    positions.offlineOnce = true
    cycle()
    assertEquals(2, positions.attempts.size)
    // The resumed trip keeps the share on the following cycles too.
    for (attempts in 3..4) {
      cycle()
      assertEquals(PositionSharingState.Live, model.uiState.value)
      assertEquals(0, positions.stops)
      assertEquals(attempts, positions.attempts.size)
      assertEquals("trip", positions.tripId)
    }
    // Once the resumed trip ends, sharing stops instead of moving to the other trip.
    owned.value =
        RepositoryResult.Success(listOf(earlier, trip.copy(status = TripStatus.COMPLETED)))
    cycle()
    assertEquals(PositionSharingState.Failed(SharingFailureReason.NO_TRIP), model.uiState.value)
    assertEquals(4, positions.attempts.size)
  }

  @Test
  fun changingVisibilityAfterAReconnectKeepsTheResumedTrip() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    owned.value = RepositoryResult.Error(TripError.NetworkError)
    cycle(2)
    val earlier = trip.copy(id = "earlier", scheduledAt = trip.scheduledAt.minusSeconds(1800))
    owned.value = RepositoryResult.Success(listOf(earlier, trip))
    cycle(2)
    assertEquals("trip", positions.tripId)
    // Turning on nearby discovery restarts the loop; it stays on the resumed trip.
    model.setDiscoveryEnabled(true)
    runCurrent()
    assertEquals(DiscoverySharingState.DISCOVERABLE, model.discoveryState.value)
    assertEquals(1, positions.discoveryWrites)
    assertEquals("trip", positions.tripId)
    cycle()
    assertEquals("trip", positions.tripId)
    // Only a new start by the owner returns to the next trip.
    model.stop().await()
    model.start(true)
    runCurrent()
    assertEquals("earlier", positions.tripId)
  }

  @Test
  fun aNewStartThatBeginsOfflinePublishesTheOwnersCurrentTrip() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    assertTrue(model.stop().await())
    val later = trip.copy(id = "later", scheduledAt = trip.scheduledAt.plusSeconds(3600))
    owned.value = RepositoryResult.Error(TripError.NetworkError)
    model.start(true)
    runCurrent()
    owned.value = RepositoryResult.Success(listOf(trip.copy(status = TripStatus.COMPLETED), later))
    cycle()
    assertEquals(PositionSharingState.Live, model.uiState.value)
    assertEquals("later", positions.tripId)
  }

  @Test
  fun anotherUpcomingTripAfterConnectionLossStopsInsteadOfSwitching() =
      tripEndedDuringConnectionLossStopsWithoutPublishing(
          trip.copy(status = TripStatus.COMPLETED),
          trip.copy(id = "later", scheduledAt = trip.scheduledAt.plusSeconds(3600)),
      )

  @Test
  fun firstSuccessfulReadAfterConnectionLossAuthorizesTheNextPublication() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    owned.value = RepositoryResult.Error(TripError.NetworkError)
    cycle(3)
    assertEquals(listOf(OK, PUBLISH, NET, NET, NET), positions.events)
    val gate = CompletableDeferred<Unit>()
    tripGate = gate
    owned.value = RepositoryResult.Success(listOf(trip))
    cycle()
    assertEquals(1, positions.attempts.size)
    gate.complete(Unit)
    runCurrent()
    assertEquals(listOf(OK, PUBLISH, NET, NET, NET, OK, PUBLISH), positions.events)
    assertEquals(2, positions.writes.size)
    assertEquals(PositionSharingState.Live, model.uiState.value)
  }

  private fun sessionChangeDuringPostReconnectReadPublishesNothing(next: String?) = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    owned.value = RepositoryResult.Error(TripError.NetworkError)
    cycle()
    val gate = CompletableDeferred<Unit>()
    tripGate = gate
    owned.value = RepositoryResult.Success(listOf(trip.copy(status = TripStatus.IN_PROGRESS)))
    cycle()
    identity.value = next
    runCurrent()
    gate.complete(Unit)
    runCurrent()
    assertEquals(1, positions.attempts.size)
    assertNull(positions.current)
    assertEquals(1, positions.stops)
    assertEquals(PositionSharingState.Off, model.uiState.value)
    cycle(3)
    assertEquals(1, positions.attempts.size)
    assertEquals(PositionSharingState.Off, model.uiState.value)
  }

  @Test
  fun signOutDuringPostReconnectTripReadPublishesNothing() =
      sessionChangeDuringPostReconnectReadPublishesNothing(null)

  @Test
  fun accountSwitchDuringPostReconnectTripReadPublishesNothing() =
      sessionChangeDuringPostReconnectReadPublishesNothing("another")

  private fun manualStopDuringPostReconnectReadPublishesNothing(request: Boolean) = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    owned.value = RepositoryResult.Error(TripError.NetworkError)
    cycle()
    val gate = CompletableDeferred<Unit>()
    tripGate = gate
    owned.value = RepositoryResult.Success(listOf(trip.copy(status = TripStatus.IN_PROGRESS)))
    cycle()
    val stopping = if (request) null.also { model.requestStop() } else model.stop()
    runCurrent()
    gate.complete(Unit)
    runCurrent()
    stopping?.let { assertTrue(it.await()) }
    assertEquals(1, positions.attempts.size)
    assertNull(positions.current)
    assertEquals(1, positions.stops)
    assertEquals(PositionSharingState.Off, model.uiState.value)
    val events = positions.events.size
    cycle(3)
    assertEquals(events, positions.events.size)
    assertEquals(PositionSharingState.Off, model.uiState.value)
  }

  @Test
  fun stopDuringPostReconnectTripReadPublishesNothingAndReconnectDoesNotRestart() =
      manualStopDuringPostReconnectReadPublishesNothing(request = false)

  @Test
  fun requestStopDuringPostReconnectTripReadPublishesNothingAndReconnectDoesNotRestart() =
      manualStopDuringPostReconnectReadPublishesNothing(request = true)

  @Test
  fun connectivityFlapsKeepASinglePublicationLoop() = modelTest {
    val model = model()
    model.start(true)
    runCurrent()
    val net = RepositoryResult.Error(TripError.NetworkError)
    val ok = RepositoryResult.Success(listOf(trip))
    for ((index, next) in listOf(net, ok, net, ok, net, net, ok, net, ok).withIndex()) {
      owned.value = next
      // A repeated opt-in mid-flap must replace, not duplicate, the loop.
      if (index == 4) {
        model.start(true)
        runCurrent()
      }
      val before = positions.events.count { it != PUBLISH }
      cycle()
      assertEquals(before + 1, positions.events.count { it != PUBLISH })
    }
    positions.events.forEachIndexed { i, event ->
      if (event == PUBLISH) assertEquals(OK, positions.events[i - 1])
      if (event == OK) assertEquals(PUBLISH, positions.events.getOrNull(i + 1))
    }
    assertEquals(positions.events.count { it == OK }, positions.writes.size)
    // Only the re-tap's replaced worker cleans up; flaps alone never delete.
    assertEquals(1, positions.stops)
    assertEquals(PositionSharingState.Live, model.uiState.value)
  }

  @Test
  fun offlineFixIsNeverResentAfterReconnectionAndAFreshFixIsUsed() = modelTest {
    var fixes = 0
    positions.offlineOnce = true
    val model =
        model(
            DeviceLocationProvider {
              val n = fixes++
              DeviceLocationResult.Available(
                  DeviceLocation(46.50 + n * 0.01, 6.56, 100f, 1000L + n * 100)
              )
            }
        )
    model.start(true)
    runCurrent()
    val dropped = positions.attempts.single()
    assertTrue(positions.writes.isEmpty())
    owned.value = RepositoryResult.Error(TripError.NetworkError)
    cycle()
    owned.value = RepositoryResult.Success(listOf(trip))
    cycle()
    val sent = positions.writes.single()
    assertEquals(now.minusMillis(500), dropped.capturedAt)
    assertEquals(now.minusMillis(400), sent.capturedAt)
    assertNotEquals(dropped.latitude, sent.latitude, 0.0)
    assertEquals(2, fixes)
    cycle(2)
    assertTrue(positions.writes.none { it.capturedAt == dropped.capturedAt })
    assertEquals(PositionSharingState.Live, model.uiState.value)
  }

  private companion object {
    const val INTERVAL = PositionSharingViewModel.PUBLICATION_INTERVAL_MILLIS
    const val OK = "read:ok"
    const val NET = "read:net"
    const val PUBLISH = "publish"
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
    val attempts = mutableListOf<CommandoPosition>()
    val events = mutableListOf<String>()

    override suspend fun publish(tripId: String, position: CommandoPosition) {
      attempts += position
      events += PUBLISH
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
