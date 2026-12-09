package com.commando.app.model

// AI assistance: OpenAI Codex. #593 paid, multi-store and item-outcome regressions.
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShoppingChecklistTest {
  private val now = Instant.parse("2026-12-08T12:00:00Z")
  private val tripId = "trip-1"
  private val milk = OrderItem("migros:milk", "Milk", 150, 2)

  private fun order(
      id: String,
      vararg items: OrderItem,
      status: OrderStatus = OrderStatus.ACCEPTED,
  ) = Order(id, tripId, "requester-$id", items.toList(), 50, status, now)

  private fun paid(
      order: Order,
      status: PaymentStatus = PaymentStatus.CONFIRMED,
      provider: String? = "stripe",
      final: Long? = null,
      replacements: Map<String, ReplacementProposal> = emptyMap(),
  ) =
      PaidShoppingOrder(
          order,
          Payment(
              order.id,
              order.id,
              order.requesterId,
              order.totalCents,
              PaymentMethod.CARD,
              status,
              provider,
              final,
          ),
          replacements,
      )

  /** Paid order [id] of milk, with an oat drink proposed instead and answered with [response]. */
  private fun swapped(id: String, response: ReplacementResponse, proposedAt: Instant = now) =
      paid(
          order(id, milk),
          replacements =
              mapOf(
                  milk.productId to
                      ReplacementProposal(
                          milk.productId,
                          "Oat drink",
                          120,
                          response,
                          proposedAt,
                          now.takeIf { response != ReplacementResponse.PENDING },
                      )
              ),
      )

  @Test
  fun groupsProviderConfirmedLinesByStoreAndProduct() {
    val coopBread = OrderItem("coop:bread", "Bread", 300, 1)
    val result =
        buildShoppingChecklist(
            tripId,
            listOf(paid(order("a", milk, coopBread)), paid(order("b", milk.copy(quantity = 3)))),
            emptyMap(),
            now,
        )

    assertEquals(listOf("coop", "migros"), result.items.map { it.storeId })
    assertEquals(listOf(1L, 5L), result.items.map { it.requiredQuantity })
    assertEquals(1_150L, result.totalAmountCents)
  }

  @Test
  fun excludesUnpaidSimulatedPendingAndUncertainOrders() {
    val confirmed = order("confirmed", milk)
    val candidates =
        listOf(
            paid(confirmed),
            paid(order("simulated", milk), provider = null),
            paid(order("pending", milk), status = PaymentStatus.PENDING),
            paid(order("uncertain", milk), status = PaymentStatus.UNCERTAIN),
            paid(order("closed", milk, status = OrderStatus.CANCELLED)),
            paid(order("otherTrip", milk).copy(tripId = "trip-2")),
            paid(order("foreignPayment", milk)).let {
              it.copy(payment = it.payment.copy(orderId = "other"))
            },
            paid(order("foreignPayer", milk)).let {
              it.copy(payment = it.payment.copy(requesterId = "other"))
            },
        )

    val result = buildShoppingChecklist(tripId, candidates, emptyMap(), now)

    assertEquals(listOf(confirmed.id), result.items.single().lines.map { it.orderId })
    assertEquals(350L, result.totalAmountCents)
  }

  @Test
  fun lateConfirmationAddsAnUnpurchasedLineWithoutChangingOldProgress() {
    val old = order("old", milk)
    val late = order("late", milk.copy(quantity = 1))
    val oldProgress =
        mapOf(
            milk.productId to
                mapOf(
                    lineIdentity(old.id, milk.productId) to
                        ShoppingChecklistLine(old.id, 2, purchased = true, version = 1)
                )
        )

    val before = buildShoppingChecklist(tripId, listOf(paid(old)), oldProgress, now).items.single()
    val after =
        buildShoppingChecklist(tripId, listOf(paid(old), paid(late)), oldProgress, now)
            .items
            .single()

    assertTrue(before.purchased)
    assertEquals(2L, after.purchasedQuantity)
    assertEquals(3L, after.requiredQuantity)
    assertFalse(after.purchased)
  }

  @Test
  fun acceptedReplacementUsesItsNameAndPriceWhileSkippedItemsDisappear() {
    val result =
        buildShoppingChecklist(
            tripId,
            listOf(
                swapped("accepted", ReplacementResponse.ACCEPTED),
                swapped("declined", ReplacementResponse.DECLINED),
                swapped("expired", ReplacementResponse.PENDING, now.minusSeconds(301)),
                swapped("pending", ReplacementResponse.PENDING),
            ),
            emptyMap(),
            now,
        )

    val item = result.items.single()
    assertEquals("Oat drink", item.name)
    assertEquals(120, item.unitPriceCents)
    assertEquals(listOf("accepted"), item.lines.map { it.orderId })
  }

  @Test
  fun authoritativeFinalAmountOverridesCapturedAmount() {
    val order = order("settled", milk)
    val result = buildShoppingChecklist(tripId, listOf(paid(order, final = 200)), emptyMap(), now)
    assertEquals(200L, result.totalAmountCents)
  }
}
