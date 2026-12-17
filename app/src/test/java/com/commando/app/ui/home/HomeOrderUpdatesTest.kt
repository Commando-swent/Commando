package com.commando.app.ui.home

// AI assistance: OpenAI Codex.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderNegotiationRepository
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.model.*
import com.commando.app.ui.orders.NegotiationFixture
import com.commando.app.ui.orders.OrderPaymentFixture
import io.mockk.coEvery
import io.mockk.mockk
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeOrderUpdatesTest {
  private val now = Instant.parse("2026-12-17T12:00:00Z")
  private val clock = Clock.fixed(now, ZoneOffset.UTC)
  private val original = NegotiationFixture.snapshot
  private val start = now.plusSeconds(3600)
  private val offer =
      original.copy(
          trip = original.trip.copy(scheduledAt = start),
          offer =
              original.offer.copy(terms = original.offer.terms.copy(at = start.plusSeconds(3600))),
      )
  private val negotiation = mockk<OrderNegotiationRepository>()

  private suspend fun offerLabel(user: String = offer.trip.ownerId): HomeOrderUpdate? =
      observeHomeOrderUpdates(
              listOf(offer.order),
              user,
              false,
              negotiation,
              null,
              clock = clock,
          )
          .first()[offer.order.id]

  @Test
  fun acceptedSummaryDistinguishesPaymentAndHandoffStatesForEachRole() = runTest {
    val order = OrderPaymentFixture.order.copy(paymentDueAt = now.plusSeconds(3600))
    val payments = mockk<PaymentRepository>()
    suspend fun update(stored: Order, requester: Boolean): HomeOrderUpdate? =
        observeHomeOrderUpdates(
                listOf(stored),
                if (requester) stored.requesterId else OrderPaymentFixture.trip.ownerId,
                requester,
                null,
                payments,
                clock = clock,
            )
            .first()[stored.id]

    coEvery { payments.getPayment(order.id) } returns RepositoryResult.Success(null)
    assertEquals(HomeOrderUpdate.PAY, update(order, true))
    assertEquals(HomeOrderUpdate.WAITING_FOR_PAYMENT, update(order, false))
    assertEquals(
        HomeOrderUpdate.PAYMENT_OVERDUE,
        update(order.copy(paymentDueAt = Instant.EPOCH), true),
    )
    assertEquals(HomeOrderUpdate.ACCEPTED, update(order.copy(paymentDueAt = null), true))

    coEvery { payments.getPayment(order.id) } returns
        RepositoryResult.Success(OrderPaymentFixture.payment(PaymentStatus.PENDING))
    assertEquals(HomeOrderUpdate.ACCEPTED, update(order, true))
    coEvery { payments.getPayment(order.id) } returns
        RepositoryResult.Success(OrderPaymentFixture.payment(PaymentStatus.FAILED))
    assertEquals(HomeOrderUpdate.PAY, update(order, true))
    coEvery { payments.getPayment(order.id) } returns
        RepositoryResult.Success(OrderPaymentFixture.payment(PaymentStatus.CONFIRMED))
    assertEquals(HomeOrderUpdate.PAYMENT_CONFIRMED, update(order, true))

    val handoff = order.copy(status = OrderStatus.READY_FOR_HANDOFF)
    assertEquals(HomeOrderUpdate.CONFIRM_RECEIPT, update(handoff, true))
    assertEquals(HomeOrderUpdate.HANDOFF, update(handoff, false))
    assertEquals(null, update(order.copy(status = OrderStatus.DELIVERED), true))
  }

  @Test
  fun pendingReplacementNeedsAReplyOnlyWhileTheWindowIsOpen() = runTest {
    val item = OrderItem("milk", "Milk", 220, 1)
    val order = NegotiationFixture.order.copy(status = OrderStatus.ACCEPTED, items = listOf(item))
    val repository = mockk<SubstitutionRepository>()
    suspend fun update() =
        observeHomeOrderUpdates(
                listOf(order),
                order.requesterId,
                true,
                null,
                null,
                repository,
                clock,
            )
            .first()[order.id]
    assertEquals(
        HomeOrderUpdate.ACCEPTED,
        observeHomeOrderUpdates(
                listOf(order),
                "another-requester",
                true,
                null,
                null,
                repository,
                clock,
            )
            .first()[order.id],
    )
    val proposal = ReplacementProposal(item.productId, "Oat", 200, ReplacementResponse.PENDING, now)
    coEvery { repository.getReplacements(order.id) } returns
        RepositoryResult.Success(mapOf(item.productId to proposal))
    assertEquals(HomeOrderUpdate.REPLACEMENT, update())
    for (closed in
        listOf(
            proposal.copy(response = ReplacementResponse.DECLINED),
            proposal.copy(proposedAt = Instant.EPOCH),
        )) {
      coEvery { repository.getReplacements(order.id) } returns
          RepositoryResult.Success(mapOf(item.productId to closed))
      assertEquals(HomeOrderUpdate.ACCEPTED, update())
    }
  }

  @Test
  fun onlyParticipantsSeeTheCurrentOfferAction() = runTest {
    coEvery { negotiation[offer.order.id] } returns RepositoryResult.Success(offer)
    assertEquals(HomeOrderUpdate.OFFER_TO_REVIEW, offerLabel())
    assertEquals(HomeOrderUpdate.PENDING, offerLabel("someone-else"))
  }

  @Test
  fun staleOrExpiredOffersFallBackToPending() = runTest {
    val outdated =
        listOf(
            offer.copy(order = offer.order.copy(id = "other")),
            offer.copy(order = offer.order.copy(revision = offer.order.revision + 1)),
            offer.copy(status = OfferStatus.AGREED),
            offer.copy(
                offer = offer.offer.copy(terms = offer.offer.terms.copy(at = Instant.EPOCH))
            ),
        )
    for (stale in outdated) {
      coEvery { negotiation[offer.order.id] } returns RepositoryResult.Success(stale)
      assertEquals(HomeOrderUpdate.PENDING, offerLabel())
    }
  }

  @Test
  fun confirmedTripStartClosesTheOffer() = runTest {
    coEvery { negotiation[offer.order.id] } returns
        RepositoryResult.Success(
            offer.copy(trip = offer.trip.copy(status = TripStatus.IN_PROGRESS))
        )
    assertEquals(HomeOrderUpdate.OFFERS_CLOSED, offerLabel())
  }

  @Test
  fun unavailableOfferFallsBackToPending() = runTest {
    coEvery { negotiation[offer.order.id] } throws IllegalStateException("Offer read unavailable")
    assertEquals(HomeOrderUpdate.PENDING, offerLabel())
  }

  @Test
  fun counterofferActionFollowsTheRecipientInBothDirections() = runTest {
    val original = NegotiationFixture.snapshot
    val scheduled = now.plusSeconds(3600)
    val trip = original.trip.copy(scheduledAt = scheduled)
    val order = original.order
    val repository = mockk<OrderNegotiationRepository>()
    val cases = listOf(trip.ownerId, order.requesterId)
    for (proposer in cases) {
      coEvery { repository[order.id] } returns
          RepositoryResult.Success(
              original.copy(
                  trip = trip,
                  offer =
                      original.offer.copy(
                          revision = 1,
                          proposerId = proposer,
                          terms = original.offer.terms.copy(at = scheduled.plusSeconds(3600)),
                      ),
              )
          )
      val requester =
          observeHomeOrderUpdates(
                  listOf(order),
                  order.requesterId,
                  true,
                  repository,
                  null,
                  clock = clock,
              )
              .first()
      val commando =
          observeHomeOrderUpdates(
                  listOf(order),
                  trip.ownerId,
                  false,
                  repository,
                  null,
                  clock = clock,
              )
              .first()
      if (proposer == trip.ownerId) {
        assertEquals(HomeOrderUpdate.COUNTEROFFER_TO_REVIEW, requester[order.id])
        assertEquals(HomeOrderUpdate.WAITING_FOR_REQUESTER, commando[order.id])
      } else {
        assertEquals(HomeOrderUpdate.WAITING_FOR_COMMANDO, requester[order.id])
        assertEquals(HomeOrderUpdate.COUNTEROFFER_TO_REVIEW, commando[order.id])
      }
    }
  }
}
