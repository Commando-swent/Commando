package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.lifecycle.ViewModelStore
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.CommandoPositionRepository
import com.commando.app.data.repository.location.FakeCommandoPositionRepository
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderNegotiationRepository
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.data.repository.payments.FakePaymentRepository
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.PaymentResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.*
import com.commando.app.ui.home.HomeOrderUpdate
import com.commando.app.ui.trips.discoveryTrip
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.time.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

/** Reactive mode changes, privacy, filtering, expiration and session-bound subscription cleanup. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveMapViewModelTest {
  @get:Rule val main = MainDispatcherRule()
  private val store = ViewModelStore()
  private val now = Instant.parse("2026-11-17T10:00:00Z")
  private val identity = MutableStateFlow<String?>("viewer")
  private val a =
      discoveryTrip(
          "a",
          TripLocations.stores.first(),
          CAMPUS_DISCOVERY_CENTER,
          now.plusSeconds(3600),
          "alice",
          now,
      )
  private val b = a.copy(id = "b", ownerId = "bob", status = TripStatus.COMPLETED)
  private val feed =
      MutableStateFlow<TripResult<List<Trip>>?>(RepositoryResult.Success(listOf(a, b)))
  private val orders =
      MutableStateFlow<OrderResult<List<Order>>?>(RepositoryResult.Success(emptyList()))
  private val point = MutableStateFlow<Location?>(null)
  private val criteria = MutableStateFlow(TripSearchCriteria())
  private val fixes =
      MutableStateFlow<CommandoPosition?>(CommandoPosition(46.521, 6.566, 20.0, now))
  private var failPosition = false
  private var failLookup = false
  private val observed = mutableListOf<String?>()
  private val repository =
      object : TripRepository by FakeTripRepository("viewer", initialTrips = listOf(a, b)) {
        override fun observeUpcomingTrips() = feed

        override suspend fun getTripById(tripId: String) =
            if (failLookup) RepositoryResult.Error(TripError.NotFound)
            else
                RepositoryResult.Success(
                    when (tripId) {
                      "a" -> a
                      "c" -> a.copy(id = "c")
                      else -> b
                    }
                )
      }
  private val positions =
      object : CommandoPositionRepository by FakeCommandoPositionRepository(identity) {
        override fun observe(ownerId: String, orderId: String?): Flow<CommandoPosition?> = flow {
          observed += orderId
          if (failPosition || orderId == "wrong") error("Unavailable")
          emitAll(fixes)
        }

        override fun observeDiscovery(ownerId: String, tripId: String) = observe(ownerId, null)
      }

  private fun model(
      clock: Clock = Clock.fixed(now, ZoneOffset.UTC),
      tripRepo: TripRepository = repository,
      positionRepo: CommandoPositionRepository = positions,
      preferredOrderId: String? = null,
      online: StateFlow<Boolean> = MutableStateFlow(true),
      payments: PaymentRepository? = null,
      negotiation: Lazy<OrderNegotiationRepository>? = null,
      replacements: Lazy<SubstitutionRepository>? = null,
  ): LiveMapViewModel =
      LiveMapViewModel(
              object : OrderRepository by FakeOrderRepository({ identity.value }) {
                override fun observeMyOrders() = orders
              },
              tripRepo,
              positionRepo,
              { identity.value },
              identity,
              point,
              criteria,
              clock,
              preferredOrderId = preferredOrderId,
              online = online,
              payments = payments?.let { lazyOf(it) },
              negotiation = negotiation,
              replacements = replacements,
          )
          .also {
            store.put("live", it)
            it.start()
          }

  private fun modelTest(block: suspend TestScope.() -> Unit) = runTest {
    try {
      block()
    } finally {
      store.clear()
      runCurrent()
    }
  }

  private fun content(model: LiveMapViewModel): LiveMapState.Content {
    assertTrue(
        "Expected content, got ${model.uiState.value}",
        model.uiState.value is LiveMapState.Content,
    )
    return model.uiState.value as LiveMapState.Content
  }

  private fun order(id: String, tripId: String = "a", status: OrderStatus = OrderStatus.PENDING) =
      Order(
          id = id,
          requesterId = "viewer",
          tripId = tripId,
          items = listOf(OrderItem("milk", "Milk", 200, 1)),
          commissionCents = 0,
          status = status,
          createdAt = now,
      )

  @Test
  fun unknownAndFailedOrdersNeverEnterDiscoveryAndConfirmedFeedsRecover() = modelTest {
    orders.value = null
    val vm = model()
    runCurrent()
    assertEquals(LiveMapState.Loading, vm.uiState.value)
    assertTrue(observed.isEmpty())
    orders.value = RepositoryResult.Error(OrderError.Unknown)
    runCurrent()
    assertEquals(LiveMapState.Unavailable, vm.uiState.value)
    orders.value = RepositoryResult.Success(emptyList())
    runCurrent()
    assertEquals(listOf("alice"), content(vm).commandos.map { it.ownerId })
    feed.value = null
    runCurrent()
    assertEquals(LiveMapState.Loading, vm.uiState.value)
    feed.value = RepositoryResult.Error(TripError.NetworkError)
    runCurrent()
    assertEquals(LiveMapState.Unavailable, vm.uiState.value)
    feed.value = RepositoryResult.Success(emptyList())
    runCurrent()
    assertTrue(content(vm).commandos.isEmpty())
  }

  @Test
  fun activeStatusesGroupEveryLinkAndClosedTripsWhileTerminalOrdersRestoreDiscovery() = modelTest {
    val vm = model()
    orders.value = RepositoryResult.Success(listOf(order("one"), order("two"), order("three", "b")))
    feed.value = RepositoryResult.Error(TripError.NetworkError)
    runCurrent()
    assertEquals(LiveMapMode.TRACKING, content(vm).mode)
    assertEquals(2, content(vm).commandos.size)
    assertEquals(listOf("one", "two"), content(vm).commandos.first().orders.map { it.id })
    fixes.value = null
    runCurrent()
    assertEquals(2, content(vm).commandos.size)
    assertTrue(content(vm).commandos.all { it.position == null })
    for (status in OrderStatus.entries) {
      orders.value = RepositoryResult.Success(listOf(order("one", status = status)))
      feed.value = RepositoryResult.Success(listOf(a))
      runCurrent()
      assertEquals(
          status.name,
          if (status.isActiveForTracking()) LiveMapMode.TRACKING else LiveMapMode.DISCOVERY,
          content(vm).mode,
      )
    }
  }

  @Test
  fun discoveryReactsToFiltersPositionsAndTripRemoval() = modelTest {
    val vm = model()
    runCurrent()
    assertEquals(1, content(vm).commandos.size)
    criteria.value = TripSearchCriteria(store = StoreFilter.COOP)
    runCurrent()
    assertTrue(content(vm).commandos.isEmpty())
    criteria.value =
        TripSearchCriteria(
            period = DeparturePeriod.Custom(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 19))
        )
    runCurrent()
    assertEquals(CriteriaProblem.INVALID_RANGE, content(vm).criteriaProblem)
    criteria.value = TripSearchCriteria()
    point.value = Location("Far", 0.0, 0.0)
    runCurrent()
    assertTrue(content(vm).commandos.isEmpty())
    point.value = null
    fixes.value = fixes.value!!.copy(latitude = 0.0)
    runCurrent()
    assertNull(content(vm).commandos.single().position)
    assertEquals(listOf(a), content(vm).commandos.single().trips)
    fixes.value = CommandoPosition(46.521, 6.566, 20.0, now)
    runCurrent()
    feed.value = RepositoryResult.Success(listOf(a.copy(ownerId = "viewer")))
    runCurrent()
    assertTrue(content(vm).commandos.isEmpty())
  }

  @Test
  fun discoveryKeepsPublicNearbyHandoffsAndExcludesTripsWithNoCapacity() = modelTest {
    val full = a.copy(id = "full", ownerId = "full-owner", capacity = 1, acceptedOrderCount = 1)
    val far = a.copy(id = "far", ownerId = "far-owner", handoffLocation = Location("Far", 0.0, 0.0))
    fixes.value = null
    feed.value = RepositoryResult.Success(listOf(full, a, far))
    val vm = model()
    runCurrent()
    val entry = content(vm).commandos.single()
    assertEquals(listOf(a), entry.trips)
    assertNull(entry.position)
  }

  @Test
  fun incomingFixIsVisibleBeforeTheNextRefreshTick() = modelTest {
    val clock =
        object : Clock() {
          override fun getZone() = ZoneOffset.UTC

          override fun withZone(zone: ZoneId) = this

          override fun instant() = now.plusMillis(testScheduler.currentTime)
        }
    val vm = model(clock)
    runCurrent()
    assertNotNull(content(vm).commandos.single().position)
    advanceTimeBy(400)
    val next = fixes.value!!.copy(longitude = 6.568, capturedAt = clock.instant().minusMillis(100))
    fixes.value = next
    runCurrent()
    assertEquals(next, content(vm).commandos.single().position)
  }

  @Test
  fun quietExpiryClearsCoordinatesButRetainsTrackingSummaries() = modelTest {
    val clock =
        object : Clock() {
          override fun getZone() = ZoneOffset.UTC

          override fun withZone(zone: ZoneId) = this

          override fun instant() = now.plusMillis(testScheduler.currentTime)
        }
    orders.value = RepositoryResult.Success(listOf(order("one")))
    val vm = model(clock)
    runCurrent()
    assertNotNull(content(vm).commandos.single().position)
    advanceTimeBy(120_000)
    runCurrent()
    assertNull(content(vm).commandos.single().position)
    assertEquals("one", content(vm).commandos.single().orders.single().id)
    for (bad in
        listOf(
            CommandoPosition(46.521, 6.566, 1.0, now.plusSeconds(1000)),
            CommandoPosition(91.0, 6.566, 1.0, clock.instant()),
        )) {
      fixes.value = bad
      runCurrent()
      assertNull(content(vm).commandos.single().position)
    }
  }

  @Test
  fun failedWitnessFallsBackAndRetryReplacesSubscriptions() = modelTest {
    orders.value = RepositoryResult.Success(listOf(order("wrong"), order("z", "c")))
    val vm = model()
    runCurrent()
    assertNotNull(content(vm).commandos.single().position)
    assertTrue(observed.containsAll(listOf("wrong", "z")))
    failPosition = true
    vm.start()
    runCurrent()
    assertTrue(content(vm).commandos.all { it.positionUnavailable })
    failPosition = false
    vm.start()
    runCurrent()
    assertNotNull(content(vm).commandos.last().position)
    vm.stop()
    runCurrent()
    assertEquals(0, orders.subscriptionCount.value)
    assertEquals(0, fixes.subscriptionCount.value)
    assertEquals(LiveMapState.Loading, vm.uiState.value)
  }

  @Test
  fun trackingOrderUpdatesReadOnlyWhileSubscribedAndOnline() = modelTest {
    val accepted =
        order("accepted", status = OrderStatus.ACCEPTED).copy(paymentDueAt = now.plusSeconds(3600))
    orders.value = RepositoryResult.Success(listOf(accepted))
    val online = MutableStateFlow(true)
    var reads = 0
    val payments =
        object :
            PaymentRepository by FakePaymentRepository(
                { identity.value },
                listOf(accepted),
                mapOf(a.id to a.ownerId),
            ) {
          override suspend fun getPayment(orderId: String): PaymentResult<Payment?> {
            reads++
            return RepositoryResult.Success(null)
          }
        }
    val vm = model(online = online, payments = payments)
    runCurrent()
    assertEquals(0, reads)
    val observer =
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
          vm.orderUpdates.collect()
        }
    runCurrent()
    assertEquals(mapOf(accepted.id to HomeOrderUpdate.PAY), vm.orderUpdates.value)
    assertEquals(1, reads)

    online.value = false
    advanceTimeBy(20_000)
    runCurrent()
    assertTrue(vm.orderUpdates.value.isEmpty())
    assertEquals(1, reads)

    online.value = true
    runCurrent()
    assertEquals(2, reads)
    observer.cancel()
    advanceTimeBy(20_000)
    runCurrent()
    assertEquals(2, reads)
  }

  @Test
  fun trackingSwitchesFromOfferReadsToReplacementReadsAfterAcceptance() = modelTest {
    val pending = order("tracked")
    val accepted = pending.copy(status = OrderStatus.ACCEPTED)
    val offer =
        OrderNegotiation(
            pending,
            a,
            OrderOffer(
                1,
                a.ownerId,
                OrderTerms(pending.commissionCents, a.handoffLocation.name, now.plusSeconds(7200)),
            ),
            OfferStatus.OPEN,
        )
    val negotiation = mockk<OrderNegotiationRepository>()
    val replacements = mockk<SubstitutionRepository>()
    val item = accepted.items.single()
    val proposal =
        ReplacementProposal(
            item.productId,
            "Oat drink",
            220,
            ReplacementResponse.PENDING,
            now,
        )
    coEvery { negotiation[pending.id] } returns RepositoryResult.Success(offer)
    coEvery { replacements.getReplacements(accepted.id) } returns
        RepositoryResult.Success(mapOf(item.productId to proposal))
    val offerSource = lazy { negotiation }
    val replacementSource = lazy { replacements }
    val vm = model(negotiation = offerSource, replacements = replacementSource)
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.orderUpdates.collect() }

    orders.value = RepositoryResult.Success(listOf(pending))
    runCurrent()
    assertEquals(mapOf(pending.id to HomeOrderUpdate.COUNTEROFFER_TO_REVIEW), vm.orderUpdates.value)
    assertFalse(replacementSource.isInitialized())

    orders.value = RepositoryResult.Success(listOf(accepted))
    runCurrent()
    assertEquals(mapOf(accepted.id to HomeOrderUpdate.REPLACEMENT), vm.orderUpdates.value)

    vm.selectMode(LiveMapMode.DISCOVERY)
    runCurrent()
    advanceTimeBy(20_000)
    runCurrent()
    assertTrue(vm.orderUpdates.value.isEmpty())
    coVerify(exactly = 1) { negotiation[pending.id] }
    coVerify(exactly = 1) { replacements.getReplacements(accepted.id) }
  }

  @Test
  fun focusedRouteUsesOnlyTheTripAuthorizedForItsOrder() = modelTest {
    val otherTrip = a.copy(id = "c")
    val person =
        LiveCommando(
            a.ownerId,
            listOf(a, otherTrip),
            listOf(order("first"), order("second", "c")),
            position = fixes.value,
            positionTripId = otherTrip.id,
        )
    val live = LiveMapState.Content(LiveMapMode.TRACKING, listOf(person))
    val destination = CAMPUS_MAP_PROJECTION.project(otherTrip.handoffLocation)

    assertNull(mapRouteEndpoints(null, null, null, live, null, "first").end)
    assertEquals(destination, mapRouteEndpoints(null, null, null, live, null, "second").end)
    assertEquals(destination, mapRouteEndpoints(null, null, null, live, null, null).end)
  }

  @Test
  fun liveOwnerRouteDefaultsToTheStoreBeforeDepartureAndHandoffAfterwards() = modelTest {
    val fix = DeviceLocation(46.522, 6.566, 30f, 0L)
    val start = CAMPUS_MAP_PROJECTION.project(Location("", fix.latitude, fix.longitude))
    val published = a.copy(store = a.store.copy(latitude = 46.523, longitude = 6.567))
    val preview = mapRouteEndpoints(published, null, null, null, null, null)
    assertTrue(preview.preview)
    assertEquals(CAMPUS_MAP_PROJECTION.project(published.handoffLocation), preview.end)

    assertEquals(
        MapRouteEndpoints(start, CAMPUS_MAP_PROJECTION.project(published.store)),
        mapRouteEndpoints(published, null, fix, null, null, null),
    )
    assertEquals(
        MapRouteEndpoints(start, CAMPUS_MAP_PROJECTION.project(published.handoffLocation)),
        mapRouteEndpoints(
            published.copy(status = TripStatus.IN_PROGRESS),
            null,
            fix,
            null,
            null,
            null,
        ),
    )
  }

  @Test
  fun focusedOrderChoosesItsTripAsTheFirstPositionWitness() = modelTest {
    orders.value = RepositoryResult.Success(listOf(order("first"), order("focused", "c")))
    val vm = model(preferredOrderId = "focused")
    runCurrent()

    assertEquals(listOf("focused"), observed)
    val person = content(vm).commandos.single()
    assertEquals(fixes.value, person.position)
    assertEquals("c", person.positionTripId)
  }

  @Test
  fun trackingUsesTheFirstOrderWithoutFocusAndClearsTheTripWhenItsFixDisappears() = modelTest {
    orders.value = RepositoryResult.Success(listOf(order("first"), order("second", "c")))
    val vm = model()
    runCurrent()
    assertEquals(listOf("first"), observed)
    assertEquals("a", content(vm).commandos.single().positionTripId)

    fixes.value = null
    runCurrent()
    assertNull(content(vm).commandos.single().positionTripId)
  }

  @Test
  fun switchingSharedTripRetriesEarlierWitnessWithoutOrderChanges() = modelTest {
    val sharedTrip = MutableStateFlow("c")
    val attempts = mutableListOf<String?>()
    val switchingPositions =
        object : CommandoPositionRepository by positions {
          override fun observe(ownerId: String, orderId: String?) = flow {
            attempts += orderId
            emitAll(
                sharedTrip.map { tripId ->
                  check(tripId == if (orderId == "one") "a" else "c")
                  fixes.value
                }
            )
          }
        }
    orders.value = RepositoryResult.Success(listOf(order("one"), order("two", "c")))
    val vm = model(positionRepo = switchingPositions)
    runCurrent()
    assertEquals(listOf("one", "two"), attempts)
    assertNotNull(content(vm).commandos.single().position)

    sharedTrip.value = "a"
    runCurrent()
    assertNull(content(vm).commandos.single().position)
    advanceTimeBy(LiveMapViewModel.WITNESS_RETRY_MILLIS)
    runCurrent()
    val person = content(vm).commandos.single()
    assertNotNull(person.position)
    assertFalse(person.positionUnavailable)
    assertEquals(listOf("one", "two"), person.orders.map { it.id })
    assertEquals(listOf("one", "two", "one"), attempts)
    assertEquals(1, sharedTrip.subscriptionCount.value)
  }

  @Test
  fun exhaustedWitnessesRecoverAutomaticallyAndStopCancelsBackoff() = modelTest {
    orders.value = RepositoryResult.Success(listOf(order("one")))
    failPosition = true
    val vm = model()
    runCurrent()
    assertTrue(content(vm).commandos.single().positionUnavailable)
    assertNull(content(vm).commandos.single().positionTripId)
    assertEquals(listOf("one"), observed)
    advanceTimeBy(LiveMapViewModel.WITNESS_RETRY_MILLIS - 1)
    runCurrent()
    assertEquals(listOf("one"), observed)
    failPosition = false
    advanceTimeBy(1)
    runCurrent()
    assertNotNull(content(vm).commandos.single().position)
    assertFalse(content(vm).commandos.single().positionUnavailable)

    failPosition = true
    vm.start()
    runCurrent()
    vm.stop()
    runCurrent()
    val attemptsAtStop = observed.size
    advanceTimeBy(3 * LiveMapViewModel.WITNESS_RETRY_MILLIS)
    runCurrent()
    assertEquals(attemptsAtStop, observed.size)
    assertEquals(0, fixes.subscriptionCount.value)
    assertEquals(LiveMapState.Loading, vm.uiState.value)
  }

  @Test
  fun explicitEmptyTrackingStaysOnOrdersAndRejectsChangesAfterSignOut() = modelTest {
    orders.value = RepositoryResult.Success(emptyList())
    val vm = model()
    vm.selectMode(LiveMapMode.TRACKING)
    runCurrent()
    assertEquals(LiveMapMode.TRACKING, content(vm).mode)
    assertTrue(content(vm).commandos.isEmpty())
    assertEquals(0, feed.subscriptionCount.value)

    identity.value = null
    runCurrent()
    vm.selectMode(LiveMapMode.DISCOVERY)
    assertEquals(LiveMapMode.TRACKING, vm.selectedMode.value)
    assertEquals(LiveMapState.Loading, vm.uiState.value)
  }

  @Test
  fun accountChangeClearsQuietListenersAndReturningAccountCannotRestart() = modelTest {
    val vm = model()
    runCurrent()
    identity.value = "other"
    runCurrent()
    identity.value = "viewer"
    vm.start()
    runCurrent()
    assertEquals(LiveMapState.Loading, vm.uiState.value)
    assertEquals(0, orders.subscriptionCount.value)
    assertEquals(0, feed.subscriptionCount.value)
    assertEquals(0, fixes.subscriptionCount.value)
  }

  @Test
  fun discoveryPositionFailureClearsMarkersAndRetryRecovers() = modelTest {
    failPosition = true
    val vm = model()
    runCurrent()
    assertEquals(LiveMapMode.DISCOVERY, content(vm).mode)
    assertNull(content(vm).commandos.single().position)
    assertEquals(listOf(a), content(vm).commandos.single().trips)
    failPosition = false
    vm.start()
    runCurrent()
    assertEquals(listOf("alice"), content(vm).commandos.map { it.ownerId })
    assertNotNull(content(vm).commandos.single().position)
  }

  @Test
  fun lateTripLookupCannotRestoreCoordinatesAfterAnAccountChange() = modelTest {
    val reply = CompletableDeferred<TripResult<Trip>>()
    val delayed =
        object : TripRepository by repository {
          override suspend fun getTripById(tripId: String) =
              withContext(NonCancellable) { reply.await() }
        }
    orders.value = RepositoryResult.Success(listOf(order("one")))
    val vm = model(tripRepo = delayed)
    runCurrent()
    identity.value = "other"
    runCurrent()
    reply.complete(RepositoryResult.Success(a))
    runCurrent()
    assertEquals(LiveMapState.Loading, vm.uiState.value)
    assertEquals(0, fixes.subscriptionCount.value)
    assertTrue(observed.isEmpty())
  }

  @Test
  fun foreignOrdersOrMissingAssociatedTripsFailClosed() = modelTest {
    orders.value = RepositoryResult.Success(listOf(order("one").copy(requesterId = "other")))
    val vm = model()
    runCurrent()
    assertEquals(LiveMapState.Unavailable, vm.uiState.value)
    orders.value = RepositoryResult.Success(listOf(order("one")))
    failLookup = true
    vm.start()
    runCurrent()
    assertEquals(LiveMapState.Unavailable, vm.uiState.value)
  }
}
