package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Confirmed snapshot ordering and ambiguity safety.
import com.commando.app.model.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class OrderConfirmationReconciliationTest {
  private val now = Instant.parse("2030-01-01T00:00:00Z")
  private val order =
      Order(
          "order",
          "trip",
          "requester",
          listOf(OrderItem("milk", "Milk", 100, 1)),
          25,
          OrderStatus.PENDING,
          now,
      )
  private val trip =
      Trip(
          "trip",
          "owner",
          Location("Store", 0.0, 0.0),
          now,
          Location("EPFL", 0.0, 0.0),
          TripStatus.PUBLISHED,
          now,
          now,
      )

  private fun content(value: Order) = OrderDetailsUiState.Content(value, trip, "requester")

  @Test
  fun laterLifecycleConfirmationWinsInBothArrivalOrders() {
    for ((before, after) in
        listOf(
            OrderStatus.PENDING to OrderStatus.REJECTED,
            OrderStatus.PENDING to OrderStatus.ACCEPTED,
            OrderStatus.PENDING to OrderStatus.CANCELLED,
            OrderStatus.ACCEPTED to OrderStatus.READY_FOR_HANDOFF,
            OrderStatus.READY_FOR_HANDOFF to OrderStatus.DELIVERED,
            OrderStatus.PENDING to OrderStatus.DELIVERED,
            OrderStatus.ACCEPTED to OrderStatus.DELIVERED,
        )) {
      val older = content(order.copy(status = before))
      // Acceptance may also freeze a negotiated fee and deadline without an edit revision.
      val newer = content(order.copy(status = after, commissionCents = 50, paymentDueAt = now))
      assertEquals(newer, reconcileOrderConfirmations(older, newer))
      assertEquals(newer, reconcileOrderConfirmations(newer, older))
    }
  }

  @Test
  fun aLaterPendingEditWinsInEitherArrivalOrder() {
    val before = content(order)
    val after = content(order.copy(revision = 1, commissionCents = 50))
    assertEquals(after, reconcileOrderConfirmations(before, after))
    assertEquals(after, reconcileOrderConfirmations(after, before))
  }

  @Test
  fun incompatibleTerminalOrBusinessEvidenceDisablesActions() {
    val accepted = content(order.copy(status = OrderStatus.ACCEPTED))
    for ((first, second) in
        listOf(
            content(order.copy(status = OrderStatus.REJECTED)) to
                content(order.copy(status = OrderStatus.CANCELLED)),
            accepted to accepted.copy(order = accepted.order.copy(commissionCents = 50)),
            content(order.copy(revision = 2)) to accepted,
        )) {
      assertFalse(reconcileOrderConfirmations(first, second).live)
      assertFalse(reconcileOrderConfirmations(second, first).live)
    }
  }

  @Test
  fun differentIdentitiesCannotBeReconciled() {
    for (other in
        listOf(
            order.copy(id = "other"),
            order.copy(tripId = "other"),
            order.copy(requesterId = "other"),
            order.copy(createdAt = now.plusSeconds(1)),
        )) assertFalse(reconcileOrderConfirmations(content(order), content(other)).live)
  }

  @Test
  fun equalConfirmationAndFreshObservationOfCachedDataRemainUsable() {
    val confirmed = content(order)
    assertEquals(confirmed, reconcileOrderConfirmations(confirmed, confirmed))
    assertEquals(confirmed, reconcileOrderConfirmations(confirmed.copy(live = false), confirmed))
  }
}
