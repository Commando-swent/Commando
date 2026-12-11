package com.commando.app.data.repository.orders

// AI assistance: OpenAI Codex (online-only atomic receipts and cancellation/session guards).

import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.data.repository.common.requireServerConfirmation
import com.commando.app.data.repository.common.runFirestoreOperation
import com.commando.app.model.isValidProductPhoto
import com.google.firebase.Timestamp
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await

/** Receipt documents share the existing photo limit and write gate; rules authorize every order. */
class ReceiptRepositoryFirestore(
    private val currentUserId: () -> String?,
    private val firestore: () -> FirebaseFirestore = FirebaseFirestore::getInstance,
    private val writes: FirestoreWriteGate = FirestoreWriteGate.process,
) : ReceiptRepository {
  private fun receipt(database: FirebaseFirestore, orderId: String) =
      database.collection("orders").document(orderId).collection("receipts").document("current")

  override suspend fun load(orderId: String): OrderResult<ByteArray?> =
      session(orderId.isDocumentId()) {
        val saved = receipt(firestore(), orderId).get(Source.SERVER).await()
        saved.metadata.requireServerConfirmation()
        if (!saved.exists()) null
        else {
          val bytes = saved.getBlob("photo")?.toBytes()
          if (
              saved.data?.keys != setOf("tripId", "photo", "updatedAt") ||
                  saved.getString("tripId")?.isDocumentId() != true ||
                  saved.get("updatedAt") !is Timestamp ||
                  bytes?.isValidProductPhoto() != true
          )
              throw FirebaseFirestoreException(
                  "Malformed receipt",
                  FirebaseFirestoreException.Code.DATA_LOSS,
              )
          bytes
        }
      }

  override suspend fun save(tripId: String, orderIds: List<String>, photo: ByteArray) =
      session(
          tripId.isDocumentId() &&
              orderIds.size in 1..MAX_RECEIPT_ORDERS &&
              orderIds.distinct().size == orderIds.size &&
              orderIds.all { it.isDocumentId() } &&
              photo.isValidProductPhoto()
      ) { uid ->
        val database = firestore()
        val fields =
            mapOf(
                "tripId" to tripId,
                "photo" to Blob.fromBytes(photo.copyOf()),
                "updatedAt" to FieldValue.serverTimestamp(),
            )
        val caller = currentCoroutineContext()
        fun guard() {
          caller.ensureActive()
          check(currentUserId() == uid) { "The receipt session ended" }
        }
        writes
            .enqueue {
              guard()
              database.runTransaction { transaction ->
                guard()
                // Read before staging: transactions require the server and never queue offline.
                orderIds.forEach { transaction.get(database.collection("orders").document(it)) }
                writes.enqueue {
                  guard()
                  orderIds.forEach { transaction.set(receipt(database, it), fields) }
                  guard()
                }
                Unit
              }
            }
            .await()
        Unit
      }

  private suspend fun <T> session(valid: Boolean, action: suspend (String) -> T): OrderResult<T> {
    currentCoroutineContext().ensureActive()
    val uid =
        currentUserId()?.takeUnless(String::isBlank)
            ?: return RepositoryResult.Error(OrderError.NotAuthenticated)
    if (!valid) return RepositoryResult.Error(OrderError.InvalidData)
    val result =
        runFirestoreOperation(
            onFailure = { RepositoryResult.Error(it.toOrderError()) },
            operation = { RepositoryResult.Success(action(uid)) },
        )
    currentCoroutineContext().ensureActive()
    return if (currentUserId() == uid) result
    else RepositoryResult.Error(OrderError.NotAuthenticated)
  }
}
