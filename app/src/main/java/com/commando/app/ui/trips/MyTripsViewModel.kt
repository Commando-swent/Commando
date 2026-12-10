package com.commando.app.ui.trips

// AI assistance: Claude Code.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.TripError
import com.commando.app.data.repository.TripRepository
import com.commando.app.data.repository.TripResult
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed class MyTripsUiState {
  data object Loading : MyTripsUiState()

  data class Content(val trips: List<Trip>, val overdueTripIds: Set<String> = emptySet()) :
      MyTripsUiState() {
    internal fun isPast(trip: Trip): Boolean =
        trip.id in overdueTripIds ||
            trip.status == TripStatus.COMPLETED ||
            trip.status == TripStatus.CANCELLED
  }

  data object Empty : MyTripsUiState()

  data class Error(val error: TripError) : MyTripsUiState()
}

/**
 * Loads the trips published by [ownerId]. It is created per signed-in account, so an account change
 * discards it together with the previous account's trips; trips owned by anyone else are never
 * displayed, even if a repository returns them.
 */
class MyTripsViewModel(
    private val repository: TripRepository,
    private val ownerId: String,
    private val now: () -> Instant = Instant::now,
) : ViewModel() {
  private val mutableState = MutableStateFlow<MyTripsUiState>(MyTripsUiState.Loading)
  val uiState: StateFlow<MyTripsUiState> = mutableState.asStateFlow()
  private var isLoading = false

  init {
    loadTrips()
  }

  fun retry() {
    loadTrips()
  }

  private fun loadTrips() {
    if (isLoading) return
    if (ownerId.isBlank()) {
      mutableState.value = MyTripsUiState.Error(TripError.PermissionDenied)
      return
    }
    // Set this before launching so repeated calls cannot start concurrent requests.
    isLoading = true
    mutableState.value = MyTripsUiState.Loading
    viewModelScope.launch {
      try {
        mutableState.value =
            when (val result = repository.getMyTrips()) {
              is TripResult.Success -> {
                val trips = result.data.filter { it.ownerId == ownerId }
                if (trips.isEmpty()) MyTripsUiState.Empty else groupTrips(trips, now())
              }
              is TripResult.Error -> MyTripsUiState.Error(result.error)
            }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        mutableState.value = MyTripsUiState.Error(TripError.Unknown)
      } finally {
        isLoading = false
      }
    }
  }

  private fun groupTrips(trips: List<Trip>, now: Instant): MyTripsUiState.Content {
    val overdue =
        trips
            .filter { it.status == TripStatus.PUBLISHED && (it.returnAt ?: it.scheduledAt) <= now }
            .mapTo(mutableSetOf(), Trip::id)
    val state = MyTripsUiState.Content(trips, overdue)
    val (past, active) = trips.partition(state::isPast)
    return state.copy(
        trips =
            active.sortedWith(compareBy(Trip::scheduledAt, Trip::id)) +
                past.sortedWith(compareByDescending(Trip::scheduledAt).thenBy(Trip::id))
    )
  }
}
