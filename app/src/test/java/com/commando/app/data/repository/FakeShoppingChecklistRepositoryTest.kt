package com.commando.app.data.repository

// AI assistance: Claude Code.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeShoppingChecklistRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.model.ShoppingChecklistItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class FakeShoppingChecklistRepositoryTest {
  private var userId: String? = "owner"
  private val repository = FakeShoppingChecklistRepository { userId }
  private val milk = ShoppingChecklistItem("milk", "Milk", 3, purchased = false)
  private val bread = ShoppingChecklistItem("bread", "Bread", 1, purchased = false)

  @Test
  fun checkingAndUncheckingKeepsOtherItems() = runTest {
    assertEquals(RepositoryResult.Success(emptyMap<String, Long>()), progress())

    assertEquals(RepositoryResult.Success(Unit), repository.setPurchased("trip", milk, true))
    repository.setPurchased("trip", bread, true)
    assertEquals(RepositoryResult.Success(mapOf("milk" to 3L, "bread" to 1L)), progress())

    repository.setPurchased("trip", milk, false)
    assertEquals(RepositoryResult.Success(mapOf("bread" to 1L)), progress())
    assertEquals(RepositoryResult.Success(emptyMap<String, Long>()), progress("other-trip"))
  }

  @Test
  fun progressBelongsToTheSignedInUser() = runTest {
    repository.setPurchased("trip", milk, true)

    userId = "someone-else"
    assertEquals(RepositoryResult.Success(emptyMap<String, Long>()), progress())
    userId = null
    assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), progress())
    userId = "owner"
    assertEquals(RepositoryResult.Success(mapOf("milk" to 3L)), progress())
  }

  @Test
  fun rejectsInvalidInputAndReportsForcedErrors() = runTest {
    val invalid = RepositoryResult.Error(OrderError.InvalidData)
    assertEquals(invalid, progress("a/b"))
    assertEquals(invalid, repository.setPurchased("trip", milk.copy(productId = " "), true))
    assertEquals(invalid, repository.setPurchased("trip", milk.copy(requiredQuantity = 0), true))

    repository.forcedError = OrderError.Unknown
    assertEquals(RepositoryResult.Error(OrderError.Unknown), progress())
    assertEquals(
        RepositoryResult.Error(OrderError.Unknown),
        repository.setPurchased("trip", milk, true),
    )
  }

  private suspend fun progress(tripId: String = "trip") = repository.getPurchasedQuantities(tripId)
}
