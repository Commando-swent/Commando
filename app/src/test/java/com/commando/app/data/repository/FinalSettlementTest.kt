package com.commando.app.data.repository

import com.commando.app.data.repository.common.FirestoreDocument
import com.commando.app.data.repository.payments.PaymentFailure
import com.commando.app.data.repository.payments.withSettlement
import com.commando.app.model.*
import com.commando.app.ui.orders.OrderPaymentFixture
import org.junit.Assert.*
import org.junit.Test

/** Typed final amounts never turn an unresolved partial refund into lifecycle confirmation. */
class FinalSettlementTest {
  private val order = OrderPaymentFixture.order
  private val payment =
      Payment(
          order.id,
          order.id,
          order.requesterId,
          order.totalCents,
          PaymentMethod.CARD,
          PaymentStatus.CONFIRMED,
          "stripe",
      )
  private val final = payment.amountCents - 25

  private fun fields(status: RefundStatus = RefundStatus.CONFIRMED) =
      mapOf<String, Any?>(
          "orderId" to order.id,
          "requesterId" to order.requesterId,
          "termsRevision" to order.revision.toLong(),
          "capturedCents" to payment.amountCents,
          "finalAmountCents" to final,
          "refundedCents" to if (status == RefundStatus.CONFIRMED) 25L else 0L,
          "status" to status.name,
      )

  private fun decode(data: Map<String, Any?>) =
      payment.withSettlement(order, FirestoreDocument(order.id, data))

  @Test
  fun confirmedDifferenceExposesBothTheFinalAmountAndRecordedRefund() {
    val result = decode(fields())
    assertEquals(final, result.finalAmountCents)
    assertEquals(FinalSettlement(final, 25, RefundStatus.CONFIRMED), result.settlement)
    assertEquals(payment.amountCents, result.amountCents)
  }

  @Test
  fun unresolvedOutcomesNeverFillTheConfirmedLifecycleField() {
    for (status in listOf(RefundStatus.PENDING, RefundStatus.FAILED, RefundStatus.UNCERTAIN)) {
      val result = decode(fields(status))
      assertNull(result.finalAmountCents)
      assertEquals(FinalSettlement(final, 0, status), result.settlement)
    }
  }

  @Test
  fun unchangedTotalAllowsAConfirmedZeroRefund() {
    val result =
        decode(fields() + mapOf("finalAmountCents" to payment.amountCents, "refundedCents" to 0L))
    assertEquals(payment.amountCents, result.finalAmountCents)
    assertEquals(0L, result.settlement!!.refundedCents)
  }

  @Test
  fun inconsistentParticipantRevisionAndCaptureAreRejected() {
    for (change in
        listOf(
            "orderId" to "another",
            "requesterId" to "another",
            "termsRevision" to order.revision.toLong() + 1,
            "capturedCents" to payment.amountCents + 1,
        )) {
      assertThrows(PaymentFailure::class.java) { decode(fields() + change) }
    }
  }

  @Test
  fun impossibleRefundBalancesAndUnknownStatusAreRejected() {
    for (change in
        listOf(
            "finalAmountCents" to -1L,
            "finalAmountCents" to payment.amountCents + 1,
            "refundedCents" to -1L,
            "refundedCents" to 26L,
            "status" to "LOCAL_SUCCESS",
        )) {
      assertThrows(PaymentFailure::class.java) { decode(fields() + change) }
    }
    assertThrows(PaymentFailure::class.java) {
      decode(fields(RefundStatus.PENDING) + ("refundedCents" to 25L))
    }
  }

  @Test
  fun missingSettlementPreservesTheOriginalPayment() {
    assertSame(payment, payment.withSettlement(order, null))
  }

  @Test
  fun settlementEventsUseStableOrderIdsAndExistingDecisionPreferences() {
    val disabled = NotificationPreferences(orderDecisions = false)
    for (type in
        listOf(
            NotificationEventType.ORDER_FINAL_AMOUNT,
            NotificationEventType.ORDER_PARTIAL_REFUND,
        )) {
      assertEquals("${order.id}_${type.name}", type.eventId(order.id))
      assertFalse(disabled.allows(type))
      assertTrue(NotificationPreferences().allows(type))
    }
  }
}
