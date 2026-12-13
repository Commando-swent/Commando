package com.commando.app.ui.orders

import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.model.OrderItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class OrderDraftStateTest {
  private val milk = OrderItem("migros:milk", "Milk", 220, 2)

  @Test
  fun savedBasketAndIntentPreservePackageSizesAndAccountIsolation() {
    val shared = OrderDraftState("trip-1")
    shared.addItem(milk.copy(sizeText = "1 l"))
    shared.addItem(OrderItem("coop:bag", "Bag", 10, 1))
    shared.updateQuantity(milk.productId, 3)
    val draft = shared.draft.value
    val saved = draft.toSavedState("requester", "intent")

    assertEquals("intent" to draft, saved.toSavedDraft("requester"))
    assertNull(saved.toSavedDraft("other"))
  }

  @Test
  fun corruptedPackageSizeDiscardsTheSavedDraft() {
    val draft = OrderDraftState("trip-1").apply { addItem(milk.copy(sizeText = "1 l")) }.draft.value
    val saved = draft.toSavedState("requester", "intent")

    for (invalid in listOf(" ", "x".repeat(101))) {
      assertNull((saved.dropLast(1) + invalid).toSavedDraft("requester"))
    }
  }

  @Test
  fun legacySavedDraftRestoresWithoutPackageSize() {
    val saved = listOf("requester", "intent", "trip-1", "0", "migros:milk", "Milk", "220", "2")

    assertEquals(listOf(milk), saved.toSavedDraft("requester")?.second?.items)
  }

  @Test
  fun bothConsumersObserveQuantityChangesWithoutDuplicatingRows() {
    val shared = OrderDraftState("trip-1")
    val catalogue = shared.draft
    val review = shared.draft
    shared.addItem(milk)
    shared.addItem(milk.copy(quantity = 3))
    assertEquals(listOf(milk.copy(quantity = 3)), review.value.items)
    shared.updateQuantity("migros:milk", 4)
    shared.startTrip("trip-1")
    assertEquals(4, catalogue.value.items.single().quantity)
    assertSame(catalogue, review)
    assertThrows(UnsupportedOperationException::class.java) {
      (review.value.items as MutableList).clear()
    }
  }

  @Test
  fun zeroRemovesAndChangingTripsResetsSelectionAndCommission() {
    val shared = OrderDraftState("trip-1")
    shared.addItem(milk)
    shared.updateQuantity("unknown", 8)
    assertEquals(listOf(milk), shared.draft.value.items)
    shared.updateQuantity("migros:milk", 0)
    assertTrue(shared.draft.value.items.isEmpty())
    shared.addItem(milk)
    shared.updateCommission(150)
    shared.startTrip("trip-2")
    assertEquals("trip-2", shared.draft.value.tripId)
    assertTrue(shared.draft.value.items.isEmpty())
    assertEquals(0, shared.draft.value.commissionCents)
  }

  @Test
  fun recoveryTransfersQuantitiesPricesAndCommissionToTheSameChainOnlyOnce() {
    val shared = OrderDraftState("own-trip")
    shared.addItem(milk)
    shared.updateCommission(150)
    shared.prepareTripRecovery()
    shared.startTrip("alternative")
    shared.recoverForTrip("old-stale-trip", listOf("migros"))
    assertTrue(shared.draft.value.items.isEmpty())
    shared.recoverForTrip("alternative", listOf("migros"))
    assertEquals(listOf(milk), shared.draft.value.items)
    assertEquals(150, shared.draft.value.commissionCents)
    assertEquals("alternative", shared.draft.value.tripId)
    shared.startTrip("next")
    shared.recoverForTrip("next", listOf("migros"))
    assertTrue(shared.draft.value.items.isEmpty())
  }

  @Test
  fun incompatibleChainConsumesRecoveryWithoutCopyingProducts() {
    val shared = OrderDraftState("own-trip")
    shared.addItem(milk)
    shared.prepareTripRecovery()
    shared.startTrip("coop-trip")
    shared.recoverForTrip("coop-trip", listOf("coop"))
    assertTrue(shared.draft.value.items.isEmpty())
    shared.startTrip("migros-trip")
    shared.recoverForTrip("migros-trip", listOf("migros"))
    assertTrue(shared.draft.value.items.isEmpty())
  }

  @Test
  fun multiStoreBasketRecoversOnlyIntoATripServingEveryProductStore() {
    fun armed(tripId: String) =
        OrderDraftState("own-trip").apply {
          addItem(milk)
          addItem(OrderItem("coop:bread", "Bread", 300, 1))
          prepareTripRecovery()
          startTrip(tripId)
        }
    val migrosOnly = armed("migros-only").apply { recoverForTrip("migros-only", listOf("migros")) }
    assertTrue(migrosOnly.draft.value.items.isEmpty())
    val multi = armed("multi").apply { recoverForTrip("multi", listOf("coop", "migros")) }
    assertEquals(listOf("migros:milk", "coop:bread"), multi.draft.value.items.map { it.productId })
  }

  @Test
  fun clearingBasketAlsoClearsPendingRecovery() {
    val shared = OrderDraftState("own-trip")
    shared.addItem(milk)
    shared.prepareTripRecovery()
    shared.clear()
    shared.startTrip("alternative")
    shared.recoverForTrip("alternative", listOf("migros"))
    assertTrue(shared.draft.value.items.isEmpty())
  }

  @Test
  fun unsupportedStoresCannotTransferABasket() {
    val shared = OrderDraftState("own-trip")
    shared.addItem(milk)
    shared.prepareTripRecovery()
    shared.startTrip("alternative")
    shared.recoverForTrip("alternative", emptyList())
    assertTrue(shared.draft.value.items.isEmpty())
  }

  @Test
  fun editingAnExistingOrderCannotArmTripRecovery() {
    val shared = OrderDraftState("trip", com.commando.app.model.OrderDraft("trip", listOf(milk)), 3)
    shared.prepareTripRecovery()
    shared.startTrip("alternative")
    shared.recoverForTrip("alternative", listOf("migros"))
    assertTrue(shared.draft.value.items.isEmpty())
  }

  @Test
  fun invalidEditsPreserveTheDraft() {
    val shared = OrderDraftState("trip-1")
    shared.addItem(milk)
    val before = shared.draft.value
    assertThrows(IllegalArgumentException::class.java) { shared.startTrip(" ") }
    assertThrows(IllegalArgumentException::class.java) { shared.updateQuantity("migros:milk", -1) }
    assertThrows(IllegalArgumentException::class.java) { shared.updateCommission(-1) }
    assertThrows(IllegalArgumentException::class.java) { shared.addItem(milk.copy(quantity = 0)) }
    assertEquals(before, shared.draft.value)
  }

  @Test
  fun repositoryLeavesDraftIntactAndCallerClearsOnlyAfterSuccess() = runTest {
    val shared = OrderDraftState("trip-1")
    val fake = FakeOrderRepository({ "requester" })
    shared.addItem(milk)
    fake.forcedError = OrderError.Unknown
    assertEquals(RepositoryResult.Error(OrderError.Unknown), fake.createOrder(shared.draft.value))
    assertEquals(listOf(milk), shared.draft.value.items)
    fake.forcedError = null
    val retry = fake.createOrder(shared.draft.value)
    assertTrue("Retry must succeed before clearing the draft", retry is RepositoryResult.Success)
    assertEquals(listOf(milk), shared.draft.value.items)
    shared.clear()
    assertTrue(shared.draft.value.items.isEmpty())
    assertEquals("trip-1", shared.draft.value.tripId)
  }
}
