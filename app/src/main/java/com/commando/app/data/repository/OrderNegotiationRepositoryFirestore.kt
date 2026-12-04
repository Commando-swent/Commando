package com.commando.app.data.repository

// AI assistance: OpenAI Codex. Reuses the trusted #585 negotiation transactions.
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
                FirebaseFunctionsException.Code.INVALID_ARGUMENT -> OrderError.InvalidData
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

/**
 * Maps only persisted agreement evidence; a legacy accepted order never fabricates an agreement.
 */
internal fun decodeNegotiation(
    order: Order,
    trip: Trip,
    agreed: Map<*, *>?,
    stored: Map<*, *>?,
): OrderNegotiation? {
  val matching = stored?.takeIf { (it["revision"] as? Number)?.toLong() == order.revision.toLong() }
  val fields = agreed ?: matching
  val terms =
      if (fields == null)
          OrderTerms(order.commissionCents, trip.handoffLocation.name, trip.scheduledAt)
      else
          OrderTerms(
              (fields["feeCents"] as? Long)?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()
                  ?: return null,
              fields["location"] as? String ?: return null,
              (fields["at"] as? Timestamp)?.toInstant() ?: return null,
          )
  val proposer =
      if (fields == null) order.requesterId else fields["proposerId"] as? String ?: return null
  if (
      order.tripId != trip.id ||
          terms.location.isBlank() ||
          terms.location.length > MAX_CHAT_TEXT_LENGTH ||
          (order.revision == 0 && proposer != order.requesterId) ||
          proposer !in listOf(order.requesterId, trip.ownerId) ||
          order.requesterId == trip.ownerId
  )
      return null
  val status =
      when {
        agreed != null -> {
          val acceptedBy = agreed["acceptedBy"]
          if (
              (agreed["revision"] as? Long) != order.revision.toLong() ||
                  acceptedBy !in listOf(order.requesterId, trip.ownerId) ||
                  acceptedBy == proposer ||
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
          OfferStatus.AGREED
        }
        order.status in listOf(OrderStatus.REJECTED, OrderStatus.CANCELLED) -> OfferStatus.DECLINED
        order.status != OrderStatus.PENDING || (matching != null && matching["status"] != "OPEN") ->
            return null
        else -> OfferStatus.OPEN
      }
  return OrderNegotiation(order, trip, OrderOffer(order.revision, proposer, terms), status)
}
