package com.commando.app.emulator.firestore.security

// AI assistance: Claude Code (#449), OpenAI Codex (unavailable trips, #773).
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FirebaseOrderFirestoreDataSource
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderFirestoreDocument
import com.commando.app.data.repository.orders.OrderRepositoryFirestore
import com.commando.app.data.repository.payments.FirebasePaymentDataSource
import com.commando.app.data.repository.payments.PaymentRepositoryFirestore
import com.commando.app.data.repository.payments.TransactionalPaymentRepository
import com.commando.app.data.repository.successData
import com.commando.app.data.repository.trips.FirebaseTripFirestoreDataSource
import com.commando.app.data.repository.trips.TripError.*
import com.commando.app.data.repository.trips.TripFirestoreDataSource
import com.commando.app.data.repository.trips.TripRepositoryFirestore
import com.commando.app.model.*
import com.commando.app.model.OrderDecision.ACCEPT
import com.commando.app.model.OrderDecision.REJECT
import com.commando.app.model.TripTransition.CANCEL
import com.commando.app.model.TripTransition.CLOSE
import com.commando.app.model.TripTransition.COMPLETE
import com.commando.app.model.authentication.AuthRepositoryFirebase
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import io.mockk.every
import io.mockk.mockk
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executor
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Trip close, complete (#233) and cancel (#449) against the production rules, for every actor. */
@RunWith(RobolectricTestRunner::class)
class TripLifecycleFirestoreSecurityRulesEmulatorTest {
  private val clients =
      arrayOf("owner" to true, "requester" to true, "outsider" to true, "signedOut" to false)

  @Test
  fun owner_closesThenCompletesOrCancelsAndIsDeniedEveryOtherChange() = runTest {
    val denied =
        listOf(
            "PUBLISHED" to move("COMPLETED"),
            "IN_PROGRESS" to move("PUBLISHED"),
            "IN_PROGRESS" to move("CANCELLED"),
            "COMPLETED" to move("IN_PROGRESS"),
            "COMPLETED" to move("PUBLISHED"),
            "COMPLETED" to move("CANCELLED"),
            "CANCELLED" to move("PUBLISHED"),
            "CANCELLED" to move("IN_PROGRESS"),
            "PUBLISHED" to mapOf("status" to "CANCELLED"),
            "PUBLISHED" to move("PUBLISHED"),
            "PUBLISHED" to mapOf("status" to "IN_PROGRESS"),
            "PUBLISHED" to move("IN_PROGRESS") + ("updatedAt" to Timestamp.now()),
            "PUBLISHED" to move("IN_PROGRESS") + ("scheduledAt" to Timestamp(0, 0)),
            "PUBLISHED" to move("IN_PROGRESS") + ("store" to mapOf("name" to "Coop")),
            "PUBLISHED" to move("IN_PROGRESS") + ("ownerId" to "someone-else"),
        )
    withClients("owner" to true) { (owner) ->
      val trip = publish(owner, "PUBLISHED")
      for (status in listOf("IN_PROGRESS", "COMPLETED")) {
        tripRef(owner, trip).update(move(status)).await()
        assertEquals(status, statusOf(owner, trip))
      }
      val cancelled = publish(owner, "PUBLISHED")
      tripRef(owner, cancelled).update(move("CANCELLED")).await()
      assertEquals("CANCELLED", statusOf(owner, cancelled))
      for ((from, change) in denied) {
        val seeded = publish(owner, from)
        assertPermissionDenied("$from -> $change") { tripRef(owner, seeded).update(change).await() }
        assertEquals(from, statusOf(owner, seeded))
      }
    }
  }

  @Test
  fun requesterOutsiderAndSignedOut_areDeniedEveryTransition() = runTest {
    withClients(*clients) { (owner, requester, outsider, signedOut) ->
      val trip = publishWithOrder(owner, requester)
      for (transition in TripTransition.entries) {
        updateDocumentAsOwner("trips/$trip", mapOf("status" to transition.source.name))
        for (actor in listOf(requester, outsider, signedOut)) {
          assertPermissionDenied("$transition by ${actor.app.name}") {
            tripRef(actor, trip).update(move(transition.target.name)).await()
          }
          assertEquals(transition.source.name, statusOf(owner, trip))
        }
      }
    }
  }

  @Test
  fun endedTripsAreReadableByIdButNotListable() = runTest {
    withClients(*clients) { (owner, requester, outsider, signedOut) ->
      val trip = publishWithOrder(owner, requester)
      for (status in listOf("IN_PROGRESS", "COMPLETED", "CANCELLED")) {
        updateDocumentAsOwner("trips/$trip", mapOf("status" to status))
        // Order Details and My Orders read the trip of every past order by id.
        for (reader in listOf(owner, requester, outsider, signedOut)) {
          val get = suspend { tripRef(reader, trip).get(Source.SERVER).await() }
          if (reader != signedOut) assertTrue("$status get", get().exists())
          else assertPermissionDenied("$status get by ${reader.app.name}") { get() }
        }
        for (reader in listOf(requester, outsider)) {
          assertPermissionDenied("$status list") {
            reader.firestore
                .collection("trips")
                .whereEqualTo("status", status)
                .get(Source.SERVER)
                .await()
          }
        }
        assertTrue(trips(owner).getMyTrips().successData().any { it.id == trip })
      }
    }
  }

  @Test
  fun repositoryFlow_closeBlocksNewOrdersAndCompleteWaitsForOpenOrders() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val ownerTrips = trips(owner)
      val trip = publishWithOrder(owner, requester, listOf(150, 300))
      val (a, b) = ordersOf(owner, trip).sortedBy { it.commissionCents }
      for (transition in TripTransition.entries) {
        // The rules cannot read a missing document's owner; the repository must still say NotFound.
        val unknown = ownerTrips.transitionTrip("missing-trip", transition)
        assertEquals("$transition on unknown trip", RepositoryResult.Error(NotFound), unknown)
      }
      assertTrue(
          "accept",
          orders(owner).decideOrder(a.id, ACCEPT, a.revision) is RepositoryResult.Success,
      )
      val closed = ownerTrips.transitionTrip(trip, CLOSE).successData()

      assertEquals(TripStatus.IN_PROGRESS, closed.status)
      assertEquals(RepositoryResult.Success(closed), ownerTrips.transitionTrip(trip, CLOSE))
      assertEquals(
          RepositoryResult.Error(PermissionDenied),
          trips(requester).transitionTrip(trip, CLOSE),
      )
      assertEquals(
          RepositoryResult.Error(OrderError.TripUnavailable),
          orders(requester).createOrder(OrderDraft(trip, listOf(ITEM))),
      )
      assertTrue(trips(requester).getUpcomingTrips().successData().none { it.id == trip })
      assertEquals(
          RepositoryResult.Error(OrdersStillOpen),
          ownerTrips.transitionTrip(trip, COMPLETE),
      )

      // Accepted orders of a closed trip can still be settled; pending orders can be rejected.
      seedStripeHandoffPayment(requester, a.id)
      assertTrue("ready", orders(owner).markReadyForHandoff(a.id) is RepositoryResult.Success)
      assertTrue("receipt", orders(requester).confirmReceipt(a.id) is RepositoryResult.Success)
      // #713: a repeated receipt is a no-op; both participants read one delivery, counted once.
      assertTrue("retry", orders(requester).confirmReceipt(a.id) is RepositoryResult.Success)
      for (client in listOf(owner, requester)) {
        assertEquals(
            OrderStatus.DELIVERED,
            (orders(client).getOrderById(a.id) as RepositoryResult.Success).data.status,
        )
      }
      assertEquals(
          mapOf("completedCount" to 1L, "lateCancellationCount" to 0L),
          owner.firestore
              .collection("reliabilitySummaries")
              .document(owner.auth.currentUser!!.uid)
              .get(Source.SERVER)
              .await()
              .data,
      )
      assertTrue(
          "reject",
          orders(owner).decideOrder(b.id, REJECT, b.revision) is RepositoryResult.Success,
      )

      val completed = ownerTrips.transitionTrip(trip, COMPLETE).successData()
      assertEquals(TripStatus.COMPLETED, completed.status)
      assertEquals(RepositoryResult.Success(completed), ownerTrips.transitionTrip(trip, COMPLETE))
      assertEquals(TripStatus.COMPLETED, trips(requester).getTripById(trip).successData().status)
      assertEquals(
          RepositoryResult.Error(InvalidTransition),
          ownerTrips.transitionTrip(trip, CLOSE),
      )
    }
  }

  @Test
  fun repositoryFlow_cancelWaitsForOpenOrdersThenHidesTheTripAndBlocksNewOrders() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val ownerTrips = trips(owner)
      val trip = publishWithOrder(owner, requester)
      val (order) = ordersOf(owner, trip)
      assertEquals(RepositoryResult.Error(OrdersStillOpen), ownerTrips.transitionTrip(trip, CANCEL))
      assertEquals(TripStatus.PUBLISHED, ownerTrips.getTripById(trip).successData().status)
      assertTrue(
          "cancel order",
          orders(requester).cancelOrder(order.id) is RepositoryResult.Success,
      )

      val cancelled = ownerTrips.transitionTrip(trip, CANCEL).successData()

      assertEquals(TripStatus.CANCELLED, cancelled.status)
      assertEquals(RepositoryResult.Success(cancelled), ownerTrips.transitionTrip(trip, CANCEL))
      assertEquals(
          RepositoryResult.Error(InvalidTransition),
          ownerTrips.transitionTrip(trip, CLOSE),
      )
      assertEquals(
          RepositoryResult.Error(OrderError.TripUnavailable),
          orders(requester).createOrder(OrderDraft(trip, listOf(ITEM))),
      )
      assertTrue(trips(requester).getUpcomingTrips().successData().none { it.id == trip })
    }
  }

  @Test
  fun rulesRefuseCancelOrCompleteWhileTheTripCountsAnOpenOrder() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val trip = publishWithOrder(owner, requester)
      val (order) = ordersOf(owner, trip)
      assertEquals(1L, openOrderCount(owner, trip))
      val steps =
          listOf<suspend () -> Unit>(
              {}, // PENDING
              { orders(owner).decideOrder(order.id, ACCEPT, order.revision) },
              {
                seedStripeHandoffPayment(requester, order.id)
                orders(owner).markReadyForHandoff(order.id)
              },
          )
      // A direct write skips the repository's order check; the rules still refuse it.
      for (step in steps) {
        step()
        assertPermissionDenied("cancel") { tripRef(owner, trip).update(move("CANCELLED")).await() }
        updateDocumentAsOwner("trips/$trip", mapOf("status" to "IN_PROGRESS"))
        assertPermissionDenied("complete") {
          tripRef(owner, trip).update(move("COMPLETED")).await()
        }
        updateDocumentAsOwner("trips/$trip", mapOf("status" to "PUBLISHED"))
      }
      // Nobody can lower the counter without settling the order it names.
      for (actor in listOf(owner, requester)) {
        assertPermissionDenied("counter reset by ${actor.app.name}") {
          actor.firestore
              .runBatch {
                it.update(tripRef(actor, trip), "openOrderCount", 0)
                it.set(witness(actor, trip), mapOf("lastOrderId" to order.id))
              }
              .await()
        }
      }
      assertTrue(orders(requester).confirmReceipt(order.id) is RepositoryResult.Success)
      assertEquals(0L, openOrderCount(owner, trip))
      tripRef(owner, trip).update(move("CANCELLED")).await()
      assertEquals("CANCELLED", statusOf(owner, trip))
    }
  }

  @Test
  fun readersSeeTheCountButNotWhichOrderMovedIt() = runTest {
    withClients("owner" to true, "requester" to true, "outsider" to true) {
        (owner, requester, outsider) ->
      val trip = publishWithOrder(owner, requester)
      val read = tripRef(outsider, trip).get(Source.SERVER).await()
      assertEquals(1L, read.getLong("openOrderCount"))
      assertTrue(read.data!!.keys.none { it.contains("OrderId") })
      for (client in listOf(owner, requester, outsider)) {
        assertPermissionDenied("witness read") { witness(client, trip).get(Source.SERVER).await() }
      }
    }
  }

  @Test
  fun onlyTheTripOwnerOrTheNamedRequesterCanWriteTheWitness() = runTest {
    withClients("owner" to true, "requester" to true, "outsider" to true) {
        (owner, requester, outsider) ->
      val trip = publishWithOrder(owner, requester)
      val (order) = ordersOf(owner, trip)
      val named = mapOf("lastOrderId" to order.id)
      assertPermissionDenied("outsider") { witness(outsider, trip).set(named).await() }
      assertPermissionDenied("tripless witness") {
        witness(requester, UUID.randomUUID().toString()).set(named).await()
      }
      witness(owner, trip).set(named).await()
      witness(requester, trip).set(named).await()
    }
  }

  @Test
  fun tripWithoutCounterCannotEndUntilItsOrdersAreCounted() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val trip = publishWithOrder(owner, requester)
      val (order) = ordersOf(owner, trip)
      val empty = publish(owner, "PUBLISHED")
      for (legacy in listOf(trip, empty)) asLegacy(owner, legacy)

      // Without a counter the app and the rules assume open orders, even on a trip without any.
      for (legacy in listOf(trip, empty)) {
        assertEquals(
            RepositoryResult.Error(OrdersStillOpen),
            trips(owner).transitionTrip(legacy, CANCEL),
        )
      }
      assertPermissionDenied("cancel") { tripRef(owner, trip).update(move("CANCELLED")).await() }
      // Until counted, no order can be settled or created there, so the count cannot drift.
      val denied = RepositoryResult.Error(OrderError.PermissionDenied)
      assertEquals(denied, orders(requester).cancelOrder(order.id))
      val placed = orders(requester).createOrder(OrderDraft(empty, listOf(ITEM)))
      assertEquals(RepositoryResult.Error(OrderError.TripUnavailable), placed)
      assertTrue(ordersOf(owner, empty).isEmpty())

      updateDocumentAsOwner("trips/$trip", mapOf("openOrderCount" to 1L)) // tools/trip-counters
      assertTrue(orders(requester).cancelOrder(order.id) is RepositoryResult.Success)
      val cancelled = trips(owner).transitionTrip(trip, CANCEL).successData()
      assertEquals(TripStatus.CANCELLED, cancelled.status)
    }
  }

  @Test
  fun orderPlacedAfterTheOrderCheckStillBlocksCancellation() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val trip = publish(owner, "PUBLISHED")
      val firestore = FirebaseTripFirestoreDataSource(owner.firestore)
      // The order arrives after the repository's order query, before its transaction.
      val racing =
          object : TripFirestoreDataSource by firestore {
            override suspend fun getOrderStatuses(tripId: String): List<String?> =
                firestore.getOrderStatuses(tripId).also {
                  val placed = orders(requester).createOrder(OrderDraft(trip, listOf(ITEM)))
                  assertTrue(placed is RepositoryResult.Success)
                }
          }
      val ownerTrips =
          TripRepositoryFirestore(racing, AuthRepositoryFirebase(owner.auth), Instant::now)

      assertEquals(RepositoryResult.Error(OrdersStillOpen), ownerTrips.transitionTrip(trip, CANCEL))
      assertEquals("PUBLISHED", statusOf(owner, trip))
      assertEquals(1, ordersOf(owner, trip).size)
      // A status that no longer matches is neither written nor reported as open orders.
      val stale = firestore.transitionTrip(trip, "IN_PROGRESS", "COMPLETED", true)!!
      assertEquals(false to false, stale.written to stale.ordersOpen)
    }
  }

  @Test
  fun tripCancellationResumesAfterPendingRefundConfirmation() =
      cancellationResumesAfterConfirmation(RefundStatus.PENDING)

  @Test
  fun tripCancellationResumesAfterFailedRefundRecovery() =
      cancellationResumesAfterConfirmation(RefundStatus.FAILED)

  @Test
  fun tripCancellationResumesAfterUncertainRefundReconciliation() =
      cancellationResumesAfterConfirmation(RefundStatus.UNCERTAIN)

  @Test
  fun lostLateCancellationReplyPreservesOneEventAndOneReliabilityPenalty() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val trip = publish(owner, "PUBLISHED")
      val order = acceptedPaidOrder(owner, requester, trip)
      val refund = payments(owner).refundForCancellation(order.id)
      assertTrue(refund is RepositoryResult.Success)
      updateDocumentAsOwner(
          "orderEvents/${order.id}_ORDER_ACCEPTED",
          mapOf("occurredAt" to Timestamp(0, 0)),
      )

      // Run real transactions against production rules, dropping only the first committed reply.
      val transport = mockk<FirebaseFirestore>()
      every { transport.app } returns owner.app
      every { transport.collection(any()) } answers { owner.firestore.collection(firstArg()) }
      var replyLost = false
      every {
        transport.runTransaction(any<Transaction.Function<OrderFirestoreDocument>>())
      } answers
          {
            owner.firestore
                .runTransaction(firstArg<Transaction.Function<OrderFirestoreDocument>>())
                .continueWithTask(Executor { it.run() }) { result ->
                  if (
                      result.isSuccessful &&
                          result.result.data["status"] == "CANCELLED" &&
                          !replyLost
                  ) {
                    replyLost = true
                    Tasks.forException(
                        FirebaseFirestoreException(
                            "lost reply",
                            FirebaseFirestoreException.Code.UNAVAILABLE,
                        )
                    )
                  } else result
                }
          }
      val source = FirebaseOrderFirestoreDataSource(transport) { owner.auth.currentUser?.uid }
      val recovering = OrderRepositoryFirestore(source, { owner.auth.currentUser?.uid })
      val cancelled = recovering.cancelAcceptedOrder(order.id)
      assertEquals(RepositoryResult.Success(order.copy(status = OrderStatus.CANCELLED)), cancelled)
      assertTrue(replyLost)
      val event =
          requester.firestore.collection("orderEvents").document("${order.id}_ORDER_CANCELLED")
      val time = event.get(Source.SERVER).await().getTimestamp("occurredAt")
      assertTrue(time != null)

      assertEquals(cancelled, orders(owner).cancelAcceptedOrder(order.id))
      assertEquals(time, event.get(Source.SERVER).await().getTimestamp("occurredAt"))
      assertEquals(refund, payments(owner).refundForCancellation(order.id))
      assertEquals(0L, openOrderCount(owner, trip))
      assertEquals("PUBLISHED", statusOf(owner, trip))
      assertEquals(
          mapOf("completedCount" to 0L, "lateCancellationCount" to 1L),
          owner.firestore
              .collection("reliabilitySummaries")
              .document(owner.auth.currentUser!!.uid)
              .get(Source.SERVER)
              .await()
              .data,
      )
    }
  }

  private fun cancellationResumesAfterConfirmation(status: RefundStatus) = runTest {
    withClients("owner" to true, "first" to true, "second" to true) { (owner, first, second) ->
      val trip = publish(owner, "PUBLISHED")
      val ownerOrders = orders(owner)
      val ownerPayments = payments(owner)
      val settled = acceptedPaidOrder(owner, first, trip)
      val outstanding = acceptedPaidOrder(owner, second, trip)
      val refund = ownerPayments.refundForCancellation(settled.id) as RepositoryResult.Success
      val recorded = ownerOrders.cancelAcceptedOrder(settled.id)
      assertTrue(recorded is RepositoryResult.Success)
      val event =
          first.firestore.collection("orderEvents").document("${settled.id}_ORDER_CANCELLED")
      val eventTime = event.get(Source.SERVER).await().getTimestamp("occurredAt")
      assertTrue(eventTime != null)

      val unresolved =
          TransactionalPaymentRepository(
              FirebasePaymentDataSource(owner.firestore),
              { owner.auth.currentUser?.uid },
              simulateRefund = { status },
          )
      val reserved = unresolved.refundForCancellation(outstanding.id) as RepositoryResult.Success
      assertEquals(status, reserved.data.status)
      assertEquals(
          RepositoryResult.Error(OrderError.PermissionDenied),
          ownerOrders.cancelAcceptedOrder(outstanding.id),
      )
      assertEquals(
          OrderStatus.ACCEPTED,
          (orders(owner).getOrderById(outstanding.id) as RepositoryResult.Success).data.status,
      )
      assertEquals(
          RepositoryResult.Error(OrdersStillOpen),
          trips(owner).transitionTrip(trip, CANCEL),
      )
      assertEquals("PUBLISHED", statusOf(owner, trip))
      assertEquals(1L, openOrderCount(owner, trip))
      val pendingEvents =
          second.firestore
              .collection("orderEvents")
              .whereEqualTo("recipientId", second.auth.currentUser!!.uid)
              .get(Source.SERVER)
              .await()
              .documents
      assertTrue(pendingEvents.none { it.getString("type") == "ORDER_CANCELLED" })
      assertPermissionDenied("another requester's refund") {
        first.firestore.collection("refunds").document(outstanding.id).get(Source.SERVER).await()
      }

      // Seed only the trusted result; provider callbacks and sandbox execution belong to #505.
      updateDocumentAsOwner("refunds/${outstanding.id}", mapOf("status" to "CONFIRMED"))
      val reconciled = payments(owner).getRefund(outstanding.id) as RepositoryResult.Success
      assertEquals(reserved.data.copy(status = RefundStatus.CONFIRMED), reconciled.data)
      assertEquals(reconciled, payments(owner).refundForCancellation(outstanding.id))
      assertTrue(orders(owner).cancelAcceptedOrder(outstanding.id) is RepositoryResult.Success)
      assertEquals(refund, payments(owner).refundForCancellation(settled.id))
      assertEquals(recorded, orders(owner).cancelAcceptedOrder(settled.id))
      assertEquals(eventTime, event.get(Source.SERVER).await().getTimestamp("occurredAt"))
      assertEquals(0L, openOrderCount(owner, trip))
      assertEquals(
          TripStatus.CANCELLED,
          trips(owner).transitionTrip(trip, CANCEL).successData().status,
      )
    }
  }

  private suspend fun acceptedPaidOrder(
      owner: EmulatorClient,
      requester: EmulatorClient,
      trip: String,
  ): Order {
    val order =
        (orders(requester).createOrder(OrderDraft(trip, listOf(ITEM), 150))
                as RepositoryResult.Success)
            .data
    val accepted =
        (orders(owner).decideOrder(order.id, ACCEPT, order.revision) as RepositoryResult.Success)
            .data
    assertTrue(
        payments(requester).processPayment(order.id, PaymentMethod.TWINT)
            is RepositoryResult.Success
    )
    return accepted
  }

  private fun payments(client: EmulatorClient) =
      PaymentRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)

  private fun move(status: String): Map<String, Any> =
      mapOf("status" to status, "updatedAt" to FieldValue.serverTimestamp())

  private fun tripRef(client: EmulatorClient, id: String) =
      client.firestore.collection("trips").document(id)

  private suspend fun statusOf(client: EmulatorClient, id: String) =
      tripRef(client, id).get(Source.SERVER).await().getString("status")

  /** Rewrites [trip] as written before #449: no counter, so its orders were never counted. */
  private suspend fun asLegacy(owner: EmulatorClient, trip: String) {
    val data = tripRef(owner, trip).get(Source.SERVER).await().data!!
    deleteDocumentAsOwner("trips/$trip")
    createDocumentAsOwner("trips", trip, data - "openOrderCount")
  }

  private fun witness(client: EmulatorClient, trip: String) =
      client.firestore.collection("tripOrderCounterWrites").document(trip)

  private suspend fun openOrderCount(client: EmulatorClient, id: String) =
      tripRef(client, id).get(Source.SERVER).await().getLong("openOrderCount")

  private suspend fun ordersOf(owner: EmulatorClient, trip: String) =
      (orders(owner).getOrdersForTrip(trip) as RepositoryResult.Success).data

  private fun trips(client: EmulatorClient) =
      TripRepositoryFirestore(AuthRepositoryFirebase(client.auth), client.firestore)

  private fun orders(client: EmulatorClient) =
      OrderRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)

  /** Publishes a trip through the repository, then seeds [status] as the admin (clients cannot). */
  private suspend fun publish(owner: EmulatorClient, status: String): String {
    val place = Location("Migros EPFL", 46.5, 6.5)
    val id =
        trips(owner)
            .publishTrip(
                NewTrip(
                    place,
                    Instant.now().plusSeconds(TRIP_LEAD_SECONDS),
                    place,
                    capacity = 10,
                )
            )
            .successData()
            .id
    if (status != "PUBLISHED") updateDocumentAsOwner("trips/$id", mapOf("status" to status))
    return id
  }

  /** Publishes a trip and has [requester] place one order per commission. */
  private suspend fun publishWithOrder(
      owner: EmulatorClient,
      requester: EmulatorClient,
      commissions: List<Int> = listOf(150),
  ): String {
    val trip = publish(owner, "PUBLISHED")
    commissions.forEach { orders(requester).createOrder(OrderDraft(trip, listOf(ITEM), it)) }
    return trip
  }

  private companion object {
    const val TRIP_LEAD_SECONDS = 3_600L
    val ITEM = OrderItem("milk", "Milk", 220, 2)
  }
}
