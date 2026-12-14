package com.commando.app.model

// AI assistance: OpenAI Codex. #593 paid, multi-store and item-outcome regressions.
// AI assistance: Claude Code; confirmed skips (#655); failed payments (#674).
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
      skipped: Set<String> = emptySet(),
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
          skipped,
      )

  private fun build(
      vararg orders: PaidShoppingOrder,
      progress: Map<String, Map<String, ShoppingChecklistLine>> = emptyMap(),
  ) = buildShoppingChecklist(tripId, orders.toList(), progress, now)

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
    val result = build(paid(order("a", milk, coopBread)), paid(order("b", milk.copy(quantity = 3))))

    assertEquals(listOf("coop", "migros"), result.items.map { it.storeId })
    assertEquals(listOf(1L, 5L), result.items.map { it.requiredQuantity })
    assertEquals(1_150L, result.totalAmountCents)
  }

  @Test
  fun packageSizesKeepSameNamedRowsAndProgressDistinct() {
    val small = milk.copy(sizeText = "500 ml")
    val large = milk.copy(sizeText = "1 l")
    val result =
        build(
            paid(order("bought", small)),
            paid(order("large", large)),
            paid(order("old", milk)),
            progress =
                mapOf(
                    milk.productId to
                        mapOf(
                            lineIdentity("bought", milk.productId) to
                                ShoppingChecklistLine("bought", small.quantity, purchased = true)
                        )
                ),
        )

    assertEquals(3, result.items.map { it.key }.distinct().size)
    val bySize = result.items.associateBy { it.sizeText }
    assertTrue(bySize.getValue("500 ml").purchased)
    assertFalse(bySize.getValue("1 l").purchased)
    assertEquals(listOf("old"), bySize.getValue(null).lines.map { it.orderId })
  }

  @Test
  fun acceptedReplacementDoesNotInheritTheOriginalPackageSize() {
    val paid = swapped("swap", ReplacementResponse.ACCEPTED)
    val sized = paid.copy(order = paid.order.copy(items = listOf(milk.copy(sizeText = "1 l"))))

    assertEquals(null, build(sized).items.single().sizeText)
  }

  @Test
  fun excludesUnpaidSimulatedPendingAndUncertainOrders() {
    val confirmed = order("confirmed", milk)
    val result =
        build(
            paid(confirmed),
            paid(order("simulated", milk), provider = null),
            paid(order("pending", milk), status = PaymentStatus.PENDING),
            paid(order("uncertain", milk), status = PaymentStatus.UNCERTAIN),
            paid(order("failed", milk), status = PaymentStatus.FAILED),
            paid(order("closed", milk, status = OrderStatus.CANCELLED)),
            paid(order("otherTrip", milk).copy(tripId = "trip-2")),
            paid(order("foreignPayment", milk)).let {
              it.copy(payment = it.payment.copy(orderId = "other"))
            },
            paid(order("foreignPayer", milk)).let {
              it.copy(payment = it.payment.copy(requesterId = "other"))
            },
        )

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

    val before = build(paid(old), progress = oldProgress).items.single()
    val after = build(paid(old), paid(late), progress = oldProgress).items.single()

    assertTrue(before.purchased)
    assertEquals(2L, after.purchasedQuantity)
    assertEquals(3L, after.requiredQuantity)
    assertFalse(after.purchased)
  }

  @Test
  fun acceptedReplacementUsesItsNameAndPriceWhileOtherProposalsStayNotBought() {
    val result =
        build(
            swapped("accepted", ReplacementResponse.ACCEPTED),
            swapped("declined", ReplacementResponse.DECLINED),
            swapped("expired", ReplacementResponse.PENDING, now.minusSeconds(301)),
            swapped("pending", ReplacementResponse.PENDING),
        )

    val (milkRow, oat) = result.items
    assertEquals("Oat drink", oat.name)
    assertEquals(120, oat.unitPriceCents)
    assertEquals(listOf("accepted"), oat.lines.map { it.orderId })
    // The other lines stay on Milk's row (#655), with nothing left to buy there.
    assertEquals("Milk", milkRow.name)
    assertTrue(milkRow.lines.isEmpty())
    assertEquals(0, milkRow.requiredQuantity)
    assertFalse(milkRow.purchased)
    assertEquals(
        listOf(
            "declined" to ReplacementStatus.DECLINED,
            "expired" to ReplacementStatus.EXPIRED,
            "pending" to ReplacementStatus.PENDING,
        ),
        milkRow.proposals.map { it.orderId to it.status },
    )
    assertEquals(listOf(2, 2, 2), milkRow.proposals.map { it.quantity })
  }

  @Test
  fun aTickSavedBeforeTheProposalDoesNotBuyTheAcceptedReplacement() {
    fun line(orderId: String, savedAt: Instant) =
        lineIdentity(orderId, milk.productId) to
            ShoppingChecklistLine(orderId, 2, purchased = true, version = 3, updatedAt = savedAt)
    val result =
        build(
            swapped("before", ReplacementResponse.ACCEPTED),
            swapped("after", ReplacementResponse.ACCEPTED),
            swapped("unknown", ReplacementResponse.ACCEPTED),
            progress =
                mapOf(
                    milk.productId to
                        mapOf(
                            line("before", now.minusSeconds(60)),
                            line("after", now.plusSeconds(60)),
                            lineIdentity("unknown", milk.productId) to
                                ShoppingChecklistLine("unknown", 2, purchased = true, version = 1),
                        )
                ),
        )

    val oat = result.items.single()
    // Milk ticked before the oat drink was proposed: the oat drink is still to buy, and its next
    // tick names the stored version.
    assertEquals(
        listOf("after" to true, "before" to false, "unknown" to false),
        oat.lines.map { it.orderId to it.purchased },
    )
    assertEquals(listOf(3L, 3L, 1L), oat.lines.map { it.version })
    assertEquals(2L, oat.purchasedQuantity)
    assertFalse(oat.purchased)
  }

  @Test
  fun proposedLineSharesItsRowWithTheLinesStillToBuy() {
    val row =
        build(paid(order("plain", milk)), swapped("pending", ReplacementResponse.PENDING))
            .items
            .single()
    assertEquals(listOf("plain"), row.lines.map { it.orderId })
    assertEquals(2, row.requiredQuantity)
    assertEquals(listOf("pending"), row.proposals.map { it.orderId })
  }

  @Test
  fun confirmedSkipStaysOnItsRowAsNotBoughtAndWinsOverAProposal() {
    val proposed = swapped("both", ReplacementResponse.PENDING)
    val row =
        build(
                paid(order("plain", milk)),
                paid(order("skipped", milk.copy(quantity = 3)), skipped = setOf(milk.productId)),
                proposed.copy(skipped = setOf(milk.productId)),
            )
            .items
            .single()
    assertEquals(listOf("plain"), row.lines.map { it.orderId })
    assertEquals(2L, row.requiredQuantity)
    assertEquals(
        listOf(ShoppingChecklistSkip("both", 2), ShoppingChecklistSkip("skipped", 3)),
        row.skipped,
    )
    assertTrue(row.proposals.isEmpty())
    // A row with only skipped lines has nothing to buy.
    val onlySkipped =
        build(paid(order("skipped", milk), skipped = setOf(milk.productId))).items.single()
    assertTrue(onlySkipped.lines.isEmpty())
    assertFalse(onlySkipped.purchased)
  }

  @Test
  fun authoritativeFinalAmountOverridesCapturedAmount() {
    assertEquals(200L, build(paid(order("settled", milk), final = 200)).totalAmountCents)
  }
}
