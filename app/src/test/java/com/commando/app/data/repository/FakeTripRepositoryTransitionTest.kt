package com.commando.app.data.repository

// AI assistance: Claude Code (trip cancellation: #449).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripError.*
import com.commando.app.model.*
import com.commando.app.model.OrderStatus.ACCEPTED
import com.commando.app.model.OrderStatus.DELIVERED
import com.commando.app.model.OrderStatus.PENDING
import com.commando.app.model.OrderStatus.READY_FOR_HANDOFF
import com.commando.app.model.OrderStatus.REJECTED
import com.commando.app.model.TripStatus.CANCELLED
import com.commando.app.model.TripStatus.COMPLETED
import com.commando.app.model.TripStatus.IN_PROGRESS
import com.commando.app.model.TripStatus.PUBLISHED
import com.commando.app.model.TripTransition.*
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeTripRepositoryTransitionTest {
  private class Case(
      val transition: TripTransition,
      val status: TripStatus,
      val orders: List<OrderStatus> = emptyList(),
      val error: TripError? = null,
  )

  @Test
  fun transitions_succeedRepeatOrFailAccordingToStatusAndOrders() = runTest {
    val open = listOf(PENDING, ACCEPTED, READY_FOR_HANDOFF)
    val settled = listOf(REJECTED, OrderStatus.CANCELLED, DELIVERED)
    val cases =
        listOf(
            Case(CLOSE, PUBLISHED, open), // closing does not wait for open orders
            Case(COMPLETE, IN_PROGRESS),
            Case(COMPLETE, IN_PROGRESS, settled),
            Case(CLOSE, IN_PROGRESS, open), // repeat
            Case(COMPLETE, COMPLETED, open), // repeat: orders are not consulted
            Case(COMPLETE, PUBLISHED, error = InvalidTransition),
            Case(CLOSE, COMPLETED, error = InvalidTransition),
            Case(CLOSE, CANCELLED, error = InvalidTransition),
            Case(COMPLETE, CANCELLED, error = InvalidTransition),
            Case(CANCEL, PUBLISHED, settled),
            Case(CANCEL, CANCELLED, open), // repeat: orders are not consulted
            Case(CANCEL, IN_PROGRESS, error = InvalidTransition),
            Case(CANCEL, COMPLETED, error = InvalidTransition),
        ) +
            listOf(COMPLETE to IN_PROGRESS, CANCEL to PUBLISHED).flatMap { (transition, status) ->
              open.map { Case(transition, status, settled + it, OrdersStillOpen) }
            }
    for (case in cases) {
      val after =
          if (case.error != null || case.status == case.transition.target) trip(case.status)
          else trip(case.transition.target, updatedAt = NOW)
      val expected =
          case.error?.let { RepositoryResult.Error(it) } ?: RepositoryResult.Success(after)
      val repository = repository(trip(case.status), case.orders)

      assertEquals(case.toString(), expected, repository.transitionTrip(ID, case.transition))
      assertEquals(after, repository.getTripById(ID).successData())
    }
  }

  @Test
  fun close_leavesDiscoveryButStaysInMyTrips() = runTest {
    val repository = repository(trip(PUBLISHED))
    assertEquals(1, repository.getUpcomingTrips().successData().size)
    val closed = repository.transitionTrip(ID, CLOSE).successData()
    assertTrue(repository.getUpcomingTrips().successData().isEmpty())
    assertEquals(listOf(closed), repository.getMyTrips().successData())
  }

  @Test
  fun cancel_leavesDiscoveryButStaysInMyTrips() = runTest {
    val repository = repository(trip(PUBLISHED))
    val cancelled = repository.transitionTrip(ID, CANCEL).successData()
    assertEquals(CANCELLED, cancelled.status)
    assertTrue(repository.getUpcomingTrips().successData().isEmpty())
    assertEquals(listOf(cancelled), repository.getMyTrips().successData())
  }

  @Test
  fun otherFailures_areReportedAndLeaveTheTripUntouched() = runTest {
    val repository = repository(trip(PUBLISHED))
    val errors =
        listOf("", "a/b", ".", "..").associateWith { InvalidData } + ("missing" to NotFound)
    for ((id, error) in errors) {
      assertEquals(id, RepositoryResult.Error(error), repository.transitionTrip(id, CLOSE))
    }
    val requester = repository(trip(PUBLISHED), user = "requester")
    assertEquals(RepositoryResult.Error(PermissionDenied), requester.transitionTrip(ID, CLOSE))
    assertEquals(trip(PUBLISHED), requester.getTripById(ID).successData())
    assertEquals(trip(PUBLISHED), repository.getTripById(ID).successData())
    repository.forcedError = NetworkError
    assertEquals(RepositoryResult.Error(NetworkError), repository.transitionTrip(ID, CLOSE))
  }

  private fun repository(
      trip: Trip,
      orders: List<OrderStatus> = emptyList(),
      user: String = "owner",
  ) = FakeTripRepository(user, { NOW }, listOf(trip), { orders })

  private fun trip(status: TripStatus, updatedAt: Instant = EARLIER) =
      Trip(ID, "owner", PLACE, LATER, PLACE, status, EARLIER, updatedAt)

  private companion object {
    const val ID = "trip-1"
    const val TRIP_LEAD_SECONDS = 3_600L
    val NOW: Instant = Instant.parse("2026-10-04T12:00:00Z")
    val EARLIER: Instant = NOW.minusSeconds(TRIP_LEAD_SECONDS)
    val LATER: Instant = NOW.plusSeconds(TRIP_LEAD_SECONDS)
    val PLACE = Location("Migros", 46.5191, 6.6332)
  }
}
