package com.commando.app.data.repository.orders

// AI assistance: Claude Code; online-only proposals and confirmed skips (#655), proposal event
// (#656).
import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.data.repository.common.runFirestoreOperation
import com.commando.app.data.repository.notifications.NotificationFirestoreData
import com.commando.app.model.NotificationEventType
import com.commando.app.model.ReplacementProposal
import com.commando.app.model.ReplacementResponse
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.SubstitutionPreference
import com.commando.app.model.isValidProductPhoto
import com.commando.app.model.isValidReplacement
import com.commando.app.model.statusAt
import com.google.firebase.Timestamp
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import java.time.Clock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await

/**
 * Firestore [SubstitutionRepository] under `orders/{orderId}`; see ORDERS_FIRESTORE.md (#490).
 * [clock] only labels a refused answer as EXPIRED; the server decides whether an answer is late.
 */
class SubstitutionRepositoryFirestore(
    private val currentUserId: () -> String?,
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val writes: FirestoreWriteGate = FirestoreWriteGate.process,
    private val clock: Clock = Clock.systemUTC(),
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
      ) { uid ->
        val proposal =
            mapOf(
                PRODUCT_ID to productId,
                NAME to name.trim(),
                UNIT_PRICE_CENTS to unitPriceCents,
                RESPONSE to ReplacementResponse.PENDING.name,
                PROPOSED_AT to FieldValue.serverTimestamp(),
            )
        val caller = currentCoroutineContext()
        fun guard() {
          caller.ensureActive()
          check(currentUserId() == uid) { "The proposal session ended" }
        }
        val type = NotificationEventType.REPLACEMENT_PROPOSED
        val event =
            firestore
                .collection(NotificationFirestoreData.EVENTS)
                .document(type.itemEventId(orderId, documentKey(productId)))
        // A transaction, not a batch: it needs the server and is never queued offline, so a
        // cancelled or failed send cannot reach the requester later (as for receipts, #617). The
        // rules accept the replacement photo, its proposal and the requester's event (#656) only
        // together.
        writes
            .enqueue {
              guard()
              firestore.runTransaction { transaction ->
                guard()
                // Read before staging: a transaction with a read needs the server.
                val requesterId =
                    transaction.get(order(orderId)).getString(REQUESTER_ID)
                        ?: throw FirebaseFirestoreException("No order", Code.NOT_FOUND)
                writes.enqueue {
                  guard()
                  transaction
                      .set(
                          photoDocument(orderId, REPLACEMENT_PHOTO_PREFIX, productId),
                          photoData(productId, photo),
                      )
                      .set(itemDocument(orderId, PROPOSALS, documentKey(productId)), proposal)
                      .set(
                          event,
                          NotificationFirestoreData.publishedEventData(orderId, requesterId, type),
                      )
                  guard()
                }
                Unit
              }
            }
            .await()
        Unit
      }

  override suspend fun skipItem(orderId: String, productId: String) =
      session(orderId, productId) { uid ->
        val caller = currentCoroutineContext()
        fun guard() {
          caller.ensureActive()
          check(currentUserId() == uid) { "The skip session ended" }
        }
        val skip = itemDocument(orderId, SKIPPED_ITEMS, documentKey(productId))
        // Online only, as for proposals; a skip that already landed is not written again.
        writes
            .enqueue {
              guard()
              firestore.runTransaction { transaction ->
                guard()
                val stored = transaction.get(skip)
                writes.enqueue {
                  guard()
                  if (!stored.exists()) {
                    transaction.set(
                        skip,
                        mapOf(PRODUCT_ID to productId, SKIPPED_AT to FieldValue.serverTimestamp()),
                    )
                  }
                  guard()
                }
                Unit
              }
            }
            .await()
        Unit
      }

  override suspend fun getReplacements(orderId: String) =
      session(orderId) {
        val documents = order(orderId).collection(PROPOSALS).get(Source.SERVER).await().documents
        // As for preferences, documents written outside the app are skipped.
        documents.mapNotNull { it.toReplacementProposal() }.associateBy { it.productId }
      }

  override suspend fun loadReplacementPhoto(orderId: String, productId: String) =
      loadPhoto(orderId, REPLACEMENT_PHOTO_PREFIX, productId)

  override suspend fun respondToReplacement(orderId: String, productId: String, accept: Boolean) =
      session(orderId, productId) { uid ->
        // requesterId never changes, so no transaction is needed. Denying here, outside the
        // fallback below, keeps the Commando (who can read proposals) from getting Success.
        if (order(orderId).get(Source.SERVER).await().get(REQUESTER_ID) != uid) {
          throw FirebaseFirestoreException("Only the requester answers", Code.PERMISSION_DENIED)
        }
        val proposal = itemDocument(orderId, PROPOSALS, documentKey(productId))
        try {
          firestore.runTransaction { transaction -> answer(transaction, proposal, accept) }.await()
        } catch (exception: FirebaseFirestoreException) {
          storedStatusAfter(exception, proposal)
        }
      }

  /**
   * Writes the answer if [proposal] is still PENDING and returns the resulting status. The rules
   * decide by server time whether it is late, so a fast device clock cannot skip a valid answer.
   */
  private fun answer(
      transaction: Transaction,
      proposal: DocumentReference,
      accept: Boolean,
  ): ReplacementStatus {
    val snapshot = transaction.get(proposal)
    if (!snapshot.exists()) throw FirebaseFirestoreException("No proposal", Code.NOT_FOUND)
    val stored =
        snapshot.toReplacementProposal()
            ?: throw FirebaseFirestoreException("Malformed proposal", Code.INVALID_ARGUMENT)
    if (stored.response != ReplacementResponse.PENDING) return stored.statusAt(clock.instant())
    val (response, answered) =
        if (accept) ReplacementResponse.ACCEPTED to ReplacementStatus.ACCEPTED
        else ReplacementResponse.DECLINED to ReplacementStatus.DECLINED
    transaction.update(
        proposal,
        mapOf(RESPONSE to response.name, RESPONDED_AT to FieldValue.serverTimestamp()),
    )
    return answered
  }

  /**
   * After [failure], the status stored meanwhile: another answer won, or the deadline has passed on
   * this clock too. Rethrows [failure] when it is not a refusal or the proposal still looks PENDING
   * on this clock (another refusal, or this clock is behind the server's).
   */
  private suspend fun storedStatusAfter(
      failure: FirebaseFirestoreException,
      proposal: DocumentReference,
  ): ReplacementStatus {
    if (failure.code !in ANSWER_REFUSAL_CODES) throw failure
    val stored =
        proposal.get(Source.SERVER).await().toReplacementProposal()?.statusAt(clock.instant())
    if (stored == null || stored == ReplacementStatus.PENDING) throw failure
    return stored
  }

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
   * Validates the arguments, runs [operation] with the signed-in user ID and discards its result if
   * the session changed meanwhile. [valid] carries the method-specific argument checks.
   */
  private suspend fun <T> session(
      orderId: String,
      productId: String? = null,
      valid: Boolean = true,
      operation: suspend (uid: String) -> T,
  ): OrderResult<T> {
    currentCoroutineContext().ensureActive()
    val uid =
        currentUserId()?.takeIf { it.isNotBlank() }
            ?: return RepositoryResult.Error(OrderError.NotAuthenticated)
    if (!orderId.isDocumentId() || productId?.isBlank() == true || !valid) {
      return RepositoryResult.Error(OrderError.InvalidData)
    }
    val result =
        runFirestoreOperation(
            onFailure = { RepositoryResult.Error(it.toOrderError()) },
            operation = { RepositoryResult.Success(operation(uid)) },
        )
    currentCoroutineContext().ensureActive()
    return if (currentUserId() == uid) result
    else RepositoryResult.Error(OrderError.NotAuthenticated)
  }
}

private const val ORDERS = "orders"
private const val PREFERENCES = "substitutionPreferences"
private const val PHOTOS = "productPhotos"
private const val REFERENCE_PHOTO_PREFIX = "REFERENCE_"
private const val REPLACEMENT_PHOTO_PREFIX = "REPLACEMENT_"
private const val PROPOSALS = "replacementProposals"
private const val SKIPPED_ITEMS = "skippedItems"
private const val SKIPPED_AT = "skippedAt"
private const val PRODUCT_ID = "productId"
private const val PREFERENCE = "preference"
private const val PHOTO = "photo"
private const val UPDATED_AT = "updatedAt"
private const val NAME = "name"
private const val UNIT_PRICE_CENTS = "unitPriceCents"
private const val RESPONSE = "response"
private const val PROPOSED_AT = "proposedAt"
private const val REQUESTER_ID = "requesterId"
private const val RESPONDED_AT = "respondedAt"

/** Codes of a refused or aborted answer, after which the stored status may already be final. */
private val ANSWER_REFUSAL_CODES = setOf(Code.PERMISSION_DENIED, Code.ABORTED)

/**
 * Decodes a stored proposal from [DocumentSnapshot.getData], or null when the document is missing
 * or any field is missing, mistyped, invalid or inconsistent (written outside the app, bypassing
 * the rules).
 */
internal fun DocumentSnapshot.toReplacementProposal(): ReplacementProposal? {
  val fields: Map<String, Any?> = data ?: return null
  val productId = (fields[PRODUCT_ID] as? String)?.takeIf { it.isNotBlank() } ?: return null
  val name = fields[NAME] as? String ?: return null
  val unitPriceCents =
      (fields[UNIT_PRICE_CENTS] as? Long)?.takeIf { it in 0..Int.MAX_VALUE }?.toInt() ?: return null
  if (!isValidReplacement(name, unitPriceCents)) return null
  val response =
      ReplacementResponse.entries.firstOrNull { it.name == fields[RESPONSE] } ?: return null
  val proposedAt = (fields[PROPOSED_AT] as? Timestamp)?.toInstant() ?: return null
  val respondedAtField = fields[RESPONDED_AT]
  val respondedAt = (respondedAtField as? Timestamp)?.toInstant()
  // A settled proposal has a server answer time; a PENDING one has none.
  if (respondedAtField != null && respondedAt == null) return null
  if ((response == ReplacementResponse.PENDING) != (respondedAt == null)) return null
  return ReplacementProposal(productId, name, unitPriceCents, response, proposedAt, respondedAt)
}
