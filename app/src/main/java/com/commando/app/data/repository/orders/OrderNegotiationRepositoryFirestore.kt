package com.commando.app.data.repository.orders

// AI assistance: OpenAI Codex. Reuses the trusted #585 negotiation transactions.
// Claude Code aligned decoding and callable errors with #594 after review.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.data.repository.common.toFirestoreDocument
import com.commando.app.data.repository.trips.toTrip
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
          return RepositoryResult.Error(OrderError.InvalidData)
        }
    if (terms.feeCents < 0 || !terms.location.isValidChatText() || millis <= 0)
        return RepositoryResult.Error(OrderError.InvalidData)
    return mutate(
        orderId,
        operationId,
        expectedRevision,
        "proposeOrderTerms",
        // #594: proposing creates revision + 1, so the last Int revision can only be answered.
        maxRevision = Int.MAX_VALUE - 1,
        payload =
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
          maxRevision = Int.MAX_VALUE,
          payload = mapOf("decision" to decision.name),
      )

  private suspend fun mutate(
      orderId: String,
      operationId: String,
      revision: Int,
      name: String,
      maxRevision: Int,
      payload: Map<String, Any>,
  ): OrderResult<OrderNegotiation> =
      guarded(orderId) {
        if (!operationId.isDocumentId() || revision !in 0..maxRevision)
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
        // Replays return the CURRENT aggregate, never a stored acknowledgement.
        confirmedRead(orderId)
      }

  /**
   * The callable succeeded, so the write may be committed: a failed reload must stay uncertain and
   * keep the operation identity instead of looking like a definitive rejection.
   */
  private suspend fun confirmedRead(orderId: String): OrderNegotiation =
      try {
        read(orderId)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failure: NegotiationFailure) {
        if (failure.error == OrderError.NotAuthenticated) throw failure
        throw NegotiationFailure(OrderError.Unknown)
      } catch (_: Exception) {
        throw NegotiationFailure(OrderError.Unknown)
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
        return RepositoryResult.Error(OrderError.NotAuthenticated)
    if (!orderId.isDocumentId()) return RepositoryResult.Error(OrderError.InvalidData)
    val result =
        try {
          RepositoryResult.Success(action())
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (failure: NegotiationFailure) {
          RepositoryResult.Error(failure.error)
        } catch (failure: FirebaseFunctionsException) {
          RepositoryResult.Error(
              when (failure.code) {
                FirebaseFunctionsException.Code.UNAUTHENTICATED -> OrderError.NotAuthenticated
                FirebaseFunctionsException.Code.PERMISSION_DENIED -> OrderError.PermissionDenied
                FirebaseFunctionsException.Code.NOT_FOUND -> OrderError.NotFound
                // The server deterministically refused the write; nothing remains uncertain.
                FirebaseFunctionsException.Code.INVALID_ARGUMENT,
                FirebaseFunctionsException.Code.FAILED_PRECONDITION -> OrderError.InvalidData
                FirebaseFunctionsException.Code.RESOURCE_EXHAUSTED -> OrderError.TripFull
                else -> OrderError.Unknown
              }
          )
        } catch (failure: Exception) {
          RepositoryResult.Error(failure.toOrderError())
        }
    return if (user == currentUserId()) result
    else RepositoryResult.Error(OrderError.NotAuthenticated)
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
            decodeNegotiation(order, trip, orderDoc.data?.agreedTermsField(), offer)
                ?: throw NegotiationFailure(OrderError.InvalidData)
          }
          .await()

  override suspend fun call(name: String, payload: Map<String, Any>) {
    functions.getHttpsCallable(name).call(payload).await()
  }
}

/** Stands for a field that is present with a null value, which a missing field must not hide. */
private val NULL_FIELD = Any()

/** #594 rejects a pending order whenever `agreedTerms` exists, even if null or malformed. */
internal fun Map<String, Any?>.agreedTermsField(): Any? =
    if (containsKey("agreedTerms")) this["agreedTerms"] ?: NULL_FIELD else null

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

/** Result of reading `orderOffers/{orderId}` against the order's current revision. */
private sealed interface StoredOffer {
  /** Malformed or impossible document: the whole aggregate fails closed. */
  data object Invalid : StoredOffer

  /** No offer, or a valid open offer superseded by a requester edit: initial terms apply. */
  data object None : StoredOffer

  data class Current(val offer: OrderOffer, val status: Any?) : StoredOffer
}

private val SETTLED_ORDER_STATUSES =
    listOf(
        OrderStatus.ACCEPTED,
        OrderStatus.READY_FOR_HANDOFF,
        OrderStatus.DELIVERED,
        OrderStatus.CANCELLED,
    )

private fun participantsCoherent(order: Order, trip: Trip) =
    order.tripId == trip.id &&
        order.requesterId.isNotBlank() &&
        trip.ownerId.isNotBlank() &&
        order.requesterId != trip.ownerId &&
        order.revision >= 0

private fun decodeStoredOffer(stored: Map<*, *>?, order: Order, trip: Trip): StoredOffer {
  if (stored == null) return StoredOffer.None
  val revision = stored.revision() ?: return StoredOffer.Invalid
  val terms = stored.terms() ?: return StoredOffer.Invalid
  val status = stored["status"]
  val invalid =
      stored.keys != OFFER_FIELDS ||
          revision > order.revision ||
          status !in listOf("OPEN", "AGREED", "DECLINED") ||
          !validProposer(stored["proposerId"], revision, order, trip)
  return when {
    invalid -> StoredOffer.Invalid
    revision == order.revision ->
        StoredOffer.Current(OrderOffer(revision, stored["proposerId"] as String, terms), status)
    // An older offer is legitimate only while open: a requester edit superseded it.
    status == "OPEN" -> StoredOffer.None
    else -> StoredOffer.Invalid
  }
}

/** Mirrors the #594 backend `frozenAgreement`, without the expiry check for past handoffs. */
private fun decodeAgreement(agreed: Map<*, *>, order: Order, trip: Trip): OrderOffer? {
  val terms = agreed.terms() ?: return null
  val proposer = agreed["proposerId"]
  val otherParticipant = if (proposer == order.requesterId) trip.ownerId else order.requesterId
  val valid =
      agreed.keys == AGREEMENT_FIELDS &&
          agreed.revision() == order.revision &&
          validProposer(proposer, order.revision, order, trip) &&
          agreed["acceptedBy"] == otherParticipant &&
          order.status in SETTLED_ORDER_STATUSES &&
          terms.feeCents == order.commissionCents &&
          (agreed["totalCents"] as? Long) == order.totalCents
  return if (valid) OrderOffer(order.revision, proposer as String, terms) else null
}

/** An order without agreement is open while pending, declined once closed, else malformed. */
private fun unsettledOffer(
    order: Order,
    trip: Trip,
    current: StoredOffer.Current?,
): Pair<OfferStatus, OrderOffer>? {
  val status =
      when {
        order.status in listOf(OrderStatus.REJECTED, OrderStatus.CANCELLED) -> OfferStatus.DECLINED
        order.status == OrderStatus.PENDING && (current == null || current.status == "OPEN") ->
            OfferStatus.OPEN
        else -> return null
      }
  val offer =
      current?.offer
          ?: OrderOffer(
              order.revision,
              order.requesterId,
              OrderTerms(
                  order.commissionCents,
                  trip.handoffLocation.name,
                  trip.returnAt ?: trip.scheduledAt,
              ),
          )
  val validTerms = offer.terms.location.isValidChatText() && offer.terms.at.toEpochMilli() > 0
  return if (validTerms) status to offer else null
}

/**
 * Maps only persisted agreement evidence; a legacy accepted order never fabricates an agreement.
 * Malformed offers or agreements are rejected rather than replaced by the initial order terms.
 * [agreed] is the raw `agreedTerms` field: null only when the field is absent.
 */
internal fun decodeNegotiation(
    order: Order,
    trip: Trip,
    agreed: Any?,
    stored: Map<*, *>?,
): OrderNegotiation? {
  if (!participantsCoherent(order, trip)) return null
  val current =
      when (val decoded = decodeStoredOffer(stored, order, trip)) {
        StoredOffer.Invalid -> return null
        StoredOffer.None -> null
        is StoredOffer.Current -> decoded
      }
  val (status, offer) =
      if (agreed == null) unsettledOffer(order, trip, current) ?: return null
      else {
        // A present `agreedTerms` that is not a valid map is malformed, never an absent field.
        val agreement = (agreed as? Map<*, *>)?.let { decodeAgreement(it, order, trip) }
        OfferStatus.AGREED to (agreement ?: return null)
      }
  return OrderNegotiation(order, trip, offer, status)
}
