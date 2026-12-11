package com.commando.app.data.repository.trips

// AI assistance: Claude Code.
import android.content.Context
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.ratings.context
import com.commando.app.model.DeparturePeriod
import com.commando.app.model.SavedTripSearch
import com.commando.app.model.StoreFilter
import com.commando.app.model.TripSearchCriteria
import com.commando.app.model.TripSort
import com.commando.app.model.normalizedSearchName
import com.commando.app.model.sameSearchName
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Keeps presets on this device in private SharedPreferences, one JSON list per user ID, so each
 * account only ever reads and writes its own presets. They are not synced to other devices.
 * Malformed entries are skipped; an unreadable list is InvalidData and is never overwritten.
 */
class SavedTripSearchRepositoryLocal(
    context: Context,
    private val currentUserId: () -> String?,
    private val now: () -> Instant = Instant::now,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SavedTripSearchRepository {
  private val preferences =
      context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

  override suspend fun getSavedSearches(): TripResult<List<SavedTripSearch>> {
    val uid = currentUserId() ?: return RepositoryResult.Error(TripError.PermissionDenied)
    return edit(uid) { RepositoryResult.Success(it) }
  }

  override suspend fun saveSearch(
      name: String,
      criteria: TripSearchCriteria,
  ): TripResult<SavedTripSearch> {
    val uid = currentUserId() ?: return RepositoryResult.Error(TripError.PermissionDenied)
    val valid = normalizedSearchName(name) ?: return RepositoryResult.Error(TripError.InvalidData)
    // Stored as epoch milliseconds, so the returned preset must equal the one read back.
    val createdAt = now().truncatedTo(ChronoUnit.MILLIS)
    val saved = SavedTripSearch(UUID.randomUUID().toString(), valid, criteria, createdAt)
    return edit(uid) { searches ->
          if (searches.any { sameSearchName(it.name, valid) }) DUPLICATE
          else RepositoryResult.Success(searches + saved)
        }
        .map { saved }
  }

  override suspend fun renameSearch(id: String, name: String): TripResult<Unit> {
    val uid = currentUserId() ?: return RepositoryResult.Error(TripError.PermissionDenied)
    val valid = normalizedSearchName(name) ?: return RepositoryResult.Error(TripError.InvalidData)
    return edit(uid) { searches ->
          when {
            searches.none { it.id == id } -> RepositoryResult.Error(TripError.NotFound)
            // A preset may keep its own name with another case or spacing.
            searches.any { it.id != id && sameSearchName(it.name, valid) } -> DUPLICATE
            else ->
                RepositoryResult.Success(
                    searches.map { if (it.id == id) it.copy(name = valid) else it }
                )
          }
        }
        .map {}
  }

  override suspend fun deleteSearch(id: String): TripResult<Unit> {
    val uid = currentUserId() ?: return RepositoryResult.Error(TripError.PermissionDenied)
    return edit(uid) { searches -> RepositoryResult.Success(searches.filterNot { it.id == id }) }
        .map {}
  }

  /**
   * Reads [uid]'s list, applies [change] and stores the result when it differs. [uid] is the one
   * operation's account: if the session changed meanwhile, nothing is read or written. An error
   * from [change] is returned as it is, and nothing is written.
   */
  private suspend fun edit(
      uid: String,
      change: (List<SavedTripSearch>) -> TripResult<List<SavedTripSearch>>,
  ): TripResult<List<SavedTripSearch>> =
      withContext(ioDispatcher) {
        // ponytail: one lock for all users; per-user locks if presets ever see real contention.
        synchronized(LOCK) {
          if (currentUserId() != uid)
              return@withContext RepositoryResult.Error(TripError.PermissionDenied)
          // A value of another type under this key is unreadable data, never overwritten.
          val stored =
              try {
                preferences.getString(uid, null)
              } catch (_: ClassCastException) {
                return@withContext RepositoryResult.Error(TripError.InvalidData)
              }
          val current =
              readSearches(stored)
                  ?: return@withContext RepositoryResult.Error(TripError.InvalidData)
          val updated =
              when (val changed = change(current)) {
                is RepositoryResult.Success -> changed.data
                is RepositoryResult.Error -> return@withContext changed
              }
          // commit(), not apply(): success is only reported once the change is on disk.
          if (
              updated != current &&
                  !preferences.edit().putString(uid, writeSearches(updated)).commit()
          ) {
            return@withContext RepositoryResult.Error(TripError.Unknown)
          }
          RepositoryResult.Success(updated.sortedWith(compareBy({ it.createdAt }, { it.id })))
        }
      }

  private companion object {
    const val PREFERENCES = "saved_trip_searches"
    val LOCK = Any()
    val DUPLICATE = RepositoryResult.Error(TripError.DuplicateName)
  }
}

private fun <T, R> TripResult<T>.map(transform: (T) -> R): TripResult<R> =
    when (this) {
      is RepositoryResult.Success -> RepositoryResult.Success(transform(data))
      is RepositoryResult.Error -> this
    }

private const val ID = "id"
private const val NAME = "name"
private const val STORE = "store"
private const val PERIOD = "period"
private const val START = "start"
private const val END = "end"
private const val SORT = "sort"
private const val CREATED_AT = "createdAt"
private const val ANY_TIME = "any"
private const val TODAY = "today"
private const val TOMORROW = "tomorrow"
private const val CUSTOM = "custom"

/** Stores enum names, ISO dates (custom periods only) and epoch milliseconds. */
internal fun writeSearches(searches: List<SavedTripSearch>): String =
    JSONArray(
            searches.map { search ->
              val period = search.criteria.period
              JSONObject()
                  .put(ID, search.id)
                  .put(NAME, search.name)
                  .put(STORE, search.criteria.store.name)
                  .put(
                      PERIOD,
                      when (period) {
                        DeparturePeriod.AnyTime -> ANY_TIME
                        DeparturePeriod.Today -> TODAY
                        DeparturePeriod.Tomorrow -> TOMORROW
                        is DeparturePeriod.Custom -> CUSTOM
                      },
                  )
                  .put(START, (period as? DeparturePeriod.Custom)?.start?.toString())
                  .put(END, (period as? DeparturePeriod.Custom)?.end?.toString())
                  .put(SORT, search.criteria.sort.name)
                  .put(CREATED_AT, search.createdAt.toEpochMilli())
            }
        )
        .toString()

/** The presets in [json] (empty when null), skipping malformed entries; null if unparsable. */
internal fun readSearches(json: String?): List<SavedTripSearch>? {
  if (json == null) return emptyList()
  val array =
      try {
        JSONArray(json)
      } catch (_: JSONException) {
        return null
      }
  return (0 until array.length()).mapNotNull { index ->
    array.optJSONObject(index)?.let(::readSearch)
  }
}

// ponytail: skipped entries are dropped on the next write, so renaming or removing a StoreFilter /
// TripSort value would erase presets using it; add a migration here before doing that.
private fun readSearch(entry: JSONObject): SavedTripSearch? {
  val id = entry.text(ID)?.takeIf { it.isNotEmpty() } ?: return null
  val name = normalizedSearchName(entry.text(NAME) ?: return null) ?: return null
  val store = StoreFilter.entries.find { it.name == entry.text(STORE) } ?: return null
  val sort = TripSort.entries.find { it.name == entry.text(SORT) } ?: return null
  val createdAt = (entry.opt(CREATED_AT) as? Number)?.let { Instant.ofEpochMilli(it.toLong()) }
  if (createdAt == null) return null
  val period =
      when (entry.text(PERIOD)) {
        ANY_TIME -> DeparturePeriod.AnyTime
        TODAY -> DeparturePeriod.Today
        TOMORROW -> DeparturePeriod.Tomorrow
        CUSTOM ->
            DeparturePeriod.Custom(
                isoDate(entry.text(START) ?: return null) ?: return null,
                isoDate(entry.text(END) ?: return null) ?: return null,
            )
        else -> return null
      }
  return SavedTripSearch(id, name, TripSearchCriteria(store, period, sort), createdAt)
}

/** The field as a JSON string; null when missing or of another type (JSON null, number...). */
private fun JSONObject.text(key: String): String? = opt(key) as? String

private fun isoDate(value: String): LocalDate? = runCatching { LocalDate.parse(value) }.getOrNull()
