package com.commando.app.data.repository

// AI assistance: OpenAI Codex. Reuses the trusted #585 negotiation transactions.
// Claude Code aligned decoding and callable errors with #594 after review.
import com.commando.app.model.*
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * Session-bound adapter; side effects run only in authenticated, idempotent server transactions.
 */
internal class OrderNegotiationRepositoryFirestore(
    private val currentUserId: () -> String?,
    private val source: NegotiationSource = FirebaseNegotiationSource(),
) : OrderNegotiationRepository {
  private val user = currentUserId()

  override suspend fun get(orderId: String): OrderResult<OrderNegotiation> =
      guarded(orderId) { read(orderId) }

  override suspend fun propose(
      orderId: String,
      operationId: String,
      expectedRevision: Int,
      terms: OrderTerms,
  ): OrderResult<OrderNegotiation> {
    val millis =
        try {
          terms.at.toEpochMilli()
        } catch (_: ArithmeticException) {
          return OrderResult.Error(OrderError.InvalidData)
        }
    if (terms.feeCents < 0 || !terms.location.isValidChatText() || millis <= 0)
        return OrderResult.Error(OrderError.InvalidData)
    return mutate(
        orderId,
        operationId,
        expectedRevision,
        "proposeOrderTerms",
        mapOf(
            "terms" to
                mapOf(
                    "feeCents" to terms.feeCents,
                    "location" to terms.location,
                    "atMillis" to millis,
                )
        ),
    )
  }

  override suspend fun respond(
      orderId: String,
      operationId: String,
      expectedRevision: Int,
      decision: OrderDecision,
  ) =
      mutate(
          orderId,
          operationId,
          expectedRevision,
          "respondToOrderTerms",
          mapOf("decision" to decision.name),
      )

  private suspend fun mutate(
      orderId: String,
      operationId: String,
      revision: Int,
      name: String,
      payload: Map<String, Any>,
  ): OrderResult<OrderNegotiation> =
      guarded(orderId) {
        if (!operationId.isDocumentId() || revision !in 0 until Int.MAX_VALUE)
            throw NegotiationFailure(OrderError.InvalidData)
        try {
          source.call(
              name,
              payload +
                  mapOf(
                      "orderId" to orderId,
                      "operationId" to operationId,
                      "expectedRevision" to revision,
                  ),
          )
        } catch (error: FirebaseFunctionsException) {
          if (error.code == FirebaseFunctionsException.Code.ABORTED)
              throw NegotiationFailure(OrderError.AlreadyDecided(read(orderId).order))
          throw error
        }
        read(orderId) // Replays return the CURRENT aggregate, never a stored acknowledgement.
      }

  private suspend fun read(orderId: String): OrderNegotiation {
    if (user == null || user != currentUserId())
        throw NegotiationFailure(OrderError.NotAuthenticated)
    val snapshot = source.read(orderId) ?: throw NegotiationFailure(OrderError.NotFound)
    if (snapshot.order.id != orderId) throw NegotiationFailure(OrderError.InvalidData)
    if (!snapshot.isParticipant(user)) throw NegotiationFailure(OrderError.PermissionDenied)
    return snapshot
  }

  private suspend fun guarded(
      orderId: String,
      action: suspend () -> OrderNegotiation,
  ): OrderResult<OrderNegotiation> {
    if (user == null || user != currentUserId())
        return OrderResult.Error(OrderError.NotAuthenticated)
    if (!orderId.isDocumentId()) return OrderResult.Error(OrderError.InvalidData)
    val result =
        try {
          OrderResult.Success(action())
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (failure: NegotiationFailure) {
          OrderResult.Error(failure.error)
        } catch (failure: FirebaseFunctionsException) {
          OrderResult.Error(
              when (failure.code) {
                FirebaseFunctionsException.Code.UNAUTHENTICATED -> OrderError.NotAuthenticated
                FirebaseFunctionsException.Code.PERMISSION_DENIED -> OrderError.PermissionDenied
                FirebaseFunctionsException.Code.NOT_FOUND -> OrderError.NotFound
                // The server deterministically refused the write; nothing remains uncertain.
                FirebaseFunctionsException.Code.INVALID_ARGUMENT,
                FirebaseFunctionsException.Code.FAILED_PRECONDITION -> OrderError.InvalidData
                else -> OrderError.Unknown
              }
          )
        } catch (failure: Exception) {
          OrderResult.Error(failure.toOrderError())
        }
    return if (user == currentUserId()) result else OrderResult.Error(OrderError.NotAuthenticated)
  }
}

internal interface NegotiationSource {
  suspend fun read(orderId: String): OrderNegotiation?

  suspend fun call(name: String, payload: Map<String, Any>)
}

private class NegotiationFailure(val error: OrderError) : Exception()

/** A read-only Firestore transaction returns a coherent server snapshot; offline reads fail. */
internal class FirebaseNegotiationSource(
    private val db: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val functions: FirebaseFunctions = FirebaseFunctions.getInstance("europe-west6"),
) : NegotiationSource {
  override suspend fun read(orderId: String): OrderNegotiation? =
      db.runTransaction { tx ->
            val orderDoc = tx.get(db.collection("orders").document(orderId))
            if (!orderDoc.exists()) return@runTransaction null
            val order =
                orderDoc.toFirestoreDocument().toOrder()
                    ?: throw NegotiationFailure(OrderError.InvalidData)
            val trip =
                tx.get(db.collection("trips").document(order.tripId)).toFirestoreDocument().toTrip()
                    ?: throw NegotiationFailure(OrderError.InvalidData)
            val offer = tx.get(db.collection("orderOffers").document(orderId)).data
            decodeNegotiation(order, trip, orderDoc.data?.get("agreedTerms") as? Map<*, *>, offer)
                ?: throw NegotiationFailure(OrderError.InvalidData)
          }
          .await()

  override suspend fun call(name: String, payload: Map<String, Any>) {
    functions.getHttpsCallable(name).call(payload).await()
  }
}

private val OFFER_FIELDS = setOf("revision", "proposerId", "feeCents", "location", "at", "status")
private val AGREEMENT_FIELDS =
    setOf("revision", "proposerId", "acceptedBy", "feeCents", "location", "at", "totalCents")

/** Firestore stores integers as Long; a fractional Double revision is malformed, not truncated. */
private fun Map<*, *>.revision(): Int? =
    (this["revision"] as? Long)?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()

/** Mirrors the #594 backend `validTerms`: integral fee, bounded location, positive timestamp. */
private fun Map<*, *>.terms(): OrderTerms? {
  val fee = (this["feeCents"] as? Long)?.takeIf { it in 0..Int.MAX_VALUE } ?: return null
  val location = (this["location"] as? String)?.takeIf { it.isValidChatText() } ?: return null
  val at = (this["at"] as? Timestamp)?.toInstant()?.takeIf { it.toEpochMilli() > 0 } ?: return null
  return OrderTerms(fee.toInt(), location, at)
}

/** Only the requester opens revision 0; afterwards either participant may propose. */
private fun validProposer(proposer: Any?, revision: Int, order: Order, trip: Trip) =
    proposer == order.requesterId || (revision > 0 && proposer == trip.ownerId)

/**
 * Maps only persisted agreement evidence; a legacy accepted order never fabricates an agreement.
 * Malformed offers or agreements are rejected rather than replaced by the initial order terms.
 */
internal fun decodeNegotiation(
    order: Order,
    trip: Trip,
    agreed: Map<*, *>?,
    stored: Map<*, *>?,
): OrderNegotiation? {
  if (
      order.tripId != trip.id ||
          order.requesterId.isBlank() ||
          trip.ownerId.isBlank() ||
          order.requesterId == trip.ownerId ||
          order.revision < 0
  )
      return null
  val persisted = stored?.let {
    val revision = it.revision() ?: return null
    if (
        it.keys != OFFER_FIELDS ||
            revision > order.revision ||
            it["status"] !in listOf("OPEN", "AGREED", "DECLINED") ||
            !validProposer(it["proposerId"], revision, order, trip)
    )
        return null
    val terms = it.terms() ?: return null
    if (revision < order.revision) {
      // An older offer is legitimate only while open: a requester edit superseded it, so the
      // edited order terms apply again.
      if (it["status"] != "OPEN") return null
      null
    } else OrderOffer(revision, it["proposerId"] as String, terms) to it["status"]
  }
  val (status, offer) =
      if (agreed != null) {
        val terms = agreed.terms() ?: return null
        val proposer = agreed["proposerId"]
        val acceptedBy = agreed["acceptedBy"]
        if (
            agreed.keys != AGREEMENT_FIELDS ||
                agreed.revision() != order.revision ||
                !validProposer(proposer, order.revision, order, trip) ||
                acceptedBy !=
                    (if (proposer == order.requesterId) trip.ownerId else order.requesterId) ||
                order.status !in
                    listOf(
                        OrderStatus.ACCEPTED,
                        OrderStatus.READY_FOR_HANDOFF,
                        OrderStatus.DELIVERED,
                        OrderStatus.CANCELLED,
                    ) ||
                terms.feeCents != order.commissionCents ||
                (agreed["totalCents"] as? Long) != order.totalCents
        )
            return null
        OfferStatus.AGREED to OrderOffer(order.revision, proposer as String, terms)
      } else {
        val status =
            when {
              order.status in listOf(OrderStatus.REJECTED, OrderStatus.CANCELLED) ->
                  OfferStatus.DECLINED
              order.status != OrderStatus.PENDING -> return null
              persisted != null && persisted.second != "OPEN" -> return null
              else -> OfferStatus.OPEN
            }
        val offer =
            persisted?.first
                ?: OrderOffer(
                    order.revision,
                    order.requesterId,
                    OrderTerms(order.commissionCents, trip.handoffLocation.name, trip.scheduledAt),
                )
        if (!offer.terms.location.isValidChatText() || offer.terms.at.toEpochMilli() <= 0)
            return null
        status to offer
      }
  return OrderNegotiation(order, trip, offer, status)
}
