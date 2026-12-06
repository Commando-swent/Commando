package com.commando.app.ui.home

// AI assistance: OpenAI Codex.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.ui.common.LoadingGuard
import com.commando.app.ui.common.runUiOperation
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface HomeTripUiState {
  data object Loading : HomeTripUiState

  data object Empty : HomeTripUiState

  data class Content(val trip: Trip) : HomeTripUiState

  data class Error(val error: TripError) : HomeTripUiState
}

/** Loads the signed-in commando's current trip when Home becomes visible. */
class HomeViewModel(
    private val repository: TripRepository,
    private val now: () -> Instant = Instant::now,
) : ViewModel() {
  private val mutableState = MutableStateFlow<HomeTripUiState>(HomeTripUiState.Loading)
  val uiState = mutableState.asStateFlow()
  private val loading = LoadingGuard()

  fun refresh() {
    loading.launch(
        viewModelScope,
        onStart = {
          if (mutableState.value !is HomeTripUiState.Content)
              mutableState.value = HomeTripUiState.Loading
        },
    ) {
      runUiOperation(
          onFailure = { _ -> mutableState.value = HomeTripUiState.Error(TripError.Unknown) }
      ) {
        mutableState.value =
            when (val result = repository.getMyTrips()) {
              is RepositoryResult.Error -> HomeTripUiState.Error(result.error)
              is RepositoryResult.Success -> {
                val currentTime = now()
                // An ongoing trip takes priority over the next scheduled departure.
                val current =
                    result.data
                        .filter { it.status == TripStatus.IN_PROGRESS }
                        .minWithOrNull(compareBy(Trip::scheduledAt, Trip::id))
                        ?: result.data
                            .filter {
                              it.status == TripStatus.PUBLISHED && it.scheduledAt >= currentTime
                            }
                            .minWithOrNull(compareBy(Trip::scheduledAt, Trip::id))
                current?.let(HomeTripUiState::Content) ?: HomeTripUiState.Empty
              }
            }
      }
    }
  }
}
