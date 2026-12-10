package com.commando.app.data.repository.payments

// AI assistance: OpenAI Codex (#571).
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.time.Instant
import kotlinx.coroutines.tasks.await

/** State of a delivered order's transfer to the Commando's Stripe account. */
internal enum class EarningsStatus {
  PENDING,
  SENT,
  NO_PAYOUT,
}

/** Beneficiary-visible information about one settled order. */
internal data class OrderEarnings(
    val orderId: String,
    val amountCents: Long,
    val status: EarningsStatus,
    val updatedAt: Instant,
)

/** Loads the authenticated Commando's server-confirmed earnings history. */
internal fun interface EarningsRepository {
  suspend fun load(): List<OrderEarnings>
}

/** Binds reads to one account and rejects data served from Firestore's shared disk cache. */
internal class FirebaseEarningsRepository(
    private val uid: String,
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
) : EarningsRepository {
  override suspend fun load(): List<OrderEarnings> {
    check(auth.currentUser?.uid == uid)
    val snapshot =
        firestore
            .collection("orderPayouts")
            .whereEqualTo("commandoId", uid)
            .get(Source.SERVER)
            .await()
    check(auth.currentUser?.uid == uid)
    check(!snapshot.metadata.isFromCache && !snapshot.metadata.hasPendingWrites())
    return snapshot.documents
        .map { doc ->
          val orderId = checkNotNull(doc.getString("orderId"))
          val amount = checkNotNull(doc.getLong("amountCents"))
          val status = EarningsStatus.valueOf(checkNotNull(doc.getString("status")))
          check(doc.getString("commandoId") == uid && orderId == doc.id && amount >= 0)
          OrderEarnings(
              orderId,
              amount,
              status,
              checkNotNull(doc.getTimestamp("updatedAt")).toDate().toInstant(),
          )
        }
        .sortedWith(compareByDescending<OrderEarnings> { it.updatedAt }.thenBy { it.orderId })
  }
}
