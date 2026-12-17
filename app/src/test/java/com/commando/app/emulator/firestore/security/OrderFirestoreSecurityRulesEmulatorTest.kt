package com.commando.app.emulator.firestore.security

// AI assistance: OpenAI Codex; trip-owner query tests (#147), trip seeding (#233), Commando
// cancellation (#401), its race with handoff readiness and the open-order counter fixtures (#449):
// Claude Code; order intent reuse (#620): Claude Code.
// AI assistance: OpenAI Codex for payment deadline rules regressions (#603).
// AI assistance: Claude Code for the default Stripe checkout requirement (#765).
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.field
import com.commando.app.data.repository.notifications.NotificationFirestoreData
import com.commando.app.data.repository.orders.FirebaseOrderFirestoreDataSource
import com.commando.app.data.repository.orders.NEWEST_ORDER_FIRST
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepositoryFirestore
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.payments.PaymentRepositoryFirestore
import com.commando.app.data.repository.ratings.summary
import com.commando.app.model.*
import com.commando.app.model.OrderDecision.ACCEPT
import com.commando.app.model.OrderDecision.REJECT
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Concrete adapter AND direct SDK access against production rules, never permissive rules. */
@RunWith(RobolectricTestRunner::class)
class OrderFirestoreSecurityRulesEmulatorTest {
  /** Two intents sent at once on one trip both commit, each with its event and counter move. */
  @Test
  fun concurrentIntentsOnOneTripEachCreateTheirOrderEventAndCounterMove() = runTest {
    withClients("owner" to true, "first" to true, "second" to true) { (owner, first, second) ->
      val tripId = publish(owner)
      val draft = OrderDraft(tripId, listOf(OrderItem("milk", "Milk", 220, 1)), 100)
      val gate = CompletableDeferred<Unit>()
      val attempts =
          listOf(first to "intent-a", second to "intent-b").map { (client, intentId) ->
            async(Dispatchers.Default) {
              gate.await()
              OrderRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)
                  .createOrder(draft, intentId)
            }
          }
      gate.complete(Unit)

      val outcomes = attempts.awaitAll()

      assertTrue("Outcomes: $outcomes", outcomes.all { it is RepositoryResult.Success })
      for (id in listOf("intent-a", "intent-b")) {
        assertTrue(
            owner.firestore
                .collection(NotificationFirestoreData.EVENTS)
                .document(NotificationEventType.ORDER_PLACED.eventId(id))
                .get(Source.SERVER)
                .await()
                .exists()
        )
      }
      val trip = owner.firestore.collection("trips").document(tripId).get(Source.SERVER).await()
      assertEquals(2L, trip.getLong("openOrderCount"))
    }
  }

  @Test
  fun capacityReservesTheLastPlaceAtomicallyAndRejectsCounterBypass() = runTest {
    withClients("owner" to true, "first" to true, "second" to true) { (owner, first, second) ->
      val tripId = publishCapacityTrip(owner)
      val pending = listOf(createOrder(first, tripId), createOrder(second, tripId))
      val gate = CompletableDeferred<Unit>()
      val attempts = pending.map {
        async(Dispatchers.Default) {
          gate.await()
          orders(owner).decideOrder(it.id, ACCEPT, it.revision)
        }
      }
      gate.complete(Unit)

      val outcomes = attempts.awaitAll()

      assertEquals(
          "Acceptance outcomes: $outcomes",
          1,
          outcomes.count { it is RepositoryResult.Success },
      )
      assertEquals(
          "Acceptance outcomes: $outcomes",
          1,
          outcomes.count { it == RepositoryResult.Error(OrderError.TripFull) },
      )
      val trip = owner.firestore.collection("trips").document(tripId)
      assertEquals(1L, trip.get(Source.SERVER).await().getLong("acceptedOrderCount"))
      assertPermissionDenied { trip.update("acceptedOrderCount", 0).await() }
      val winner = pending.single {
        (orders(owner).getOrderById(it.id) as RepositoryResult.Success).data.status ==
            OrderStatus.ACCEPTED
      }
      assertTrue(orders(owner).cancelAcceptedOrder(winner.id) is RepositoryResult.Success)
      assertEquals(0L, trip.get(Source.SERVER).await().getLong("acceptedOrderCount"))
    }
  }

  @Test
  fun oneCapacityStepCannotAcceptABatchOfOrders() = runTest {
    withClients("owner" to true, "first" to true, "second" to true) { (owner, first, second) ->
      val tripId = publishCapacityTrip(owner)
      val pending = listOf(createOrder(first, tripId), createOrder(second, tripId))
      val db = owner.firestore
      val trip = db.collection("trips").document(tripId)

      assertPermissionDenied {
        db.runBatch { batch ->
              pending.forEach {
                batch.update(db.collection("orders").document(it.id), "status", "ACCEPTED")
                batch.set(
                    db.collection("orderEvents").document("${it.id}_ORDER_ACCEPTED"),
                    event(it.id, it.requesterId, "ORDER_ACCEPTED"),
                )
              }
              batch.update(trip, "acceptedOrderCount", 1)
              batch.set(
                  db.collection("tripOrderCounterWrites").document(tripId),
                  mapOf("lastOrderId" to pending.first().id),
              )
            }
            .await()
      }

      assertEquals(0L, trip.get(Source.SERVER).await().getLong("acceptedOrderCount"))
      pending.forEach { assertEquals(OrderStatus.PENDING, orders(owner).statusOf(it.id)) }
      val order = pending.first()
      assertTrue(
          orders(owner).decideOrder(order.id, ACCEPT, order.revision) is RepositoryResult.Success
      )
    }
  }

  @Test
  fun capacityTransitionsRefuseCorruptOrClosedTripsWithoutChangingTheOrder() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      // Corrupt trips would break later classes listing upcoming trips in the shared emulator.
      val trips = mutableListOf<String>()
      try {
        listOf(
                mapOf("acceptedOrderCount" to null),
                mapOf("acceptedOrderCount" to 2),
                mapOf("status" to "IN_PROGRESS"),
            )
            .forEach { corruption ->
              val tripId = publishCapacityTrip(owner).also(trips::add)
              val order = createOrder(requester, tripId)
              updateDocumentAsOwner("trips/$tripId", corruption)

              val result = orders(owner).decideOrder(order.id, ACCEPT, order.revision)

              assertFalse("$corruption: $result", result is RepositoryResult.Success)
              assertEquals(OrderStatus.PENDING, orders(owner).statusOf(order.id))
            }

        val tripId = publishCapacityTrip(owner).also(trips::add)
        val order = createOrder(requester, tripId)
        assertTrue(
            orders(owner).decideOrder(order.id, ACCEPT, order.revision) is RepositoryResult.Success
        )
        updateDocumentAsOwner("trips/$tripId", mapOf("acceptedOrderCount" to 0))

        assertFalse(orders(owner).cancelAcceptedOrder(order.id) is RepositoryResult.Success)
        assertEquals(OrderStatus.ACCEPTED, orders(owner).statusOf(order.id))
      } finally {
        trips.forEach { deleteDocumentAsOwner("trips/$it") }
      }
    }
  }

  @Test
  fun deliverySummaryAndWitnessRequireCampusEligibility() =
      withReliability { owner, requester, order ->
        seedStripeHandoffPayment(
            requester,
            order.id,
        ) // Handoff requires a confirmed payment (#420).
        assertTrue(orders(owner).markReadyForHandoff(order.id) is RepositoryResult.Success)
        assertCampusWriteRequiresEligibility(requester) { actor ->
          actor.firestore
              .runBatch {
                it.recordDelivery(
                    actor,
                    order.id,
                    owner.auth.currentUser!!.uid,
                    tripId = order.tripId,
                )
              }
              .await()
        }
      }

  @Test
  fun orderDecisionEventsRequireCampusEligibility() = withReliability { owner, requester, order ->
    val pending = createOrder(requester, order.tripId)
    assertCampusWriteRequiresEligibility(owner) { actor ->
      actor.firestore
          .runBatch {
            it.update(
                actor.firestore.collection("orders").document(pending.id),
                "status",
                "ACCEPTED",
            )
            it.set(
                actor.firestore.collection("orderEvents").document("${pending.id}_ORDER_ACCEPTED"),
                event(pending.id, pending.requesterId, "ORDER_ACCEPTED"),
            )
          }
          .await()
    }
  }

  @Test
  fun stripeCutoverRequiresCallableAcceptanceAndKeepsLegacyRejection() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val tripId = publish(owner)
      val acceptedBeforeCutover = createOrder(requester, tripId)
      writeDecision(owner, acceptedBeforeCutover.id, "ACCEPTED")
      assertEquals(
          RepositoryResult.Success(acceptedBeforeCutover.copy(status = OrderStatus.ACCEPTED)),
          orders(owner).getOrderById(acceptedBeforeCutover.id),
      )
      val payment =
          PaymentRepositoryFirestore({ requester.auth.currentUser?.uid }, requester.firestore)
              .processPayment(acceptedBeforeCutover.id, PaymentMethod.CARD)
      assertEquals(PaymentStatus.CONFIRMED, (payment as RepositoryResult.Success).data.status)
      val pending = createOrder(requester, tripId)

      setLegacyCheckoutWindow(open = false)
      try {
        for (client in listOf(owner, requester)) {
          val config = client.firestore.document(CHECKOUT_CONFIG_PATH)
          assertPermissionDenied("config read") { config.get().await() }
          assertPermissionDenied("config write") {
            config.set(mapOf("stripeRequired" to false)).await()
          }
          assertPermissionDenied("config delete") { config.delete().await() }
        }
        assertPermissionDenied { writeDecision(owner, pending.id, "ACCEPTED") }
        assertPermissionDenied {
          writeDecision(owner, acceptedBeforeCutover.id, "READY_FOR_HANDOFF")
        }
        writeDecision(owner, pending.id, "REJECTED")
      } finally {
        setLegacyCheckoutWindow(open = true)
      }
    }
  }

  /** Without an administrator's config, the rules require Stripe: nothing can be self-confirmed. */
  @Test
  fun missingCheckoutConfigDeniesSdkAcceptance() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val pending = createOrder(requester, publish(owner))
      deleteDocumentAsOwner(CHECKOUT_CONFIG_PATH)
      try {
        assertPermissionDenied { writeDecision(owner, pending.id, "ACCEPTED") }
        writeDecision(owner, pending.id, "REJECTED")
      } finally {
        setLegacyCheckoutWindow(open = true)
      }
    }
  }

  /** A legacy order can be neither self-paid nor handed off once the config is removed. */
  @Test
  fun missingCheckoutConfigDeniesSimulatedPaymentAndHandoff() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val accepted = createOrder(requester, publish(owner))
      writeDecision(owner, accepted.id, "ACCEPTED")
      val pay = suspend {
        requester.firestore
            .collection("payments")
            .document(accepted.id)
            .set(
                mapOf(
                    "orderId" to accepted.id,
                    "requesterId" to accepted.requesterId,
                    "amountCents" to accepted.totalCents.toLong(),
                    "method" to "CARD",
                    "status" to "CONFIRMED",
                )
            )
            .await()
      }
      deleteDocumentAsOwner(CHECKOUT_CONFIG_PATH)
      try {
        assertPermissionDenied { pay() }
      } finally {
        setLegacyCheckoutWindow(open = true)
      }
      // Positive control: the same write is valid once the legacy window is explicitly open.
      pay()
      deleteDocumentAsOwner(CHECKOUT_CONFIG_PATH)
      try {
        assertPermissionDenied("simulated handoff") {
          writeDecision(owner, accepted.id, "READY_FOR_HANDOFF")
        }
      } finally {
        setLegacyCheckoutWindow(open = true)
      }
      // Positive control: the legacy-paid order can be handed off while the window is open.
      writeDecision(owner, accepted.id, "READY_FOR_HANDOFF")
    }
  }

  /** Only an explicit Boolean `false` opens the legacy window; any other value requires Stripe. */
  @Test
  fun malformedCheckoutConfigDeniesSdkAcceptance() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val pending = createOrder(requester, publish(owner))
      try {
        for (config in
            listOf(
                emptyMap(),
                mapOf("stripeRequired" to null),
                mapOf("stripeRequired" to "false"),
                mapOf("stripeRequired" to 0L),
            )) {
          setDocumentAsOwner(CHECKOUT_CONFIG_PATH, config)
          assertPermissionDenied("acceptance with $config") {
            writeDecision(owner, pending.id, "ACCEPTED")
          }
        }
      } finally {
        setLegacyCheckoutWindow(open = true)
      }
      // Positive control: the explicit `false` window admits the same acceptance.
      writeDecision(owner, pending.id, "ACCEPTED")
    }
  }

  @Test
  fun participantsCannotCreateOrReplaceNegotiationOffers() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = createOrder(requester, publish(owner))
      val terms =
          mapOf(
              "revision" to 0L,
              "proposerId" to order.requesterId,
              "feeCents" to order.commissionCents.toLong(),
              "location" to "EPFL",
              "at" to Timestamp(4102444800L, 0),
              "status" to "OPEN",
          )
      val offer = requester.firestore.collection("orderOffers").document(order.id)
      assertPermissionDenied { offer.set(terms).await() }
      assertFalse(offer.get(Source.SERVER).await().exists())

      createDocumentAsOwner("orderOffers", order.id, terms)
      val ownerOffer = owner.firestore.collection("orderOffers").document(order.id)
      assertPermissionDenied { ownerOffer.update("status", "AGREED").await() }
      assertEquals(terms, ownerOffer.get(Source.SERVER).await().data)
    }
  }

  @Test
  fun requesterCannotBatchAValidEditWithABelowMinimumOffer() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = createOrder(requester, publish(owner))
      val db = requester.firestore
      val orderRef = db.collection("orders").document(order.id)
      val offerRef = db.collection("orderOffers").document(order.id)
      val before = orderRef.get(Source.SERVER).await().data
      val edit = mapOf("commissionCents" to 200L, "revision" to 1L)
      val lowOffer =
          mapOf(
              "revision" to 1L,
              "proposerId" to order.requesterId,
              "feeCents" to 199L,
              "location" to "EPFL",
              "at" to Timestamp(4102444800L, 0),
              "status" to "OPEN",
          )
      assertPermissionDenied {
        db.batch().update(orderRef, edit).set(offerRef, lowOffer).commit().await()
      }
      assertEquals(before, orderRef.get(Source.SERVER).await().data)
      assertFalse(offerRef.get(Source.SERVER).await().exists())
      // The same order edit is legal on its own.
      orderRef.update(edit).await()
      assertEquals(200L, orderRef.get(Source.SERVER).await().getLong("commissionCents"))
    }
  }

  @Test
  fun participantsCannotForgeReadOrModifyNegotiationReceipts() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = createOrder(requester, publish(owner))
      val path = "orderOffers/${order.id}/operations"
      val operation = "accept-operation"
      val receipt = owner.firestore.collection(path).document(operation)
      assertPermissionDenied { receipt.set(mapOf("signature" to "forged")).await() }
      // A create-only admin seed also proves the denied SDK write left no receipt.
      createDocumentAsOwner(path, operation, mapOf("signature" to "trusted"))
      for (participant in listOf(owner, requester)) {
        val ref = participant.firestore.collection(path).document(operation)
        assertPermissionDenied { ref.get(Source.SERVER).await() }
        assertPermissionDenied { ref.update("signature", "different").await() }
        assertPermissionDenied { ref.delete().await() }
      }
    }
  }

  @Test
  fun legacyDecisionBatchCannotForgeAcceptedTermsOrDeadline() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = createOrder(requester, publish(owner))
      val ref = requester.firestore.collection("orders").document(order.id)
      val before = ref.get(Source.SERVER).await().data
      assertPermissionDenied {
        writeDecision(
            owner,
            order.id,
            "ACCEPTED",
            mutation = mapOf("agreedTerms" to agreement(order, owner.auth.currentUser!!.uid)),
        )
      }
      assertPermissionDenied {
        writeDecision(
            owner,
            order.id,
            "ACCEPTED",
            mutation = mapOf("paymentDueAt" to FieldValue.serverTimestamp()),
        )
      }
      assertEquals(before, ref.get(Source.SERVER).await().data)
      // Creating the canonical event in this batch also checks that the rejected batch left it
      // free.
      writeDecision(owner, order.id, "ACCEPTED")
      val accepted = ref.get(Source.SERVER).await()
      assertEquals("ACCEPTED", accepted.getString("status"))
      assertFalse(accepted.contains("agreedTerms"))
    }
  }

  @Test
  fun acceptedTermsCommissionAndDeadlineSurviveReadinessAndDelivery() =
      withReliability { owner, requester, order ->
        seedStripeHandoffPayment(requester, order.id)
        val ref = requester.firestore.collection("orders").document(order.id)
        val payment = requester.firestore.collection("payments").document(order.id)
        val terms = agreement(order, owner.auth.currentUser!!.uid)
        val deadline = Timestamp(order.createdAt.plusSeconds(1800))
        updateDocumentAsOwner(
            "orders/${order.id}",
            mapOf("agreedTerms" to terms, "paymentDueAt" to deadline),
        )
        val before = ref.get(Source.SERVER).await().data
        assertPermissionDenied {
          writeDecision(
              owner,
              order.id,
              "READY_FOR_HANDOFF",
              mutation = mapOf("agreedTerms.location" to "Elsewhere"),
          )
        }
        for (mutation in listOf(FieldValue.serverTimestamp(), FieldValue.delete())) {
          assertPermissionDenied {
            writeDecision(
                owner,
                order.id,
                "READY_FOR_HANDOFF",
                mutation = mapOf("paymentDueAt" to mutation),
            )
          }
        }
        assertEquals(before, ref.get(Source.SERVER).await().data)
        assertTrue(orders(owner).markReadyForHandoff(order.id) is RepositoryResult.Success)
        assertTrue(orders(requester).confirmReceipt(order.id) is RepositoryResult.Success)
        val delivered = ref.get(Source.SERVER).await()
        assertEquals("DELIVERED", delivered.getString("status"))
        assertEquals(terms, delivered.get("agreedTerms"))
        assertEquals(deadline, delivered.getTimestamp("paymentDueAt"))
        assertEquals(order.commissionCents.toLong(), delivered.getLong("commissionCents"))
        assertEquals(order.totalCents, payment.get(Source.SERVER).await().getLong("amountCents"))
      }

  private fun agreement(order: Order, ownerId: String): Map<String, Any> =
      mapOf(
          "revision" to order.revision.toLong(),
          "proposerId" to order.requesterId,
          "acceptedBy" to ownerId,
          "feeCents" to order.commissionCents.toLong(),
          "location" to "EPFL",
          "at" to Timestamp(4102444800L, 0),
          "totalCents" to order.totalCents,
      )

  @Test
  fun requesterEditsAreAtomicValidatedAndDoNotChangeIdentity() = runTest {
    withClients("owner" to true, "requester" to true, "outsider" to true, "anonymous" to false) {
        (owner, requester, outsider, anonymous) ->
      val tripId = publish(owner)
      val repo = OrderRepositoryFirestore({ requester.auth.currentUser?.uid }, requester.firestore)
      val draft = OrderDraft(tripId, listOf(OrderItem("milk", "Milk", 220, 1)), 100)
      val saved = (repo.createOrder(draft) as RepositoryResult.Success).data
      for (client in listOf(owner, outsider, anonymous)) assertPermissionDenied {
        client.firestore
            .collection("orders")
            .document(saved.id)
            .update(mapOf("commissionCents" to 200, "revision" to 1))
            .await()
      }
      val ref = requester.firestore.collection("orders").document(saved.id)
      for ((field, value) in
          listOf(
              "tripId" to "other",
              "requesterId" to owner.auth.currentUser!!.uid,
              "createdAt" to FieldValue.serverTimestamp(),
              "status" to "ACCEPTED",
              "extra" to true,
              "items" to emptyList<Any>(),
              "commissionCents" to -1,
              "commissionCents" to 2147483648L,
          )) {
        assertPermissionDenied { ref.update(mapOf(field to value, "revision" to 1)).await() }
      }
      val edited =
          draft.copy(
              items = listOf(OrderItem("bread", "Bread", 300, 2, sizeText = "400 g")),
              commissionCents = 150,
          )
      val expected = saved.copy(items = edited.items, commissionCents = 150, revision = 1)
      assertEquals(
          RepositoryResult.Success(expected),
          repo.editOrder(saved.id, edited, saved.revision),
      )
      assertEquals(
          RepositoryResult.Success(expected),
          repo.editOrder(saved.id, edited, saved.revision),
      )
      assertEquals(RepositoryResult.Success(listOf(expected)), repo.getMyOrders())
      val ownerRepo = OrderRepositoryFirestore({ owner.auth.currentUser?.uid }, owner.firestore)
      assertEquals(RepositoryResult.Success(listOf(expected)), ownerRepo.getOrdersForTrip(tripId))
      assertEquals(RepositoryResult.Success(expected), repo.getOrderById(saved.id))
      // Closing the trip independently blocks raw requester edits, not just the Kotlin guard.
      // Owners can no longer set arbitrary trip statuses (#233), so seed it as the emulator admin.
      updateDocumentAsOwner("trips/$tripId", mapOf("status" to "CANCELLED"))
      assertPermissionDenied {
        ref.update(mapOf("commissionCents" to 200, "revision" to 2)).await()
      }
      assertEquals(
          RepositoryResult.Error(OrderError.InvalidData),
          repo.editOrder(saved.id, draft, saved.revision),
      )
    }
  }

  @Test
  fun editsRejectWrongTripsAndInvalidHistoricalEligibility() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val tripId = publish(owner)
      val repo = OrderRepositoryFirestore({ requester.auth.currentUser?.uid }, requester.firestore)
      val draft = OrderDraft(tripId, listOf(OrderItem("milk", "Milk", 220, 1)), 100)
      val saved = (repo.createOrder(draft) as RepositoryResult.Success).data
      val tripRef = owner.firestore.collection("trips").document(tripId)
      val fields = tripRef.get(Source.SERVER).await().data!!
      assertEquals(
          RepositoryResult.Error(OrderError.InvalidData),
          repo.editOrder(saved.id, draft.copy(tripId = "different-trip"), saved.revision),
      )
      // Historical malformed trips remain readable when PUBLISHED; eligibility must still fail.
      for (trip in
          listOf(
              fields - "scheduledAt",
              fields + ("scheduledAt" to Timestamp(Instant.now().minusSeconds(60))),
              fields + ("ownerId" to requester.auth.currentUser!!.uid),
          )) {
        deleteDocumentAsOwner("trips/$tripId")
        createDocumentAsOwner("trips", tripId, trip)
        assertEquals(
            RepositoryResult.Error(OrderError.InvalidData),
            repo.editOrder(saved.id, draft, saved.revision),
        )
        assertEquals(RepositoryResult.Success(saved), repo.getOrderById(saved.id))
      }
      val direct = FirebaseOrderFirestoreDataSource(requester.firestore) { null }
      assertEquals(
          RepositoryResult.Error(OrderError.NotAuthenticated),
          OrderRepositoryFirestore(direct, { requester.auth.currentUser?.uid })
              .editOrder(saved.id, draft, saved.revision),
      )
    }
  }

  @Test
  fun revisionsProtectOwnerDecisionsAndSerializeCompetingEdits() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val tripId = publish(owner)
      val repo = orders(requester)
      val ownerRepo = orders(owner)
      val draft = OrderDraft(tripId, listOf(OrderItem("milk", "Milk", 220, 1)), 100)
      for (decision in OrderDecision.entries) {
        val saved = (repo.createOrder(draft) as RepositoryResult.Success).data
        val first =
            async(Dispatchers.IO) {
              repo.editOrder(saved.id, draft.copy(commissionCents = 300), saved.revision)
            }
        val second =
            async(Dispatchers.IO) {
              repo.editOrder(saved.id, draft.copy(commissionCents = 8000), saved.revision)
            }
        val results = listOf(first.await(), second.await())
        assertEquals(1, results.count { it is RepositoryResult.Success })
        val edited = (repo.getOrderById(saved.id) as RepositoryResult.Success).data
        assertEquals(1, edited.revision)
        assertTrue(results.contains(RepositoryResult.Error(OrderError.AlreadyDecided(edited))))
        assertEquals(
            RepositoryResult.Error(OrderError.AlreadyDecided(edited)),
            ownerRepo.decideOrder(saved.id, decision, saved.revision),
        )
        val ref = requester.firestore.collection("orders").document(saved.id)
        for (revision in listOf(1, 3, -1)) assertPermissionDenied {
          ref.update(mapOf("commissionCents" to 500, "revision" to revision)).await()
        }
        assertTrue(
            ownerRepo.decideOrder(saved.id, decision, edited.revision) is RepositoryResult.Success
        )
      }
    }
  }

  @Test
  fun editRacesWithAcceptRejectAndCancelPreserveTheCommittedWinner() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val tripId = publish(owner)
      val repo = OrderRepositoryFirestore({ requester.auth.currentUser?.uid }, requester.firestore)
      val ownerRepo = OrderRepositoryFirestore({ owner.auth.currentUser?.uid }, owner.firestore)
      val draft = OrderDraft(tripId, listOf(OrderItem("milk", "Milk", 220, 1)), 100)
      for (target in listOf(OrderStatus.ACCEPTED, OrderStatus.REJECTED, OrderStatus.CANCELLED)) {
        val saved = (repo.createOrder(draft) as RepositoryResult.Success).data
        val edited = draft.copy(commissionCents = 250)
        val result = async(Dispatchers.IO) { repo.editOrder(saved.id, edited, saved.revision) }
        val transition =
            async(Dispatchers.IO) {
              when (target) {
                OrderStatus.ACCEPTED -> ownerRepo.decideOrder(saved.id, ACCEPT, saved.revision)
                OrderStatus.REJECTED -> ownerRepo.decideOrder(saved.id, REJECT, saved.revision)
                else -> repo.cancelOrder(saved.id)
              }
            }
        val edit = result.await()
        val decision = transition.await()
        if (target == OrderStatus.CANCELLED) assertTrue(decision is RepositoryResult.Success)
        val stored = (repo.getOrderById(saved.id) as RepositoryResult.Success).data
        if (decision is RepositoryResult.Success) assertEquals(target, stored.status)
        else {
          assertEquals(RepositoryResult.Error(OrderError.AlreadyDecided(stored)), decision)
          assertEquals(OrderStatus.PENDING, stored.status)
        }
        assertEquals(saved.tripId, stored.tripId)
        assertEquals(saved.createdAt, stored.createdAt)
        assertTrue(
            edit is RepositoryResult.Success ||
                (edit is RepositoryResult.Error && edit.error is OrderError.AlreadyDecided)
        )
        if (edit is RepositoryResult.Success) assertEquals(250, stored.commissionCents)
        else assertEquals(100, stored.commissionCents)
        if (stored.status != OrderStatus.PENDING)
            assertEquals(
                RepositoryResult.Error(OrderError.AlreadyDecided(stored)),
                repo.editOrder(saved.id, edited, saved.revision),
            )
      }
    }
  }

  /** One intent ID creates one order and one counter move; nobody else can reuse it (#620). */
  @Test
  fun sameIntentCreatesOneOrderAndItsIdCannotBeReusedOrRewritten() = runTest {
    withClients("owner" to true, "requester" to true, "outsider" to true) {
        (owner, requester, outsider) ->
      val tripId = publish(owner)
      val repo = OrderRepositoryFirestore({ requester.auth.currentUser?.uid }, requester.firestore)
      val draft = OrderDraft(tripId, listOf(OrderItem("milk", "Milk", 220, 1)), 100)
      val saved = (repo.createOrder(draft, "intent-620") as RepositoryResult.Success).data
      assertEquals(RepositoryResult.Success(saved), repo.createOrder(draft, "intent-620"))
      assertEquals(
          RepositoryResult.Error(OrderError.InvalidData),
          repo.createOrder(draft.copy(commissionCents = 200), "intent-620"),
      )
      val others = OrderRepositoryFirestore({ outsider.auth.currentUser?.uid }, outsider.firestore)
      assertEquals(
          RepositoryResult.Error(OrderError.PermissionDenied),
          others.createOrder(draft, "intent-620"),
      )
      // A direct overwrite of the existing order is refused by the rules, whoever sends it.
      for (client in listOf(requester, outsider)) assertPermissionDenied {
        client.firestore
            .collection("orders")
            .document("intent-620")
            .set(mapOf("tripId" to tripId, "commissionCents" to 999))
            .await()
      }
      assertEquals(RepositoryResult.Success(listOf(saved)), repo.getMyOrders())
      val trip = owner.firestore.collection("trips").document(tripId).get(Source.SERVER).await()
      assertEquals(1L, trip.getLong("openOrderCount"))
    }
  }

  @Test
  fun selfOrdersAreRejectedByTheAdapterAndDirectWrites() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val trip = publish(owner)
      val ownerId = owner.auth.currentUser!!.uid
      val ownerOrders = OrderRepositoryFirestore({ ownerId }, owner.firestore)
      val draft = OrderDraft(trip, listOf(OrderItem("milk", "Milk", 220, 1)))
      assertEquals(RepositoryResult.Error(OrderError.OwnTrip), ownerOrders.createOrder(draft))
      val requesterOrders =
          OrderRepositoryFirestore({ requester.auth.currentUser?.uid }, requester.firestore)
      val saved = (requesterOrders.createOrder(draft) as RepositoryResult.Success).data
      val data =
          requester.firestore
              .collection("orders")
              .document(saved.id)
              .get(Source.SERVER)
              .await()
              .data!!
      // Bypass the Kotlin guard with an otherwise valid document belonging to the trip owner.
      assertPermissionDenied {
        writeOrder(
            owner,
            data +
                mapOf(
                    "requesterId" to ownerId,
                    "createdAt" to FieldValue.serverTimestamp(),
                ),
            ownerId,
        )
      }
      assertEquals(RepositoryResult.Success(emptyList<Order>()), ownerOrders.getMyOrders())
      assertEquals(RepositoryResult.Success(listOf(saved)), requesterOrders.getMyOrders())
    }
  }

  @Test
  fun persistentSnapshotRequesterQueriesAndOwnerDetailAccess() = runTest {
    withClients("requester" to true, "owner" to true, "other" to true, "signedOut" to false) {
        (requester, owner, other, signedOut) ->
      val trip = publish(owner)
      val uid = requester.auth.currentUser!!.uid
      val repository =
          OrderRepositoryFirestore({ requester.auth.currentUser?.uid }, requester.firestore)
      val draft =
          OrderDraft(trip, listOf(OrderItem("milk", "Milk", 220, 2, sizeText = "6 × 1,5 l")), 150)
      val saved = (repository.createOrder(draft) as RepositoryResult.Success).data
      assertEquals(draft.items, saved.items)
      assertEquals(150, saved.commissionCents)
      assertEquals(uid, saved.requesterId)
      assertEquals(OrderStatus.PENDING, saved.status)
      // New repository + explicit SERVER reads cannot pass solely from cached data.
      val fresh = OrderRepositoryFirestore({ uid }, requester.firestore)
      assertEquals(RepositoryResult.Success(saved), fresh.getOrderById(saved.id))
      assertEquals(RepositoryResult.Success(listOf(saved)), fresh.getMyOrders())
      assertFalse(
          requester.firestore
              .collection("orders")
              .document(saved.id)
              .get(Source.SERVER)
              .await()
              .metadata
              .isFromCache
      )
      val ownerRepository =
          OrderRepositoryFirestore({ owner.auth.currentUser?.uid }, owner.firestore)
      assertEquals(RepositoryResult.Success(saved), ownerRepository.getOrderById(saved.id))
      assertEquals(RepositoryResult.Success(emptyList<Order>()), ownerRepository.getMyOrders())
      for (client in listOf(other, signedOut)) {
        assertPermissionDenied {
          client.firestore.collection("orders").document(saved.id).get(Source.SERVER).await()
        }
      }
      // Lists must filter by requester or owned trip; an unfiltered list is denied to everyone.
      for (client in listOf(requester, owner, other, signedOut)) {
        assertPermissionDenied { client.firestore.collection("orders").get(Source.SERVER).await() }
        if (client != owner)
            assertPermissionDenied {
              client.firestore
                  .collection("orders")
                  .document(saved.id)
                  .update("status", "ACCEPTED")
                  .await()
            }
        assertPermissionDenied {
          client.firestore.collection("orders").document(saved.id).delete().await()
        }
      }
      writeDecision(owner, saved.id, "ACCEPTED")
      assertEquals(
          RepositoryResult.Success(saved.copy(status = OrderStatus.ACCEPTED)),
          fresh.getOrderById(saved.id),
      )
      assertPermissionDenied {
        other.firestore
            .collection("orders")
            .whereEqualTo("requesterId", uid)
            .get(Source.SERVER)
            .await()
      }
      assertPermissionDenied {
        requester.firestore
            .collection("orders")
            .document(saved.id)
            .update("items", emptyList<Any>())
            .await()
      }
      assertEquals(
          RepositoryResult.Error(OrderError.NotFound),
          fresh.getOrderById("missing-${UUID.randomUUID()}"),
      )
    }
  }

  @Test
  fun directWritesRejectSpoofingStatusMalformedFieldsAndUnavailableTrips() = runTest {
    withClients("requester" to true, "owner" to true, "signedOut" to false) {
        (requester, owner, signedOut) ->
      val trip = publish(owner)
      val uid = requester.auth.currentUser!!.uid
      val data =
          mapOf(
              "tripId" to trip,
              "requesterId" to uid,
              "items" to
                  listOf(
                      mapOf(
                          "productId" to "milk",
                          "name" to "Milk",
                          "unitPriceCents" to 220,
                          "quantity" to 1,
                      )
                  ),
              "commissionCents" to 0,
              "status" to "PENDING",
              "createdAt" to FieldValue.serverTimestamp(),
          )
      val item = (data.getValue("items") as List<*>).single() as Map<*, *>
      val five = List(5) { item + mapOf("productId" to "product-$it", "sizeText" to "250 g") }
      val invalidItems =
          listOf(
              listOf("malformed"),
              listOf(item, null),
              listOf(item - "name"),
              listOf(item + ("extra" to true)),
              listOf(item + ("sizeText" to null)),
              listOf(item + ("sizeText" to 1)),
              listOf(item + ("sizeText" to "\u00a0\u2003")),
              listOf(item + ("sizeText" to "x".repeat(101))),
              listOf(item + ("productId" to " ")),
              listOf(item + ("name" to " ")),
              listOf(item + ("name" to "\u00a0\u2003")),
              listOf(item + ("productId" to 1)),
              listOf(item + ("name" to true)),
              listOf(item + ("quantity" to 0)),
              listOf(item + ("quantity" to -1)),
              listOf(item + ("quantity" to 1.5)),
              listOf(item + ("quantity" to Long.MAX_VALUE)),
              listOf(item + ("unitPriceCents" to -1)),
              listOf(item + ("unitPriceCents" to 1.5)),
              listOf(item + ("unitPriceCents" to Long.MAX_VALUE)),
              listOf(item + mapOf("unitPriceCents" to Long.MAX_VALUE, "quantity" to 2)),
              listOf(item + mapOf("unitPriceCents" to 0, "quantity" to 2147483648L)),
              listOf(item + mapOf("unitPriceCents" to Int.MAX_VALUE, "quantity" to 2)),
              listOf(item + ("unitPriceCents" to Int.MAX_VALUE), item + ("productId" to "other")),
              five.dropLast(1) + (item + ("quantity" to -1)),
              five.dropLast(1) + five.first(),
              five + (item + ("productId" to "sixth")),
          )
      for (items in invalidItems) assertPermissionDenied {
        writeOrder(requester, data + ("items" to items), owner.auth.currentUser!!.uid)
      }
      assertPermissionDenied {
        writeOrder(
            requester,
            data +
                mapOf(
                    "items" to listOf(item + ("unitPriceCents" to Int.MAX_VALUE)),
                    "commissionCents" to 1,
                ),
            owner.auth.currentUser!!.uid,
        )
      }
      // Exercise the last permitted index and the inclusive Int boundary with direct writes.
      writeOrder(requester, data + ("items" to five), owner.auth.currentUser!!.uid)
      writeOrder(
          requester,
          data + ("items" to listOf(item + ("unitPriceCents" to Int.MAX_VALUE))),
          owner.auth.currentUser!!.uid,
      )
      val malformed =
          listOf(
              data + ("requesterId" to "spoofed"),
              data + ("status" to "ACCEPTED"),
              data + ("commissionCents" to -1),
              data + ("commissionCents" to 1.5),
              data + ("commissionCents" to Long.MAX_VALUE),
              data + ("items" to emptyList<Any>()),
              data + ("createdAt" to Timestamp(0, 0)),
              data + ("extra" to true),
              data - "tripId",
              data + ("tripId" to "missing-${UUID.randomUUID()}"),
          )
      for (invalid in malformed) assertPermissionDenied {
        writeOrder(requester, invalid, owner.auth.currentUser!!.uid)
      }
      assertPermissionDenied { writeOrder(signedOut, data, owner.auth.currentUser!!.uid) }
      // Owners can no longer set arbitrary trip statuses (#233), so seed them as the emulator
      // admin.
      for (status in listOf("IN_PROGRESS", "COMPLETED", "CANCELLED")) {
        updateDocumentAsOwner("trips/$trip", mapOf("status" to status))
        assertPermissionDenied("order on $status trip") {
          writeOrder(requester, data, owner.auth.currentUser!!.uid)
        }
      }
      updateDocumentAsOwner(
          "trips/$trip",
          mapOf("status" to "PUBLISHED", "scheduledAt" to Timestamp(0, 0)),
      )
      assertPermissionDenied { writeOrder(requester, data, owner.auth.currentUser!!.uid) }
    }
  }

  @Test
  fun tripOwnerListsOnlyTheirTripsOrdersAndOthersAreDenied() = runTest {
    withClients("requester" to true, "owner" to true, "other" to true, "signedOut" to false) {
        (requester, owner, other, signedOut) ->
      val trip = publish(owner)
      val otherTrip = publish(other)
      val requesterOrders =
          OrderRepositoryFirestore({ requester.auth.currentUser?.uid }, requester.firestore)
      val items = listOf(OrderItem("milk", "Milk", 220, 2))
      val drafts = listOf(150, 300).map { OrderDraft(trip, items, it) }
      val saved = drafts.map { (requesterOrders.createOrder(it) as RepositoryResult.Success).data }
      requesterOrders.createOrder(OrderDraft(otherTrip, items, 150))
      // A fresh owner repository reads through the production rules from the server.
      val ownerOrders = OrderRepositoryFirestore({ owner.auth.currentUser?.uid }, owner.firestore)
      assertEquals(
          RepositoryResult.Success(saved.sortedWith(NEWEST_ORDER_FIRST)),
          ownerOrders.getOrdersForTrip(trip),
      )
      assertEquals(
          RepositoryResult.Error(OrderError.PermissionDenied),
          ownerOrders.getOrdersForTrip(otherTrip),
      )
      for (client in listOf(requester, other)) {
        assertEquals(
            RepositoryResult.Error(OrderError.PermissionDenied),
            OrderRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)
                .getOrdersForTrip(trip),
        )
      }
      // Direct SDK queries cannot bypass the repository's owner check.
      for (client in listOf(requester, other, signedOut)) assertPermissionDenied {
        client.firestore
            .collection("orders")
            .whereEqualTo("tripId", trip)
            .get(Source.SERVER)
            .await()
      }
      assertPermissionDenied {
        owner.firestore
            .collection("orders")
            .whereEqualTo("tripId", otherTrip)
            .get(Source.SERVER)
            .await()
      }
    }
  }

  @Test
  fun ownerDecisionsPersistAndRetriesDoNotWriteAgainEvenForPastOrClosedTrips() = runTest {
    withClients("requester" to true, "owner" to true) { (requester, owner) ->
      assertTrue(owner.auth.currentUser!!.isEmailVerified)
      for (decision in OrderDecision.entries) {
        val trip = publish(owner)
        val saved = createOrder(requester, trip)
        assertEquals(
            RepositoryResult.Error(OrderError.AlreadyDecided(saved)),
            orders(owner).markReadyForHandoff(saved.id),
        )
        updateDocumentAsOwner(
            "trips/$trip",
            mapOf("status" to "COMPLETED", "scheduledAt" to Timestamp(0, 0)),
        )
        val target = expectedDecisionStatus(decision)
        val expected = saved.copy(status = target)
        // Repeated decision writes are denied; the second call must be read-only.
        repeat(2) {
          assertEquals(
              RepositoryResult.Success(expected),
              orders(owner).decideOrder(saved.id, decision, saved.revision),
          )
        }
        val opposite = if (decision == ACCEPT) REJECT else ACCEPT
        assertEquals(
            RepositoryResult.Error(OrderError.AlreadyDecided(expected)),
            orders(owner).decideOrder(saved.id, opposite, saved.revision),
        )
        assertEquals(RepositoryResult.Success(expected), orders(requester).getOrderById(saved.id))
        val ref = owner.firestore.collection("orders").document(saved.id)
        for (status in
            OrderStatus.entries.filterNot {
              target == OrderStatus.ACCEPTED && it == OrderStatus.READY_FOR_HANDOFF
            }) assertPermissionDenied("invalid order -> $status") {
          ref.update("status", status.name).await()
        }
        if (decision == ACCEPT) {
          seedStripeHandoffPayment(requester, saved.id)
          val ready = saved.copy(status = OrderStatus.READY_FOR_HANDOFF)
          repeat(2) {
            assertEquals(
                RepositoryResult.Success(ready),
                orders(owner).markReadyForHandoff(saved.id),
            )
          }
          assertEquals(RepositoryResult.Success(ready), orders(requester).getOrderById(saved.id))
          for (status in OrderStatus.entries) assertPermissionDenied {
            ref.update("status", status.name).await()
          }
        }
        assertPermissionDenied { ref.delete().await() }
      }
    }
  }

  @Test
  fun requesterCancellationPersistsAndIsIdempotent() = runTest {
    withClients("requester" to true, "owner" to true, "other" to true) { (requester, owner, other)
      ->
      val saved = createOrder(requester, publish(owner))
      val expected = saved.copy(status = OrderStatus.CANCELLED)
      repeat(2) {
        assertEquals(RepositoryResult.Success(expected), orders(requester).cancelOrder(saved.id))
      }
      assertEquals(RepositoryResult.Success(expected), orders(owner).getOrderById(saved.id))
      for (client in listOf(owner, other)) {
        assertEquals(
            RepositoryResult.Error(OrderError.PermissionDenied),
            orders(client).cancelOrder(saved.id),
        )
      }
    }
  }

  @Test
  fun cancellationRejectsMissingOrMalformedStoredOrdersWithoutWriting() = runTest {
    withClients("requester" to true, "owner" to true) { (requester, owner) ->
      val saved = createOrder(requester, publish(owner))
      val repository = orders(requester)
      assertEquals(RepositoryResult.Error(OrderError.NotFound), repository.cancelOrder("missing"))
      val malformed = "malformed-${saved.id}"
      val fields =
          requester.firestore
              .collection("orders")
              .document(saved.id)
              .get(Source.SERVER)
              .await()
              .data!! + ("status" to "UNKNOWN_STATUS")
      createDocumentAsOwner("orders", malformed, fields)
      assertEquals(
          RepositoryResult.Error(OrderError.InvalidData),
          repository.cancelOrder(malformed),
      )
      assertEquals(
          fields,
          requester.firestore
              .collection("orders")
              .document(malformed)
              .get(Source.SERVER)
              .await()
              .data,
      )
    }
  }

  @Test
  fun directCancellationRequiresRequesterAndPreservesImmutableFields() = runTest {
    withClients("requester" to true, "owner" to true, "other" to true, "signedOut" to false) {
        (requester, owner, other, signedOut) ->
      val saved = createOrder(requester, publish(owner))
      val ref = requester.firestore.collection("orders").document(saved.id)
      val original = ref.get(Source.SERVER).await().data!!
      for (client in listOf(owner, other, signedOut)) {
        assertPermissionDenied {
          client.firestore
              .collection("orders")
              .document(saved.id)
              .update("status", "CANCELLED")
              .await()
        }
      }
      for (mutation in
          listOf(
              mapOf("commissionCents" to 999),
              mapOf("items" to emptyList<Any>()),
              mapOf("requesterId" to owner.auth.currentUser!!.uid),
              mapOf("tripId" to publish(owner)),
              mapOf("createdAt" to Timestamp(0, 0)),
              mapOf("extra" to true),
          )) {
        assertPermissionDenied {
          writeDecision(requester, saved.id, "CANCELLED", mutation = mutation)
        }
      }
      assertEquals(original, ref.get(Source.SERVER).await().data)
      writeDecision(requester, saved.id, "CANCELLED")
      assertEquals(original + ("status" to "CANCELLED"), ref.get(Source.SERVER).await().data)
      for (client in listOf(requester, owner)) for (status in OrderStatus.entries) {
        assertPermissionDenied {
          client.firestore
              .collection("orders")
              .document(saved.id)
              .update("status", status.name)
              .await()
        }
      }
    }
  }

  @Test
  fun requesterCannotCancelAcceptedOrRejectedOrdersThroughDirectSdk() = runTest {
    withClients("requester" to true, "owner" to true) { (requester, owner) ->
      for (decision in OrderDecision.entries) {
        val saved = createOrder(requester, publish(owner))
        val decided =
            (orders(owner).decideOrder(saved.id, decision, saved.revision)
                    as RepositoryResult.Success)
                .data
        assertPermissionDenied {
          requester.firestore
              .collection("orders")
              .document(saved.id)
              .update("status", "CANCELLED")
              .await()
        }
        assertEquals(
            RepositoryResult.Error(OrderError.AlreadyDecided(decided)),
            orders(requester).cancelOrder(saved.id),
        )
        assertEquals(RepositoryResult.Success(decided), orders(requester).getOrderById(saved.id))
      }
    }
  }

  @Test
  fun cancellationAndOwnerDecisionCannotOverwriteEachOther() = runTest {
    withClients("requester" to true, "owner" to true) { (requester, owner) ->
      repeat(6) {
        val saved = createOrder(requester, publish(owner))
        val gate = CompletableDeferred<Unit>()
        val cancel =
            async(Dispatchers.Default) {
              gate.await()
              orders(requester).cancelOrder(saved.id)
            }
        val accept =
            async(Dispatchers.Default) {
              gate.await()
              orders(owner).decideOrder(saved.id, ACCEPT, saved.revision)
            }
        gate.complete(Unit)
        val results = awaitAll(cancel, accept)
        val persisted = (orders(requester).getOrderById(saved.id) as RepositoryResult.Success).data
        assertTrue(persisted.status in listOf(OrderStatus.CANCELLED, OrderStatus.ACCEPTED))
        assertEquals(1, results.count { it is RepositoryResult.Success })
        results.forEach { result ->
          val snapshot =
              when (result) {
                is RepositoryResult.Success -> result.data
                is RepositoryResult.Error ->
                    (result.error as OrderError.AlreadyDecided).persistedOrder
              }
          assertEquals(persisted, snapshot)
        }
      }
    }
  }

  @Test
  fun directSdkDecisionsRequirePersistedOwnerAndOnlyStatusMayChange() = runTest {
    withClients("requester" to true, "owner" to true, "other" to true, "signedOut" to false) {
        (requester, owner, other, signedOut) ->
      val saved = createOrder(requester, publish(owner))
      for (client in listOf(requester, other, signedOut)) for (status in
          listOf("ACCEPTED", "REJECTED")) {
        assertPermissionDenied {
          writeDecision(client, saved.id, status, requester.auth.currentUser!!.uid)
        }
      }
      val ref = owner.firestore.collection("orders").document(saved.id)
      val original = ref.get(Source.SERVER).await().data!!
      val item = (original.getValue("items") as List<*>).single() as Map<*, *>
      val mutations =
          listOf(
              mapOf("items" to emptyList<Any>()),
              mapOf("items" to listOf(item + ("unitPriceCents" to 1))),
              mapOf("requesterId" to owner.auth.currentUser!!.uid),
              mapOf("tripId" to publish(owner)),
              mapOf("commissionCents" to 999),
              mapOf("createdAt" to Timestamp(0, 0)),
              mapOf("updatedAt" to FieldValue.serverTimestamp()),
              mapOf("extra" to true),
              mapOf("commissionCents" to FieldValue.delete()),
          )
      for (mutation in mutations) assertPermissionDenied("immutable fields $mutation") {
        writeDecision(owner, saved.id, "ACCEPTED", mutation = mutation)
      }
      val attackTrip = publish(other)
      assertPermissionDenied("tripId owner impersonation") {
        val attack = other.firestore.collection("orders").document(saved.id)
        writeDecision(
            other,
            attack.id,
            "ACCEPTED",
            requester.auth.currentUser!!.uid,
            mapOf("tripId" to attackTrip),
        )
      }
      for (status in listOf("PENDING", "UNKNOWN")) assertPermissionDenied {
        ref.update("status", status).await()
      }
      assertPermissionDenied { ref.delete().await() }
      assertEquals(original, ref.get(Source.SERVER).await().data)
      writeDecision(owner, saved.id, "REJECTED")
      assertEquals(original + ("status" to "REJECTED"), ref.get(Source.SERVER).await().data)
      assertEquals(
          RepositoryResult.Error(
              OrderError.AlreadyDecided(saved.copy(status = OrderStatus.REJECTED))
          ),
          orders(owner).markReadyForHandoff(saved.id),
      )
      for (client in listOf(requester, other, signedOut)) {
        val error =
            if (client == signedOut) OrderError.NotAuthenticated else OrderError.PermissionDenied
        for (decision in OrderDecision.entries) {
          assertEquals(
              RepositoryResult.Error(error),
              orders(client).decideOrder(saved.id, decision, saved.revision),
          )
        }
        assertEquals(RepositoryResult.Error(error), orders(client).markReadyForHandoff(saved.id))
      }
      val accepted = createOrder(requester, publish(owner))
      writeDecision(owner, accepted.id, "ACCEPTED")
      for (mutation in mutations) assertPermissionDenied {
        writeDecision(owner, accepted.id, "READY_FOR_HANDOFF", mutation = mutation)
      }
      for (client in listOf(requester, other, signedOut)) {
        assertPermissionDenied {
          client.firestore
              .collection("orders")
              .document(accepted.id)
              .update("status", "READY_FOR_HANDOFF")
              .await()
        }
      }
      assertEquals(
          RepositoryResult.Success(accepted.copy(status = OrderStatus.ACCEPTED)),
          orders(owner).getOrderById(accepted.id),
      )
    }
  }

  @Test
  fun legacySelfOrdersRemainReadableButDenyAllDecisions() = runTest {
    withClients("requester" to true, "owner" to true) { (requester, owner) ->
      val original = createOrder(requester, publish(owner))
      val saved =
          original.copy(
              id = UUID.randomUUID().toString(),
              requesterId = owner.auth.currentUser!!.uid,
          )
      val fields =
          owner.firestore
              .collection("orders")
              .document(original.id)
              .get(Source.SERVER)
              .await()
              .data!!
      // Seed historical data through the emulator admin API: clients can no longer create it.
      createDocumentAsOwner("orders", saved.id, fields + ("requesterId" to saved.requesterId))
      val repo = orders(owner)
      val denied = RepositoryResult.Error(OrderError.PermissionDenied)
      val ref = owner.firestore.collection("orders").document(saved.id)
      assertEquals(denied, repo.markReadyForHandoff(saved.id))
      for (decision in OrderDecision.entries) {
        assertEquals(denied, repo.decideOrder(saved.id, decision, saved.revision))
        assertPermissionDenied {
          ref.update("status", expectedDecisionStatus(decision).name).await()
        }
        assertEquals(RepositoryResult.Success(saved), repo.getOrderById(saved.id))
      }
      val uid = owner.auth.currentUser!!.uid
      val authError = RepositoryResult.Error(OrderError.NotAuthenticated)
      val direct = FirebaseOrderFirestoreDataSource(owner.firestore)
      assertEquals(
          authError,
          OrderRepositoryFirestore(direct, { "spoofed" })
              .decideOrder(saved.id, ACCEPT, saved.revision),
      )
      val revoked = FirebaseOrderFirestoreDataSource(owner.firestore) { null }
      assertEquals(
          authError,
          OrderRepositoryFirestore(revoked, { uid }).decideOrder(saved.id, ACCEPT, saved.revision),
      )
      val active = OrderRepositoryFirestore(direct, { uid })
      assertEquals(
          RepositoryResult.Error(OrderError.NotFound),
          active.decideOrder("missing-order", ACCEPT, 0),
      )
      owner.auth.signOut()
      assertEquals(authError, active.decideOrder(saved.id, ACCEPT, saved.revision))
    }
  }

  @Test
  fun separateRepositoriesResolveCompetingTransactionsWithoutOverwriting() = runTest {
    assertConcurrentDecisions(OrderDecision.entries.toList())
  }

  @Test
  fun separateRepositoriesResolveRepeatedOperationsAndStaleDecisionsWithoutOverwriting() = runTest {
    assertConcurrentDecisions(listOf(ACCEPT, ACCEPT))
    assertConcurrentDecisions(listOf(null, null))
    assertConcurrentDecisions(listOf(null, REJECT))
  }

  private suspend fun assertConcurrentDecisions(decisions: List<OrderDecision?>) =
      kotlinx.coroutines.coroutineScope {
        withClients("requester" to true, "owner" to true) { (requester, owner) ->
          var saved = createOrder(requester, publish(owner))
          if (null in decisions) {
            saved =
                (orders(owner).decideOrder(saved.id, ACCEPT, saved.revision)
                        as RepositoryResult.Success)
                    .data
            seedStripeHandoffPayment(requester, saved.id)
          }
          val gate = CompletableDeferred<Unit>()
          val calls = decisions.map { decision ->
            val repo = orders(owner)
            async(Dispatchers.Default) {
              gate.await()
              if (decision == null) repo.markReadyForHandoff(saved.id)
              else repo.decideOrder(saved.id, decision, saved.revision)
            }
          }
          gate.complete(Unit)
          val results = calls.awaitAll()
          val persisted = (orders(owner).getOrderById(saved.id) as RepositoryResult.Success).data
          assertTrue(
              decisions.any {
                (it?.let(::expectedDecisionStatus) ?: OrderStatus.READY_FOR_HANDOFF) ==
                    persisted.status
              }
          )
          assertEquals(saved.copy(status = persisted.status), persisted)
          decisions.zip(results).forEach { (decision, result) ->
            if (null in decisions && decision != null) {
              // A stale decision can observe ACCEPTED before readiness commits, or READY after it.
              assertTrue(
                  result == RepositoryResult.Error(OrderError.AlreadyDecided(saved)) ||
                      result == RepositoryResult.Error(OrderError.AlreadyDecided(persisted))
              )
              return@forEach
            }
            val target = decision?.let(::expectedDecisionStatus) ?: OrderStatus.READY_FOR_HANDOFF
            assertEquals(
                if (persisted.status == target) RepositoryResult.Success(persisted)
                else RepositoryResult.Error(OrderError.AlreadyDecided(persisted)),
                result,
            )
          }
          assertEquals(
              RepositoryResult.Success(persisted),
              orders(requester).getOrderById(saved.id),
          )
        }
      }

  @Test
  fun receiptRequiresRequesterAndReadyStatusAndPreservesEveryOtherField() = runTest {
    withClients("requester" to true, "owner" to true, "other" to true, "signedOut" to false) {
        (requester, owner, other, signedOut) ->
      for (status in listOf(OrderStatus.PENDING, OrderStatus.ACCEPTED, OrderStatus.REJECTED)) {
        val saved = createOrder(requester, publish(owner))
        if (status != OrderStatus.PENDING) {
          orders(owner)
              .decideOrder(
                  saved.id,
                  if (status == OrderStatus.ACCEPTED) ACCEPT else REJECT,
                  saved.revision,
              )
        }
        assertEquals(
            RepositoryResult.Error(OrderError.AlreadyDecided(saved.copy(status = status))),
            orders(requester).confirmReceipt(saved.id),
        )
        assertPermissionDenied {
          requester.firestore
              .runBatch { it.recordDelivery(requester, saved.id, owner.auth.currentUser!!.uid) }
              .await()
        }
      }
      val saved = createOrder(requester, publish(owner))
      orders(owner).decideOrder(saved.id, ACCEPT, saved.revision)
      seedStripeHandoffPayment(requester, saved.id)
      orders(owner).markReadyForHandoff(saved.id)
      val ref = requester.firestore.collection("orders").document(saved.id)
      val original = ref.get(Source.SERVER).await().data!!
      for (client in listOf(owner, other, signedOut)) {
        assertEquals(
            RepositoryResult.Error(
                if (client == signedOut) OrderError.NotAuthenticated
                else OrderError.PermissionDenied
            ),
            orders(client).confirmReceipt(saved.id),
        )
        assertPermissionDenied {
          client.firestore
              .runBatch { it.recordDelivery(client, saved.id, owner.auth.currentUser!!.uid) }
              .await()
        }
      }
      for (mutation in
          listOf(
              mapOf("requesterId" to other.auth.currentUser!!.uid),
              mapOf("tripId" to "other"),
              mapOf("items" to emptyList<Any>()),
              mapOf("commissionCents" to 999),
              mapOf("createdAt" to Timestamp(0, 0)),
              mapOf("extra" to true),
              mapOf("commissionCents" to FieldValue.delete()),
          )) assertPermissionDenied {
        requester.firestore
            .runBatch {
              it.recordDelivery(requester, saved.id, owner.auth.currentUser!!.uid)
              it.update(ref, mutation)
            }
            .await()
      }
      val expected = RepositoryResult.Success(saved.copy(status = OrderStatus.DELIVERED))
      val gate = CompletableDeferred<Unit>()
      val calls =
          List(2) {
            async(Dispatchers.Default) {
              gate.await()
              orders(requester).confirmReceipt(saved.id)
            }
          }
      gate.complete(Unit)
      assertEquals(listOf(expected, expected), calls.awaitAll())
      assertEquals(expected, orders(requester).confirmReceipt(saved.id))
      assertEquals(original + ("status" to "DELIVERED"), ref.get(Source.SERVER).await().data)
      assertEquals(expected, orders(requester).getOrderById(saved.id))
      for (status in OrderStatus.entries) assertPermissionDenied {
        ref.update("status", status.name).await()
      }
      for (client in listOf(owner, other)) assertEquals(
          RepositoryResult.Error(OrderError.PermissionDenied),
          orders(client).confirmReceipt(saved.id),
      )
      val direct = createOrder(requester, publish(owner))
      orders(owner).decideOrder(direct.id, ACCEPT, 0)
      seedStripeHandoffPayment(requester, direct.id)
      orders(owner).markReadyForHandoff(direct.id)
      requester.firestore
          .runBatch {
            it.recordDelivery(
                requester,
                direct.id,
                owner.auth.currentUser!!.uid,
                tripId = direct.tripId,
            )
          }
          .await()
      assertEquals(
          RepositoryResult.Success(direct.copy(status = OrderStatus.DELIVERED)),
          orders(requester).confirmReceipt(direct.id),
      )
      val uid = requester.auth.currentUser!!.uid
      assertEquals(
          RepositoryResult.Error(OrderError.NotAuthenticated),
          OrderRepositoryFirestore(
                  FirebaseOrderFirestoreDataSource(requester.firestore) { null },
                  { uid },
              )
              .confirmReceipt(saved.id),
      )
    }
  }

  private suspend fun writeOrder(
      client: EmulatorClient,
      data: Map<String, Any?>,
      recipient: String,
  ): DocumentReference {
    val ref = client.firestore.collection("orders").document()
    client.firestore
        .runBatch {
          it.set(ref, data)
          it.set(
              client.firestore.collection("orderEvents").document("${ref.id}_ORDER_PLACED"),
              event(ref.id, recipient, "ORDER_PLACED"),
          )
          (data["tripId"] as? String)?.let { trip ->
            it.moveOpenOrderCount(client, trip, ref.id, 1)
          }
        }
        .await()
    return ref
  }

  private suspend fun writeDecision(
      client: EmulatorClient,
      id: String,
      status: String,
      recipient: String? = null,
      mutation: Map<String, Any> = emptyMap(),
  ) {
    val ref = client.firestore.collection("orders").document(id)
    // Outsiders cannot read the order: their write then also lacks the counter move.
    val stored = runCatching { ref.get(Source.SERVER).await() }.getOrNull()
    val requester = recipient ?: stored!!.getString("requesterId")!!
    val tripId = stored?.getString("tripId")
    val owner =
        if (status == "CANCELLED" && tripId != null)
            client.firestore
                .collection("trips")
                .document(tripId)
                .get(Source.SERVER)
                .await()
                .getString("ownerId")
        else null
    client.firestore
        .runBatch {
          it.update(ref, mutation + ("status" to status))
          it.set(
              client.firestore.collection("orderEvents").document("${id}_ORDER_$status"),
              event(id, requester, "ORDER_$status"),
          )
          if (owner != null)
              it.set(
                  client.firestore
                      .collection("orderEvents")
                      .document("${id}_ORDER_CANCELLED_$owner"),
                  event(id, owner, "ORDER_CANCELLED"),
              )
          if (status in listOf("REJECTED", "CANCELLED") && tripId != null)
              it.moveOpenOrderCount(client, tripId, id, -1)
        }
        .await()
  }

  @Test
  fun ownerCancelsAnAcceptedOrderAndPublishesItsTrustedCancellationTime() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = acceptedOrder(owner, requester)
      val cancelled = order.copy(status = OrderStatus.CANCELLED)
      repeat(2) {
        assertEquals(
            RepositoryResult.Success(cancelled),
            orders(owner).cancelAcceptedOrder(order.id),
        )
      }
      val acceptedAt = eventTime(requester, order.id, NotificationEventType.ORDER_ACCEPTED)
      val cancelledAt = eventTime(requester, order.id, NotificationEventType.ORDER_CANCELLED)
      assertTrue(isPenaltyFreeCancellation(acceptedAt, cancelledAt))
      assertEquals(RepositoryResult.Success(cancelled), orders(requester).getOrderById(order.id))
    }
  }

  @Test
  fun commandoCancellationIsDeniedWithoutItsEventAndFromOtherStatuses() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = acceptedOrder(owner, requester)
      val ref = owner.firestore.collection("orders").document(order.id)
      assertPermissionDenied("cancellation without event") {
        ref.update("status", "CANCELLED").await()
      }
      assertPermissionDenied("event for another recipient") {
        writeDecision(owner, order.id, "CANCELLED", owner.auth.currentUser!!.uid)
      }
      seedStripeHandoffPayment(requester, order.id)
      orders(owner).markReadyForHandoff(order.id)
      assertPermissionDenied("cancellation when ready") {
        writeDecision(owner, order.id, "CANCELLED")
      }
      assertEquals(
          RepositoryResult.Error(
              OrderError.AlreadyDecided(order.copy(status = OrderStatus.READY_FOR_HANDOFF))
          ),
          orders(owner).cancelAcceptedOrder(order.id),
      )
      val pending = createOrder(requester, publish(owner))
      assertPermissionDenied("cancellation when pending") {
        writeDecision(owner, pending.id, "CANCELLED")
      }
    }
  }

  @Test
  fun requesterOutsiderAndSignedOutUsersCannotCancelAnAcceptedOrder() = runTest {
    withClients("owner" to true, "requester" to true, "outsider" to true, "signedOut" to false) {
        (owner, requester, outsider, signedOut) ->
      val order = acceptedOrder(owner, requester)
      for (client in listOf(requester, outsider, signedOut)) {
        val error =
            if (client == signedOut) OrderError.NotAuthenticated else OrderError.PermissionDenied
        assertEquals(RepositoryResult.Error(error), orders(client).cancelAcceptedOrder(order.id))
        assertPermissionDenied("cancellation by ${client.app.name}") {
          writeDecision(client, order.id, "CANCELLED", requester.auth.currentUser!!.uid)
        }
      }
      assertEquals(RepositoryResult.Success(order), orders(owner).getOrderById(order.id))
    }
  }

  @Test
  fun cancellationAndReadinessRacePublishesOnlyTheWinnersEventSet() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = acceptedOrder(owner, requester)
      val gate = CompletableDeferred<Unit>()
      val (cancel, ready) =
          kotlinx.coroutines.coroutineScope {
            val calls =
                listOf<suspend () -> OrderResult<Order>>(
                        { orders(owner).cancelAcceptedOrder(order.id) },
                        { orders(owner).markReadyForHandoff(order.id) },
                    )
                    .map { call ->
                      async(Dispatchers.Default) {
                        gate.await()
                        call()
                      }
                    }
            gate.complete(Unit)
            calls.awaitAll()
          }
      val persisted = (orders(owner).getOrderById(order.id) as RepositoryResult.Success).data
      // The order is unpaid (#420), so cancellation always wins; readiness may run before it.
      assertEquals(order.copy(status = OrderStatus.CANCELLED), persisted)
      assertEquals(RepositoryResult.Success(persisted), cancel)
      assertTrue(
          ready == RepositoryResult.Error(OrderError.AlreadyDecided(persisted)) ||
              ready == RepositoryResult.Error(OrderError.PaymentNotConfirmed)
      )
      eventTime(requester, order.id, NotificationEventType.ORDER_CANCELLED)
      for (client in listOf(owner, requester)) {
        val types =
            client.firestore
                .collection("orderEvents")
                .whereEqualTo("recipientId", client.auth.currentUser!!.uid)
                .get(Source.SERVER)
                .await()
                .documents
                .map { it.getString("type") }
                .toSet()
        assertEquals(
            if (client == owner) setOf("ORDER_PLACED", "ORDER_CANCELLED")
            else setOf("ORDER_ACCEPTED", "ORDER_CANCELLED"),
            types,
        )
      }
    }
  }

  @Test fun requesterCancellationRequiresOwnerEvent() = missingCancellationEvent(false)

  @Test fun requesterCancellationRequiresRequesterEvent() = missingCancellationEvent(true)

  @Test fun ownerCancellationRequiresOwnerEvent() = missingCancellationEvent(false, true)

  @Test fun ownerCancellationRequiresRequesterEvent() = missingCancellationEvent(true, true)

  private fun missingCancellationEvent(omitRequester: Boolean, accepted: Boolean = false) =
      runTest {
        withClients("owner" to true, "requester" to true) { (owner, requester) ->
          val order =
              if (accepted) acceptedOrder(owner, requester)
              else createOrder(requester, publish(owner))
          val actor = if (accepted) owner else requester
          val uid = if (omitRequester) owner.auth.currentUser!!.uid else order.requesterId
          val type = NotificationEventType.ORDER_CANCELLED
          val id = type.eventId(order.id, uid.takeIf { omitRequester })
          val ref = actor.firestore.collection("orders").document(order.id)
          val trip = actor.firestore.collection("trips").document(order.tripId)
          val before = trip.get(Source.SERVER).await().data
          assertPermissionDenied {
            actor.firestore
                .runBatch {
                  it.update(ref, "status", "CANCELLED")
                  it.moveOpenOrderCount(actor, order.tripId, order.id, -1)
                  it.set(
                      actor.firestore.collection("orderEvents").document(id),
                      event(order.id, uid, type.name),
                  )
                }
                .await()
          }
          assertEquals(RepositoryResult.Success(order), orders(requester).getOrderById(order.id))
          assertEquals(before, trip.get(Source.SERVER).await().data)
          val client = if (omitRequester) owner else requester
          assertPermissionDenied {
            client.firestore.collection("orderEvents").document(id).get(Source.SERVER).await()
          }
        }
      }

  @Test
  fun handoffWithoutItsEventLeavesAcceptedOrderUnchanged() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = acceptedOrder(owner, requester)
      assertPermissionDenied {
        owner.firestore
            .collection("orders")
            .document(order.id)
            .update("status", "READY_FOR_HANDOFF")
            .await()
      }
      assertEquals(RepositoryResult.Success(order), orders(requester).getOrderById(order.id))
    }
  }

  private suspend fun acceptedOrder(owner: EmulatorClient, requester: EmulatorClient): Order {
    val order = createOrder(requester, publish(owner))
    val decided = orders(owner).decideOrder(order.id, ACCEPT, order.revision)
    return (decided as RepositoryResult.Success).data
  }

  // AI assistance: OpenAI Codex authored #387 security and transaction regressions for human
  // review.
  @Test
  fun concurrentDeliveriesAndTerminalRetriesCountEachOrderOnce() =
      withReliability { owner, requester, order ->
        val another = createOrder(requester, order.tripId)
        orders(owner).decideOrder(another.id, ACCEPT, 0)
        for (id in listOf(order.id, another.id)) {
          seedStripeHandoffPayment(requester, id)
          orders(owner).markReadyForHandoff(id)
        }
        val gate = CompletableDeferred<Unit>()
        val calls =
            listOf(order.id, another.id, order.id).map { id ->
              async(Dispatchers.IO) {
                gate.await()
                orders(requester).confirmReceipt(id)
              }
            }
        gate.complete(Unit)
        calls.awaitAll().forEach { assertTrue(it is RepositoryResult.Success) }
        assertTrue(orders(requester).confirmReceipt(another.id) is RepositoryResult.Success)
        assertEquals(counts(2, 0), reliability(owner).get(Source.SERVER).await().data)
      }

  @Test
  fun earlyCancellationDoesNotCreateCounters() =
      withReliability(late = false) { owner, _, order ->
        assertTrue(orders(owner).cancelAcceptedOrder(order.id) is RepositoryResult.Success)
        assertFalse(reliability(owner).get(Source.SERVER).await().exists())
      }

  @Test
  fun overdueUnpaidOrderCannotBeCancelledOrExpiredThroughTheSdk() =
      withReliability { owner, requester, order ->
        updateDocumentAsOwner(
            "orders/${order.id}",
            mapOf("createdAt" to Timestamp(0, 0), "paymentDueAt" to Timestamp(1800, 0)),
        )
        assertPermissionDenied { writeDecision(owner, order.id, "CANCELLED") }
        assertPermissionDenied {
          writeDecision(owner, order.id, "CANCELLED", mutation = mapOf("expiredUnpaid" to true))
        }
        val type = "ORDER_EXPIRED"
        assertPermissionDenied {
          owner.firestore
              .collection("orderEvents")
              .document("${order.id}_$type")
              .set(event(order.id, requester.auth.currentUser!!.uid, type))
              .await()
        }
        val saved = (orders(requester).getOrderById(order.id) as RepositoryResult.Success).data
        assertEquals(OrderStatus.ACCEPTED, saved.status)
        assertFalse(saved.expiredUnpaid)
        assertFalse(reliability(owner).get(Source.SERVER).await().exists())
      }

  @Test fun delayedRefundKeepsAnEarlyCancellationFree() = paidCancellationAt(1, false)

  @Test fun legacyRefundWithoutTrustedRequestTimeKeepsLatePenalty() = paidCancellationAt(null, true)

  @Test
  fun legacyPrivateRefundWithoutTrustedRequestTimeKeepsLatePenalty() =
      paidCancellationAt(null, true, storedLegacy = true)

  @Test
  fun earlyLegacyRefundWithoutTrustedRequestTimeRemainsFree() = paidCancellationAt(null, false)

  @Test fun latePaidCancellationIsCountedOnce() = paidCancellationAt(600, true)

  @Test fun malformedCancellationTimestampIsDenied() = invalidCancellationTimestamp("invalid")

  @Test fun nullCancellationTimestampIsDenied() = invalidCancellationTimestamp(null)

  @Test
  fun futureCancellationTimestampIsDenied() =
      invalidCancellationTimestamp(Timestamp(Instant.now().plusSeconds(86_400)))

  private fun invalidCancellationTimestamp(value: Any?) =
      withReliability { owner, requester, order ->
        seedStripeHandoffPayment(requester, order.id)
        seedCancellationRefund(owner, order)
        createDocumentAsOwner("stripeRefunds", order.id, mapOf("cancellationRequestedAt" to value))
        val trip = owner.firestore.collection("trips").document(order.tripId)
        val before = trip.get(Source.SERVER).await().data
        assertEquals(
            RepositoryResult.Error(OrderError.PermissionDenied),
            orders(owner).cancelAcceptedOrder(order.id),
        )
        assertPermissionDenied { writeDecision(owner, order.id, "CANCELLED") }
        assertEquals(RepositoryResult.Success(order), orders(owner).getOrderById(order.id))
        assertEquals(before, trip.get(Source.SERVER).await().data)
        assertFalse(reliability(owner).get(Source.SERVER).await().exists())
      }

  private fun paidCancellationAt(seconds: Long?, late: Boolean, storedLegacy: Boolean = false) =
      withReliability(late = seconds != null || late) { owner, requester, order ->
        seedStripeHandoffPayment(requester, order.id)
        seedCancellationRefund(owner, order)
        if (seconds != null || storedLegacy)
            createDocumentAsOwner(
                "stripeRefunds",
                order.id,
                if (seconds == null) emptyMap()
                else mapOf("cancellationRequestedAt" to Timestamp(seconds, 0)),
            )
        repeat(2) {
          assertTrue(orders(owner).cancelAcceptedOrder(order.id) is RepositoryResult.Success)
        }
        assertEquals(
            if (late) counts(0, 1) else null,
            reliability(owner).get(Source.SERVER).await().data,
        )
      }

  private fun seedCancellationRefund(owner: EmulatorClient, order: Order) =
      createDocumentAsOwner(
          "refunds",
          order.id,
          mapOf(
              "operationId" to "refund-${order.id}",
              "orderId" to order.id,
              "paymentId" to order.id,
              "requesterId" to order.requesterId,
              "requestedBy" to owner.auth.currentUser!!.uid,
              "amountCents" to order.totalCents,
              "status" to "CONFIRMED",
              "updatedAt" to Timestamp.now(),
          ),
      )

  @Test
  fun cancellationNineMinutesAfterAcceptancePreservesCounters() =
      withReliability(late = false) { owner, requester, order ->
        val acceptedAt =
            eventTime(requester, order.id, NotificationEventType.ORDER_ACCEPTED)
                .minus(COMMANDO_CANCELLATION_GRACE.minusMinutes(1))
        updateDocumentAsOwner(
            "orderEvents/${order.id}_ORDER_ACCEPTED",
            mapOf("occurredAt" to Timestamp(acceptedAt)),
        )
        val before = counts(2, 1)
        createDocumentAsOwner("reliabilitySummaries", owner.auth.currentUser!!.uid, before)

        writeDecision(owner, order.id, "CANCELLED")

        assertEquals(
            RepositoryResult.Success(order.copy(status = OrderStatus.CANCELLED)),
            orders(requester).getOrderById(order.id),
        )
        assertTrue(
            isPenaltyFreeCancellation(
                acceptedAt,
                eventTime(requester, order.id, NotificationEventType.ORDER_CANCELLED),
            )
        )
        assertEquals(before, reliability(owner).get(Source.SERVER).await().data)
      }

  @Test
  fun cancellationElevenMinutesAfterAcceptanceRequiresOneLateIncrement() =
      withReliability(late = false) { owner, requester, order ->
        val acceptedAt =
            eventTime(requester, order.id, NotificationEventType.ORDER_ACCEPTED)
                .minus(COMMANDO_CANCELLATION_GRACE.plusMinutes(1))
        updateDocumentAsOwner(
            "orderEvents/${order.id}_ORDER_ACCEPTED",
            mapOf("occurredAt" to Timestamp(acceptedAt)),
        )

        assertPermissionDenied { writeDecision(owner, order.id, "CANCELLED") }
        assertEquals(RepositoryResult.Success(order), orders(requester).getOrderById(order.id))
        assertFalse(reliability(owner).get(Source.SERVER).await().exists())

        val cancelled = RepositoryResult.Success(order.copy(status = OrderStatus.CANCELLED))
        assertEquals(cancelled, orders(owner).cancelAcceptedOrder(order.id))
        assertEquals(cancelled, orders(requester).getOrderById(order.id))
        assertFalse(
            isPenaltyFreeCancellation(
                acceptedAt,
                eventTime(requester, order.id, NotificationEventType.ORDER_CANCELLED),
            )
        )
        assertEquals(counts(0, 1), reliability(owner).get(Source.SERVER).await().data)
        assertEquals(cancelled, orders(owner).cancelAcceptedOrder(order.id))
        assertEquals(counts(0, 1), reliability(owner).get(Source.SERVER).await().data)
      }

  @Test
  fun concurrentLateCancellationsAndRetriesIncrementOnce() = withReliability { owner, _, order ->
    val gate = CompletableDeferred<Unit>()
    val calls =
        List(3) {
          async(Dispatchers.IO) {
            gate.await()
            orders(owner).cancelAcceptedOrder(order.id)
          }
        }
    gate.complete(Unit)
    calls.awaitAll().forEach { assertTrue(it is RepositoryResult.Success) }
    assertTrue(orders(owner).cancelAcceptedOrder(order.id) is RepositoryResult.Success)
    assertEquals(counts(0, 1), reliability(owner).get(Source.SERVER).await().data)
  }

  @Test
  fun legacyMissingAcceptanceRemainsPenaltyFree() = withReliability { owner, _, order ->
    deleteDocumentAsOwner("orderEvents/${order.id}_ORDER_ACCEPTED")
    assertTrue(orders(owner).cancelAcceptedOrder(order.id) is RepositoryResult.Success)
    assertFalse(reliability(owner).get(Source.SERVER).await().exists())
  }

  @Test
  fun newAcceptanceEvidenceCannotBeOmittedDeletedOrRewritten() =
      withReliability { owner, requester, order ->
        val pending = createOrder(requester, order.tripId)
        assertPermissionDenied {
          owner.firestore
              .collection("orders")
              .document(pending.id)
              .update("status", "ACCEPTED")
              .await()
        }
        assertPermissionDenied("backdated new acceptance") {
          owner.firestore
              .runBatch {
                it.update(
                    owner.firestore.collection("orders").document(pending.id),
                    "status",
                    "ACCEPTED",
                )
                it.set(
                    owner.firestore
                        .collection("orderEvents")
                        .document("${pending.id}_ORDER_ACCEPTED"),
                    event(pending.id, pending.requesterId, "ORDER_ACCEPTED") +
                        ("occurredAt" to Timestamp(0, 0)),
                )
              }
              .await()
        }
        val evidence =
            owner.firestore.collection("orderEvents").document("${order.id}_ORDER_ACCEPTED")
        assertPermissionDenied { evidence.delete().await() }
        assertPermissionDenied {
          evidence.update("occurredAt", FieldValue.serverTimestamp()).await()
        }
      }

  @Test
  fun malformedOrFutureAcceptanceFailsClosed() = withReliability { owner, _, order ->
    for (value in listOf(null, "invalid", Timestamp(4102444800L, 0))) {
      updateDocumentAsOwner("orderEvents/${order.id}_ORDER_ACCEPTED", mapOf("occurredAt" to value))
      assertEquals(
          RepositoryResult.Error(OrderError.PermissionDenied),
          orders(owner).cancelAcceptedOrder(order.id),
      )
      assertFalse(reliability(owner).get(Source.SERVER).await().exists())
    }
  }

  @Test
  fun missingOrForgedDeliveryCountersCannotCommit() = withReliability { owner, requester, order ->
    seedStripeHandoffPayment(requester, order.id)
    orders(owner).markReadyForHandoff(order.id)
    val summary = reliability(owner)
    val witness = requester.firestore.collection("reliabilitySummaryWrites").document(summary.id)
    val invalid =
        listOf(
            null,
            counts(0, 0),
            counts(2, 0),
            counts(1, 1),
            counts(1, 0) + ("private" to order.id),
        ) +
            listOf("completedCount", "lateCancellationCount").flatMap { field ->
              listOf(counts(1, 0) - field) +
                  listOf(null, -1L, 0.5, "1").map { counts(1, 0) + (field to it) }
            }
    for (payload in invalid) {
      assertPermissionDenied("delivery counters $payload") {
        requester.firestore
            .runBatch {
              it.update(
                  requester.firestore.collection("orders").document(order.id),
                  "status",
                  "DELIVERED",
              )
              it.set(witness, mapOf("lastOrderId" to order.id))
              if (payload != null)
                  it.set(
                      requester.firestore.collection("reliabilitySummaries").document(summary.id),
                      payload,
                  )
            }
            .await()
      }
    }
    assertEquals(
        "READY_FOR_HANDOFF",
        requester.firestore
            .collection("orders")
            .document(order.id)
            .get(Source.SERVER)
            .await()
            .getString("status"),
    )
    assertFalse(summary.get(Source.SERVER).await().exists())
  }

  @Test
  fun deliveryRequiresItsMatchingWitness() = withReliability { owner, requester, order ->
    seedStripeHandoffPayment(requester, order.id)
    orders(owner).markReadyForHandoff(order.id)
    for (id in listOf<String?>(null, "another-order")) assertPermissionDenied {
      requester.firestore
          .runBatch {
            it.recordDelivery(requester, order.id, owner.auth.currentUser!!.uid, id, order.tripId)
          }
          .await()
    }
  }

  @Test
  fun earlyCancellationCannotForgeALateIncrement() =
      withReliability(late = false) { owner, _, order ->
        assertPermissionDenied {
          owner.firestore
              .runBatch {
                it.update(
                    owner.firestore.collection("orders").document(order.id),
                    "status",
                    "CANCELLED",
                )
                it.set(
                    owner.firestore
                        .collection("orderEvents")
                        .document("${order.id}_ORDER_CANCELLED"),
                    event(order.id, order.requesterId, "ORDER_CANCELLED"),
                )
                val uid = owner.auth.currentUser!!.uid
                it.set(
                    owner.firestore
                        .collection("orderEvents")
                        .document("${order.id}_ORDER_CANCELLED_$uid"),
                    event(order.id, uid, "ORDER_CANCELLED"),
                )
                it.moveOpenOrderCount(owner, order.tripId, order.id, -1)
                it.set(reliability(owner), counts(0, 1))
                it.set(
                    owner.firestore
                        .collection("reliabilitySummaryWrites")
                        .document(owner.auth.currentUser!!.uid),
                    mapOf("lastOrderId" to order.id),
                )
              }
              .await()
        }
      }

  @Test
  fun lateCancellationCannotOmitCounters() = withReliability { owner, _, order ->
    assertPermissionDenied { writeDecision(owner, order.id, "CANCELLED") }
    assertEquals(RepositoryResult.Success(order), orders(owner).getOrderById(order.id))
    assertFalse(reliability(owner).get(Source.SERVER).await().exists())
  }

  @Test
  fun lateCounterOverflowRejectsTheEntireCancellation() = withReliability { owner, _, order ->
    val before = counts(4, Int.MAX_VALUE.toLong())
    createDocumentAsOwner("reliabilitySummaries", owner.auth.currentUser!!.uid, before)
    assertEquals(
        RepositoryResult.Error(OrderError.PermissionDenied),
        orders(owner).cancelAcceptedOrder(order.id),
    )
    assertEquals(before, reliability(owner).get(Source.SERVER).await().data)
    assertEquals(RepositoryResult.Success(order), orders(owner).getOrderById(order.id))
    val types =
        owner.firestore
            .collection("orderEvents")
            .whereEqualTo("recipientId", owner.auth.currentUser!!.uid)
            .get(Source.SERVER)
            .await()
            .documents
            .map { it.getString("type") }
    assertEquals(listOf("ORDER_PLACED"), types)
  }

  @Test
  fun detachedCounterAndWitnessCannotCommit() = withReliability { owner, _, order ->
    assertPermissionDenied {
      owner.firestore
          .runBatch {
            it.set(reliability(owner), counts(0, 1))
            it.set(
                owner.firestore
                    .collection("reliabilitySummaryWrites")
                    .document(owner.auth.currentUser!!.uid),
                mapOf("lastOrderId" to order.id),
            )
          }
          .await()
    }
    assertFalse(reliability(owner).get(Source.SERVER).await().exists())
  }

  @Test
  fun sessionChangeBeforeTerminalWritesLeavesOrderAndCountersUntouched() =
      withReliability { owner, requester, order ->
        for (identity in listOf(null, "another-account")) for (check in listOf(3, 8)) {
          var checks = 0
          val uid = owner.auth.currentUser!!.uid
          // Check 3 follows the first order/trip reads; check 8 precedes the fallback late writes.
          val source =
              FirebaseOrderFirestoreDataSource(owner.firestore) {
                if (++checks < check) uid else identity
              }
          try {
            source.cancelAccepted(order.id, uid)
            fail("Changed session must abort the transaction")
          } catch (error: FirebaseFirestoreException) {
            assertEquals(FirebaseFirestoreException.Code.UNAUTHENTICATED, error.code)
          }
          assertTrue(checks >= check)
          assertEquals(RepositoryResult.Success(order), orders(requester).getOrderById(order.id))
          assertFalse(reliability(owner).get(Source.SERVER).await().exists())
        }
      }

  @Test
  fun wrongOwnerAndUnauthorizedDeliveryCountersAreDenied() =
      withReliability { owner, requester, order ->
        seedStripeHandoffPayment(requester, order.id)
        orders(owner).markReadyForHandoff(order.id)
        withClients("outsider" to true, "signedOut" to false) { clients ->
          for (client in listOf(owner) + clients) assertPermissionDenied {
            client.firestore
                .runBatch { it.recordDelivery(client, order.id, owner.auth.currentUser!!.uid) }
                .await()
          }
          assertPermissionDenied("wrong summary owner") {
            requester.firestore
                .runBatch {
                  val other = clients[0].auth.currentUser!!.uid
                  it.recordDelivery(requester, order.id, other, tripId = order.tripId)
                }
                .await()
          }
        }
      }

  @Test
  fun twoDeliveriesCannotShareOneIncrement() = withReliability { owner, requester, order ->
    val another = createOrder(requester, order.tripId)
    orders(owner).decideOrder(another.id, ACCEPT, 0)
    for (id in listOf(order.id, another.id)) {
      seedStripeHandoffPayment(requester, id)
      orders(owner).markReadyForHandoff(id)
    }
    assertPermissionDenied {
      requester.firestore
          .runBatch {
            it.recordDelivery(requester, order.id, owner.auth.currentUser!!.uid)
            it.update(
                requester.firestore.collection("orders").document(another.id),
                "status",
                "DELIVERED",
            )
          }
          .await()
    }
    assertFalse(reliability(owner).get(Source.SERVER).await().exists())
  }

  @Test
  fun invalidAndOverflowingCountersRejectTheEntireDelivery() =
      withReliability { owner, requester, order ->
        seedStripeHandoffPayment(requester, order.id)
        orders(owner).markReadyForHandoff(order.id)
        for (field in listOf("completedCount", "lateCancellationCount")) {
          for (value in
              listOf(-1L, 0.5, "0", null, 2147483648L) +
                  if (field == "completedCount") listOf(Int.MAX_VALUE.toLong()) else emptyList()) {
            val data = counts(0, 0) + (field to value)
            createDocumentAsOwner("reliabilitySummaries", owner.auth.currentUser!!.uid, data)
            assertEquals(
                RepositoryResult.Error(OrderError.PermissionDenied),
                orders(requester).confirmReceipt(order.id),
            )
            assertEquals(data, reliability(owner).get(Source.SERVER).await().data)
            deleteDocumentAsOwner("reliabilitySummaries/${owner.auth.currentUser!!.uid}")
          }
        }
      }

  @Test
  fun summaryReadsExposeOnlyCountersAndProtectPrivateWitnesses() =
      withReliability { owner, requester, order ->
        assertTrue(orders(owner).cancelAcceptedOrder(order.id) is RepositoryResult.Success)
        withClients("outsider" to true, "signedOut" to false) { (outsider, signedOut) ->
          for (client in listOf(owner, requester, outsider, signedOut)) {
            val summary =
                client.firestore
                    .collection("reliabilitySummaries")
                    .document(owner.auth.currentUser!!.uid)
            if (client == signedOut) assertPermissionDenied { summary.get(Source.SERVER).await() }
            else assertEquals(counts(0, 1), summary.get(Source.SERVER).await().data)
            assertPermissionDenied { summary.parent.get(Source.SERVER).await() }
            assertPermissionDenied { summary.delete().await() }
            assertPermissionDenied { summary.set(counts(1, 1)).await() }
            val witness =
                client.firestore.collection("reliabilitySummaryWrites").document(summary.id)
            assertPermissionDenied { witness.get(Source.SERVER).await() }
            assertPermissionDenied { witness.parent.get(Source.SERVER).await() }
            assertPermissionDenied { witness.delete().await() }
            assertPermissionDenied { witness.set(mapOf("lastOrderId" to order.id)).await() }
          }
          assertPermissionDenied {
            outsider.firestore.collection("orders").document(order.id).get(Source.SERVER).await()
          }
          assertPermissionDenied {
            outsider.firestore
                .collection("orderEvents")
                .document("${order.id}_ORDER_ACCEPTED")
                .get(Source.SERVER)
                .await()
          }
        }
      }

  private fun counts(completed: Long, late: Long): Map<String, Any?> =
      mapOf("completedCount" to completed, "lateCancellationCount" to late)

  private fun reliability(owner: EmulatorClient) =
      owner.firestore.collection("reliabilitySummaries").document(owner.auth.currentUser!!.uid)

  private fun withReliability(
      late: Boolean = true,
      test: suspend CoroutineScope.(EmulatorClient, EmulatorClient, Order) -> Unit,
  ) = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = acceptedOrder(owner, requester)
      if (late)
          updateDocumentAsOwner(
              "orderEvents/${order.id}_ORDER_ACCEPTED",
              mapOf("occurredAt" to Timestamp(0, 0)),
          )
      test(owner, requester, order)
    }
  }

  /** Server time of the [type] event of [orderId], read by its [recipient]. */
  private suspend fun eventTime(
      recipient: EmulatorClient,
      orderId: String,
      type: NotificationEventType,
  ): Instant =
      recipient.firestore
          .collection("orderEvents")
          .document(type.eventId(orderId))
          .get(Source.SERVER)
          .await()
          .getTimestamp("occurredAt")!!
          .toInstant()

  private fun event(id: String, recipient: String, type: String) =
      mapOf(
          "orderId" to id,
          "recipientId" to recipient,
          "type" to type,
          "occurredAt" to FieldValue.serverTimestamp(),
      )

  private fun expectedDecisionStatus(decision: OrderDecision): OrderStatus =
      when (decision) {
        ACCEPT -> OrderStatus.ACCEPTED
        REJECT -> OrderStatus.REJECTED
      }

  private fun orders(client: EmulatorClient) =
      OrderRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)

  private suspend fun createOrder(requester: EmulatorClient, trip: String) =
      (orders(requester)
              .createOrder(OrderDraft(trip, listOf(OrderItem("milk", "Milk", 220, 2)), 150))
              as RepositoryResult.Success)
          .data

  /** A one-place Migros trip with the capacity contract, seeded past the creation rules. */
  private fun publishCapacityTrip(owner: EmulatorClient): String {
    val now = Instant.now()
    val location = mapOf("name" to "Migros", "latitude" to 46.5, "longitude" to 6.5)
    return UUID.randomUUID().toString().also {
      createDocumentAsOwner(
          "trips",
          it,
          mapOf(
              "ownerId" to owner.auth.currentUser!!.uid,
              "store" to location,
              "storeIds" to listOf("migros"),
              "capacity" to 1,
              "acceptedOrderCount" to 0,
              "scheduledAt" to Timestamp(now.epochSecond + 3600, 0),
              "returnAt" to Timestamp(now.epochSecond + 7200, 0),
              "handoffLocation" to location,
              "status" to "PUBLISHED",
              "createdAt" to Timestamp(now.epochSecond, 0),
              "updatedAt" to Timestamp(now.epochSecond, 0),
              "openOrderCount" to 0,
          ),
      )
    }
  }

  private suspend fun OrderRepositoryFirestore.statusOf(orderId: String) =
      (getOrderById(orderId) as RepositoryResult.Success).data.status

  private suspend fun publish(owner: EmulatorClient): String {
    val time = Instant.now()
    val location = mapOf("name" to "EPFL", "latitude" to 46.5, "longitude" to 6.5)
    return UUID.randomUUID().toString().also {
      createDocumentAsOwner(
          "trips",
          it,
          mapOf(
              "ownerId" to owner.auth.currentUser!!.uid,
              "store" to location,
              "handoffLocation" to location,
              "status" to "PUBLISHED",
              "scheduledAt" to Timestamp(time.epochSecond + 3600, 0),
              "createdAt" to Timestamp(time.epochSecond, 0),
              "updatedAt" to Timestamp(time.epochSecond, 0),
              "openOrderCount" to 0,
          ),
      )
    }
  }
}
