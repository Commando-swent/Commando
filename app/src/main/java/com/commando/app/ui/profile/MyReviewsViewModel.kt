package com.commando.app.ui.profile

// AI assistance: OpenAI Codex.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.profile.PublicProfileRepository
import com.commando.app.data.repository.ratings.RatingError
import com.commando.app.data.repository.ratings.RatingRepository
import com.commando.app.data.repository.ratings.RatingResult
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.OrderStatus
import com.commando.app.model.Rating
import com.commando.app.ui.orders.RATING_SCORE_RANGE
import com.commando.app.ui.session.SessionGuard
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/** Received feedback with its store and the requester's published name, when available. */
internal data class ReceivedReview(
    val rating: Rating,
    val store: String,
    val requesterName: String? = null,
)

/** One successful load and the statistics calculated from those same reviews. */
internal class ReceivedReviews(val reviews: List<ReceivedReview>) {
  val average = reviews.takeIf { it.isNotEmpty() }?.map { it.rating.score }?.average()
  val distribution =
      RATING_SCORE_RANGE.reversed().associateWith { score ->
        reviews.count { it.rating.score == score }
      }
}

/** Loads received feedback for one Profile destination and its signed-in session. */
internal class MyReviewsViewModel(
    private val trips: TripRepository,
    private val orders: OrderRepository,
    private val ratings: RatingRepository,
    private val profiles: Lazy<PublicProfileRepository>,
    currentUserId: () -> String?,
    sessionChanges: Flow<String?>,
) : ViewModel() {
  private val session = SessionGuard(currentUserId)
  private val ended = RepositoryResult.Error(RatingError.NotAuthenticated)
  private val state = MutableStateFlow<RatingResult<ReceivedReviews>?>(null)
  /** Null while loading; success can contain an empty list. */
  val uiState = state.asStateFlow()
  private var load: Job? = null

  init {
    viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
      sessionChanges.firstOrNull { session.hasEnded(it) }
      if (session.ended) {
        load?.cancel()
        state.value = ended
      }
    }
    refresh()
  }

  /** Starts one server-backed load at a time and replaces the previous state. */
  fun refresh() {
    val uid = session.initialUserId
    if (uid.isNullOrBlank() || session.hasEnded()) {
      state.value = ended
      return
    }
    if (load?.isActive == true) return
    state.value = null
    load =
        viewModelScope.launch(start = CoroutineStart.LAZY) {
          val result =
              try {
                fetch(uid)?.let { RepositoryResult.Success(ReceivedReviews(it)) }
              } catch (_: Exception) {
                ensureActive()
                null
              }
          ensureActive()
          state.value =
              if (session.hasEnded()) ended
              else result ?: RepositoryResult.Error(RatingError.Unknown)
        }
    load?.start()
  }

  private suspend fun fetch(uid: String): List<ReceivedReview>? {
    val context = currentCoroutineContext()
    val summary = (ratings.getRatingSummary(uid) as? RepositoryResult.Success)?.data ?: return null
    if (summary.commandoId != uid) return null
    if (summary.ratingCount == 0) return emptyList()
    context.ensureActive()
    val owned = (trips.getMyTrips() as? RepositoryResult.Success)?.data ?: return null
    val reviews = mutableListOf<ReceivedReview>()
    for (trip in owned) {
      context.ensureActive()
      if (trip.ownerId != uid) return null
      val ordersForTrip =
          orders.getOrdersForTrip(trip.id) as? RepositoryResult.Success ?: return null
      for (order in ordersForTrip.data) {
        if (order.status != OrderStatus.DELIVERED) continue
        context.ensureActive()
        val result = ratings.getRatingForOrder(order.id) as? RepositoryResult.Success ?: return null
        val review = result.data ?: continue
        if (review.commandoId != uid) return null
        reviews += ReceivedReview(review, trip.store.name)
      }
    }
    val newestFirst = compareByDescending<ReceivedReview> { it.rating.createdAt }
    val names = mutableMapOf<String, String?>()
    return reviews.sortedWith(newestFirst.thenBy { it.rating.orderId }).map { review ->
      context.ensureActive()
      val requester = review.rating.requesterId
      if (requester !in names) names[requester] = publicName(requester)
      review.copy(requesterName = names[requester])
    }
  }

  private suspend fun publicName(uid: String): String? =
      try {
        profiles.value.getDisplayName(uid)?.takeUnless(String::isBlank)
      } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
      }
}
