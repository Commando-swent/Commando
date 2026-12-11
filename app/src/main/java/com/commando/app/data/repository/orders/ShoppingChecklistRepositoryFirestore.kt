package com.commando.app.data.repository.orders

// AI assistance: Claude Code; OpenAI Codex (#593 paid, store-grouped checklist); Claude Code
// (confirmed skips, #655).
import com.commando.app.data.repository.common.FirestoreFailure
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.data.repository.common.toFirestoreDocument
import com.commando.app.data.repository.common.toFirestoreFailure
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.data.repository.payments.PaymentFailure
import com.commando.app.data.repository.payments.toPayment
import com.commando.app.data.repository.payments.withSettlement
import com.commando.app.model.Order
import com.commando.app.model.OrderStatus
import com.commando.app.model.PaidShoppingOrder
import com.commando.app.model.PaymentStatus
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.ShoppingChecklistLine
import com.commando.app.model.buildShoppingChecklist
import com.commando.app.model.lineIdentity
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import java.io.IOException
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await

/** Reads trusted paid-order data and delegates atomic progress writes to the callable backend. */
class ShoppingChecklistRepositoryFirestore(
    private val currentUserId: () -> String?,
    firestore: FirebaseFirestore? = null,
    functions: FirebaseFunctions? = null,
    private val clock: Clock = Clock.systemUTC(),
) : ShoppingChecklistRepository {
  // Resolved on first use, so building the app graph needs no initialized FirebaseApp.
  private val db by lazy { firestore ?: FirebaseFirestore.getInstance() }
  private val callables by lazy { functions ?: FirebaseFunctions.getInstance("europe-west6") }

  override suspend fun getChecklist(tripId: String, orders: List<Order>) =
      session(tripId) {
        try {
          val progress = readProgress(tripId)
          val paid = coroutineScope {
            orders
                .filter { it.tripId == tripId && it.status == OrderStatus.ACCEPTED }
                .map { order -> async { readPaidOrder(order) } }
                .awaitAll()
                .filterNotNull()
          }
          RepositoryResult.Success(buildShoppingChecklist(tripId, paid, progress, clock.instant()))
        } catch (_: PaymentFailure) {
          // Fails closed: a corrupt payment, settlement or replacement could show unpaid or
          // wrong items, and skipping its order would silently hide items its requester paid.
          RepositoryResult.Error(OrderError.InvalidData)
        }
      }

  override suspend fun setPurchased(
      tripId: String,
      item: ShoppingChecklistItem,
      purchased: Boolean,
      operationId: String,
  ) =
      session(tripId) {
        // The callable validates the intent; an invalid one fails as INVALID_ARGUMENT.
        try {
          val response =
              callables
                  .getHttpsCallable("setShoppingChecklistPurchased")
                  .call(
                      mapOf(
                          "tripId" to tripId,
                          "productId" to item.productId,
                          "purchased" to purchased,
                          "operationId" to operationId,
                          "lines" to
                              item.lines.map {
                                mapOf("orderId" to it.orderId, "expectedVersion" to it.version)
                              },
                      )
                  )
                  .await()
                  .getData() as? Map<*, *>
          val versions = response?.get("resultVersions") as? Map<*, *>
          // Every sent line must come back with its new version, keyed by order ID.
          val byOrder =
              item.lines.associate { line ->
                line.orderId to
                    ((versions?.get(line.orderId) as? Number)?.toLong()
                        ?: return@session RepositoryResult.Error(OrderError.InvalidData))
              }
          RepositoryResult.Success(byOrder)
        } catch (failure: FirebaseFunctionsException) {
          RepositoryResult.Error(failure.toOrderError())
        }
      }

  private suspend fun readPaidOrder(order: Order): PaidShoppingOrder? {
    val paymentSnapshot = db.collection("payments").document(order.id).get(Source.SERVER).await()
    if (!paymentSnapshot.exists()) return null
    var payment = paymentSnapshot.toFirestoreDocument().toPayment()
    if (payment.provider != "stripe" || payment.status != PaymentStatus.CONFIRMED) return null
    val settlement = db.collection("orderSettlements").document(order.id).get(Source.SERVER).await()
    payment =
        payment.withSettlement(order, settlement.takeIf { it.exists() }?.toFirestoreDocument())
    val replacements =
        db.collection("orders")
            .document(order.id)
            .collection("replacementProposals")
            .get(Source.SERVER)
            .await()
            .documents
            // An unreadable proposal fails the load: dropping it shows a line the callable refuses.
            .map { it.toReplacementProposal() ?: throw PaymentFailure(PaymentError.INVALID_DATA) }
            .associateBy { it.productId }
    val skipped =
        db.collection("orders")
            .document(order.id)
            .collection("skippedItems")
            .get(Source.SERVER)
            .await()
            .documents
            // As for proposals, an unreadable skip fails the load.
            .map { it.getString("productId") ?: throw PaymentFailure(PaymentError.INVALID_DATA) }
            .toSet()
    return PaidShoppingOrder(order, payment, replacements, skipped)
  }

  private suspend fun readProgress(
      tripId: String
  ): Map<String, Map<String, ShoppingChecklistLine>> =
      lineGroups(tripId).get(Source.SERVER).await().documents.mapNotNull(::decodeProgress).toMap()

  // Only the callable writes progress (the rules deny clients), so keys are not re-derived here.
  private fun decodeProgress(
      document: DocumentSnapshot
  ): Pair<String, Map<String, ShoppingChecklistLine>>? {
    val productId = document.getString("productId") ?: return null
    val raw = document.get("lines") as? Map<*, *> ?: return null
    val lines =
        raw.values
            .mapNotNull { value ->
              val fields = value as? Map<*, *> ?: return@mapNotNull null
              val orderId = fields["orderId"] as? String ?: return@mapNotNull null
              val purchased = fields["purchased"] as? Boolean ?: return@mapNotNull null
              val version =
                  (fields["version"] as? Number)?.toLong()?.takeIf { it > 0 }
                      ?: return@mapNotNull null
              val updatedAt =
                  (fields["updatedAt"] as? Timestamp)?.let {
                    Instant.ofEpochSecond(it.seconds, it.nanoseconds.toLong())
                  }
              lineIdentity(orderId, productId) to
                  ShoppingChecklistLine(orderId, quantity = 0, purchased, version, updatedAt)
            }
            .toMap()
    return productId to lines
  }

  private fun lineGroups(tripId: String) =
      db.collection(COLLECTION).document(tripId).collection(LINE_GROUPS)

  private suspend fun <T> session(
      tripId: String,
      action: suspend () -> OrderResult<T>,
  ): OrderResult<T> {
    currentCoroutineContext().ensureActive()
    val uid =
        currentUserId()?.takeIf { it.isNotBlank() }
            ?: return RepositoryResult.Error(OrderError.NotAuthenticated)
    if (!tripId.isDocumentId()) return RepositoryResult.Error(OrderError.InvalidData)
    val result =
        try {
          action()
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (exception: Exception) {
          val failure = exception.toFirestoreFailure()
          RepositoryResult.Error(
              if (failure == FirestoreFailure.NETWORK_UNAVAILABLE) OrderError.NetworkError
              else failure.toOrderError()
          )
        }
    currentCoroutineContext().ensureActive()
    return if (currentUserId() == uid) result
    else RepositoryResult.Error(OrderError.NotAuthenticated)
  }

  private companion object {
    const val COLLECTION = "shoppingChecklists"
    const val LINE_GROUPS = "lineGroups"
  }
}

/** Lowercase hex SHA-256 of [productId]; the rules recompute it to bind each document to its ID. */
internal fun documentKey(productId: String): String =
    MessageDigest.getInstance("SHA-256").digest(productId.toByteArray()).joinToString("") {
      "%02x".format(it)
    }

/** A lost connection surfaces as INTERNAL wrapping the IOException, so it is checked first. */
private fun FirebaseFunctionsException.toOrderError(): OrderError =
    if (cause is IOException) OrderError.NetworkError
    else
        when (code) {
          FirebaseFunctionsException.Code.UNAVAILABLE,
          FirebaseFunctionsException.Code.DEADLINE_EXCEEDED -> OrderError.NetworkError
          FirebaseFunctionsException.Code.UNAUTHENTICATED -> OrderError.NotAuthenticated
          FirebaseFunctionsException.Code.PERMISSION_DENIED -> OrderError.PermissionDenied
          FirebaseFunctionsException.Code.INVALID_ARGUMENT,
          FirebaseFunctionsException.Code.FAILED_PRECONDITION -> OrderError.InvalidData
          else -> OrderError.Unknown
        }
