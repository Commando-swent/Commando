package com.commando.app.data.repository

// AI assistance: OpenAI Codex; trip-owner query tests (#147), closed-trip creation (#233),
// Commando cancellation (#401): Claude Code.
// AI assistance: Claude Code (independent creation-intent parity tests, #620).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.PaymentResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.FinalSettlement
import com.commando.app.model.Location
import com.commando.app.model.Order
import com.commando.app.model.OrderDecision
import com.commando.app.model.OrderDecision.ACCEPT
import com.commando.app.model.OrderDecision.REJECT
import com.commando.app.model.OrderDraft
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.Payment
import com.commando.app.model.PaymentStatus
import com.commando.app.model.Refund
import com.commando.app.model.RefundStatus
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeOrderRepositoryTest {
  private val time = Instant.parse("2026-10-13T12:00:00Z")
  private val tripId = "trip-demo-1"
  private val item = OrderItem("oat-milk", "Oat milk", 220, 2)
  private val input = OrderDraft(tripId, listOf(item), 150)
  private var userId: String? = "requester-demo"

  @Test
  fun submissionIsVisibleThroughBothReadOperationsOnTheSameInstance() = runTest {
    val repository = fake()
    val order = repository.createOrder(input).data()

    assertEquals("order-demo-1", order.id)
    assertEquals("requester-demo", order.requesterId)
    assertEquals(tripId, order.tripId)
    assertEquals(listOf(item), order.items)
    assertEquals(150, order.commissionCents)
    assertEquals(OrderStatus.PENDING, order.status)
    assertEquals(time, order.createdAt)
    assertEquals(RepositoryResult.Success(order), repository.getOrderById(order.id))
    assertEquals(listOf(order), repository.getMyOrders().data())
    assertTrue(fake().getMyOrders().data().isEmpty())
  }

  @Test
  fun submissionUsesInjectedIdentityClockAndIds() = runTest {
    var idCounter = 0
    var clockReads = 0
    val repository =
        FakeOrderRepository(
            { userId },
            now = {
              clockReads++
              time
            },
            newId = { "order-${++idCounter}" },
        )
    val first = repository.createOrder(input).data()
    userId = "another-requester"
    val second = repository.createOrder(input).data()

    assertNotEquals(first.id, second.id)
    assertEquals("another-requester", second.requesterId)
    assertEquals(2, clockReads)
    assertEquals(listOf(second), repository.getMyOrders().data())
  }

  @Test
  fun missingSessionRejectsEveryOperationEvenWhenAnErrorIsForced() = runTest {
    val repository = fake(listOf(order()))
    repository.forcedError = OrderError.Unknown
    listOf(null, "", "  ").forEach { missing ->
      userId = missing
      assertEquals(
          RepositoryResult.Error(OrderError.NotAuthenticated),
          repository.createOrder(input),
      )
      assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), repository.getMyOrders())
      assertEquals(
          RepositoryResult.Error(OrderError.NotAuthenticated),
          repository.getOrderById("order-demo-1"),
      )
    }
  }

  @Test
  fun requesterCanReadButOtherAccountsCannot() = runTest {
    val repository = fake(listOf(order()))
    assertEquals(RepositoryResult.Success(order()), repository.getOrderById("order-demo-1"))
    userId = "other-demo"
    assertEquals(
        RepositoryResult.Error(OrderError.PermissionDenied),
        repository.getOrderById("order-demo-1"),
    )
    assertTrue(repository.getMyOrders().data().isEmpty())
  }

  @Test
  fun listFiltersAccountsAndSortsNewestFirstWithStableTies() = runTest {
    val older = order("older", time.minusSeconds(1))
    val a = order("a")
    val b = order("b")
    val other = order("other").copy(requesterId = "other-demo")
    val repository = fake(listOf(b, older, other, a))
    assertEquals(listOf(a, b, older), repository.getMyOrders().data())
    userId = "other-demo"
    assertEquals(listOf(other), repository.getMyOrders().data())
  }

  @Test
  fun missingAndBlankIdsHaveDifferentErrors() = runTest {
    val repository = fake()
    assertEquals(RepositoryResult.Error(OrderError.NotFound), repository.getOrderById("missing"))
    assertEquals(RepositoryResult.Error(OrderError.InvalidData), repository.getOrderById("  "))
  }

  @Test
  fun invalidSubmissionsNeverInsertAnOrder() = runTest {
    val repository = fake()
    val invalidItems =
        listOf(
            item.copy(productId = " "),
            item.copy(name = " "),
            item.copy(quantity = 0),
            item.copy(quantity = -1),
            item.copy(unitPriceCents = -1),
        )
    val invalidInputs =
        invalidItems.map { input.copy(items = listOf(it)) } +
            listOf(
                input.copy(commissionCents = -1),
                input.copy(items = emptyList()),
                input.copy(items = listOf(item, item)),
                input.copy(tripId = " "),
            )
    invalidInputs.forEach {
      assertEquals(RepositoryResult.Error(OrderError.InvalidData), repository.createOrder(it))
    }
    assertTrue(repository.getMyOrders().data().isEmpty())
  }

  @Test
  fun freeProductsAndZeroCommissionAreValid() = runTest {
    val free =
        input.copy(
            items = listOf(item.copy(unitPriceCents = 0, quantity = 1)),
            commissionCents = 0,
        )
    assertEquals(0, fake().createOrder(free).data().commissionCents)
  }

  @Test
  fun monetaryOverflowIsRejectedWithoutWrapping() = runTest {
    val repository = fake()
    val huge = item.copy(unitPriceCents = Int.MAX_VALUE, quantity = 1)
    val overflowing =
        listOf(
            OrderDraft(tripId, listOf(huge.copy(quantity = 2))),
            OrderDraft(tripId, listOf(huge, item.copy(productId = "bread", quantity = 1))),
            OrderDraft(tripId, listOf(huge), 1),
        )
    overflowing.forEach {
      assertEquals(RepositoryResult.Error(OrderError.InvalidData), repository.createOrder(it))
    }
    assertEquals(
        Int.MAX_VALUE,
        repository
            .createOrder(OrderDraft(tripId, listOf(huge)))
            .data()
            .items
            .single()
            .unitPriceCents,
    )
  }

  @Test
  fun injectedFailurePreservesStorageAndRetryCreatesOneOrder() = runTest {
    val repository = fake()
    repository.forcedError = OrderError.Unknown
    assertEquals(RepositoryResult.Error(OrderError.Unknown), repository.createOrder(input))
    assertEquals(RepositoryResult.Error(OrderError.Unknown), repository.getMyOrders())
    assertEquals(RepositoryResult.Error(OrderError.Unknown), repository.getOrderById("missing"))
    repository.forcedError = null
    assertTrue(repository.getMyOrders().data().isEmpty())
    repository.createOrder(input)
    assertEquals(1, repository.getMyOrders().data().size)
  }

  @Test
  fun idCollisionAndBlankGeneratedIdCannotOverwriteOrInsert() = runTest {
    val stored = order()
    val repository = fake(listOf(stored))
    assertEquals(
        RepositoryResult.Error(OrderError.Unknown),
        repository.createOrder(input.copy(commissionCents = 900)),
    )
    assertEquals(listOf(stored), repository.getMyOrders().data())
    val blank = FakeOrderRepository({ userId }, newId = { " " })
    assertEquals(RepositoryResult.Error(OrderError.Unknown), blank.createOrder(input))
    assertTrue(blank.getMyOrders().data().isEmpty())
  }

  @Test
  fun callerMutationCannotChangeSeededSubmittedOrReturnedOrders() = runTest {
    val items = mutableListOf(item, item.copy(productId = "bread"))
    val seeded = fake(listOf(order().copy(items = items)))
    val submitted = fake()
    val result = submitted.createOrder(input.copy(items = items)).data()
    items.clear()
    assertEquals(2, seeded.getOrderById("order-demo-1").data().items.size)
    assertEquals(2, result.items.size)
    (result.items as MutableList).clear()
    val read = submitted.getOrderById(result.id).data()
    assertEquals(2, read.items.size)
    (read.items as MutableList).clear()
    assertEquals(2, submitted.getMyOrders().data().single().items.size)
  }

  @Test
  fun invalidFixturesFailAtSetupInsteadOfSilentlyReplacingData() {
    val invalid =
        listOf(
            order().copy(id = " "),
            order().copy(requesterId = " "),
            order().copy(items = emptyList()),
            order().copy(commissionCents = -1),
        )
    invalid.forEach { fixture ->
      assertThrows(IllegalArgumentException::class.java) { fake(listOf(fixture)) }
    }
    assertThrows(IllegalArgumentException::class.java) { fake(listOf(order(), order())) }
  }

  @Test
  fun concurrentCreatesKeepDistinctOrders() = runTest {
    var nextId = 0
    val repository =
        FakeOrderRepository({ "requester-demo" }, now = { time }, newId = { "order-${++nextId}" })
    val results =
        (1..40)
            .map { async(Dispatchers.Default) { repository.createOrder(input).data() } }
            .awaitAll()
    assertEquals(40, results.map { it.id }.distinct().size)
    assertEquals(40, repository.getMyOrders().data().size)
  }

  @Test
  fun cancellationPropagatesWithoutWritingAndReleasesTheLock() = runTest {
    var cancel = true
    val repository =
        FakeOrderRepository(
            { userId },
            now = { time },
            newId = {
              if (cancel) throw CancellationException("cancelled")
              "order-demo-1"
            },
        )
    try {
      repository.createOrder(input)
      org.junit.Assert.fail("Cancellation must propagate")
    } catch (_: CancellationException) {
      cancel = false
    }
    assertTrue(repository.getMyOrders().data().isEmpty())
    assertEquals("order-demo-1", repository.createOrder(input).data().id)
  }

  @Test
  fun creationRejectsSelfOrdersWithoutConsumingIdsOrChangingLegacyOrders() = runTest {
    var generatedIds = 0
    val legacy = order().copy(requesterId = "commando")
    val repository =
        FakeOrderRepository(
            { userId },
            listOf(legacy),
            now = { time },
            newId = { "new-${++generatedIds}" },
            tripRepository = trips(),
        )
    userId = "commando"
    assertEquals(failure(OrderError.OwnTrip), repository.createOrder(input))
    assertEquals(0, generatedIds)
    assertEquals(listOf(legacy), repository.getMyOrders().data())
    assertEquals(RepositoryResult.Success(legacy), repository.getOrderById(legacy.id))
    userId = "requester-demo"
    val saved = repository.createOrder(input).data()
    assertEquals("new-1", saved.id)
    assertEquals(userId, saved.requesterId)
    assertEquals(listOf(saved), repository.getMyOrders().data())
  }

  @Test
  fun creationDoesNotInsertWhenInjectedTripLookupFailsOrReturnsAnotherTrip() = runTest {
    val source = trips()
    val repository = FakeOrderRepository({ userId }, now = { time }, tripRepository = source)
    for ((error, expected) in
        listOf(
            TripError.NotFound to OrderError.NotFound,
            TripError.PermissionDenied to OrderError.PermissionDenied,
            TripError.NetworkError to OrderError.Unknown,
            TripError.InvalidData to OrderError.Unknown,
            TripError.Unknown to OrderError.Unknown,
        )) {
      source.forcedError = error
      assertEquals(failure(expected), repository.createOrder(input))
      assertTrue(repository.getMyOrders().data().isEmpty())
    }
    source.forcedError = null
    val mismatched =
        object : TripRepository by source {
          override suspend fun getTripById(tripId: String): TripResult<Trip> =
              source.getTripById(this@FakeOrderRepositoryTest.tripId)
        }
    val wrong = FakeOrderRepository({ userId }, now = { time }, tripRepository = mismatched)
    assertEquals(failure(OrderError.InvalidData), wrong.createOrder(input.copy(tripId = "another")))
    assertTrue(wrong.getMyOrders().data().isEmpty())
  }

  @Test
  fun creationDiscardsAnAccountChangeDuringTripLookup() = runTest {
    val entered = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val source = trips()
    val delayed =
        object : TripRepository by source {
          override suspend fun getTripById(tripId: String): TripResult<Trip> {
            entered.complete(Unit)
            release.await()
            return source.getTripById(tripId)
          }
        }
    val repository = FakeOrderRepository({ userId }, now = { time }, tripRepository = delayed)
    val pending = async { repository.createOrder(input) }
    entered.await()
    userId = "new-account"
    release.complete(Unit)
    assertEquals(failure(OrderError.NotAuthenticated), pending.await())
    assertTrue(repository.getMyOrders().data().isEmpty())
    assertTrue(repository.createOrder(input) is RepositoryResult.Success)
  }

  @Test
  fun creationOnUnpublishedTripReturnsTripUnavailableAndStoresNothing() = runTest {
    for (status in TripStatus.entries - TripStatus.PUBLISHED) {
      val repository =
          FakeOrderRepository({ userId }, now = { time }, tripRepository = trips(status = status))
      assertEquals(status.name, failure(OrderError.TripUnavailable), repository.createOrder(input))
      assertTrue(repository.getMyOrders().data().isEmpty())
    }
    val published = FakeOrderRepository({ userId }, now = { time }, tripRepository = trips())
    assertTrue(published.createOrder(input) is RepositoryResult.Success)
  }

  @Test
  fun creationLookupExceptionsAndCancellationLeaveStorageAndMutexUsable() = runTest {
    for (scenario in listOf("exception", "account-change", "cancellation")) {
      userId = "requester-demo"
      var failing = true
      val source = trips()
      val throwing =
          object : TripRepository by source {
            override suspend fun getTripById(tripId: String): TripResult<Trip> {
              if (failing) {
                if (scenario == "account-change") userId = "new-account"
                if (scenario == "cancellation") throw CancellationException("cancelled")
                error("Trip lookup failed")
              }
              return source.getTripById(tripId)
            }
          }
      val repository = FakeOrderRepository({ userId }, now = { time }, tripRepository = throwing)
      if (scenario == "cancellation") {
        try {
          repository.createOrder(input)
          org.junit.Assert.fail("Cancellation must propagate")
        } catch (_: CancellationException) {}
      } else {
        assertEquals(
            failure(
                if (scenario == "account-change") OrderError.NotAuthenticated
                else OrderError.Unknown
            ),
            repository.createOrder(input),
        )
      }
      assertTrue(repository.getMyOrders().data().isEmpty())
      failing = false
      assertTrue(repository.createOrder(input) is RepositoryResult.Success)
    }
  }

  @Test
  fun creationRefusesDepartedTripWithoutWriting() = runTest {
    val repo =
        FakeOrderRepository(
            { userId },
            now = { time },
            tripRepository = trips(departure = time.minusSeconds(1)),
        )
    assertEquals(failure(OrderError.TripUnavailable), repo.createOrder(input))
    assertTrue(repo.getMyOrders().data().isEmpty())
  }

  private fun trips(
      ownerId: String = "commando",
      status: TripStatus = TripStatus.PUBLISHED,
      departure: Instant = time.plusSeconds(3600),
  ) =
      FakeTripRepository(
          ownerId,
          initialTrips =
              listOf(
                  Trip(
                      tripId,
                      ownerId,
                      Location("Store", 46.5, 6.6),
                      departure,
                      Location("Campus", 46.5, 6.6),
                      status,
                      time,
                      time,
                  )
              ),
      )

  @Test
  fun associatedTripOwnerCanReadDetailsButRequesterListStaysScoped() = runTest {
    val repository = FakeOrderRepository({ userId }, listOf(order()), tripRepository = trips())
    userId = "commando"
    assertEquals(RepositoryResult.Success(order()), repository.getOrderById("order-demo-1"))
    assertTrue(repository.getMyOrders().data().isEmpty())
    userId = "unrelated"
    assertEquals(
        RepositoryResult.Error(OrderError.PermissionDenied),
        repository.getOrderById("order-demo-1"),
    )
    userId = null
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repository.getOrderById("order-demo-1"),
    )
  }

  @Test
  fun requesterDoesNotDependOnTripAvailabilityAndLookupFailureNeverGrantsAccess() = runTest {
    val trips = trips()
    val repository = FakeOrderRepository({ userId }, listOf(order()), tripRepository = trips)
    listOf(TripError.NotFound, TripError.NetworkError, TripError.PermissionDenied).forEach {
      trips.forcedError = it
      userId = "requester-demo"
      assertEquals(RepositoryResult.Success(order()), repository.getOrderById("order-demo-1"))
      userId = "commando"
      assertEquals(
          RepositoryResult.Error(OrderError.PermissionDenied),
          repository.getOrderById("order-demo-1"),
      )
    }
  }

  @Test
  fun ownerOfADifferentTripCannotReadThisOrder() = runTest {
    val repository =
        FakeOrderRepository(
            { userId },
            listOf(order().copy(tripId = "another-trip")),
            tripRepository = trips(),
        )
    userId = "commando"
    assertEquals(
        RepositoryResult.Error(OrderError.PermissionDenied),
        repository.getOrderById("order-demo-1"),
    )
  }

  @Test
  fun lookupReturningADifferentTripDoesNotGrantItsOwnerAccess() = runTest {
    val source = trips()
    val wrongTrip =
        object : TripRepository by source {
          override suspend fun getTripById(tripId: String): TripResult<Trip> =
              source.getTripById(this@FakeOrderRepositoryTest.tripId)
        }
    val repository =
        FakeOrderRepository(
            { userId },
            listOf(order().copy(tripId = "another-trip")),
            tripRepository = wrongTrip,
        )
    userId = "commando"
    assertEquals(
        RepositoryResult.Error(OrderError.PermissionDenied),
        repository.getOrderById("order-demo-1"),
    )
  }

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  @Test
  fun accountChangeDuringLookupDeniesTheOldSession() = runTest {
    val gate = CompletableDeferred<Unit>()
    val source = trips()
    val delayed =
        object : TripRepository by source {
          override suspend fun getTripById(tripId: String): TripResult<Trip> {
            gate.await()
            return source.getTripById(tripId)
          }
        }
    val repository = FakeOrderRepository({ userId }, listOf(order()), tripRepository = delayed)
    userId = "commando"
    val read = async { repository.getOrderById("order-demo-1") }
    runCurrent()
    userId = "unrelated"
    gate.complete(Unit)
    assertEquals(RepositoryResult.Error(OrderError.PermissionDenied), read.await())
  }

  @Test
  fun lookupExceptionAndCancellationCannotExposeAnOrderOrKeepTheLock() = runTest {
    var cancelled = false
    val throwing =
        object : TripRepository by trips() {
          override suspend fun getTripById(tripId: String): TripResult<Trip> {
            if (cancelled) throw CancellationException("cancelled")
            error("lookup failed")
          }
        }
    val repository = FakeOrderRepository({ userId }, listOf(order()), tripRepository = throwing)
    userId = "commando"
    assertEquals(
        RepositoryResult.Error(OrderError.Unknown),
        repository.getOrderById("order-demo-1"),
    )
    cancelled = true
    try {
      repository.getOrderById("order-demo-1")
      org.junit.Assert.fail("Cancellation must propagate")
    } catch (_: CancellationException) {}
    userId = "requester-demo"
    assertEquals(RepositoryResult.Success(order()), repository.getOrderById("order-demo-1"))
  }

  @Test
  fun tripQueryListsOnlyThatTripForItsOwnerNewestFirst() = runTest {
    val older = order("older", time.minusSeconds(1))
    val a = order("a")
    val b = order("b").copy(requesterId = "another-requester")
    val elsewhere = order("elsewhere").copy(tripId = "another-trip")
    val repository =
        FakeOrderRepository({ userId }, listOf(b, older, elsewhere, a), tripRepository = trips())
    userId = "commando"
    assertEquals(listOf(a, b, older), repository.getOrdersForTrip(tripId).data())
    assertEquals(RepositoryResult.Error(OrderError.InvalidData), repository.getOrdersForTrip(" "))
    // A trip the lookup cannot resolve is never treated as owned.
    assertEquals(
        RepositoryResult.Error(OrderError.PermissionDenied),
        repository.getOrdersForTrip("another-trip"),
    )
    // Placing an order on the trip does not grant access to the trip's other orders.
    listOf("requester-demo", "unrelated").forEach {
      userId = it
      assertEquals(
          RepositoryResult.Error(OrderError.PermissionDenied),
          repository.getOrdersForTrip(tripId),
      )
    }
    userId = null
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repository.getOrdersForTrip(tripId),
    )
  }

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  @Test
  fun tripQueryWithoutLookupOrAfterAnAccountChangeIsDenied() = runTest {
    userId = "commando"
    assertEquals(
        RepositoryResult.Error(OrderError.PermissionDenied),
        fake(listOf(order())).getOrdersForTrip(tripId),
    )
    val gate = CompletableDeferred<Unit>()
    val source = trips()
    val delayed =
        object : TripRepository by source {
          override suspend fun getTripById(tripId: String): TripResult<Trip> {
            gate.await()
            return source.getTripById(tripId)
          }
        }
    val repository = FakeOrderRepository({ userId }, listOf(order()), tripRepository = delayed)
    val read = async { repository.getOrdersForTrip(tripId) }
    runCurrent()
    userId = "unrelated"
    gate.complete(Unit)
    assertEquals(RepositoryResult.Error(OrderError.PermissionDenied), read.await())
  }

  @Test
  fun decisionsPreserveSnapshotsAndFinalOutcomes() = runTest {
    userId = "commando"
    for (selfOrder in listOf(false, true)) for (status in OrderStatus.entries) for (decision in
        OrderDecision.entries) {
      val stored =
          order()
              .copy(
                  status = status,
                  requesterId = if (selfOrder) "commando" else "requester-demo",
                  items = listOf(item, item.copy(productId = "bread")),
              )
      val orders = FakeOrderRepository({ userId }, listOf(stored), tripRepository = trips())
      val target = if (decision == ACCEPT) OrderStatus.ACCEPTED else OrderStatus.REJECTED
      val expected = stored.copy(status = if (status == OrderStatus.PENDING) target else status)
      val result = orders.decideOrder(stored.id, decision, stored.revision)
      if (selfOrder) {
        assertEquals(failure(OrderError.PermissionDenied), result)
        assertEquals(RepositoryResult.Success(stored), orders.getOrderById(stored.id))
        continue
      }
      assertEquals(
          if (expected.status == target) RepositoryResult.Success(expected)
          else failure(OrderError.AlreadyDecided(expected)),
          result,
      )
      val snapshot = result.persisted()
      (snapshot.items as MutableList).clear()
      assertEquals(RepositoryResult.Success(expected), orders.getOrderById(stored.id))
    }
  }

  @Test
  fun decisionsRequireOwnerSessionAndValidExistingOrder() = runTest {
    val orders = FakeOrderRepository({ userId }, listOf(order()), tripRepository = trips())
    for (caller in listOf("requester-demo", "outsider", null)) {
      userId = caller
      val expected =
          if (caller == null) OrderError.NotAuthenticated else OrderError.PermissionDenied
      assertEquals(failure(expected), orders.decideOrder(order().id, ACCEPT, 0))
    }
    userId = "commando"
    for (id in listOf("", " ", "a/b", ".", "..")) {
      assertEquals(failure(OrderError.InvalidData), orders.decideOrder(id, ACCEPT, 0))
    }
    assertEquals(failure(OrderError.NotFound), orders.decideOrder("missing", ACCEPT, 0))
    assertEquals(RepositoryResult.Success(order()), orders.getOrderById(order().id))
  }

  @Test
  fun suspendedDecisionsDiscardChangedSessionsAndCancellationReleasesLock() = runTest {
    for (cancel in listOf(false, true)) {
      val entered = CompletableDeferred<Unit>()
      val release = CompletableDeferred<Unit>()
      val source = trips()
      val delayed =
          object : TripRepository by source {
            override suspend fun getTripById(tripId: String): TripResult<Trip> {
              entered.complete(Unit)
              release.await()
              return source.getTripById(tripId)
            }
          }
      userId = "commando"
      val orders = FakeOrderRepository({ userId }, listOf(order()), tripRepository = delayed)
      val pending = async { orders.decideOrder(order().id, ACCEPT, 0) }
      entered.await()
      if (cancel) {
        pending.cancel()
        pending.join()
        assertTrue(pending.isCancelled)
      } else {
        userId = "outsider"
        release.complete(Unit)
        assertEquals(failure(OrderError.NotAuthenticated), pending.await())
      }
      userId = "requester-demo"
      assertEquals(RepositoryResult.Success(order()), orders.getOrderById(order().id))
      release.complete(Unit)
      userId = "commando"
      assertEquals(
          RepositoryResult.Success(order().copy(status = OrderStatus.REJECTED)),
          orders.decideOrder(order().id, REJECT, 0),
      )
    }
  }

  @Test
  fun concurrentDecisionsCannotReplaceTheWinner() = runTest {
    userId = "commando"
    for (decisions in
        listOf(
            OrderDecision.entries.toList(),
            listOf(ACCEPT, ACCEPT),
        )) {
      val orders = FakeOrderRepository({ userId }, listOf(order()), tripRepository = trips())
      val gate = CompletableDeferred<Unit>()
      val results = decisions.map {
        async(Dispatchers.Default) {
          gate.await()
          orders.decideOrder(order().id, it, 0)
        }
      }
      gate.complete(Unit)
      val outcomes = results.awaitAll()
      val persisted = orders.getOrderById(order().id).data()
      assertTrue(persisted.status != OrderStatus.PENDING)
      assertEquals(order().copy(status = persisted.status), persisted)
      assertEquals(
          if (decisions.distinct().size == 1) 2 else 1,
          outcomes.count { it is RepositoryResult.Success },
      )
      outcomes.forEach { assertEquals(persisted, it.persisted()) }
    }
  }

  @Test
  fun requesterCanCancelPendingOrderIdempotently() = runTest {
    userId = "requester-demo"
    val original = order().copy(items = listOf(item, item.copy(productId = "bread")))
    val orders = FakeOrderRepository({ userId }, listOf(original), tripRepository = trips())
    val cancelled = original.copy(status = OrderStatus.CANCELLED)

    repeat(2) { assertEquals(RepositoryResult.Success(cancelled), orders.cancelOrder(original.id)) }
    assertEquals(RepositoryResult.Success(cancelled), orders.getOrderById(original.id))
  }

  @Test
  fun cancellationRequiresRequesterAndPendingStatus() = runTest {
    for (status in listOf(OrderStatus.ACCEPTED, OrderStatus.REJECTED)) {
      userId = "requester-demo"
      val persisted = order().copy(status = status)
      val orders = FakeOrderRepository({ userId }, listOf(persisted), tripRepository = trips())
      assertEquals(
          failure(OrderError.AlreadyDecided(persisted)),
          orders.cancelOrder(persisted.id),
      )
    }
    val orders = FakeOrderRepository({ userId }, listOf(order()), tripRepository = trips())
    userId = "commando"
    assertEquals(failure(OrderError.PermissionDenied), orders.cancelOrder(order().id))
    userId = null
    assertEquals(failure(OrderError.NotAuthenticated), orders.cancelOrder(order().id))
  }

  @Test
  fun invalidOrFailedCancellationLeavesTheOrderUnchanged() = runTest {
    val stored = order()
    val orders = fake(listOf(stored))
    for (id in listOf("", "a/b", ".", "..")) {
      assertEquals(failure(OrderError.InvalidData), orders.cancelOrder(id))
    }
    assertEquals(failure(OrderError.NotFound), orders.cancelOrder("missing"))
    orders.forcedError = OrderError.Unknown
    assertEquals(failure(OrderError.Unknown), orders.cancelOrder(stored.id))
    orders.forcedError = null
    assertEquals(RepositoryResult.Success(stored), orders.getOrderById(stored.id))
  }

  private fun failure(error: OrderError) = RepositoryResult.Error(error)

  @Test
  fun readinessPreservesFieldsAndAuthorizesBeforeIdempotencyOrConflicts() = runTest {
    for (status in OrderStatus.entries) for (selfOrder in listOf(false, true)) {
      val stored =
          order()
              .copy(status = status, requesterId = if (selfOrder) "commando" else "requester-demo")
      val orders =
          FakeOrderRepository(
              { userId },
              listOf(stored),
              tripRepository = trips(),
              paymentRepository = confirmedPayments({ userId }, stored),
          )
      for (caller in listOf("requester-demo", "outsider", null, "commando")) {
        userId = caller
        val result = orders.markReadyForHandoff(stored.id)
        val expected =
            when {
              caller == null -> failure(OrderError.NotAuthenticated)
              caller != "commando" || selfOrder -> failure(OrderError.PermissionDenied)
              status in listOf(OrderStatus.ACCEPTED, OrderStatus.READY_FOR_HANDOFF) ->
                  RepositoryResult.Success(stored.copy(status = OrderStatus.READY_FOR_HANDOFF))
              else -> failure(OrderError.AlreadyDecided(stored))
            }
        assertEquals(expected, result)
        assertEquals(expected, orders.markReadyForHandoff(stored.id))
      }
      val expected =
          if (!selfOrder && status == OrderStatus.ACCEPTED)
              stored.copy(status = OrderStatus.READY_FOR_HANDOFF)
          else stored
      assertEquals(RepositoryResult.Success(expected), orders.getOrderById(stored.id))
    }
  }

  @Test
  fun expiryRejectsInvalidTargetsAndUnauthorizedCallers() = runTest {
    userId = "commando"
    val stored = order().copy(status = OrderStatus.ACCEPTED, paymentDueAt = time)
    val repo = FakeOrderRepository({ userId }, listOf(stored), { time }, tripRepository = trips())
    assertEquals(failure(OrderError.InvalidData), repo.expireUnpaidOrder("bad/path"))
    assertEquals(failure(OrderError.NotFound), repo.expireUnpaidOrder("missing"))
    for (caller in listOf<String?>(null, "requester-demo", "outsider")) {
      userId = caller
      assertEquals(
          failure(if (caller == null) OrderError.NotAuthenticated else OrderError.PermissionDenied),
          repo.expireUnpaidOrder(stored.id),
      )
    }
    userId = "commando"
    val selfOrder = stored.copy(requesterId = "commando")
    val selfRepo =
        FakeOrderRepository({ userId }, listOf(selfOrder), { time }, tripRepository = trips())
    assertEquals(failure(OrderError.PermissionDenied), selfRepo.expireUnpaidOrder(stored.id))
    assertEquals(RepositoryResult.Success(stored), repo.getOrderById(stored.id))
  }

  @Test
  fun expiryRejectsOrdersThatAreNotAccepted() = runTest {
    userId = "commando"
    val stored = order().copy(status = OrderStatus.ACCEPTED, paymentDueAt = time)
    val pending = stored.copy(status = OrderStatus.PENDING)
    val pendingRepo =
        FakeOrderRepository({ userId }, listOf(pending), { time }, tripRepository = trips())
    assertEquals(failure(OrderError.ExpiryUnavailable), pendingRepo.expireUnpaidOrder(stored.id))
    assertEquals(RepositoryResult.Success(pending), pendingRepo.getOrderById(stored.id))
  }

  @Test
  fun expiryRequiresDefinitivelyFailedStripePayment() = runTest {
    userId = "commando"
    val stored = order().copy(status = OrderStatus.ACCEPTED, paymentDueAt = time)
    for (status in PaymentStatus.entries) {
      val payments = confirmedPayments({ userId }, stored)
      val reader =
          object : PaymentRepository by payments {
            override suspend fun getPayment(orderId: String) =
                RepositoryResult.Success(
                    (payments.getPayment(orderId) as RepositoryResult.Success)
                        .data!!
                        .copy(status = status, provider = "stripe")
                )
          }
      val orders =
          FakeOrderRepository(
              { userId },
              listOf(stored),
              { time },
              tripRepository = trips(),
              paymentRepository = reader,
          )
      val result = orders.expireUnpaidOrder(stored.id)
      if (status == PaymentStatus.FAILED) {
        assertTrue((result as RepositoryResult.Success).data.expiredUnpaid)
      } else {
        assertEquals(failure(OrderError.ExpiryUnavailable), result)
        assertEquals(RepositoryResult.Success(stored), orders.getOrderById(stored.id))
      }
    }
  }

  @Test
  fun expiryRejectsPaymentReadFailuresAndEndedSessions() = runTest {
    userId = "commando"
    val stored = order().copy(status = OrderStatus.ACCEPTED, paymentDueAt = time)
    for (changeSession in listOf(false, true)) {
      val payments = confirmedPayments({ userId }, stored)
      val reader =
          object : PaymentRepository by payments {
            override suspend fun getPayment(orderId: String): PaymentResult<Payment?> {
              if (changeSession) userId = "other"
              return RepositoryResult.Error(PaymentError.UNKNOWN)
            }
          }
      val orders =
          FakeOrderRepository(
              { userId },
              listOf(stored),
              { time },
              tripRepository = trips(),
              paymentRepository = reader,
          )
      assertEquals(
          failure(if (changeSession) OrderError.NotAuthenticated else OrderError.ExpiryUnavailable),
          orders.expireUnpaidOrder(stored.id),
      )
    }
  }

  @Test
  fun expiryRejectsMismatchedPaymentsAndSettlementEvidence() = runTest {
    userId = "commando"
    val stored = order().copy(status = OrderStatus.ACCEPTED, paymentDueAt = time)
    val failed = confirmedPayment(stored, PaymentStatus.FAILED).copy(provider = "stripe")
    for (payment in
        listOf(
            failed.copy(provider = null),
            failed.copy(id = "other"),
            failed.copy(requesterId = "other"),
            failed.copy(amountCents = 0),
            failed.copy(finalAmountCents = 1),
            failed.copy(settlement = FinalSettlement(1, 0, RefundStatus.PENDING)),
        )) {
      val payments = confirmedPayments({ userId }, stored, listOf(payment))
      val orders =
          FakeOrderRepository(
              { userId },
              listOf(stored),
              { time },
              tripRepository = trips(),
              paymentRepository = payments,
          )
      assertEquals(failure(OrderError.ExpiryUnavailable), orders.expireUnpaidOrder(stored.id))
      assertEquals(RepositoryResult.Success(stored), orders.getOrderById(stored.id))
    }
  }

  @Test
  fun expiryRejectsExistingRefundsRegardlessOfStatus() = runTest {
    userId = "commando"
    val stored = order().copy(status = OrderStatus.ACCEPTED, paymentDueAt = time)
    for (status in RefundStatus.entries) {
      val refund =
          Refund(
              "refund-${stored.id}",
              stored.id,
              stored.id,
              stored.requesterId,
              "commando",
              1,
              status,
          )
      val payments =
          confirmedPayments(
              { userId },
              stored,
              listOf(confirmedPayment(stored, PaymentStatus.FAILED).copy(provider = "stripe")),
          )
      val reader =
          object : PaymentRepository by payments {
            override suspend fun getRefund(orderId: String) = RepositoryResult.Success(refund)
          }
      val orders =
          FakeOrderRepository(
              { userId },
              listOf(stored),
              { time },
              tripRepository = trips(),
              paymentRepository = reader,
          )
      assertEquals(failure(OrderError.ExpiryUnavailable), orders.expireUnpaidOrder(stored.id))
      assertEquals(RepositoryResult.Success(stored), orders.getOrderById(stored.id))
    }
  }

  @Test
  fun unpaidExpiryAtTheDeadlineIsIdempotent() = runTest {
    userId = "commando"
    val stored = order().copy(status = OrderStatus.ACCEPTED, paymentDueAt = time)
    val repo = FakeOrderRepository({ userId }, listOf(stored), { time }, tripRepository = trips())
    val closed = stored.copy(status = OrderStatus.CANCELLED, expiredUnpaid = true)
    repeat(2) { assertEquals(RepositoryResult.Success(closed), repo.expireUnpaidOrder(stored.id)) }
    assertEquals(RepositoryResult.Success(closed), repo.getOrderById(stored.id))
  }

  @Test
  fun unpaidExpiryRejectsNotYetDueAndHistoricalOrders() = runTest {
    userId = "commando"
    for (due in listOf(null, time.plusSeconds(1))) {
      val stored = order().copy(status = OrderStatus.ACCEPTED, paymentDueAt = due)
      val repo = FakeOrderRepository({ userId }, listOf(stored), { time }, tripRepository = trips())
      assertEquals(failure(OrderError.ExpiryUnavailable), repo.expireUnpaidOrder(stored.id))
      assertEquals(RepositoryResult.Success(stored), repo.getOrderById(stored.id))
    }
  }

  @Test
  fun unpaidExpiryAuthorizesBeforeReplayingClosedOrders() = runTest {
    val stored =
        order().copy(status = OrderStatus.CANCELLED, paymentDueAt = time, expiredUnpaid = true)
    val repo = FakeOrderRepository({ userId }, listOf(stored), { time }, tripRepository = trips())
    for (caller in listOf("requester-demo", "outsider")) {
      userId = caller
      assertEquals(failure(OrderError.PermissionDenied), repo.expireUnpaidOrder(stored.id))
    }
  }

  @Test
  fun commandoCancellationChangesOnlyAcceptedOrdersAndIsIdempotent() = runTest {
    userId = "commando"
    for (status in OrderStatus.entries) {
      val stored = order().copy(status = status)
      val orders = FakeOrderRepository({ userId }, listOf(stored), tripRepository = trips())
      val cancelled = stored.copy(status = OrderStatus.CANCELLED)
      val expected =
          if (status in listOf(OrderStatus.ACCEPTED, OrderStatus.CANCELLED))
              RepositoryResult.Success(cancelled)
          else failure(OrderError.AlreadyDecided(stored))
      repeat(2) { assertEquals(expected, orders.cancelAcceptedOrder(stored.id)) }
      assertEquals(expected.persisted(), orders.getOrderById(stored.id).data())
    }
  }

  @Test
  fun commandoCancellationIsDeniedToEveryoneButTheTripOwner() = runTest {
    val accepted = order().copy(status = OrderStatus.ACCEPTED)
    val selfOrder = accepted.copy(id = "self-order", requesterId = "commando")
    val orders =
        FakeOrderRepository({ userId }, listOf(accepted, selfOrder), tripRepository = trips())
    for (caller in listOf("requester-demo", "outsider")) {
      userId = caller
      assertEquals(failure(OrderError.PermissionDenied), orders.cancelAcceptedOrder(accepted.id))
    }
    userId = null
    assertEquals(failure(OrderError.NotAuthenticated), orders.cancelAcceptedOrder(accepted.id))
    userId = "commando"
    assertEquals(failure(OrderError.PermissionDenied), orders.cancelAcceptedOrder(selfOrder.id))
    assertEquals(RepositoryResult.Success(accepted), orders.getOrderById(accepted.id))
  }

  @Test
  fun receiptConfirmationPreservesFieldsAndRepeatedResultsAreIndependentSnapshots() = runTest {
    val ready =
        order()
            .copy(
                status = OrderStatus.READY_FOR_HANDOFF,
                items = listOf(item, item.copy(productId = "bread")),
            )
    val orders = fake(listOf(ready))
    val delivered = ready.copy(status = OrderStatus.DELIVERED)
    val first = orders.confirmReceipt(ready.id).data()
    assertEquals(delivered, first)
    (first.items as MutableList).clear()
    repeat(2) {
      assertEquals(RepositoryResult.Success(delivered), orders.confirmReceipt(ready.id))
      assertEquals(RepositoryResult.Success(delivered), orders.getOrderById(ready.id))
    }
  }

  @Test
  fun receiptConfirmationRejectsNonReadyStatusesWithoutChangingOrders() = runTest {
    for (status in listOf(OrderStatus.PENDING, OrderStatus.ACCEPTED, OrderStatus.REJECTED)) {
      val stored = order().copy(status = status)
      val orders = fake(listOf(stored))
      assertEquals(
          failure(OrderError.AlreadyDecided(stored)),
          orders.confirmReceipt(stored.id),
      )
      assertEquals(RepositoryResult.Success(stored), orders.getOrderById(stored.id))
    }
    val delivered = order().copy(status = OrderStatus.DELIVERED)
    assertEquals(
        RepositoryResult.Success(delivered),
        fake(listOf(delivered)).confirmReceipt(delivered.id),
    )
  }

  @Test
  fun receiptConfirmationAuthorizesBeforeSuccessOrConflictDetails() = runTest {
    for (status in OrderStatus.entries) {
      val stored = order().copy(status = status)
      val orders = FakeOrderRepository({ userId }, listOf(stored), tripRepository = trips())
      for (caller in listOf("commando", "outsider", null, " ")) {
        userId = caller
        val expected =
            if (caller.isNullOrBlank()) OrderError.NotAuthenticated else OrderError.PermissionDenied
        assertEquals(failure(expected), orders.confirmReceipt(stored.id))
      }
      userId = stored.requesterId
      assertEquals(RepositoryResult.Success(stored), orders.getOrderById(stored.id))
    }
  }

  @Test
  fun receiptConfirmationValidatesIdsAndKeepsStorageOnInjectedFailure() = runTest {
    val ready = order().copy(status = OrderStatus.READY_FOR_HANDOFF)
    val orders = fake(listOf(ready))
    for (id in listOf("", " ", "a/b", ".", "..")) {
      assertEquals(failure(OrderError.InvalidData), orders.confirmReceipt(id))
    }
    assertEquals(failure(OrderError.NotFound), orders.confirmReceipt("missing"))
    orders.forcedError = OrderError.Unknown
    assertEquals(failure(OrderError.Unknown), orders.confirmReceipt(ready.id))
    orders.forcedError = null
    assertEquals(RepositoryResult.Success(ready), orders.getOrderById(ready.id))
  }

  @Test
  fun concurrentReceiptConfirmationsReturnTheSameDeliveredOrder() = runTest {
    val ready = order().copy(status = OrderStatus.READY_FOR_HANDOFF)
    val orders = fake(listOf(ready))
    val gate = CompletableDeferred<Unit>()
    val calls =
        List(2) {
          async(Dispatchers.Default) {
            gate.await()
            orders.confirmReceipt(ready.id)
          }
        }
    gate.complete(Unit)
    val delivered = RepositoryResult.Success(ready.copy(status = OrderStatus.DELIVERED))
    assertEquals(listOf(delivered, delivered), calls.awaitAll())
    assertEquals(delivered, orders.getOrderById(ready.id))
  }

  @Test
  fun sameIntentWithOtherDataOrAnotherAccountIsRefusedWithoutOverwrite() = runTest {
    val repository = fake()
    val stored = repository.createOrder(input, "intent").data()
    assertEquals("intent", stored.id)
    // The same intent again is the same order, not a second one.
    assertEquals(
        stored,
        repository.createOrder(input.copy(items = input.items.toList()), "intent").data(),
    )
    for (other in
        listOf(
            input.copy(items = listOf(item.copy(quantity = 3))),
            input.copy(tripId = "another-trip"),
            input.copy(commissionCents = 151),
        )) {
      assertEquals(
          RepositoryResult.Error(OrderError.InvalidData),
          repository.createOrder(other, "intent"),
      )
    }
    // Like production, where the rules deny reading another requester's order.
    userId = "another-requester"
    assertEquals(
        RepositoryResult.Error(OrderError.PermissionDenied),
        repository.createOrder(input, "intent"),
    )
    userId = "requester-demo"
    assertEquals(listOf(stored), repository.getMyOrders().data())
  }

  /** An order edited or cancelled after it committed still resolves its intent (#620, rule 3). */
  @Test
  fun anEditedOrCancelledOrderStillResolvesItsIntent() = runTest {
    val stored = fake().createOrder(input, "intent").data()
    val edited = stored.copy(commissionCents = 300, revision = 1)
    assertEquals(
        RepositoryResult.Success(edited),
        fake(listOf(edited)).createOrder(input, "intent"),
    )
    val cancelled = stored.copy(status = OrderStatus.CANCELLED)
    assertEquals(
        RepositoryResult.Success(cancelled),
        fake(listOf(cancelled)).createOrder(input, "intent"),
    )
    // Still pending and unrevised: other data belongs to another intent.
    assertEquals(
        RepositoryResult.Error(OrderError.InvalidData),
        fake(listOf(stored.copy(commissionCents = 300))).createOrder(input, "intent"),
    )
  }

  /** Production refuses IDs that are not Firestore document IDs with InvalidData (#620). */
  @Test
  fun malformedIntentIdsAreRefusedLikeProduction() = runTest {
    val repository = fake()
    for (id in listOf("", "a/b")) {
      assertEquals(
          RepositoryResult.Error(OrderError.InvalidData),
          repository.createOrder(input, id),
      )
    }
    assertTrue(repository.getMyOrders().data().isEmpty())
    assertEquals("order-demo-1", repository.newOrderId())
  }

  private fun OrderResult<Order>.persisted(): Order =
      when (this) {
        is RepositoryResult.Success -> data
        is RepositoryResult.Error -> (error as OrderError.AlreadyDecided).persistedOrder
      }

  private fun fake(initial: List<Order> = emptyList()) =
      FakeOrderRepository({ userId }, initial, { time }, { "order-demo-1" })

  private fun order(id: String = "order-demo-1", createdAt: Instant = time) =
      Order(id, tripId, "requester-demo", listOf(item), 150, OrderStatus.PENDING, createdAt)

  private fun <T> OrderResult<T>.data(): T =
      when (this) {
        is RepositoryResult.Success -> data
        is RepositoryResult.Error -> error("Expected success, got $error")
      }
}
