package com.commando.app.ui.profile

// AI assistance: OpenAI Codex.
import androidx.lifecycle.viewModelScope
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.ratings.FakeRatingRepository
import com.commando.app.data.repository.ratings.RatingError
import com.commando.app.data.repository.ratings.RatingRepository
import com.commando.app.data.repository.ratings.rating
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.model.NewRating
import com.commando.app.model.OrderStatus
import com.commando.app.model.RatingSummary
import com.commando.app.ui.orders.OrderPaymentFixture
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class MyReviewsViewModelTest {
  @get:Rule val main = MainDispatcherRule()
  private val trip = OrderPaymentFixture.trip
  private val otherTrip =
      trip.copy(id = "second", store = trip.store.copy(name = "Coop"), storeIds = listOf("coop"))
  private val foreignTrip = trip.copy(id = "foreign", ownerId = "other")
  private val order = OrderPaymentFixture.order.copy(status = OrderStatus.DELIVERED)
  private val uid = MutableStateFlow<String?>(trip.ownerId)
  private val ownedTrips = listOf(trip, otherTrip, foreignTrip)
  private val trips = spyk(FakeTripRepository(trip.ownerId, initialTrips = ownedTrips))
  private val seededOrders =
      listOf(
          order,
          order.copy(id = "a", tripId = otherTrip.id),
          order.copy(id = "older"),
          order.copy(id = "missing"),
          order.copy(id = "pending", status = OrderStatus.PENDING),
          order.copy(id = "submitted", tripId = foreignTrip.id, requesterId = trip.ownerId),
      )
  private val orders =
      spyk(FakeOrderRepository({ uid.value }, seededOrders, tripRepository = trips))
  private var time = order.createdAt
  private val ratings = spyk(FakeRatingRepository({ uid.value }, orders, trips, now = { time }))
  private val profiles = PublicProfileTestRepository()
  private lateinit var model: MyReviewsViewModel

  @After
  fun clear() {
    if (::model.isInitialized) model.viewModelScope.cancel()
  }

  private fun TestScope.start(source: RatingRepository = ratings) {
    model = MyReviewsViewModel(trips, orders, source, lazyOf(profiles), { uid.value }, uid)
    runCurrent()
  }

  private fun result() = (model.uiState.value as RepositoryResult.Success).data

  private suspend fun rate(id: String, score: Int, requester: String = order.requesterId) {
    uid.value = requester
    check(ratings.submitRating(NewRating(id, score)) is RepositoryResult.Success)
    uid.value = trip.ownerId
  }

  @Test
  fun listsOnlyReceivedRatingsAcrossOwnedTripsInStableNewestFirstOrder() = runTest {
    rate("older", 2)
    time = time.plusSeconds(1)
    rate(order.id, 5)
    rate("a", 5)
    rate("submitted", 1, trip.ownerId)
    profiles.read = { throw CancellationException("Public name interrupted") }
    start()
    assertEquals(
        listOf("a" to "Coop", order.id to trip.store.name, "older" to trip.store.name),
        result().reviews.map { it.rating.orderId to it.store },
    )
    assertEquals(4.0, result().average)
    assertEquals(listOf(5 to 2, 4 to 0, 3 to 0, 2 to 1, 1 to 0), result().distribution.toList())
    coVerify(exactly = 1) { ratings.getRatingSummary(trip.ownerId) }
    coVerify(exactly = 1) { trips.getMyTrips() }
    coVerify(exactly = 2) { orders.getOrdersForTrip(any()) }
    val reads = mutableListOf<String>()
    coVerify(exactly = 4) { ratings.getRatingForOrder(capture(reads)) }
    assertEquals(listOf("a", "missing", "older", order.id).sorted(), reads.sorted())
    assertEquals(listOf(order.requesterId), profiles.reads)
    assertTrue(result().reviews.all { it.requesterName == null })
    uid.value = foreignTrip.ownerId
    runCurrent()
    assertEquals(RepositoryResult.Error(RatingError.NotAuthenticated), model.uiState.value)
  }

  @Test
  fun failedSummaryCanRetryToConfirmedZeroWithoutScanningHistory() = runTest {
    val empty = RepositoryResult.Success(RatingSummary(trip.ownerId, 0, null))
    val foreign = RepositoryResult.Success(RatingSummary(foreignTrip.ownerId, 0, null))
    coEvery { ratings.getRatingSummary(trip.ownerId) } returnsMany
        listOf(RepositoryResult.Error(RatingError.Unknown), foreign, empty)
    start()
    repeat(2) {
      assertEquals(RepositoryResult.Error(RatingError.Unknown), model.uiState.value)
      model.refresh()
      runCurrent()
    }
    assertTrue(result().reviews.isEmpty())
    coVerifySequence { repeat(3) { ratings.getRatingSummary(trip.ownerId) } }
    verify { listOf(trips, orders) wasNot Called }
    assertTrue(profiles.reads.isEmpty())
  }

  @Test
  fun retriesCoreReadFailureWithOnlyOneLoadInFlight() = runTest {
    rate(order.id, 5)
    val saved = (ratings.getRatingForOrder(order.id) as RepositoryResult.Success).data!!
    val reply = CompletableDeferred<Unit>()
    var reads = 0
    val source =
        object : RatingRepository by ratings {
          override suspend fun getRatingForOrder(orderId: String) =
              when (++reads) {
                1 -> RepositoryResult.Error(RatingError.Unknown)
                2 -> throw CancellationException("Rating read interrupted")
                3 -> RepositoryResult.Success(saved.copy(orderId = orderId, commandoId = "other"))
                else -> ratings.getRatingForOrder(orderId).also { reply.await() }
              }
        }
    trips.forcedError = TripError.NetworkError
    start(source)
    repeat(5) {
      assertEquals(RepositoryResult.Error(RatingError.Unknown), model.uiState.value)
      coVerify(exactly = it) { orders.getOrdersForTrip(any()) }
      trips.forcedError = null
      orders.forcedError = if (it == 0) OrderError.NetworkError else null
      model.refresh()
      runCurrent()
    }
    repeat(2) { model.refresh() }
    runCurrent()
    assertEquals(4, reads)
    reply.complete(Unit)
    runCurrent()
    assertEquals(order.id, result().reviews.single().rating.orderId)
  }

  @Test
  fun signOutAndReturnToSameAccountCannotPublishAnInFlightReview() = runTest {
    rate(order.id, 5)
    val reply = profiles.deferRead()
    start()
    assertEquals(listOf(order.requesterId), profiles.reads)
    uid.value = null
    runCurrent()
    assertEquals(RepositoryResult.Error(RatingError.NotAuthenticated), model.uiState.value)
    uid.value = trip.ownerId
    model.refresh()
    reply.complete("Previous session")
    runCurrent()
    assertEquals(RepositoryResult.Error(RatingError.NotAuthenticated), model.uiState.value)
  }
}
