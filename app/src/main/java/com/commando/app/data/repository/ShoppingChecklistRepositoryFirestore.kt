package com.commando.app.data.repository

// AI assistance: Claude Code.
// AI assistance: Claude Code, sign-out write gate (#542), never queued offline (#621).
import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.model.ShoppingChecklistItem
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await

/**
 * Stores one document per checked product in `shoppingChecklists/{tripId}/items/{key}`, with the
 * `productId`, the checked `quantity` and `updatedAt`; unchecking deletes it. One document per
 * product keeps the progress unbounded like the aggregation. The key is the SHA-256 of the product
 * ID, so any ID the order rules accept (even with '/' or over 1500 bytes) gets a valid document ID.
 * The rules allow only the owner of `trips/{tripId}`. [currentUserId] is the session-bound
 * identity, e.g. from SessionOrderViewModel. A save is a transaction, so Firestore never queues it
 * offline: it fails with [OrderError.NetworkError] instead (#621).
 */
class ShoppingChecklistRepositoryFirestore(
    private val currentUserId: () -> String?,
    private val instance: FirebaseFirestore? = null,
    private val writes: FirestoreWriteGate = FirestoreWriteGate.process,
) : ShoppingChecklistRepository {
  private val firestore: FirebaseFirestore
    get() = instance ?: FirebaseFirestore.getInstance()

  private fun items(tripId: String) =
      firestore.collection(COLLECTION).document(tripId).collection(ITEMS_COLLECTION)

  override suspend fun getPurchasedQuantities(tripId: String) =
      session(tripId) {
        val documents = items(tripId).get(Source.SERVER).await().documents
        // Documents written outside the app bypass the rules, so malformed ones are skipped.
        val quantities = documents.mapNotNull { document ->
          val productId = document.get(PRODUCT_ID_FIELD) as? String
          val quantity = (document.get(QUANTITY_FIELD) as? Long)?.takeIf { it > 0 }
          if (productId != null && quantity != null) productId to quantity else null
        }
        OrderResult.Success(quantities.toMap())
      }

  override suspend fun setPurchased(
      tripId: String,
      item: ShoppingChecklistItem,
      purchased: Boolean,
  ) =
      session(tripId) {
        if (item.productId.isBlank() || item.requiredQuantity <= 0) {
          return@session OrderResult.Error(OrderError.InvalidData)
        }
        val document = items(tripId).document(documentKey(item.productId))
        val data =
            mapOf(
                PRODUCT_ID_FIELD to item.productId,
                QUANTITY_FIELD to item.requiredQuantity,
                UPDATED_AT_FIELD to FieldValue.serverTimestamp(),
            )
        writes
            .enqueue {
              firestore.runTransaction { transaction ->
                // Deleting a missing document succeeds, so unchecking before any save is a no-op.
                if (purchased) transaction.set(document, data) else transaction.delete(document)
              }
            }
            .await()
        OrderResult.Success(Unit)
      }

  private suspend fun <T> session(
      tripId: String,
      action: suspend () -> OrderResult<T>,
  ): OrderResult<T> {
    currentCoroutineContext().ensureActive()
    val uid =
        currentUserId()?.takeIf { it.isNotBlank() }
            ?: return OrderResult.Error(OrderError.NotAuthenticated)
    if (!tripId.isDocumentId()) return OrderResult.Error(OrderError.InvalidData)
    val result =
        try {
          action()
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (exception: Exception) {
          val failure = exception.toFirestoreFailure()
          OrderResult.Error(
              if (failure == FirestoreFailure.NETWORK_UNAVAILABLE) OrderError.NetworkError
              else failure.toOrderError()
          )
        }
    currentCoroutineContext().ensureActive()
    return if (currentUserId() == uid) result else OrderResult.Error(OrderError.NotAuthenticated)
  }

  private companion object {
    const val COLLECTION = "shoppingChecklists"
    const val ITEMS_COLLECTION = "items"
    const val PRODUCT_ID_FIELD = "productId"
    const val QUANTITY_FIELD = "quantity"
    const val UPDATED_AT_FIELD = "updatedAt"
  }
}

/** Lowercase hex SHA-256 of [productId]; the rules recompute it to bind each document to its ID. */
internal fun documentKey(productId: String): String =
    MessageDigest.getInstance("SHA-256").digest(productId.toByteArray()).joinToString("") {
      "%02x".format(it)
    }
