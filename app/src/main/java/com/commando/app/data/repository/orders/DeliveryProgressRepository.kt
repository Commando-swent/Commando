package com.commando.app.data.repository.orders

// AI assistance: OpenAI Codex.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.isDocumentId
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

/** Delivery coordination is independent of the paid order lifecycle. */
enum class DeliveryStage {
  SHOPPING,
  ON_THE_WAY,
  ARRIVED,
  DELAYED,
}

/** Server-confirmed participant read model; writes belong to the trusted callable. */
interface DeliveryProgressRepository {
  fun observe(orderId: String): Flow<OrderResult<DeliveryStage?>>

  suspend fun update(orderId: String, state: DeliveryStage): OrderResult<Unit>
}

/** Session-bound listener; cache overlays never claim a newly confirmed delivery state. */
class DeliveryProgressRepositoryFirestore(
    private val currentUserId: () -> String?,
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val functions: FirebaseFunctions = FirebaseFunctions.getInstance("europe-west6"),
) : DeliveryProgressRepository {
  private val user = currentUserId()

  override fun observe(orderId: String): Flow<OrderResult<DeliveryStage?>> = callbackFlow {
    if (user == null || currentUserId() != user || !orderId.isDocumentId()) {
      trySend(RepositoryResult.Error(OrderError.NotAuthenticated))
      close()
      return@callbackFlow
    }
    val registration =
        firestore.collection("deliveryProgress").document(orderId).addSnapshotListener(
            MetadataChanges.INCLUDE
        ) { snapshot, error ->
          when {
            currentUserId() != user -> {
              trySend(RepositoryResult.Error(OrderError.NotAuthenticated))
              close()
            }
            error != null -> trySend(RepositoryResult.Error(OrderError.Unknown))
            snapshot != null &&
                !snapshot.metadata.isFromCache &&
                !snapshot.metadata.hasPendingWrites() -> {
              val stage =
                  DeliveryStage.entries.find { it.name == (snapshot.get("state") as? String) }
              trySend(
                  if (snapshot.exists() && stage == null)
                      RepositoryResult.Error(OrderError.InvalidData)
                  else RepositoryResult.Success(stage)
              )
            }
          }
        }
    awaitClose { registration.remove() }
  }

  override suspend fun update(orderId: String, state: DeliveryStage): OrderResult<Unit> {
    if (user == null || currentUserId() != user)
        return RepositoryResult.Error(OrderError.NotAuthenticated)
    if (!orderId.isDocumentId()) return RepositoryResult.Error(OrderError.InvalidData)
    val result =
        try {
          functions
              .getHttpsCallable("updateDeliveryProgress")
              .call(mapOf("orderId" to orderId, "state" to state.name))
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
