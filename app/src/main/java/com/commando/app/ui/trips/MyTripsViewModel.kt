package com.commando.app.ui.trips

// AI assistance: Claude Code.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.ui.common.LoadingGuard
import com.commando.app.ui.common.runUiOperation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed class MyTripsUiState {
  data object Loading : MyTripsUiState()

  data class Content(val trips: List<Trip>) : MyTripsUiState()

  data object Empty : MyTripsUiState()

  data class Error(val error: TripError) : MyTripsUiState()
}

/**
 * Loads the trips published by [ownerId]. It is created per signed-in account, so an account change
 * discards it together with the previous account's trips; trips owned by anyone else are never
 * displayed, even if a repository returns them.
 */
class MyTripsViewModel(private val repository: TripRepository, private val ownerId: String) :
    ViewModel() {
  private val mutableState = MutableStateFlow<MyTripsUiState>(MyTripsUiState.Loading)
  val uiState: StateFlow<MyTripsUiState> = mutableState.asStateFlow()
  private val loading = LoadingGuard()

  init {
    loadTrips()
  }

  fun retry() {
    loadTrips()
  }

  private fun loadTrips() {
    if (ownerId.isBlank()) {
      mutableState.value = MyTripsUiState.Error(TripError.PermissionDenied)
      return
    }
    loading.launch(viewModelScope, onStart = { mutableState.value = MyTripsUiState.Loading }) {
      runUiOperation(
          onFailure = { _ -> mutableState.value = MyTripsUiState.Error(TripError.Unknown) }
      ) {
        mutableState.value =
            when (val result = repository.getMyTrips()) {
              is RepositoryResult.Success -> {
                val trips = result.data.filter { it.ownerId == ownerId }.sortedWith(DISPLAY_ORDER)
                if (trips.isEmpty()) MyTripsUiState.Empty else MyTripsUiState.Content(trips)
              }
              is RepositoryResult.Error -> MyTripsUiState.Error(result.error)
            }
      }
    }
  }

  private companion object {
    /** Active trips come first by departure; closed trips follow, most recent first. */
    val DISPLAY_ORDER: Comparator<Trip> =
        compareBy<Trip> { it.isPast() }
            .thenComparator { a, b ->
              if (a.isPast()) b.scheduledAt.compareTo(a.scheduledAt)
              else a.scheduledAt.compareTo(b.scheduledAt)
            }
            .thenBy(Trip::id)
  }
}

/** True once the trip has ended: it then belongs to the owner's history. */
internal fun Trip.isPast(): Boolean =
    status == TripStatus.COMPLETED || status == TripStatus.CANCELLED
