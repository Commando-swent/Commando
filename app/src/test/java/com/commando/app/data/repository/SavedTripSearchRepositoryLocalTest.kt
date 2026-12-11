package com.commando.app.data.repository

// AI assistance: Claude Code.
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.field
import com.commando.app.data.repository.ratings.context
import com.commando.app.data.repository.trips.SavedTripSearchRepositoryLocal
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.data.repository.trips.readSearches
import com.commando.app.data.repository.trips.writeSearches
import com.commando.app.model.DeparturePeriod
import com.commando.app.model.SavedTripSearch
import com.commando.app.model.StoreFilter
import com.commando.app.model.TripSearchCriteria
import com.commando.app.model.TripSort
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SavedTripSearchRepositoryLocalTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val prefs: SharedPreferences =
      context.getSharedPreferences("saved_trip_searches", Context.MODE_PRIVATE)
  private val t0 = Instant.parse("2026-11-04T10:00:00Z")
  private var uid: String? = "alice"
  private var clock = t0

  private val custom =
      TripSearchCriteria(
          StoreFilter.COOP,
          DeparturePeriod.Custom(LocalDate.of(2026, 11, 5), LocalDate.of(2026, 11, 9)),
          TripSort.DISTANCE,
      )

  @Before
  fun clear() {
    prefs.edit().clear().commit()
  }

  @After
  fun clearAfter() {
    prefs.edit().clear().commit()
  }

  private fun TestScope.repo() =
      SavedTripSearchRepositoryLocal(
          context,
          { uid },
          { clock },
          UnconfinedTestDispatcher(testScheduler),
      )

  private fun <T> TripResult<T>.ok(): T = (this as RepositoryResult.Success).data

  private fun entry(
      id: String = "x",
      name: String? = "Name",
      store: String? = "MIGROS",
      period: String? = "any",
      start: String? = null,
      end: String? = null,
      sort: String? = "EARLIEST_DEPARTURE",
      createdAt: Long? = t0.toEpochMilli(),
  ): String {
    val fields =
        listOf(
                "id" to id,
                "name" to name,
                "store" to store,
                "period" to period,
                "start" to start,
                "end" to end,
                "sort" to sort,
            )
            .filter { it.second != null }
            .map { "\"${it.first}\":\"${it.second}\"" } +
            listOfNotNull(createdAt?.let { "\"createdAt\":$it" })
    return fields.joinToString(",", "{", "}")
  }

  @Test
  fun saveAndGetRoundTripEveryCriteriaShape() = runTest {
    val periods =
        listOf(
            DeparturePeriod.AnyTime,
            DeparturePeriod.Today,
            DeparturePeriod.Tomorrow,
            DeparturePeriod.Custom(LocalDate.of(2026, 11, 5), LocalDate.of(2026, 11, 9)),
        )
    val all =
        StoreFilter.entries.flatMap { store ->
          periods.flatMap { period ->
            TripSort.entries.map { TripSearchCriteria(store, period, it) }
          }
        }
    assertEquals(24, all.size)
    val repository = repo()
    val saved = all.mapIndexed { index, criteria ->
      clock = t0.plusSeconds(index.toLong())
      repository.saveSearch("Preset $index", criteria).ok()
    }
    saved.forEachIndexed { index, search ->
      assertEquals("Preset $index", search.name)
      assertEquals(all[index], search.criteria)
      assertEquals(t0.plusSeconds(index.toLong()), search.createdAt)
    }
    assertEquals(saved, repository.getSavedSearches().ok())
    assertEquals(saved, repo().getSavedSearches().ok())
  }

  @Test
  fun listIsOrderedByCreatedAtThenId() = runTest {
    val later = SavedTripSearch("a", "Later", TripSearchCriteria(), t0.plusSeconds(5))
    val tieB = SavedTripSearch("b", "Tie B", TripSearchCriteria(), t0)
    val tieA = SavedTripSearch("a0", "Tie A", custom, t0)
    prefs.edit().putString("alice", writeSearches(listOf(later, tieB, tieA))).commit()
    assertEquals(listOf(tieA, tieB, later), repo().getSavedSearches().ok())

    // A save with an earlier clock is still listed first; sub-millisecond precision survives.
    prefs.edit().clear().commit()
    val repository = repo()
    clock = t0.plusSeconds(10)
    val second = repository.saveSearch("Second", custom).ok()
    clock = Instant.parse("2026-11-04T10:00:00.123456Z")
    val first = repository.saveSearch("First", TripSearchCriteria()).ok()
    assertEquals(listOf(first, second), repository.getSavedSearches().ok())
    // Read back by a fresh instance, the sub-millisecond save is equal, timestamp included.
    assertEquals(first, repo().getSavedSearches().ok().first())
  }

  @Test
  fun saveTrimsNameAndRejectsInvalidNames() = runTest {
    val repository = repo()
    for (name in listOf("", "   ", "\t\n", "a".repeat(41), " ${"b".repeat(41)} ")) {
      assertEquals(
          RepositoryResult.Error(TripError.InvalidData),
          repository.saveSearch(name, custom),
      )
    }
    assertNull(prefs.getString("alice", null))

    assertEquals("Weekend Coop", repository.saveSearch("  Weekend Coop \n", custom).ok().name)
    val forty = "a".repeat(40)
    clock = t0.plusSeconds(1)
    assertEquals(forty, repository.saveSearch("  $forty  ", custom).ok().name)
    assertEquals(listOf("Weekend Coop", forty), repo().getSavedSearches().ok().map { it.name })
  }

  @Test
  fun renameChangesOnlyTheNameOrFailsWithoutWriting() = runTest {
    val repository = repo()
    assertEquals(
        RepositoryResult.Error(TripError.NotFound),
        repository.renameSearch("missing", "Name"),
    )
    assertNull(prefs.getString("alice", null))

    val first = repository.saveSearch("First", custom).ok()
    clock = t0.plusSeconds(1)
    val second = repository.saveSearch("Second", TripSearchCriteria()).ok()
    val stored = prefs.getString("alice", null)
    assertEquals(
        RepositoryResult.Error(TripError.NotFound),
        repository.renameSearch("missing", "Name"),
    )
    assertEquals(
        RepositoryResult.Error(TripError.InvalidData),
        repository.renameSearch(first.id, " "),
    )
    assertEquals(
        RepositoryResult.Error(TripError.InvalidData),
        repository.renameSearch(first.id, "c".repeat(41)),
    )
    assertEquals(stored, prefs.getString("alice", null))

    assertEquals(RepositoryResult.Success(Unit), repository.renameSearch(first.id, "  Renamed  "))
    assertEquals(listOf(first.copy(name = "Renamed"), second), repo().getSavedSearches().ok())
  }

  @Test
  fun aNameAlreadyUsedIsRefusedIgnoringCaseAndSpacesWithoutWriting() = runTest {
    val repository = repo()
    val coop = repository.saveSearch("Weekend Coop", custom).ok()
    clock = t0.plusSeconds(1)
    val other = repository.saveSearch("Other", TripSearchCriteria()).ok()
    val stored = prefs.getString("alice", null)
    val duplicate = RepositoryResult.Error(TripError.DuplicateName)

    assertEquals(duplicate, repository.saveSearch("  weekend  coop ", custom))
    assertEquals(duplicate, repository.saveSearch("WEEKEND \t COOP", TripSearchCriteria()))
    assertEquals(duplicate, repository.renameSearch(other.id, "weekend Coop"))
    assertEquals(stored, prefs.getString("alice", null))

    // A preset may keep its own name with another case; another user may reuse the name.
    assertEquals(RepositoryResult.Success(Unit), repository.renameSearch(coop.id, "WEEKEND COOP"))
    assertEquals("WEEKEND COOP", repo().getSavedSearches().ok().first().name)
    // The space between words counts: removing it gives another name.
    assertEquals("WeekendCoop", repository.saveSearch("WeekendCoop", custom).ok().name)
    uid = "bob"
    assertEquals("Weekend Coop", repository.saveSearch("Weekend Coop", custom).ok().name)
  }

  @Test
  fun deleteRemovesOnlyThatPresetAndIgnoresMissingIds() = runTest {
    val repository = repo()
    assertEquals(RepositoryResult.Success(Unit), repository.deleteSearch("missing"))
    assertNull(prefs.getString("alice", null))

    val first = repository.saveSearch("First", custom).ok()
    clock = t0.plusSeconds(1)
    val second = repository.saveSearch("Second", TripSearchCriteria()).ok()
    clock = t0.plusSeconds(2)
    val third = repository.saveSearch("Third", custom).ok()

    assertEquals(RepositoryResult.Success(Unit), repository.deleteSearch(second.id))
    assertEquals(RepositoryResult.Success(Unit), repository.deleteSearch(second.id))
    assertEquals(RepositoryResult.Success(Unit), repository.deleteSearch("missing"))
    assertEquals(listOf(first, third), repository.getSavedSearches().ok())
    assertEquals(listOf(first, third), repo().getSavedSearches().ok())
  }

  @Test
  fun eachUserOnlySeesAndChangesOwnPresets() = runTest {
    val repository = repo()
    val alices = repository.saveSearch("Alice", custom).ok()

    uid = "bob"
    assertEquals(emptyList<SavedTripSearch>(), repository.getSavedSearches().ok())
    val bobs = repository.saveSearch("Bob", TripSearchCriteria(StoreFilter.MIGROS)).ok()
    assertEquals(
        RepositoryResult.Error(TripError.NotFound),
        repository.renameSearch(alices.id, "Hack"),
    )
    assertEquals(RepositoryResult.Success(Unit), repository.deleteSearch(alices.id))
    assertEquals(listOf(bobs), repository.getSavedSearches().ok())

    uid = "alice"
    assertEquals(listOf(alices), repository.getSavedSearches().ok())
    assertEquals(listOf(alices), repo().getSavedSearches().ok())
    uid = "bob"
    assertEquals(listOf(bobs), repo().getSavedSearches().ok())
  }

  @Test
  fun signedOutIsPermissionDeniedWhateverTheArgumentsAndWritesNothing() = runTest {
    val saved = repo().saveSearch("Alice", custom).ok()
    val stored = prefs.all.toMap()

    uid = null
    val repository = repo()
    val denied = RepositoryResult.Error(TripError.PermissionDenied)
    assertEquals(denied, repository.getSavedSearches())
    assertEquals(denied, repository.saveSearch("Name", custom))
    assertEquals(denied, repository.saveSearch(" ", custom))
    assertEquals(denied, repository.renameSearch(saved.id, "Name"))
    assertEquals(denied, repository.renameSearch("x", "a".repeat(41)))
    assertEquals(denied, repository.deleteSearch(saved.id))
    assertEquals(stored, prefs.all.toMap())

    uid = "alice"
    assertEquals(listOf(saved), repository.getSavedSearches().ok())
  }

  @Test
  fun unparsableListIsInvalidDataNeverOverwrittenAndIsolatedPerUser() = runTest {
    for (raw in listOf("not json", "{\"id\":\"x\"}", "[{\"id\":")) {
      prefs.edit().putString("alice", raw).commit()
      val repository = repo()
      val invalid = RepositoryResult.Error(TripError.InvalidData)
      assertEquals(invalid, repository.getSavedSearches())
      assertEquals(invalid, repository.saveSearch("Name", custom))
      assertEquals(invalid, repository.renameSearch("x", "Name"))
      assertEquals(invalid, repository.deleteSearch("x"))
      assertEquals(raw, prefs.getString("alice", null))
    }

    uid = "bob"
    val saved = repo().saveSearch("Bob", custom).ok()
    assertEquals(listOf(saved), repo().getSavedSearches().ok())
  }

  @Test
  fun valueOfAnotherTypeIsInvalidDataAndNeverOverwritten() = runTest {
    prefs.edit().putInt("alice", 7).commit()
    val repository = repo()
    val invalid = RepositoryResult.Error(TripError.InvalidData)
    assertEquals(invalid, repository.getSavedSearches())
    assertEquals(invalid, repository.saveSearch("Name", custom))
    assertEquals(invalid, repository.deleteSearch("x"))
    assertEquals(7, prefs.getInt("alice", 0))
  }

  @Test
  fun accountChangeDuringAnOperationTouchesNoAccount() = runTest {
    // Signed in as alice when the call starts, bob by the time storage is reached.
    var calls = 0
    val switching =
        SavedTripSearchRepositoryLocal(
            context,
            { if (calls++ == 0) "alice" else "bob" },
            { clock },
            UnconfinedTestDispatcher(testScheduler),
        )
    assertEquals(
        RepositoryResult.Error(TripError.PermissionDenied),
        switching.saveSearch("Alice's", custom),
    )
    assertTrue(prefs.all.isEmpty())
  }

  @Test
  fun malformedEntriesAreSkipped() = runTest {
    val valid =
        entry(
            id = "ok",
            name = "Good",
            store = "COOP",
            period = "custom",
            start = "2026-11-05",
            end = "2026-11-09",
            sort = "DISTANCE",
        )
    val malformed =
        listOf(
            entry(id = ""),
            entry(name = null),
            entry(name = "  "),
            entry(name = "d".repeat(41)),
            entry(store = null),
            entry(store = "LIDL"),
            entry(period = null),
            entry(period = "yesterday"),
            entry(period = "custom"),
            entry(period = "custom", start = "2026-11-05"),
            entry(period = "custom", start = "2026-13-40", end = "2026-11-09"),
            entry(period = "custom", start = "2026-11-05", end = "tomorrow"),
            entry(sort = null),
            entry(sort = "CHEAPEST"),
            entry(createdAt = null),
            "42",
            "\"text\"",
            "null",
        )
    // Explicit JSON null or another type in a required field must not be coerced to text.
    val wrongTypes =
        listOf("id", "name", "store", "period", "start", "end", "sort").flatMap { field ->
          listOf("null", "5").map { value ->
            valid.replace(Regex("\"$field\":\"[^\"]*\""), "\"$field\":$value")
          }
        }
    val all = malformed + wrongTypes + valid
    prefs.edit().putString("alice", all.joinToString(",", "[", "]")).commit()

    assertEquals(
        listOf(SavedTripSearch("ok", "Good", custom, t0)),
        repo().getSavedSearches().ok(),
    )
  }

  @Test
  fun writeAndReadSearchesRoundTripWithOnlyExpectedFields() {
    val json = writeSearches(listOf(SavedTripSearch("1", "Custom", custom, t0)))
    assertEquals(
        "[{\"id\":\"1\",\"name\":\"Custom\",\"store\":\"COOP\",\"period\":\"custom\"," +
            "\"start\":\"2026-11-05\",\"end\":\"2026-11-09\",\"sort\":\"DISTANCE\"," +
            "\"createdAt\":${t0.toEpochMilli()}}]",
        json,
    )
    val anyTime = writeSearches(listOf(SavedTripSearch("2", "Any", TripSearchCriteria(), t0)))
    assertTrue(!anyTime.contains("start") && !anyTime.contains("end"))

    val searches =
        listOf(
            SavedTripSearch("1", "Custom", custom, t0),
            SavedTripSearch("2", "Default", TripSearchCriteria(), t0.plusMillis(1)),
        )
    assertEquals(searches, readSearches(writeSearches(searches)))
    assertEquals(emptyList<SavedTripSearch>(), readSearches(writeSearches(emptyList())))
    assertEquals(emptyList<SavedTripSearch>(), readSearches(null))
    assertNull(readSearches("garbage"))
  }
}
