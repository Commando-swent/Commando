package com.commando.app.data.repository

// AI assistance: Claude Code (#420).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.payments.FakePaymentRepository
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.Location
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.Payment
import com.commando.app.model.PaymentMethod
import com.commando.app.model.PaymentStatus
import com.commando.app.model.Refund
import com.commando.app.model.RefundStatus
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.model.authorizesHandoff
import com.commando.app.model.matchesOrder
import com.commando.app.model.totalCents
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fixture order, Commando "commando" owns the trip; payments are visible to both participants. */
internal fun handoffOrder() =
    Order(
        "order-420",
        "trip-420",
        "requester-420",
        listOf(OrderItem("oat-milk", "Oat milk", 220, 2)),
        150,
        OrderStatus.ACCEPTED,
        Instant.parse("2026-12-01T10:00:00Z"),
    )

internal fun confirmedPayment(order: Order, status: PaymentStatus = PaymentStatus.CONFIRMED) =
    Payment(order.id, order.id, order.requesterId, order.totalCents, PaymentMethod.TWINT, status)

/** A fake payment backend holding [payments] for [order], owned by the trip's Commando. */
internal fun confirmedPayments(
    currentUserId: () -> String?,
    order: Order,
    payments: List<Payment> = listOf(confirmedPayment(order)),
    refunds: List<Refund> = emptyList(),
) =
    FakePaymentRepository(
        currentUserId,
        listOf(order),
        mapOf(order.tripId to "commando"),
        payments,
        refunds,
    )

class OrderHandoffPaymentTest {
  private val order = handoffOrder()
  private val confirmed = confirmedPayment(order)
  private val trips =
      FakeTripRepository(
          "commando",
          initialTrips =
              listOf(
                  Trip(
                      order.tripId,
                      "commando",
                      Location("Store", 46.5, 6.6),
                      order.createdAt,
                      Location("Campus", 46.5, 6.6),
                      TripStatus.PUBLISHED,
                      order.createdAt,
                      order.createdAt,
                  )
              ),
      )

  private fun orders(
      stored: Order = order,
      payments: PaymentRepository? = confirmedPayments({ "commando" }, stored),
  ) =
      FakeOrderRepository(
          { "commando" },
          listOf(stored),
          tripRepository = trips,
          paymentRepository = payments,
      )

  private suspend fun FakeOrderRepository.assertBlocked() {
    assertEquals(
        RepositoryResult.Error(OrderError.PaymentNotConfirmed),
        markReadyForHandoff(order.id),
    )
    assertEquals(RepositoryResult.Success(order), getOrderById(order.id))
  }

  @Test
  fun confirmedMatchingPaymentAllowsHandoffAndRepeatsStayIdempotent() = runTest {
    val orders = orders()
    val ready = RepositoryResult.Success(order.copy(status = OrderStatus.READY_FOR_HANDOFF))
    repeat(2) { assertEquals(ready, orders.markReadyForHandoff(order.id)) }
  }

  @Test
  fun missingPaymentBackendBlocksHandoff() = runTest { orders(payments = null).assertBlocked() }

  @Test
  fun missingPaymentBlocksHandoff() = runTest {
    orders(payments = confirmedPayments({ "commando" }, order, emptyList())).assertBlocked()
  }

  @Test
  fun unconfirmedPaymentStatusesBlockHandoff() = runTest {
    for (status in PaymentStatus.entries - PaymentStatus.CONFIRMED) {
      val payments =
          confirmedPayments({ "commando" }, order, listOf(confirmedPayment(order, status)))
      orders(payments = payments).assertBlocked()
    }
  }

  @Test
  fun mismatchedPaymentsBlockHandoff() = runTest {
    for (payment in
        listOf(
            confirmed.copy(requesterId = "someone-else"),
            confirmed.copy(amountCents = confirmed.amountCents - 1),
            confirmed.copy(id = "another-payment"),
        )) {
      orders(payments = confirmedPayments({ "commando" }, order, listOf(payment))).assertBlocked()
    }
  }

  @Test
  fun refundBlocksHandoffEvenWithConfirmedPayment() = runTest {
    val refund =
        Refund(
            "refund-${order.id}",
            order.id,
            order.id,
            order.requesterId,
            "commando",
            confirmed.amountCents,
            RefundStatus.PENDING,
        )
    orders(payments = confirmedPayments({ "commando" }, order, refunds = listOf(refund)))
        .assertBlocked()
  }

  @Test
  fun ineligibleOrdersStillReportTheirPersistedStatus() = runTest {
    for (status in OrderStatus.entries - OrderStatus.ACCEPTED - OrderStatus.READY_FOR_HANDOFF) {
      val stored = order.copy(status = status)
      assertEquals(
          RepositoryResult.Error(OrderError.AlreadyDecided(stored)),
          orders(stored, payments = null).markReadyForHandoff(stored.id),
      )
    }
  }

  @Test
  fun repeatedHandoffOfAReadyOrderNeedsNoPaymentRead() = runTest {
    val ready = order.copy(status = OrderStatus.READY_FOR_HANDOFF)
    assertEquals(RepositoryResult.Success(ready), orders(ready, null).markReadyForHandoff(ready.id))
  }

  @Test
  fun confirmedMatchingPaymentAuthorizesHandoff() {
    assertTrue(confirmed.authorizesHandoff(order))
  }

  @Test
  fun missingPaymentNeverAuthorizesHandoff() {
    assertFalse((null as Payment?).authorizesHandoff(order))
  }

  @Test
  fun matchingButUnconfirmedPaymentDoesNotAuthorizeHandoff() {
    val failed = confirmed.copy(status = PaymentStatus.FAILED)
    assertTrue(failed.matchesOrder(order))
    assertFalse(failed.authorizesHandoff(order))
  }

  @Test
  fun everyMismatchedFieldBreaksTheMatch() {
    for (payment in
        listOf(
            confirmed.copy(id = "other"),
            confirmed.copy(orderId = "other"),
            confirmed.copy(requesterId = "other"),
            confirmed.copy(amountCents = 0),
            confirmed.copy(amountCents = confirmed.amountCents + 1),
        )) {
      assertFalse(payment.matchesOrder(order))
    }
  }

  @Test
  fun aZeroTotalOrderCannotMatchAnyPayment() {
    val free = order.copy(commissionCents = 0, items = emptyList())
    assertFalse(confirmed.copy(amountCents = 0).matchesOrder(free))
  }
}
