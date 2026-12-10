package com.commando.app.data.repository

// AI assistance: Claude Code.
// AI assistance: OpenAI Codex. #593 fake parity for CAS and durable replay.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeShoppingChecklistRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.ShoppingChecklistItem
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeShoppingChecklistRepositoryTest {
  private var userId: String? = "owner"
  private val repository = FakeShoppingChecklistRepository { userId }
  private val order =
      Order(
          "order",
          "trip",
          "requester",
          listOf(OrderItem("migros:milk", "Milk", 150, 2)),
          0,
          OrderStatus.ACCEPTED,
          Instant.EPOCH,
      )

  @Test
  fun checkingAndUncheckingPersistsPerLineVersions() = runTest {
    val initial = item()
    assertFalse(initial.purchased)
    assertEquals(RepositoryResult.Success(mapOf(order.id to 1L)), save(initial, true, "first"))
    val checked = item()
    assertTrue(checked.purchased)
    assertEquals(1L, checked.lines.single().version)
    assertEquals(RepositoryResult.Success(mapOf(order.id to 2L)), save(checked, false, "second"))
    assertFalse(item().purchased)
  }

  @Test
  fun replayAfterAnInterveningOperationDoesNotRevertProgress() = runTest {
    val initial = item()
    val first = save(initial, true, "first")
    save(item(), false, "second")
    assertEquals(first, save(initial, true, "first"))
    assertFalse(item().purchased)
  }

  @Test
  fun staleVersionConflictsAndOperationIdsBindTheirPayload() = runTest {
    val initial = item()
    save(initial, true, "operation")
    assertEquals(RepositoryResult.Error(OrderError.Unknown), save(initial, false, "other"))
    assertEquals(RepositoryResult.Error(OrderError.InvalidData), save(initial, false, "operation"))
  }

  @Test
  fun progressIsAccountIsolated() = runTest {
    save(item(), true, "first")
    userId = "other"
    assertFalse(item().purchased)
    userId = null
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        repository.getChecklist("trip", listOf(order)),
    )
  }

  private suspend fun item() =
      (repository.getChecklist("trip", listOf(order)) as RepositoryResult.Success)
          .data
          .items
          .single()

  private suspend fun save(
      item: com.commando.app.model.ShoppingChecklistItem,
      purchased: Boolean,
      operationId: String,
  ) = repository.setPurchased("trip", item, purchased, operationId)
}
