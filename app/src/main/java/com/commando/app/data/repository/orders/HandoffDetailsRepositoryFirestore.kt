package com.commando.app.data.repository.orders

// AI assistance: Claude Code (#557).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.data.repository.common.requireServerConfirmation
import com.commando.app.data.repository.common.runFirestoreOperation
import com.commando.app.model.MAX_HANDOFF_INSTRUCTIONS_LENGTH
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await

/**
 * Firestore [HandoffDetailsRepository] at `orders/{orderId}/handoff/details`; see firestore.rules.
 */
class HandoffDetailsRepositoryFirestore(
    private val currentUserId: () -> String?,
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
) : HandoffDetailsRepository {
  private fun details(orderId: String) =
      firestore.collection(ORDERS).document(orderId).collection(HANDOFF).document(DETAILS)

  override suspend fun get(orderId: String) =
      session(orderId) {
        // A server read: the shared disk cache may hold another account's copy.
        val snapshot = details(orderId).get(Source.SERVER).await()
        snapshot.metadata.requireServerConfirmation()
        // Written outside the app (bypassing the rules), a malformed value reads as none.
        (snapshot.get(INSTRUCTIONS) as? String)
            ?.takeIf { it.length <= MAX_HANDOFF_INSTRUCTIONS_LENGTH }
            .orEmpty()
      }

  override suspend fun save(orderId: String, instructions: String): OrderResult<Unit> {
    val text = instructions.trim()
    if (text.length > MAX_HANDOFF_INSTRUCTIONS_LENGTH)
        return RepositoryResult.Error(OrderError.InvalidData)
    return session(orderId) {
      val data = mapOf(INSTRUCTIONS to text, UPDATED_AT to FieldValue.serverTimestamp())
      // A transaction is never queued offline, so a sign-out purge cannot erase it and a failed
      // save is not sent later behind the user's back (#557).
      firestore.runTransaction { it.set(details(orderId), data) }.await()
      Unit
    }
  }

  /** Runs [operation] for the signed-in user and discards its result if the session changed. */
  private suspend fun <T> session(orderId: String, operation: suspend () -> T): OrderResult<T> {
    currentCoroutineContext().ensureActive()
    val uid =
        currentUserId()?.takeIf { it.isNotBlank() }
            ?: return RepositoryResult.Error(OrderError.NotAuthenticated)
    if (!orderId.isDocumentId()) return RepositoryResult.Error(OrderError.InvalidData)
    val result =
        runFirestoreOperation(
            onFailure = { RepositoryResult.Error(it.toOrderError()) },
            operation = { RepositoryResult.Success(operation()) },
        )
    currentCoroutineContext().ensureActive()
    return if (currentUserId() == uid) result
    else RepositoryResult.Error(OrderError.NotAuthenticated)
  }
}

private const val ORDERS = "orders"
private const val HANDOFF = "handoff"
private const val DETAILS = "details"
private const val INSTRUCTIONS = "instructions"
private const val UPDATED_AT = "updatedAt"
