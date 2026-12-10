package com.commando.app.data.repository

// AI assistance: OpenAI Codex. Scripted transport; not a two-account device journey.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.field
import com.commando.app.data.repository.orders.FirebaseNegotiationSource
import com.commando.app.data.repository.orders.NegotiationSource
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderNegotiationRepositoryFirestore
import com.commando.app.data.repository.orders.agreedTermsField
import com.commando.app.data.repository.orders.decodeNegotiation
import com.commando.app.model.*
import com.commando.app.ui.orders.NegotiationFixture
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.google.firebase.functions.HttpsCallableResult
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class OrderNegotiationRepositoryFirestoreTest {
  private val initial = NegotiationFixture.snapshot
  private var user: String? = initial.trip.ownerId
  private var snapshot: OrderNegotiation? = initial
  private var reads = 0
  private val calls = mutableListOf<Pair<String, Map<String, Any>>>()
  private var response: suspend () -> Unit = {}
  private var readAfterCall: (suspend () -> OrderNegotiation?)? = null
  private val source =
      object : NegotiationSource {
        override suspend fun read(orderId: String): OrderNegotiation? {
          reads++
          val override = readAfterCall
          return if (override != null && calls.isNotEmpty()) override() else snapshot
        }

        override suspend fun call(name: String, payload: Map<String, Any>) {
          calls += name to payload
          response()
        }
      }

  private fun repository() = OrderNegotiationRepositoryFirestore({ user }, source)

  @Test
  fun readsConfirmedAggregate() = runTest {
    assertEquals(RepositoryResult.Success(initial), repository().get(initial.order.id))
  }

  @Test
  fun signedOutDoesNotTouchTransport() = runTest {
    user = null
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repository().get(initial.order.id),
    )
    assertEquals(0, reads)
  }

  @Test
  fun invalidOrderDoesNotTouchTransport() = runTest {
    assertEquals(RepositoryResult.Error(OrderError.InvalidData), repository().get("bad/path"))
    assertEquals(0, reads)
  }

  @Test
  fun missingOrderIsNotFound() = runTest {
    snapshot = null
    assertEquals(RepositoryResult.Error(OrderError.NotFound), repository().get(initial.order.id))
  }

  @Test
  fun outsiderCannotSeeAggregate() = runTest {
    user = "stranger"
    assertEquals(
        RepositoryResult.Error(OrderError.PermissionDenied),
        repository().get(initial.order.id),
    )
  }

  @Test
  fun counterofferCarriesExactOperationAndPayload() = runTest {
    repository().propose(initial.order.id, "operation", 0, initial.offer.terms)
    assertEquals("proposeOrderTerms", calls.single().first)
    assertEquals("operation", calls.single().second["operationId"])
    assertEquals(
        initial.offer.terms.at.toEpochMilli(),
        (calls.single().second["terms"] as Map<*, *>)["atMillis"],
    )
  }

  @Test
  fun replayReturnsCurrentAggregate() = runTest {
    val repository = repository()
    repository.respond(initial.order.id, "operation", 0, OrderDecision.ACCEPT)
    snapshot = initial.copy(offer = initial.offer.copy(revision = 1))
    assertEquals(
        RepositoryResult.Success(snapshot),
        repository.respond(initial.order.id, "operation", 0, OrderDecision.ACCEPT),
    )
    assertEquals(calls.first(), calls.last())
  }

  @Test
  fun abortedMutationReturnsCurrentOrderConflict() = runTest {
    response = { throw functionFailure(FirebaseFunctionsException.Code.ABORTED) }
    assertEquals(
        RepositoryResult.Error(OrderError.AlreadyDecided(initial.order)),
        repository().respond(initial.order.id, "op", 0, OrderDecision.ACCEPT),
    )
  }

  @Test
  fun accountChangeAfterWriteDoesNotReadAnotherAccount() = runTest {
    val repository = repository()
    response = { user = "other" }
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repository.respond(initial.order.id, "op", 0, OrderDecision.ACCEPT),
    )
    assertEquals(0, reads)
  }

  @Test
  fun cancellationPropagates() = runTest {
    response = { throw CancellationException("cancel") }
    try {
      repository().respond(initial.order.id, "op", 0, OrderDecision.REJECT)
      fail("Expected cancellation")
    } catch (_: CancellationException) {
      assertEquals(0, reads)
    }
  }

  @Test
  fun invalidOperationDoesNotSubmit() = runTest {
    assertEquals(
        RepositoryResult.Error(OrderError.InvalidData),
        repository().respond(initial.order.id, "bad/path", 0, OrderDecision.ACCEPT),
    )
    assertTrue(calls.isEmpty())
  }

  @Test
  fun networkFailureStaysUncertain() = runTest {
    response = { throw functionFailure(FirebaseFunctionsException.Code.UNAVAILABLE) }
    assertEquals(
        RepositoryResult.Error(OrderError.Unknown),
        repository().respond(initial.order.id, "op", 0, OrderDecision.ACCEPT),
    )
  }

  private fun terms() =
      mapOf(
          "feeCents" to initial.order.commissionCents.toLong(),
          "location" to initial.offer.terms.location,
          "at" to Timestamp(initial.offer.terms.at),
          "proposerId" to initial.order.requesterId,
          "revision" to 0L,
      )

  @Test
  fun initialOfferUsesOrderAndTrip() {
    val decoded = decodeNegotiation(initial.order, initial.trip, null, null)!!
    assertEquals(initial.order.commissionCents, decoded.offer.terms.feeCents)
    assertEquals(OfferStatus.OPEN, decoded.status)
  }

  @Test
  fun initialOfferUsesTheTripReturnTimeLikeTheServer() {
    val returnAt = initial.trip.scheduledAt.plusSeconds(5_400)
    val trip = initial.trip.copy(returnAt = returnAt)
    assertEquals(returnAt, decodeNegotiation(initial.order, trip, null, null)!!.offer.terms.at)
    val legacy = initial.trip.copy(returnAt = null)
    assertEquals(
        legacy.scheduledAt,
        decodeNegotiation(initial.order, legacy, null, null)!!.offer.terms.at,
    )
  }

  @Test
  fun counterofferKeepsPersistedTerms() {
    val offer = offer(1L, initial.trip.ownerId)
    assertEquals(
        initial.trip.ownerId,
        decodeNegotiation(initial.order.copy(revision = 1), initial.trip, null, offer)
            ?.offer
            ?.proposerId,
    )
  }

  private fun offer(revision: Long = 0L, proposer: String = initial.order.requesterId) =
      terms() + mapOf("revision" to revision, "proposerId" to proposer, "status" to "OPEN")

  private fun agreement() =
      terms() +
          mapOf("acceptedBy" to initial.trip.ownerId, "totalCents" to initial.order.totalCents)

  @Test
  fun acceptedAgreementExposesPersistedCheckoutOrder() {
    val order = initial.order.copy(status = OrderStatus.ACCEPTED)
    assertEquals(order, decodeNegotiation(order, initial.trip, agreement(), null)?.checkoutOrder)
  }

  @Test
  fun acceptedLegacyOrderCannotInventAgreement() {
    assertNull(
        decodeNegotiation(
            initial.order.copy(status = OrderStatus.ACCEPTED),
            initial.trip,
            null,
            null,
        )
    )
  }

  @Test
  fun changedTotalRejectsAgreement() {
    assertNull(
        decodeNegotiation(
            initial.order.copy(status = OrderStatus.ACCEPTED),
            initial.trip,
            agreement() + ("totalCents" to 1L),
            null,
        )
    )
  }

  @Test
  fun proposerCannotAcceptTheirOwnTerms() {
    assertNull(
        decodeNegotiation(
            initial.order.copy(status = OrderStatus.ACCEPTED),
            initial.trip,
            agreement() + ("acceptedBy" to initial.order.requesterId),
            null,
        )
    )
  }

  @Test
  fun receiptKeepsFrozenTermsWithoutAnotherCheckout() {
    val decoded =
        decodeNegotiation(
            initial.order.copy(status = OrderStatus.DELIVERED),
            initial.trip,
            agreement(),
            null,
        )!!
    assertEquals(OfferStatus.AGREED, decoded.status)
    assertNull(decoded.checkoutOrder)
  }

  @Test
  fun invalidProposalsNeverReachTheTransport() = runTest {
    val terms = initial.offer.terms
    for (invalid in
        listOf(
            terms.copy(feeCents = -1),
            terms.copy(location = " "),
            terms.copy(at = Instant.EPOCH),
            terms.copy(at = Instant.MAX),
            terms.copy(at = Instant.MIN),
        )) {
      assertEquals(
          RepositoryResult.Error(OrderError.InvalidData),
          repository().propose(initial.order.id, "op", 0, invalid),
      )
    }
    assertTrue(calls.isEmpty())
  }

  @Test
  fun invalidRevisionsNeverSubmit() = runTest {
    assertEquals(
        RepositoryResult.Error(OrderError.InvalidData),
        repository().respond(initial.order.id, "op", -1, OrderDecision.ACCEPT),
    )
    for (revision in listOf(-1, Int.MAX_VALUE)) {
      assertEquals(
          RepositoryResult.Error(OrderError.InvalidData),
          repository().propose(initial.order.id, "op", revision, initial.offer.terms),
      )
    }
    assertTrue(calls.isEmpty())
  }

  @Test
  fun lastRevisionCanStillBeAnswered() = runTest {
    assertEquals(
        RepositoryResult.Success(initial),
        repository().respond(initial.order.id, "op", Int.MAX_VALUE, OrderDecision.REJECT),
    )
    assertEquals(Int.MAX_VALUE, calls.single().second["expectedRevision"])
  }

  @Test
  fun failedReadAfterSuccessfulCallableStaysUncertain() = runTest {
    val failures: List<suspend () -> OrderNegotiation?> =
        listOf(
            { initial.copy(order = initial.order.copy(id = "other")) }, // InvalidData
            { null }, // NotFound
            { throw IOException("offline") },
        )
    for (failure in failures) {
      calls.clear()
      readAfterCall = failure
      assertEquals(
          RepositoryResult.Error(OrderError.Unknown),
          repository().respond(initial.order.id, "op", 0, OrderDecision.ACCEPT),
      )
      assertEquals(1, calls.size)
    }
  }

  @Test
  fun callableRejectionsPreserveTheirRecoveryMeaning() = runTest {
    val cases =
        mapOf(
            FirebaseFunctionsException.Code.UNAUTHENTICATED to OrderError.NotAuthenticated,
            FirebaseFunctionsException.Code.PERMISSION_DENIED to OrderError.PermissionDenied,
            FirebaseFunctionsException.Code.NOT_FOUND to OrderError.NotFound,
            FirebaseFunctionsException.Code.INVALID_ARGUMENT to OrderError.InvalidData,
            FirebaseFunctionsException.Code.FAILED_PRECONDITION to OrderError.InvalidData,
            FirebaseFunctionsException.Code.RESOURCE_EXHAUSTED to OrderError.TripFull,
        )
    for ((code, error) in cases) {
      response = { throw functionFailure(code) }
      assertEquals(
          code.name,
          RepositoryResult.Error(error),
          repository().respond(initial.order.id, "op", 0, OrderDecision.ACCEPT),
      )
    }
  }

  @Test
  fun endedSessionRejectsReadsBeforeTransport() = runTest {
    val repo = repository()
    user = "other"
    assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), repo.get(initial.order.id))
    assertEquals(0, reads)
  }

  @Test
  fun anotherOrderCannotBeAcknowledged() = runTest {
    snapshot = initial.copy(order = initial.order.copy(id = "other"))
    assertEquals(RepositoryResult.Error(OrderError.InvalidData), repository().get(initial.order.id))
  }

  @Test
  fun failedPreconditionIsDefinitiveAndTheNextReadRecovers() = runTest {
    val repo = repository()
    response = { throw functionFailure(FirebaseFunctionsException.Code.FAILED_PRECONDITION) }
    assertEquals(
        RepositoryResult.Error(OrderError.InvalidData),
        repo.respond(initial.order.id, "op", 0, OrderDecision.ACCEPT),
    )
    assertEquals(RepositoryResult.Success(initial), repo.get(initial.order.id))
  }

  @Test
  fun lostTransportReplyRemainsUncertain() = runTest {
    response = { throw IOException("lost reply") }
    assertEquals(
        RepositoryResult.Error(OrderError.Unknown),
        repository().respond(initial.order.id, "op", 0, OrderDecision.ACCEPT),
    )
  }

  @Test
  fun malformedAgreementFieldsCannotEnableCheckout() {
    val malformed =
        listOf(
            "feeCents" to null,
            "feeCents" to -1L,
            "feeCents" to Int.MAX_VALUE.toLong() + 1,
            "feeCents" to 301L,
            "location" to null,
            "location" to " ",
            "location" to "x".repeat(MAX_CHAT_TEXT_LENGTH + 1),
            "at" to null,
            "proposerId" to null,
            "proposerId" to "outsider",
            "proposerId" to initial.trip.ownerId,
            "revision" to null,
            "revision" to 1L,
            "acceptedBy" to null,
            "acceptedBy" to "outsider",
            "totalCents" to null,
            "revision" to 0.5,
            "feeCents" to 300.0,
            "at" to Timestamp(0, 0),
            "at" to Timestamp(-1, 0),
            "at" to initial.offer.terms.at.toEpochMilli(),
            "extra" to true,
        )
    for ((field, value) in malformed) {
      assertNull(
          "Invalid $field=$value",
          decodeNegotiation(
              initial.order.copy(status = OrderStatus.ACCEPTED),
              initial.trip,
              agreement() + (field to value),
              null,
          ),
      )
    }
  }

  @Test
  fun presentButMalformedAgreedTermsIsNotAnAbsentField() {
    assertNull(mapOf("status" to "PENDING").agreedTermsField())
    for (raw in listOf<Any?>(null, "garbage", 7L, listOf("terms"))) {
      val field = mapOf("agreedTerms" to raw).agreedTermsField()
      assertNotNull(field)
      assertNull("Pending $raw", decodeNegotiation(initial.order, initial.trip, field, null))
      val accepted = initial.order.copy(status = OrderStatus.ACCEPTED)
      assertNull("Accepted $raw", decodeNegotiation(accepted, initial.trip, field, null))
    }
  }

  @Test
  fun agreementWithMissingFieldCannotEnableCheckout() {
    for (field in agreement().keys) {
      assertNull(
          "Missing $field",
          decodeNegotiation(
              initial.order.copy(status = OrderStatus.ACCEPTED),
              initial.trip,
              agreement() - field,
              null,
          ),
      )
    }
  }

  @Test
  fun historicalAgreementStaysReadableAfterItsHandoff() {
    val past = Instant.parse("2024-01-01T12:00:00Z")
    for (status in listOf(OrderStatus.ACCEPTED, OrderStatus.DELIVERED, OrderStatus.CANCELLED)) {
      val decoded =
          decodeNegotiation(
              initial.order.copy(status = status),
              initial.trip,
              agreement() + ("at" to Timestamp(past)),
              null,
          )
      assertEquals(status.name, OfferStatus.AGREED, decoded?.status)
      assertEquals(past, decoded?.offer?.terms?.at)
    }
  }

  @Test
  fun agreementCannotChangeOrderOrParticipants() {
    assertNull(
        decodeNegotiation(initial.order.copy(tripId = "other"), initial.trip, agreement(), null)
    )
    assertNull(decodeNegotiation(initial.order, initial.trip, agreement(), null))
    assertNull(
        decodeNegotiation(
            initial.order,
            initial.trip.copy(ownerId = initial.order.requesterId),
            null,
            null,
        )
    )
  }

  @Test
  fun counterofferCannotNameAnOutsider() {
    assertNull(
        decodeNegotiation(
            initial.order.copy(revision = 1),
            initial.trip,
            null,
            offer(1L, "outsider"),
        )
    )
  }

  @Test
  fun staleOfferIsReplacedByEditedOrderTerms() {
    // A requester edit advanced the order to revision 2; the open revision-1 offer is superseded.
    val edited = initial.order.copy(revision = 2, commissionCents = 200)
    val decoded = decodeNegotiation(edited, initial.trip, null, offer(1L, initial.trip.ownerId))!!
    assertEquals(OrderOffer(2, edited.requesterId, decoded.offer.terms), decoded.offer)
    assertEquals(200, decoded.offer.terms.feeCents)
    assertEquals(initial.trip.handoffLocation.name, decoded.offer.terms.location)
    assertEquals(OfferStatus.OPEN, decoded.status)
  }

  @Test
  fun malformedOrFutureOffersAreNotReplacedByInitialTerms() {
    val edited = initial.order.copy(revision = 2)
    val owner = initial.trip.ownerId
    val malformed =
        listOf(
            offer(1L, owner) + ("revision" to null),
            offer(1L, owner) + ("revision" to "1"),
            offer(1L, owner) + ("revision" to 1.5),
            offer(1L, owner) + ("revision" to -1L),
            offer(3L, owner),
            offer(1L, owner) + ("status" to "AGREED"),
            offer(1L, owner) + ("status" to "UNKNOWN"),
            offer(1L, owner) + ("feeCents" to 1.5),
            offer(1L, owner) + ("location" to " "),
            offer(1L, owner) + ("at" to Timestamp(0, 0)),
            offer(1L, "outsider"),
            offer(0L, owner),
            offer(1L, owner) + ("extra" to true),
            offer(1L, owner) - "status",
        )
    for (stored in malformed) {
      assertNull("Invalid $stored", decodeNegotiation(edited, initial.trip, null, stored))
    }
  }

  @Test
  fun incoherentParticipantsOrRevisionFailClosed() {
    for ((order, trip) in
        listOf(
            initial.order.copy(requesterId = " ") to initial.trip,
            initial.order to initial.trip.copy(ownerId = " "),
            initial.order.copy(revision = -1) to initial.trip,
        )) {
      assertNull(decodeNegotiation(order, trip, null, null))
    }
  }

  @Test
  fun outOfRangeRevisionIsMalformed() {
    assertNull(
        decodeNegotiation(
            initial.order.copy(revision = 1),
            initial.trip,
            null,
            offer(1L, initial.trip.ownerId) + ("revision" to Int.MAX_VALUE.toLong() + 1),
        )
    )
  }

  @Test
  fun ownerCounterofferAcceptedByRequesterIsAgreed() {
    val order = initial.order.copy(status = OrderStatus.ACCEPTED, revision = 1)
    val agreed =
        agreement() +
            mapOf(
                "revision" to 1L,
                "proposerId" to initial.trip.ownerId,
                "acceptedBy" to initial.order.requesterId,
            )
    val decoded = decodeNegotiation(order, initial.trip, agreed, null)!!
    assertEquals(OfferStatus.AGREED, decoded.status)
    assertEquals(initial.trip.ownerId, decoded.offer.proposerId)
    assertNull(
        decodeNegotiation(
            order,
            initial.trip,
            agreed + ("acceptedBy" to initial.trip.ownerId),
            null,
        )
    )
  }

  @Test
  fun invalidInitialTripTermsFailClosed() {
    val trip = initial.trip
    for (invalid in
        listOf(
            trip.copy(handoffLocation = trip.handoffLocation.copy(name = " ")),
            trip.copy(scheduledAt = Instant.EPOCH),
        )) {
      assertNull(decodeNegotiation(initial.order, invalid, null, null))
    }
  }

  @Test
  fun terminalOrdersStayReadOnly() {
    for (status in listOf(OrderStatus.REJECTED, OrderStatus.CANCELLED)) {
      assertEquals(
          OfferStatus.DECLINED,
          decodeNegotiation(initial.order.copy(status = status), initial.trip, null, null)?.status,
      )
    }
    assertNull(
        decodeNegotiation(initial.order, initial.trip, null, offer() + ("status" to "AGREED"))
    )
  }

  @Test
  fun callableTransportPreservesTheExactEndpointAndPayload() = runTest {
    val functions = mockk<FirebaseFunctions>()
    val payload =
        mapOf<String, Any>(
            "orderId" to initial.order.id,
            "operationId" to "op",
            "expectedRevision" to 0,
        )
    every { functions.getHttpsCallable("respondToOrderTerms").call(payload) } returns
        Tasks.forResult(mockk<HttpsCallableResult>())
    FirebaseNegotiationSource(mockk<FirebaseFirestore>(), functions)
        .call("respondToOrderTerms", payload)
  }

  private fun functionFailure(code: FirebaseFunctionsException.Code): FirebaseFunctionsException {
    val constructor =
        FirebaseFunctionsException::class.java.declaredConstructors.single {
          it.parameterCount == 3
        }
    constructor.isAccessible = true
    return constructor.newInstance("fixture", code, null) as FirebaseFunctionsException
  }
}
