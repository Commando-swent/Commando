package com.commando.app.ui.profile

// AI assistance: Claude Code (#546).
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.TripResult
import com.commando.app.data.repository.UsualDeliveryLocationRepository
import com.commando.app.model.Location
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** [location] is the saved point; [saveFailed] is true until the next successful change. */
data class UsualDeliveryLocationUiState(
    val location: Location? = null,
    val saveFailed: Boolean = false,
)

/** The account's usual delivery location, shared by Profile, its picker and the trip list. */
class UsualDeliveryLocationViewModel(private val repository: UsualDeliveryLocationRepository) :
    ViewModel() {
  private val mutableState = MutableStateFlow(UsualDeliveryLocationUiState())
  val uiState: StateFlow<UsualDeliveryLocationUiState> = mutableState.asStateFlow()
  private var changed = false
  private var saving: Job? = null

  init {
    viewModelScope.launch {
      val result = repository.get()
      // A choice made while loading wins over the stored value.
      if (result is TripResult.Success && !changed)
          mutableState.value = UsualDeliveryLocationUiState(result.data)
    }
  }

  /**
   * Shows [location] at once and keeps the previous one if saving fails. A newer choice replaces an
   * unfinished save, so a late failure can never undo it.
   */
  fun select(location: Location?) {
    changed = true
    saving?.cancel()
    val previous = mutableState.value.location
    mutableState.value = UsualDeliveryLocationUiState(location)
    saving = viewModelScope.launch {
      if (repository.set(location) !is TripResult.Success)
          mutableState.value = UsualDeliveryLocationUiState(previous, saveFailed = true)
    }
  }
}
