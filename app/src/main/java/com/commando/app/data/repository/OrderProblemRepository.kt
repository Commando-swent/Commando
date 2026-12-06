package com.commando.app.data.repository

// AI assistance: OpenAI Codex.
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

/** One stable participant-visible reference per order, resolved only by trusted evidence. */
data class OrderProblem(
    val reference: String,
    val type: ProblemType,
    val description: String,
    val resolved: Boolean,
)

enum class ProblemType {
  MISSING_ITEMS,
  NO_SHOW,
  OTHER,
}

interface OrderProblemRepository {
  fun observe(orderId: String): Flow<OrderResult<OrderProblem?>>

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
          if (failure != null) trySend(OrderResult.Error(OrderError.Unknown))
          else if (
              snapshot != null &&
                  !snapshot.metadata.isFromCache &&
                  !snapshot.metadata.hasPendingWrites()
          ) {
            val type = ProblemType.entries.find { it.name == (snapshot.get("type") as? String) }
            val description = snapshot.get("description") as? String
            val status = snapshot.get("status") as? String
            trySend(
                when {
                  !snapshot.exists() -> OrderResult.Success(null)
                  type == null ||
                      description.isNullOrBlank() ||
                      status !in listOf("OPEN", "RESOLVED") ->
                      OrderResult.Error(OrderError.InvalidData)
                  else ->
                      OrderResult.Success(
                          OrderProblem(orderId, type, description, status == "RESOLVED")
                      )
                }
            )
          }
        }
    awaitClose { registration.remove() }
  }

  override suspend fun report(
      orderId: String,
      type: ProblemType,
      description: String,
  ): OrderResult<Unit> {
    if (user == null || currentUserId() != user)
        return OrderResult.Error(OrderError.NotAuthenticated)
    if (!orderId.isDocumentId() || description.isBlank() || description.length > 500)
        return OrderResult.Error(OrderError.InvalidData)
    val result =
        try {
          functions
              .getHttpsCallable("reportOrderProblem")
              .call(mapOf("orderId" to orderId, "type" to type.name, "description" to description))
              .await()
          OrderResult.Success(Unit)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          OrderResult.Error(OrderError.Unknown)
        }
    return if (currentUserId() == user) result else OrderResult.Error(OrderError.NotAuthenticated)
  }
}
