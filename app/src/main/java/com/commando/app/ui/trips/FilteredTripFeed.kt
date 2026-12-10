package com.commando.app.ui.trips

// AI assistance: OpenAI Codex; Claude Code (search criteria).
import com.commando.app.data.repository.TripError
import com.commando.app.data.repository.TripRepository
import com.commando.app.data.repository.TripResult
import com.commando.app.model.Location
import com.commando.app.model.Trip
import com.commando.app.model.TripFeed
import com.commando.app.model.TripSearchCriteria
import com.commando.app.model.classifyTripSearch
import java.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Shared loading, cancellation and cached filtering for list/map; the owner supplies its scope. A
 * change of point or criteria re-filters the cached trips without a network call. Day-based periods
 * and expiry are evaluated against [clock] each time results are shown (load, reload, filter
 * change), so a screen left open past midnight updates on its next refresh or resume.
 */
internal class FilteredTripFeed(
    private val scope: CoroutineScope,
    private val repository: TripRepository,
    private val selectedPoint: StateFlow<Location?>,
    private val criteria: StateFlow<TripSearchCriteria>,
    private val clock: Clock,
    private val publish: (TripFeed) -> Unit,
    private val loading: () -> Unit,
    private val error: (TripError) -> Unit,
    private val excludedOwnerId: String? = null,
) {
  private var loadedTrips: List<Trip>? = null
  private var loadJob: Job? = null

  init {
    scope.launch { combine(selectedPoint, criteria, ::Pair).collect { loadedTrips?.let(::show) } }
  }

  /** Replaces any in-flight request; even a cancellation-swallowing repository cannot publish. */
  fun refresh() {
    loadJob?.cancel()
    loadedTrips = null
    loading()
    loadJob = scope.launch {
      val result =
          try {
            repository.getUpcomingTrips()
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            TripResult.Error(TripError.Unknown)
          }
      currentCoroutineContext().ensureActive()
      when (result) {
        is TripResult.Success -> {
          val eligible =
              excludedOwnerId?.let { owner -> result.data.filterNot { it.ownerId == owner } }
                  ?: result.data
          loadedTrips = eligible
          show(eligible)
        }
        is TripResult.Error -> error(result.error)
      }
    }
  }

  /** Drops cached data and cancels the current request when the owning session ends. */
  fun clear() {
    loadJob?.cancel()
    loadedTrips = null
  }

  private fun show(trips: List<Trip>) =
      publish(
          classifyTripSearch(
              trips,
              selectedPoint.value,
              criteria.value,
              clock.instant(),
              clock.zone,
          )
      )
}
