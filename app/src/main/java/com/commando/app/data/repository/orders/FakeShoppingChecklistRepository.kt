package com.commando.app.data.repository.orders

// AI assistance: Claude Code; OpenAI Codex (#593 paid, store-grouped checklist); Claude Code
// (confirmed skips, #655).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.model.Order
import com.commando.app.model.PaidShoppingOrder
import com.commando.app.model.Payment
import com.commando.app.model.PaymentMethod
import com.commando.app.model.PaymentStatus
import com.commando.app.model.ReplacementProposal
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.ShoppingChecklistLine
import com.commando.app.model.buildShoppingChecklist
import com.commando.app.model.lineIdentity
import com.commando.app.model.totalCents
import java.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** In-memory session-isolated checklist backend for tests and demo navigation. */
class FakeShoppingChecklistRepository(private val currentUserId: () -> String?) :
    ShoppingChecklistRepository {
  private val mutex = Mutex()
  private val progress =
      mutableMapOf<
          Pair<String, String>,
          MutableMap<String, MutableMap<String, ShoppingChecklistLine>>,
      >()
  private val receipts = mutableMapOf<Triple<String, String, String>, Receipt>()

  @Volatile var forcedError: OrderError? = null
  var now: Instant = Instant.EPOCH
  var paymentFor: (Order) -> Payment? = { order ->
    Payment(
        order.id,
        order.id,
        order.requesterId,
        order.totalCents,
        PaymentMethod.CARD,
        PaymentStatus.CONFIRMED,
        provider = "stripe",
    )
  }
  var replacementsFor: (Order) -> Map<String, ReplacementProposal> = { emptyMap() }
  /** Product IDs of [Order]'s confirmed skips, as `orders/{id}/skippedItems` holds them. */
  var skippedFor: (Order) -> Set<String> = { emptySet() }

  override suspend fun getChecklist(tripId: String, orders: List<Order>) =
      withSession(tripId) { key ->
        val paid = orders.mapNotNull { order ->
          paymentFor(order)?.let {
            PaidShoppingOrder(order, it, replacementsFor(order), skippedFor(order))
          }
        }
        RepositoryResult.Success(buildShoppingChecklist(tripId, paid, progress[key].orEmpty(), now))
      }

  override suspend fun setPurchased(
      tripId: String,
      item: ShoppingChecklistItem,
      purchased: Boolean,
      operationId: String,
  ) =
      withSession(tripId) { key ->
        if (item.productId.isBlank() || item.lines.isEmpty() || operationId.isBlank()) {
          return@withSession RepositoryResult.Error(OrderError.InvalidData)
        }
        val payload = item.lines.associate { it.orderId to it.version }
        val receiptKey = Triple(key.first, key.second, operationId)
        receipts[receiptKey]?.let {
          return@withSession if (it.purchased == purchased && it.expected == payload)
              RepositoryResult.Success(it.result)
          else RepositoryResult.Error(OrderError.InvalidData)
        }
        val product =
            progress.getOrPut(key) { mutableMapOf() }.getOrPut(item.productId) { mutableMapOf() }
        if (
            item.lines.any {
              (product[lineIdentity(it.orderId, item.productId)]?.version ?: 0) != it.version
            }
        ) {
          return@withSession RepositoryResult.Error(OrderError.Unknown)
        }
        val result =
            item.lines.associate { line ->
              val version = line.version + 1
              product[lineIdentity(line.orderId, item.productId)] =
                  line.copy(purchased = purchased, version = version, updatedAt = now)
              line.orderId to version
            }
        receipts[receiptKey] = Receipt(purchased, payload, result)
        RepositoryResult.Success(result)
      }

  private suspend fun <T> withSession(
      tripId: String,
      action: (Pair<String, String>) -> OrderResult<T>,
  ): OrderResult<T> = mutex.withLock {
    val userId = currentUserId()
    val error = forcedError
    when {
      userId.isNullOrBlank() -> RepositoryResult.Error(OrderError.NotAuthenticated)
      !tripId.isDocumentId() -> RepositoryResult.Error(OrderError.InvalidData)
      error != null -> RepositoryResult.Error(error)
      else -> action(userId to tripId)
    }
  }

  private data class Receipt(
      val purchased: Boolean,
      val expected: Map<String, Long>,
      val result: Map<String, Long>,
  )
}
