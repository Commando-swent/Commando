package com.commando.app.ui.home

// AI assistance: OpenAI Codex.
import com.commando.app.model.OrderStatus
import com.commando.app.ui.orders.NegotiationFixture
import org.junit.Assert.*
import org.junit.Test

class HomeDashboardTest {
  private val current = NegotiationFixture.order.copy(revision = 3)

  @Test
  fun onlyAConfirmedUpdateForTheSameRequesterRefreshesHome() {
    val requester = current.requesterId
    assertFalse(shouldRefreshHomeOrder(requester, current, null))
    assertFalse(shouldRefreshHomeOrder(requester, current, current))
    assertFalse(shouldRefreshHomeOrder(requester, current, current.copy(revision = 2)))
    assertFalse(
        shouldRefreshHomeOrder(requester, current, current.copy(id = "different", revision = 4))
    )
    assertFalse(
        shouldRefreshHomeOrder(
            requester,
            current,
            current.copy(requesterId = "other", revision = 4),
        )
    )
    assertTrue(shouldRefreshHomeOrder(requester, current, current.copy(revision = 4)))
    assertTrue(
        shouldRefreshHomeOrder(requester, current, current.copy(status = OrderStatus.ACCEPTED))
    )
  }

  @Test
  fun incomingRowsUseTheRequestersFirstTwoInitialsAndTolerateMissingNames() {
    val second = current.copy(id = "second", requesterId = "other")
    val rows =
        homeIncomingRows(
            listOf(current, second),
            mapOf(current.requesterId to "  Ana  Pérez Silva "),
        )
    assertEquals(listOf("AP", ""), rows.map(HomeIncomingRow::initials))
    assertEquals(listOf(2, 1), rows.map(HomeIncomingRow::number))
  }
}
