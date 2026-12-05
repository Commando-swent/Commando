package com.commando.app.data.repository

// AI assistance: OpenAI Codex. Scripted transport; not a two-account device journey.
import com.commando.app.model.*
import com.commando.app.ui.orders.NegotiationFixture
import com.google.firebase.Timestamp
import com.google.firebase.functions.FirebaseFunctionsException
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
  private val source =
      object : NegotiationSource {
        override suspend fun read(orderId: String): OrderNegotiation? {
          reads++
          return snapshot
        }

        override suspend fun call(name: String, payload: Map<String, Any>) {
          calls += name to payload
          response()
        }
      }

  private fun repository() = OrderNegotiationRepositoryFirestore({ user }, source)

  @Test
  fun readsConfirmedAggregate() = runTest {
    assertEquals(OrderResult.Success(initial), repository().get(initial.order.id))
  }

  @Test
  fun signedOutDoesNotTouchTransport() = runTest {
    user = null
    assertEquals(OrderResult.Error(OrderError.NotAuthenticated), repository().get(initial.order.id))
    assertEquals(0, reads)
  }

  @Test
  fun invalidOrderDoesNotTouchTransport() = runTest {
    assertEquals(OrderResult.Error(OrderError.InvalidData), repository().get("bad/path"))
    assertEquals(0, reads)
  }

  @Test
  fun missingOrderIsNotFound() = runTest {
    snapshot = null
    assertEquals(OrderResult.Error(OrderError.NotFound), repository().get(initial.order.id))
  }

  @Test
  fun outsiderCannotSeeAggregate() = runTest {
    user = "stranger"
    assertEquals(OrderResult.Error(OrderError.PermissionDenied), repository().get(initial.order.id))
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
        OrderResult.Success(snapshot),
        repository.respond(initial.order.id, "operation", 0, OrderDecision.ACCEPT),
    )
    assertEquals(calls.first(), calls.last())
  }

  @Test
  fun abortedMutationReturnsCurrentOrderConflict() = runTest {
    response = { throw functionFailure(FirebaseFunctionsException.Code.ABORTED) }
    assertEquals(
        OrderResult.Error(OrderError.AlreadyDecided(initial.order)),
        repository().respond(initial.order.id, "op", 0, OrderDecision.ACCEPT),
    )
  }

  @Test
  fun accountChangeAfterWriteDoesNotReadAnotherAccount() = runTest {
    val repository = repository()
    response = { user = "other" }
    assertEquals(
        OrderResult.Error(OrderError.NotAuthenticated),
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
        OrderResult.Error(OrderError.InvalidData),
        repository().respond(initial.order.id, "bad/path", 0, OrderDecision.ACCEPT),
    )
    assertTrue(calls.isEmpty())
  }

  @Test
  fun networkFailureStaysUncertain() = runTest {
    response = { throw functionFailure(FirebaseFunctionsException.Code.UNAVAILABLE) }
    assertEquals(
        OrderResult.Error(OrderError.Unknown),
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
  fun counterofferKeepsPersistedTerms() {
    val offer =
        terms() + mapOf("revision" to 1L, "proposerId" to initial.trip.ownerId, "status" to "OPEN")
    assertEquals(
        initial.trip.ownerId,
        decodeNegotiation(initial.order.copy(revision = 1), initial.trip, null, offer)
            ?.offer
            ?.proposerId,
    )
  }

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

  private fun functionFailure(code: FirebaseFunctionsException.Code): FirebaseFunctionsException {
    val constructor =
        FirebaseFunctionsException::class.java.declaredConstructors.single {
          it.parameterCount == 3
        }
    constructor.isAccessible = true
    return constructor.newInstance("fixture", code, null) as FirebaseFunctionsException
  }
}
