package com.commando.app.ui.home

// AI assistance: OpenAI Codex.
import androidx.annotation.StringRes
import com.commando.app.R
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderNegotiationRepository
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.model.OfferStatus
import com.commando.app.model.Order
import com.commando.app.model.OrderStatus
import com.commando.app.model.PaymentStatus
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.authorizesHandoff
import com.commando.app.model.statusAt
import com.commando.app.ui.common.runUiOperation
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow

enum class HomeOrderUpdate(@StringRes val label: Int, @StringRes val action: Int? = null) {
  PENDING(R.string.home_order_pending),
  OFFERS_CLOSED(R.string.negotiation_closed),
  OFFER_TO_REVIEW(R.string.home_order_offer_to_review, R.string.home_order_review_offer),
  COUNTEROFFER_TO_REVIEW(R.string.home_order_counteroffer, R.string.home_order_review_offer),
  WAITING_FOR_COMMANDO(R.string.negotiation_waiting_owner),
  WAITING_FOR_REQUESTER(R.string.negotiation_waiting_requester),
  REPLACEMENT(R.string.replacement_answers_title, R.string.home_review_replacement),
  ACCEPTED(R.string.home_order_accepted),
  PAY(R.string.home_order_payment_due, R.string.home_order_review_payment),
  WAITING_FOR_PAYMENT(R.string.home_order_waiting_payment),
  PAYMENT_CONFIRMED(R.string.home_order_payment_confirmed),
  PAYMENT_OVERDUE(R.string.order_stage_payment_overdue_title),
  HANDOFF(R.string.home_order_handoff_ready),
  CONFIRM_RECEIPT(R.string.home_order_handoff_ready, R.string.order_confirm_receipt),
}

internal fun Order.homeUpdate(requester: Boolean): HomeOrderUpdate? =
    when (status) {
      OrderStatus.PENDING -> HomeOrderUpdate.PENDING
      OrderStatus.ACCEPTED -> HomeOrderUpdate.ACCEPTED
      OrderStatus.READY_FOR_HANDOFF ->
          if (requester) HomeOrderUpdate.CONFIRM_RECEIPT else HomeOrderUpdate.HANDOFF
      else -> null
    }

private const val ORDER_UPDATE_INTERVAL_MILLIS = 15_000L

/**
 * Reads the update relevant to each visible order: open offers, or replacement/payment status.
 * Callers keep the flow active only while their screen is visible and online.
 */
internal fun observeHomeOrderUpdates(
    orders: List<Order>,
    userId: String,
    requester: Boolean,
    negotiation: OrderNegotiationRepository?,
    payments: PaymentRepository?,
    replacements: SubstitutionRepository? = null,
    clock: Clock = Clock.systemUTC(),
) = flow {
  while (true) {
    val now = clock.instant()
    emit(
        orders
            .mapNotNull { order ->
              val fallback = order.homeUpdate(requester) ?: return@mapNotNull null
              val update =
                  runUiOperation(onFailure = { _ -> fallback }) {
                    readHomeOrderUpdate(
                        order,
                        userId,
                        requester,
                        negotiation,
                        payments,
                        replacements,
                        now,
                    ) ?: fallback
                  }
              order.id to update
            }
            .toMap()
    )
    delay(ORDER_UPDATE_INTERVAL_MILLIS)
  }
}

private suspend fun readHomeOrderUpdate(
    order: Order,
    userId: String,
    requester: Boolean,
    negotiation: OrderNegotiationRepository?,
    payments: PaymentRepository?,
    replacements: SubstitutionRepository?,
    now: Instant,
): HomeOrderUpdate? =
    when (order.status) {
      OrderStatus.PENDING -> pendingUpdate(order, userId, requester, negotiation, now)
      OrderStatus.ACCEPTED -> {
        val proposals =
            if (requester && order.requesterId == userId)
                (replacements?.getReplacements(order.id) as? RepositoryResult.Success)?.data
            else null
        if (
            order.items.any {
              proposals?.get(it.productId)?.statusAt(now) == ReplacementStatus.PENDING
            }
        )
            HomeOrderUpdate.REPLACEMENT
        else acceptedUpdate(order, requester, payments, now)
      }
      else -> null
    }

private suspend fun pendingUpdate(
    order: Order,
    userId: String,
    requester: Boolean,
    repository: OrderNegotiationRepository?,
    now: Instant,
): HomeOrderUpdate {
  val snapshot = (repository?.get(order.id) as? RepositoryResult.Success)?.data
  if (
      snapshot == null ||
          snapshot.order.id != order.id ||
          snapshot.order.revision != order.revision ||
          snapshot.status != OfferStatus.OPEN ||
          !snapshot.isParticipant(userId) ||
          !snapshot.acceptsTerms(snapshot.offer.terms, now)
  )
      return HomeOrderUpdate.PENDING
  if (!snapshot.canRespond(snapshot.nextActorId)) return HomeOrderUpdate.OFFERS_CLOSED
  if (snapshot.nextActorId == userId) {
    return if (snapshot.offer.revision > 0) HomeOrderUpdate.COUNTEROFFER_TO_REVIEW
    else HomeOrderUpdate.OFFER_TO_REVIEW
  }
  return if (requester) HomeOrderUpdate.WAITING_FOR_COMMANDO
  else HomeOrderUpdate.WAITING_FOR_REQUESTER
}

private suspend fun acceptedUpdate(
    order: Order,
    requester: Boolean,
    repository: PaymentRepository?,
    now: Instant,
): HomeOrderUpdate {
  val result = repository?.getPayment(order.id)
  if (result !is RepositoryResult.Success) return HomeOrderUpdate.ACCEPTED
  val payment = result.data
  if (payment.authorizesHandoff(order)) return HomeOrderUpdate.PAYMENT_CONFIRMED
  if (payment != null && payment.status != PaymentStatus.FAILED) return HomeOrderUpdate.ACCEPTED
  val deadline = order.paymentDueAt ?: return HomeOrderUpdate.ACCEPTED
  return when {
    deadline <= now -> HomeOrderUpdate.PAYMENT_OVERDUE
    requester -> HomeOrderUpdate.PAY
    else -> HomeOrderUpdate.WAITING_FOR_PAYMENT
  }
}
