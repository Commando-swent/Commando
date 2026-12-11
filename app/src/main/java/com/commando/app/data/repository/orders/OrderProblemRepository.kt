package com.commando.app.data.repository.orders

// AI assistance: OpenAI Codex.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.model.MAX_PROBLEM_DESCRIPTION_LENGTH
import com.commando.app.model.OrderProblem
import com.commando.app.model.ProblemType
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

/** Reads and reports the problem attached to one order. */
interface OrderProblemRepository {
  /**
   * Emits the server-confirmed report of [orderId]: null while none exists, an error when the read
   * fails or the stored report is malformed. Cached or pending snapshots are never emitted.
   */
  fun observe(orderId: String): Flow<OrderResult<OrderProblem?>>

  /**
   * Reports a problem through the trusted callable. Success only means the server accepted the
   * call; the confirmed report arrives through [observe].
   */
  suspend fun report(orderId: String, type: ProblemType, description: String): OrderResult<Unit>
}

/** Session-bound read model and authenticated callable; never queues a report offline. */
class OrderProblemRepositoryFirestore(
    private val currentUserId: () -> String?,
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val functions: FirebaseFunctions = FirebaseFunctions.getInstance("europe-west6"),
) : OrderProblemRepository {
  private val user = currentUserId()

  override fun observe(orderId: String): Flow<OrderResult<OrderProblem?>> = callbackFlow {
    if (user == null || user != currentUserId() || !orderId.isDocumentId()) {
      close()
      return@callbackFlow
    }
    val registration =
        firestore.collection("orderProblems").document(orderId).addSnapshotListener(
            MetadataChanges.INCLUDE
        ) { snapshot, failure ->
          if (user != currentUserId()) {
            close()
            return@addSnapshotListener
          }
          if (failure != null) trySend(RepositoryResult.Error(OrderError.Unknown))
          else if (
              snapshot != null &&
                  !snapshot.metadata.isFromCache &&
                  !snapshot.metadata.hasPendingWrites()
          ) {
            trySend(decodeProblem(orderId, snapshot))
          }
        }
    awaitClose { registration.remove() }
  }

  private fun decodeProblem(
      orderId: String,
      snapshot: DocumentSnapshot,
  ): OrderResult<OrderProblem?> {
    val type = ProblemType.entries.find { it.name == (snapshot.get("type") as? String) }
    val description = snapshot.get("description") as? String
    val status = snapshot.get("status") as? String
    return when {
      !snapshot.exists() -> RepositoryResult.Success(null)
      type == null || description.isNullOrBlank() || status !in listOf("OPEN", "RESOLVED") ->
          RepositoryResult.Error(OrderError.InvalidData)
      else ->
          RepositoryResult.Success(OrderProblem(orderId, type, description, status == "RESOLVED"))
    }
  }

  override suspend fun report(
      orderId: String,
      type: ProblemType,
      description: String,
  ): OrderResult<Unit> {
    if (user == null || currentUserId() != user)
        return RepositoryResult.Error(OrderError.NotAuthenticated)
    if (
        !orderId.isDocumentId() ||
            description.isBlank() ||
            description.length > MAX_PROBLEM_DESCRIPTION_LENGTH
    )
        return RepositoryResult.Error(OrderError.InvalidData)
    val result =
        try {
          functions
              .getHttpsCallable("reportOrderProblem")
              .call(mapOf("orderId" to orderId, "type" to type.name, "description" to description))
              .await()
          RepositoryResult.Success(Unit)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          RepositoryResult.Error(OrderError.Unknown)
        }
    return if (currentUserId() == user) result
    else RepositoryResult.Error(OrderError.NotAuthenticated)
  }
}
