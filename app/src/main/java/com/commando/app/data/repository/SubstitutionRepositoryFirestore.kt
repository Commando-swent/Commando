package com.commando.app.data.repository

// AI assistance: Claude Code.
import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.model.SubstitutionPreference
import com.commando.app.model.isValidProductPhoto
import com.commando.app.model.isValidReplacement
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await

/** Firestore [SubstitutionRepository] under `orders/{orderId}`; see ORDERS_FIRESTORE.md (#490). */
class SubstitutionRepositoryFirestore(
    private val currentUserId: () -> String?,
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val writes: FirestoreWriteGate = FirestoreWriteGate.process,
) : SubstitutionRepository {
  private fun order(orderId: String) = firestore.collection(ORDERS).document(orderId)

  private fun itemDocument(orderId: String, collection: String, documentId: String) =
      order(orderId).collection(collection).document(documentId)

  private fun photoDocument(orderId: String, prefix: String, productId: String) =
      itemDocument(orderId, PHOTOS, prefix + documentKey(productId))

  private fun photoData(productId: String, photo: ByteArray) =
      mapOf(
          PRODUCT_ID to productId,
          PHOTO to Blob.fromBytes(photo),
          UPDATED_AT to FieldValue.serverTimestamp(),
      )

  override suspend fun getPreferences(orderId: String) =
      session(orderId) {
        val documents = order(orderId).collection(PREFERENCES).get(Source.SERVER).await().documents
        // Documents written outside the app bypass the rules, so malformed ones are skipped.
        documents
            .mapNotNull { document ->
              val productId = document.get(PRODUCT_ID) as? String
              val preference =
                  SubstitutionPreference.entries.firstOrNull { it.name == document.get(PREFERENCE) }
              if (productId != null && preference != null) productId to preference else null
            }
            .toMap()
      }

  override suspend fun setPreference(
      orderId: String,
      productId: String,
      preference: SubstitutionPreference,
  ) =
      session(orderId, productId) {
        val data =
            mapOf(
                PRODUCT_ID to productId,
                PREFERENCE to preference.name,
                UPDATED_AT to FieldValue.serverTimestamp(),
            )
        writes
            .enqueue { itemDocument(orderId, PREFERENCES, documentKey(productId)).set(data) }
            .await()
        Unit
      }

  override suspend fun saveReferencePhoto(orderId: String, productId: String, photo: ByteArray) =
      session(orderId, productId, photo.isValidProductPhoto()) {
        writes
            .enqueue {
              photoDocument(orderId, REFERENCE_PHOTO_PREFIX, productId)
                  .set(photoData(productId, photo))
            }
            .await()
        Unit
      }

  override suspend fun loadReferencePhoto(orderId: String, productId: String) =
      loadPhoto(orderId, REFERENCE_PHOTO_PREFIX, productId)

  override suspend fun proposeReplacement(
      orderId: String,
      productId: String,
      name: String,
      unitPriceCents: Int,
      photo: ByteArray,
  ) =
      session(
          orderId,
          productId,
          photo.isValidProductPhoto() && isValidReplacement(name.trim(), unitPriceCents),
      ) {
        val proposal =
            mapOf(
                PRODUCT_ID to productId,
                NAME to name.trim(),
                UNIT_PRICE_CENTS to unitPriceCents,
                RESPONSE to PENDING_RESPONSE,
                PROPOSED_AT to FieldValue.serverTimestamp(),
            )
        // One batch: the rules accept the replacement photo and its proposal only together.
        writes
            .enqueue {
              firestore
                  .batch()
                  .set(
                      photoDocument(orderId, REPLACEMENT_PHOTO_PREFIX, productId),
                      photoData(productId, photo),
                  )
                  .set(itemDocument(orderId, PROPOSALS, documentKey(productId)), proposal)
                  .commit()
            }
            .await()
        Unit
      }

  override suspend fun loadReplacementPhoto(orderId: String, productId: String) =
      loadPhoto(orderId, REPLACEMENT_PHOTO_PREFIX, productId)

  /** Participant read of the [prefix] photo of [productId]; null when none is stored. */
  private suspend fun loadPhoto(orderId: String, prefix: String, productId: String) =
      session(orderId, productId) {
        photoDocument(orderId, prefix, productId)
            .get(Source.SERVER)
            .await()
            .getBlob(PHOTO)
            ?.toBytes()
      }

  /**
   * Validates the arguments, runs [operation] and discards its result if the session changed
   * meanwhile. [valid] carries the method-specific argument checks.
   */
  private suspend fun <T> session(
      orderId: String,
      productId: String? = null,
      valid: Boolean = true,
      operation: suspend () -> T,
  ): OrderResult<T> {
    currentCoroutineContext().ensureActive()
    val uid =
        currentUserId()?.takeIf { it.isNotBlank() }
            ?: return OrderResult.Error(OrderError.NotAuthenticated)
    if (!orderId.isDocumentId() || productId?.isBlank() == true || !valid) {
      return OrderResult.Error(OrderError.InvalidData)
    }
    val result =
        runFirestoreOperation(
            onFailure = { OrderResult.Error(it.toOrderError()) },
            operation = { OrderResult.Success(operation()) },
        )
    currentCoroutineContext().ensureActive()
    return if (currentUserId() == uid) result else OrderResult.Error(OrderError.NotAuthenticated)
  }
}

private const val ORDERS = "orders"
private const val PREFERENCES = "substitutionPreferences"
private const val PHOTOS = "productPhotos"
private const val REFERENCE_PHOTO_PREFIX = "REFERENCE_"
private const val REPLACEMENT_PHOTO_PREFIX = "REPLACEMENT_"
private const val PROPOSALS = "replacementProposals"
private const val PRODUCT_ID = "productId"
private const val PREFERENCE = "preference"
private const val PHOTO = "photo"
private const val UPDATED_AT = "updatedAt"
private const val NAME = "name"
private const val UNIT_PRICE_CENTS = "unitPriceCents"
private const val RESPONSE = "response"
private const val PROPOSED_AT = "proposedAt"
private const val PENDING_RESPONSE = "PENDING"
