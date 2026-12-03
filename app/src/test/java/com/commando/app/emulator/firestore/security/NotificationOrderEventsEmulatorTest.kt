package com.commando.app.emulator.firestore.security

// AI assistance: OpenAI Codex; open-order counter fixture (#449): Claude Code.
import com.commando.app.data.repository.*
import com.commando.app.data.repository.NotificationRepositoryFirestore
import com.commando.app.data.repository.OrderRepositoryFirestore
import com.commando.app.data.repository.OrderResult
import com.commando.app.data.repository.targetStatus
import com.commando.app.model.*
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.google.firebase.functions.FirebaseFunctionsException.Code
import com.google.firebase.functions.HttpsCallableResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Real order operations and canonical events against production Auth/Firestore rules. */
@RunWith(RobolectricTestRunner::class)
class NotificationOrderEventsEmulatorTest {
  @Test
  fun negotiationReadsOriginalAndCurrentTermsOnlyForParticipants() = runTest {
    withClients("owner" to true, "requester" to true, "other" to true) { (owner, requester, other)
      ->
      val order = place(owner, requester)
      fun negotiation(client: EmulatorClient) =
          OrderNegotiationRepositoryFirestore(
              { client.auth.currentUser?.uid },
              client.firestore,
              mockk(),
          )
      val initial = (negotiation(owner).get(order.id) as OrderResult.Success).data
      assertEquals(order.requesterId, initial.offer.proposerId)
      assertEquals(OfferStatus.OPEN, initial.status)
      val handoff = Timestamp(initial.trip.scheduledAt)
      createDocumentAsOwner(
          "orderOffers",
          order.id,
          mapOf(
              "revision" to order.revision,
              "status" to "OPEN",
              "feeCents" to 300,
              "proposerId" to owner.auth.currentUser!!.uid,
              "location" to "Campus",
              "at" to handoff,
          ),
      )
      val offer = (negotiation(requester).get(order.id) as OrderResult.Success).data.offer
      assertEquals(OrderTerms(300, "Campus", initial.trip.scheduledAt), offer.terms)
      assertEquals(OrderResult.Error(OrderError.PermissionDenied), negotiation(other).get(order.id))
      val expectedFields =
          mapOf(
              "feeCents" to 300,
              "proposerId" to owner.auth.currentUser!!.uid,
              "location" to "Campus",
              "at" to handoff,
              "status" to "OPEN",
          )
      for ((field, value) in expectedFields) {
        updateDocumentAsOwner("orderOffers/${order.id}", mapOf(field to null))
        assertEquals(
            OrderResult.Error(OrderError.InvalidData),
            negotiation(requester).get(order.id),
        )
        updateDocumentAsOwner("orderOffers/${order.id}", mapOf(field to value))
      }
      deleteDocumentAsOwner("trips/${order.tripId}")
      assertEquals(OrderResult.Error(OrderError.InvalidData), negotiation(requester).get(order.id))
    }
  }

  @Test
  fun negotiationSendsExactRevisionAndRereadsConflictingOrAcceptedTerms() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = place(owner, requester)
      var failure: Exception? = null
      val functions = mockk<FirebaseFunctions>()
      val proposal = mockk<com.google.firebase.functions.HttpsCallableReference>()
      val response = mockk<com.google.firebase.functions.HttpsCallableReference>()
      every { functions.getHttpsCallable("proposeOrderTerms") } returns proposal
      every { functions.getHttpsCallable("respondToOrderTerms") } returns response
      every { proposal.call(any()) } returns Tasks.forResult(mockk<HttpsCallableResult>())
      every { response.call(any()) } answers
          {
            failure?.let { Tasks.forException(it) } ?: Tasks.forResult(mockk<HttpsCallableResult>())
          }
      var identity = requester.auth.currentUser?.uid
      val repository =
          OrderNegotiationRepositoryFirestore({ identity }, requester.firestore, functions)
      val terms = OrderTerms(300, "Campus", Instant.now().plusSeconds(7200))
      assertTrue(repository.propose(order.id, "proposal", 0, terms) is OrderResult.Success)
      verify {
        proposal.call(
            mapOf(
                "orderId" to order.id,
                "operationId" to "proposal",
                "expectedRevision" to 0,
                "terms" to
                    mapOf(
                        "feeCents" to 300,
                        "location" to "Campus",
                        "atMillis" to terms.at.toEpochMilli(),
                    ),
            )
        )
      }
      assertTrue(
          repository.respond(order.id, "response", 0, OrderDecision.ACCEPT) is OrderResult.Success
      )
      verify {
        response.call(
            mapOf(
                "orderId" to order.id,
                "operationId" to "response",
                "expectedRevision" to 0,
                "decision" to "ACCEPT",
            )
        )
      }

      for ((code, expected) in
          mapOf(
              Code.ABORTED to OrderError.AlreadyDecided(order),
              Code.NOT_FOUND to OrderError.NotFound,
              Code.UNAUTHENTICATED to OrderError.NotAuthenticated,
              Code.PERMISSION_DENIED to OrderError.PermissionDenied,
              Code.INVALID_ARGUMENT to OrderError.InvalidData,
              Code.UNAVAILABLE to OrderError.NetworkError,
          )) {
        failure = mockk<FirebaseFunctionsException> { every { this@mockk.code } returns code }
        assertEquals(
            OrderResult.Error(expected),
            repository.respond(order.id, "retry", 0, OrderDecision.ACCEPT),
        )
      }
      assertEquals(OrderResult.Error(OrderError.InvalidData), repository.get("order/invalid"))
      assertEquals(
          OrderResult.Error(OrderError.NotFound),
          repository.get(UUID.randomUUID().toString()),
      )
      identity = null
      assertEquals(OrderResult.Error(OrderError.NotAuthenticated), repository.get(order.id))
    }
  }

  @Test
  fun creationAndBothDecisionsNotifyOnlyTheIntendedRecipientOnce() = runTest {
    withClients("owner" to true, "requester" to true, "other" to true) { (owner, requester, other)
      ->
      for (decision in OrderDecision.entries) {
        val order = place(owner, requester)
        val placed = inbox(owner).last { it.event.orderId == order.id }
        assertEquals(NotificationEventType.ORDER_PLACED, placed.event.type)
        assertEquals(order.createdAt, placed.event.occurredAt)
        assertTrue(inbox(requester).none { it.event.orderId == order.id })
        repeat(2) {
          assertTrue(
              orders(owner).decideOrder(order.id, decision, order.revision) is OrderResult.Success
          )
        }
        val notification = inbox(requester).single { it.event.orderId == order.id }
        assertEquals("ORDER_${decision.targetStatus().name}", notification.event.type.name)
        assertEquals(requester.auth.currentUser!!.uid, notification.event.recipientId)
        assertTrue(inbox(other).isEmpty())
        // A fresh repository retries read-only; it neither recreates nor overwrites the event.
        val again = orders(owner).decideOrder(order.id, decision, order.revision)
        assertTrue(again is OrderResult.Success)
        assertEquals(notification, inbox(requester).single { it.event.orderId == order.id })
      }
    }
  }

  @Test
  fun handoffRetriesPublishOneRequesterEventAndPreserveAcceptance() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = place(owner, requester)
      assertTrue(
          orders(owner).decideOrder(order.id, OrderDecision.ACCEPT, order.revision)
              is OrderResult.Success
      )
      val before = inbox(requester).single()
      assertEquals(NotificationEventType.ORDER_ACCEPTED, before.event.type)
      seedStripeHandoffPayment(requester, order.id)
      repeat(2) {
        val ready = orders(owner).markReadyForHandoff(order.id)
        assertTrue(ready is OrderResult.Success)
        assertEquals(OrderStatus.READY_FOR_HANDOFF, (ready as OrderResult.Success).data.status)
      }
      val readyNotice =
          inbox(requester).single { it.event.type == NotificationEventType.ORDER_READY_FOR_HANDOFF }
      assertEquals(requester.auth.currentUser!!.uid, readyNotice.event.recipientId)
      assertTrue(!readyNotice.event.occurredAt.isBefore(before.event.occurredAt))
      assertEquals(setOf(before, readyNotice), inbox(requester).toSet())
      assertEquals(NotificationEventType.ORDER_PLACED, inbox(owner).single().event.type)
      val placedEvents = rawEvents(owner)
      val acceptedEvents = rawEvents(requester)
      assertEquals(setOf("${order.id}_ORDER_PLACED"), placedEvents.keys)
      assertEquals(
          setOf("${order.id}_ORDER_ACCEPTED", "${order.id}_ORDER_READY_FOR_HANDOFF"),
          acceptedEvents.keys,
      )
    }
  }

  @Test
  fun receiptRetriesPreserveHandoffEvents() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = place(owner, requester)
      orders(owner).decideOrder(order.id, OrderDecision.ACCEPT, order.revision)
      seedStripeHandoffPayment(requester, order.id)
      assertTrue(orders(owner).markReadyForHandoff(order.id) is OrderResult.Success)
      val placedInbox = inbox(owner)
      val placedEvents = rawEvents(owner)
      val acceptedEvents = rawEvents(requester)
      val before = inbox(requester)
      val delivered = OrderResult.Success(order.copy(status = OrderStatus.DELIVERED))
      val requesterOrders = orders(requester)
      assertEquals(delivered, requesterOrders.confirmReceipt(order.id))
      assertEquals(delivered, orders(requester).confirmReceipt(order.id))
      assertEquals(delivered, orders(requester).getOrderById(order.id))
      assertEquals(placedEvents, rawEvents(owner))
      assertEquals(acceptedEvents, rawEvents(requester))
      assertEquals(placedInbox, inbox(owner))
      assertEquals(before, inbox(requester))
    }
  }

  @Test
  fun requesterCancellationRetriesNotifyBothParticipantsOnce() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = place(owner, requester)
      val placed = inbox(owner).single()
      assertEquals(NotificationEventType.ORDER_PLACED, placed.event.type)
      repeat(2) {
        assertEquals(
            OrderResult.Success(order.copy(status = OrderStatus.CANCELLED)),
            orders(requester).cancelOrder(order.id),
        )
      }
      assertCancellationPair(owner, requester, order)
      assertTrue(inbox(owner).contains(placed))
    }
  }

  @Test
  fun ownerCancellationRetriesNotifyBothParticipantsOnce() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = place(owner, requester)
      orders(owner).decideOrder(order.id, OrderDecision.ACCEPT, order.revision)
      repeat(2) { assertTrue(orders(owner).cancelAcceptedOrder(order.id) is OrderResult.Success) }
      assertCancellationPair(owner, requester, order)
      assertTrue(inbox(requester).any { it.event.type == NotificationEventType.ORDER_ACCEPTED })
    }
  }

  private suspend fun assertCancellationPair(
      owner: EmulatorClient,
      requester: EmulatorClient,
      order: Order,
  ) {
    val type = NotificationEventType.ORDER_CANCELLED
    val times =
        listOf(requester, owner).map { client ->
          val notice = inbox(client).single { it.event.type == type }
          val uid = client.auth.currentUser!!.uid
          assertEquals(uid, notice.event.recipientId)
          assertEquals(type.eventId(order.id, uid.takeIf { client == owner }), notice.event.id)
          val before = rawEvents(client)
          assertEquals(OrderResult.Success(Unit), notifications(client).markAsRead(notice.event.id))
          assertTrue(inbox(client).single { it.event.type == type }.isRead)
          assertEquals(before, rawEvents(client))
          notice.event.occurredAt
        }
    assertEquals(times.first(), times.last())
  }

  @Test
  fun forgedCancellationOwnerSuffixRollsBackTheBatch() =
      rejectForgedTransitionEvent(NotificationEventType.ORDER_CANCELLED, forgeSuffixOnly = true)

  @Test
  fun forgedCancellationOwnerRecipientRollsBackTheBatch() =
      rejectForgedTransitionEvent(NotificationEventType.ORDER_CANCELLED)

  @Test
  fun forgedHandoffRecipientRollsBackTheBatch() =
      rejectForgedTransitionEvent(NotificationEventType.ORDER_READY_FOR_HANDOFF)

  private fun rejectForgedTransitionEvent(
      type: NotificationEventType,
      forgeSuffixOnly: Boolean = false,
  ) = runTest {
    withClients("owner" to true, "requester" to true, "other" to true) { (owner, requester, other)
      ->
      val order = place(owner, requester)
      orders(owner).decideOrder(order.id, OrderDecision.ACCEPT, order.revision)
      val ref = owner.firestore.collection("orders").document(order.id)
      val trip = owner.firestore.collection("trips").document(order.tripId)
      val before = ref.get(Source.SERVER).await().data
      val count = trip.get(Source.SERVER).await().getLong("openOrderCount")
      val ownerId = owner.auth.currentUser!!.uid
      val otherId = other.auth.currentUser!!.uid
      val cancellation = type == NotificationEventType.ORDER_CANCELLED
      val events = owner.firestore.collection("orderEvents")
      val forged = events.document(type.eventId(order.id, otherId.takeIf { cancellation }))
      val required =
          if (cancellation) listOf(order.requesterId to false, ownerId to true) else emptyList()
      fun data(recipient: String) =
          mapOf(
              "orderId" to order.id,
              "recipientId" to recipient,
              "type" to type.name,
              "occurredAt" to FieldValue.serverTimestamp(),
          )
      assertPermissionDenied {
        owner.firestore
            .runBatch { batch ->
              batch.update(ref, "status", if (cancellation) "CANCELLED" else "READY_FOR_HANDOFF")
              if (cancellation) batch.moveOpenOrderCount(owner, order.tripId, order.id, -1)
              for ((recipient, additional) in required) {
                batch.set(
                    events.document(type.eventId(order.id, recipient.takeIf { additional })),
                    data(recipient),
                )
              }
              batch.set(forged, data(if (forgeSuffixOnly) ownerId else otherId))
            }
            .await()
      }
      assertEquals(before, ref.get(Source.SERVER).await().data)
      assertEquals(count, trip.get(Source.SERVER).await().getLong("openOrderCount"))
      for (client in listOf(owner, requester, other)) {
        assertTrue(rawEvents(client).values.none { it["type"] == type.name })
      }
    }
  }

  @Test
  fun competingDecisionsPublishOnlyThePersistedWinner() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val order = place(owner, requester)
      OrderDecision.entries
          .map { decision ->
            async { orders(owner).decideOrder(order.id, decision, order.revision) }
          }
          .awaitAll()
      val stored = (orders(requester).getOrderById(order.id) as OrderResult.Success).data
      val notifications = inbox(requester)
      assertEquals(1, notifications.size)
      assertEquals("ORDER_${stored.status.name}", notifications.single().event.type.name)
    }
  }

  @Test
  fun orderWritesWithoutTheirEventsAreDeniedWithoutChangingTheOrder() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val saved = place(owner, requester)
      val original =
          requester.firestore
              .collection("orders")
              .document(saved.id)
              .get(Source.SERVER)
              .await()
              .data!!
      assertPermissionDenied {
        requester.firestore
            .collection("orders")
            .document()
            .set(original + ("createdAt" to FieldValue.serverTimestamp()))
            .await()
      }
      val ref = owner.firestore.collection("orders").document(saved.id)
      assertPermissionDenied { ref.update("status", "ACCEPTED").await() }
      assertEquals("PENDING", ref.get(Source.SERVER).await().getString("status"))
      assertTrue(inbox(requester).isEmpty())
    }
  }

  @Test
  fun forgedEventRecipientsTypesTimesAndIdsRollBackTheWholeBatch() = runTest {
    withClients("owner" to true, "requester" to true, "other" to true) { (owner, requester, other)
      ->
      val saved = place(owner, requester)
      val source =
          requester.firestore
              .collection("orders")
              .document(saved.id)
              .get(Source.SERVER)
              .await()
              .data!!
      for (mutation in
          listOf(
              mapOf("recipientId" to other.auth.currentUser!!.uid),
              mapOf("type" to "ORDER_ACCEPTED"),
              mapOf("occurredAt" to Timestamp(0, 0)),
              mapOf("orderId" to saved.id),
              mapOf("extra" to true),
          )) {
        val ref = requester.firestore.collection("orders").document()
        val event =
            mapOf(
                "orderId" to ref.id,
                "recipientId" to owner.auth.currentUser!!.uid,
                "type" to "ORDER_PLACED",
                "occurredAt" to FieldValue.serverTimestamp(),
            )
        assertPermissionDenied {
          requester.firestore
              .runBatch {
                it.set(ref, source + ("createdAt" to FieldValue.serverTimestamp()))
                it.set(
                    requester.firestore
                        .collection("orderEvents")
                        .document("${ref.id}_ORDER_PLACED"),
                    event + mutation,
                )
              }
              .await()
        }
        assertFalse(ref.get(Source.SERVER).await().exists())
      }
      val event = owner.firestore.collection("orderEvents").document("${saved.id}_ORDER_PLACED")
      assertPermissionDenied { event.update("occurredAt", FieldValue.serverTimestamp()).await() }
      assertPermissionDenied { event.delete().await() }
      // Publishing a decision without actually transitioning the order is forbidden too.
      assertPermissionDenied {
        owner.firestore
            .collection("orderEvents")
            .document("${saved.id}_ORDER_ACCEPTED")
            .set(
                mapOf(
                    "orderId" to saved.id,
                    "recipientId" to requester.auth.currentUser!!.uid,
                    "type" to "ORDER_ACCEPTED",
                    "occurredAt" to FieldValue.serverTimestamp(),
                )
            )
            .await()
      }
    }
  }

  @Test
  fun preferencesFilterRealOrderEventsAndReadStatePersists() = runTest {
    withClients("owner" to true, "requester" to true) { (owner, requester) ->
      val repo = notifications(owner)
      repo.updatePreferences(newOrders = false)
      val muted = place(owner, requester)
      assertTrue(inbox(owner).isEmpty())
      repo.updatePreferences(newOrders = true, orderDecisions = true)
      assertTrue(inbox(owner).isEmpty())
      val visible = place(owner, requester)
      val notification = inbox(owner).single()
      assertEquals(visible.id, notification.event.orderId)
      assertNotEquals(muted.id, notification.event.orderId)
      assertEquals(OrderResult.Success(Unit), repo.markAsRead(notification.event.id))
      assertTrue(inbox(owner).single().isRead)
    }
  }

  private fun orders(client: EmulatorClient) =
      OrderRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)

  private fun notifications(client: EmulatorClient) =
      NotificationRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)

  private suspend fun inbox(client: EmulatorClient) =
      (notifications(client).getNotifications() as OrderResult.Success).data

  // Inspect raw documents too: the inbox decoder skips unsupported event types.
  private suspend fun rawEvents(client: EmulatorClient) =
      client.firestore
          .collection("orderEvents")
          .whereEqualTo("recipientId", client.auth.currentUser!!.uid)
          .get(Source.SERVER)
          .await()
          .documents
          .associate { it.id to it.data.orEmpty() }

  private suspend fun place(owner: EmulatorClient, requester: EmulatorClient): Order {
    val id = UUID.randomUUID().toString()
    val time = Instant.now()
    val location = mapOf("name" to "EPFL", "latitude" to 46.5, "longitude" to 6.5)
    owner.firestore
        .collection("trips")
        .document(id)
        .set(
            mapOf(
                "ownerId" to owner.auth.currentUser!!.uid,
                "store" to location,
                "handoffLocation" to location,
                "status" to "PUBLISHED",
                "scheduledAt" to Timestamp(time.plusSeconds(3600)),
                "createdAt" to Timestamp(time),
                "updatedAt" to Timestamp(time),
                "openOrderCount" to 0,
            )
        )
        .await()
    return (orders(requester).createOrder(OrderDraft(id, listOf(OrderItem("milk", "Milk", 220, 1))))
            as OrderResult.Success)
        .data
  }
}
