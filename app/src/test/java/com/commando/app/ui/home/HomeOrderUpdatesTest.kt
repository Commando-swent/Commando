package com.commando.app.ui.home

// AI assistance: OpenAI Codex.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderNegotiationRepository
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.model.*
import com.commando.app.ui.orders.NegotiationFixture
import io.mockk.coEvery
import io.mockk.mockk
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeOrderUpdatesTest {
  @Test
  fun pendingReplacementNeedsAReplyOnlyWhileTheWindowIsOpen() = runTest {
    val item = OrderItem("milk", "Milk", 220, 1)
    val order = NegotiationFixture.order.copy(status = OrderStatus.ACCEPTED, items = listOf(item))
    val repository = mockk<SubstitutionRepository>()
    suspend fun update() =
        observeHomeOrderUpdates(listOf(order), order.requesterId, true, null, null, repository)
            .first()[order.id]
    val proposal =
        ReplacementProposal(item.productId, "Oat", 200, ReplacementResponse.PENDING, Instant.now())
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
  fun counterofferActionFollowsTheRecipientInBothDirections() = runTest {
    val original = NegotiationFixture.snapshot
    val scheduled = Instant.now().plusSeconds(3600)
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
          observeHomeOrderUpdates(listOf(order), order.requesterId, true, repository, null).first()
      val commando =
          observeHomeOrderUpdates(listOf(order), trip.ownerId, false, repository, null).first()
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
