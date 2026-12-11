package com.commando.app.ui.profile

// AI assistance: Claude Code (#546); OpenAI Codex (review fixes).
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.profile.UsualDeliveryLocationRepository
import com.commando.app.model.Location
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** [location] includes the current optimistic choice; [saveFailed] clears on the next choice. */
data class UsualDeliveryLocationUiState(
    val location: Location? = null,
    val saveFailed: Boolean = false,
)

/** The account's usual delivery location, shared by Profile, its picker and the trip list. */
class UsualDeliveryLocationViewModel(private val repository: UsualDeliveryLocationRepository) :
    ViewModel() {
  private val mutableState = MutableStateFlow(UsualDeliveryLocationUiState())
  val uiState: StateFlow<UsualDeliveryLocationUiState> = mutableState.asStateFlow()
  private var revision = 0L
  private var savedRevision = 0L
  private var savedLocation: Location? = null
  private var saving: Job? = null

  init {
    viewModelScope.launch {
      val result = repository.get()
      // A late load establishes the rollback value, but cannot replace a successful save.
      if (result is RepositoryResult.Success && savedRevision == 0L) {
        savedLocation = result.data
        if (revision == 0L || mutableState.value.saveFailed)
            mutableState.value = mutableState.value.copy(location = savedLocation)
      }
    }
  }

  /**
   * Shows [location] immediately and restores the last confirmed value if saving fails. Results
   * from superseded requests cannot replace the current choice, even if cancellation is ignored.
   */
  fun select(location: Location?) {
    val request = ++revision
    saving?.cancel()
    mutableState.value = UsualDeliveryLocationUiState(location)
    saving = viewModelScope.launch {
      val result = repository.set(location)
      if (result is RepositoryResult.Success && request > savedRevision) {
        savedRevision = request
        savedLocation = location
      }
      if (request == revision && result !is RepositoryResult.Success)
          mutableState.value = UsualDeliveryLocationUiState(savedLocation, saveFailed = true)
    }
  }
}
