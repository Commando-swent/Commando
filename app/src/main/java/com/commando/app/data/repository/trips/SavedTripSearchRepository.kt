package com.commando.app.data.repository.trips

// AI assistance: Claude Code.
import com.commando.app.model.SavedTripSearch
import com.commando.app.model.TripSearchCriteria

/**
 * The signed-in user's saved trip-search presets. Every call acts on the current user only; without
 * one it returns [TripError.PermissionDenied]. Applying a preset is a UI concern (its criteria
 * replace the active ones), so it has no repository call.
 */
interface SavedTripSearchRepository {
  /** The user's presets, oldest first, then by ID. */
  suspend fun getSavedSearches(): TripResult<List<SavedTripSearch>>

  /**
   * Saves [criteria] under the trimmed [name]; a blank or too long name is InvalidData, and a name
   * the user already uses (ignoring case and spaces) is DuplicateName.
   */
  suspend fun saveSearch(name: String, criteria: TripSearchCriteria): TripResult<SavedTripSearch>

  /**
   * Renames preset [id]; an unknown ID is NotFound, an invalid name InvalidData, and another
   * preset's name DuplicateName.
   */
  suspend fun renameSearch(id: String, name: String): TripResult<Unit>

  /** Deletes preset [id]; deleting an already missing preset succeeds. */
  suspend fun deleteSearch(id: String): TripResult<Unit>
}
