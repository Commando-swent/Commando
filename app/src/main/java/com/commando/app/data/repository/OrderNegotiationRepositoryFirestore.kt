package com.commando.app.data.repository

// AI assistance: OpenAI Codex. Reuses the order/trip codecs and the trusted transaction.
import com.commando.app.model.OfferStatus
import com.commando.app.model.OrderDecision
import com.commando.app.model.OrderNegotiation
import com.commando.app.model.OrderOffer
import com.commando.app.model.OrderTerms
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/** Loads a consistent negotiation snapshot; only authenticated callables mutate terms. */
internal class OrderNegotiationRepositoryFirestore(
    private val identity: () -> String?,
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val functions: FirebaseFunctions = FirebaseFunctions.getInstance("europe-west6"),
) : OrderNegotiationRepository {
  private val user = identity()

  override suspend fun get(orderId: String): OrderResult<OrderNegotiation> =
      guarded(orderId) { read(orderId) }

  override suspend fun propose(
      orderId: String,
      operationId: String,
      expectedRevision: Int,
      terms: OrderTerms,
  ) =
      transact(
          "proposeOrderTerms",
          orderId,
          operationId,
          expectedRevision,
          mapOf(
              "terms" to
                  mapOf(
                      "feeCents" to terms.feeCents,
                      "location" to terms.location,
                      "atMillis" to terms.at.toEpochMilli(),
                  )
          ),
      )

  override suspend fun respond(
      orderId: String,
      operationId: String,
      expectedRevision: Int,
      decision: OrderDecision,
  ) =
      transact(
          "respondToOrderTerms",
          orderId,
          operationId,
          expectedRevision,
          mapOf("decision" to decision.name),
      )

  private suspend fun transact(
      name: String,
      orderId: String,
      operationId: String,
      revision: Int,
      action: Map<String, Any>,
  ) =
      guarded(orderId) {
        functions
            .getHttpsCallable(name)
            .call(
                action +
                    mapOf(
                        "orderId" to orderId,
                        "operationId" to operationId,
                        "expectedRevision" to revision,
                    )
            )
            .await()
        if (identity() != user) return@guarded OrderResult.Error(OrderError.NotAuthenticated)
        read(orderId)
      }

  private suspend fun read(orderId: String): OrderResult<OrderNegotiation> =
      firestore
          .runTransaction { tx ->
            val order =
                tx.get(firestore.collection("orders").document(orderId))
                    .takeIf { it.exists() }
                    ?.toFirestoreDocument()
                    ?.toOrder() ?: return@runTransaction OrderResult.Error(OrderError.NotFound)
            val trip =
                tx.get(firestore.collection("trips").document(order.tripId))
                    .takeIf { it.exists() }
                    ?.toFirestoreDocument()
                    ?.toTrip() ?: return@runTransaction OrderResult.Error(OrderError.InvalidData)
            val stored = tx.get(firestore.collection("orderOffers").document(orderId))
            val matches = stored.getLong("revision") == order.revision.toLong()
            val offer =
                if (!matches) {
                  OrderOffer(
                      order.revision,
                      order.requesterId,
                      OrderTerms(
                          order.commissionCents,
                          trip.handoffLocation.name,
                          trip.scheduledAt,
                      ),
                  )
                } else {
                  val fee =
                      stored.getLong("feeCents")?.takeIf { it in 0..Int.MAX_VALUE.toLong() }
                          ?: return@runTransaction OrderResult.Error(OrderError.InvalidData)
                  val proposer =
                      stored.getString("proposerId")
                          ?: return@runTransaction OrderResult.Error(OrderError.InvalidData)
                  val location =
                      stored.getString("location")
                          ?: return@runTransaction OrderResult.Error(OrderError.InvalidData)
                  val at =
                      stored.getTimestamp("at")
                          ?: return@runTransaction OrderResult.Error(OrderError.InvalidData)
                  OrderOffer(
                      order.revision,
                      proposer,
                      OrderTerms(fee.toInt(), location, at.instant()),
                  )
                }
            val status =
                if (matches)
                    OfferStatus.entries.firstOrNull { it.name == stored.getString("status") }
                        ?: return@runTransaction OrderResult.Error(OrderError.InvalidData)
                else OfferStatus.OPEN
            OrderResult.Success(OrderNegotiation(order, trip, offer, status))
          }
          .await()

  private suspend fun guarded(
      orderId: String,
      request: suspend () -> OrderResult<OrderNegotiation>,
  ): OrderResult<OrderNegotiation> {
    if (user == null || identity() != user) return OrderResult.Error(OrderError.NotAuthenticated)
    if (!orderId.isDocumentId()) return OrderResult.Error(OrderError.InvalidData)
    val result =
        try {
          request()
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (failure: FirebaseFunctionsException) {
          OrderResult.Error(
              when (failure.code) {
                FirebaseFunctionsException.Code.NOT_FOUND -> OrderError.NotFound
                FirebaseFunctionsException.Code.UNAUTHENTICATED -> OrderError.NotAuthenticated
                FirebaseFunctionsException.Code.PERMISSION_DENIED -> OrderError.PermissionDenied
                FirebaseFunctionsException.Code.INVALID_ARGUMENT -> OrderError.InvalidData
                FirebaseFunctionsException.Code.ABORTED,
                FirebaseFunctionsException.Code.FAILED_PRECONDITION ->
                    when (val latest = get(orderId)) {
                      is OrderResult.Success -> OrderError.AlreadyDecided(latest.data.order)
                      is OrderResult.Error -> latest.error
                    }
                else -> OrderError.NetworkError
              }
          )
        } catch (failure: Exception) {
          OrderResult.Error(failure.toFirestoreFailure().toOrderError())
        }
    return if (identity() == user) result else OrderResult.Error(OrderError.NotAuthenticated)
  }

  private fun Timestamp.instant() = Instant.ofEpochSecond(seconds, nanoseconds.toLong())
}
