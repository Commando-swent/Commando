package com.commando.app.ui.trips

// AI assistance: Claude Code, including the uncertain publication lock test (#394) and outcome
// banners (#429).
import android.content.Context
import android.os.Looper
import android.os.Parcel
import android.view.View
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.commando.app.R
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.model.Trip
import com.commando.app.model.TripLocations
import com.commando.app.model.TripStatus
import com.commando.app.ui.navigation.AppMode
import com.commando.app.ui.navigation.AppScaffold
import com.commando.app.ui.navigation.CommandoScreens
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
class CreateTripScreenTest {

  @get:Rule val composeTestRule = createComposeRule()

  private var state by mutableStateOf(CreateTripUiState())
  private val events = mutableListOf<String>()

  @Test
  fun emptyForm_showsPlaceholdersAndCannotPublish() {
    setContent()

    composeTestRule.onNodeWithText("Publish a trip").assertExists()
    TripLocations.stores.forEach { option(it.name).assertIsOff() }
    node(CreateTripScreenTestTags.DATE_FIELD)
        .assertTextContains("Select date")
        .assertIsNotSelected()
    node(CreateTripScreenTestTags.TIME_FIELD).assertTextContains("Select time")
    TripLocations.handoffPoints.forEach { option(it.name).assertIsNotSelected() }
    node(CreateTripScreenTestTags.PUBLISH_BUTTON).assertIsNotEnabled()
    node(CreateTripScreenTestTags.PUBLISH_SUMMARY).assertDoesNotExist()
    (ERROR_TAGS + CreateTripScreenTestTags.ERROR_BANNER).forEach { node(it).assertDoesNotExist() }
  }

  @Test
  @Config(qualifiers = "w393dp-h851dp")
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun standardPhone_showsTheLastFieldAbovePublish() {
    setContentOnPhone()

    assertLastFieldVisibleAbovePublish()
  }

  @Test
  @Config(qualifiers = "fr-rFR-w393dp-h851dp")
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun standardPhoneInFrench_showsTheLastFieldAbovePublish() {
    setContentOnPhone()

    assertLastFieldVisibleAbovePublish()
  }

  @Test
  @Config(qualifiers = "w412dp-h915dp")
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun figmaHeightPhone_showsTheLastFieldAbovePublish() {
    setContentOnPhone()

    assertLastFieldVisibleAbovePublish()
  }

  @Test
  fun validationErrors_areShownUnderTheirFields() {
    state =
        CreateTripUiState(
            storeError = CreateTripError.STORE_REQUIRED,
            dateError = CreateTripError.DATE_REQUIRED,
            timeError = CreateTripError.TIME_REQUIRED,
            handoffLocationError = CreateTripError.HANDOFF_LOCATION_REQUIRED,
        )
    setContent()

    ERROR_TAGS.forEach { node(it).assertExists() }
  }

  @Test
  fun readyForm_showsTheValuesAndPublishes() {
    state = READY
    setContent()

    option(STORE.name).assertIsOn()
    option(HANDOFF.name).assertIsSelected()
    node(CreateTripScreenTestTags.dayOption(0))
        .assertTextContains("Today, 5 Oct")
        .assertIsSelected()
    node(CreateTripScreenTestTags.TIME_FIELD).assertTextContains("17:30")
    node(CreateTripScreenTestTags.PUBLISH_SUMMARY)
        .assertTextContains("${STORE.name} · Today, 5 Oct · 17:30 → 18:30", substring = true)
    node(CreateTripScreenTestTags.PUBLISH_BUTTON).assertIsEnabled().performClick()
    state = READY.copy(date = TODAY.plusDays(1))
    node(CreateTripScreenTestTags.dayOption(1))
        .assertTextContains("Tomorrow, 6 Oct")
        .assertIsSelected()
    state = READY.copy(date = TODAY.plusDays(2))
    node(CreateTripScreenTestTags.dayOption(2)).assertTextContains("Wed, 7 Oct").assertIsSelected()
    // A day past the quick chips is shown on the calendar chip.
    state = READY.copy(date = TODAY.plusDays(7))
    node(CreateTripScreenTestTags.DATE_FIELD).assertTextContains("Mon, 12 Oct").assertIsSelected()
    node(CreateTripScreenTestTags.BACK_BUTTON).performClick()

    composeTestRule.runOnIdle { assertEquals(listOf("publish", "back"), events) }
  }

  @Test
  fun quickChoices_forwardTheTappedValues() {
    state = READY
    setContent()

    option(TripLocations.stores[1].name).performClick()
    node(CreateTripScreenTestTags.dayOption(1)).performClick()
    option(TripLocations.handoffPoints[1].name).performClick()
    node(CreateTripScreenTestTags.CAPACITY_INCREASE).performClick()
    node(CreateTripScreenTestTags.CAPACITY_DECREASE).performClick()
    node(CreateTripScreenTestTags.DATE_FIELD).performClick()
    node(CreateTripScreenTestTags.DATE_PICKER).assertExists()

    composeTestRule.runOnIdle {
      assertEquals(
          listOf(
              "store ${TripLocations.stores[1].name}",
              "date ${TODAY.plusDays(1)}",
              "handoff ${TripLocations.handoffPoints[1].name}",
              "capacity 4",
              "capacity 2",
          ),
          events,
      )
    }
  }

  @Test
  fun capacityStepper_startsFromOneAndNeverGoesBelowIt() {
    setContent()

    node(CreateTripScreenTestTags.CAPACITY_DECREASE).assertIsNotEnabled()
    node(CreateTripScreenTestTags.CAPACITY_INCREASE).performClick()
    state = state.copy(capacity = "1")
    node(CreateTripScreenTestTags.CAPACITY_DECREASE).assertIsNotEnabled()

    composeTestRule.runOnIdle { assertEquals(listOf("capacity 1"), events) }
  }

  @Test
  fun capacityStepper_stopsAtTheLargestNumber() {
    state = READY.copy(capacity = Int.MAX_VALUE.toString())
    setContent()

    node(CreateTripScreenTestTags.CAPACITY_INCREASE).assertIsNotEnabled()
    node(CreateTripScreenTestTags.CAPACITY_DECREASE).assertIsEnabled()
  }

  @Test
  fun returnTimePicker_forwardsThePickedTimeAndCancelKeepsIt() {
    state = READY.copy(returnTime = LocalTime.of(19, 15))
    setContent()

    node(CreateTripScreenTestTags.RETURN_TIME_FIELD).performClick()
    composeTestRule.onNodeWithText("OK").performClick()
    node(CreateTripScreenTestTags.RETURN_TIME_FIELD).performClick()
    composeTestRule.onNodeWithText("Cancel").performClick()

    composeTestRule.onNodeWithText("Cancel").assertDoesNotExist()
    composeTestRule.runOnIdle { assertEquals(listOf("return 19:15"), events) }
  }

  @Test
  fun publishing_disablesTheWholeForm() {
    state = READY.copy(canPublish = false, isPublishing = true)
    setContent()

    (listOf(CreateTripScreenTestTags.BACK_BUTTON, CreateTripScreenTestTags.PUBLISH_BUTTON) +
            FIELD_TAGS)
        .forEach { node(it).assertIsNotEnabled() }
    node(CreateTripScreenTestTags.BACK_BUTTON).performClick()

    composeTestRule.runOnIdle { assertEquals(emptyList<String>(), events) }
  }

  @Test
  fun failedPublication_showsTheBannerAndKeepsTheInputs() {
    state = READY.copy(publishError = TripError.NetworkError)
    setContent()

    node(CreateTripScreenTestTags.ERROR_BANNER).assertExists()
    node(CreateTripScreenTestTags.UNCERTAIN_BANNER).assertDoesNotExist()
    option(STORE.name).assertIsOn()
    option(HANDOFF.name).assertIsSelected()
    node(CreateTripScreenTestTags.PUBLISH_BUTTON).assertTextContains("Try again")
  }

  @Test
  fun uncertainPublication_locksTheFieldsButAllowsARetry() {
    state = READY.copy(publishError = TripError.NetworkError, hasUncertainPublication = true)
    setContent()

    FIELD_TAGS.forEach { node(it).assertIsNotEnabled() }
    node(CreateTripScreenTestTags.PUBLISH_BUTTON).assertIsEnabled().assertTextContains("Try again")
    node(CreateTripScreenTestTags.UNCERTAIN_BANNER)
        .assertTextContains("Your trip may already be published")
        .assertTextContains("without creating a duplicate", substring = true)
    node(CreateTripScreenTestTags.ERROR_BANNER).assertDoesNotExist()
    composeTestRule.onNodeWithText("Couldn", substring = true).assertDoesNotExist()
    // A restored intent has no error yet and still offers a retry.
    state = state.copy(publishError = null)
    node(CreateTripScreenTestTags.PUBLISH_BUTTON).assertTextContains("Try again")
    state = state.copy(publishError = TripError.InvalidData, hasUncertainPublication = false)
    FIELD_TAGS.forEach { node(it).assertIsEnabled() }
  }

  @Test
  fun offlineRefusal_showsOnlyItsOwnBannerAndARetry() {
    // Refused offline while an uncertain attempt is pending: only the refusal is shown.
    state =
        READY.copy(
            isOffline = true,
            hasUncertainPublication = true,
            publishError = TripError.NetworkError,
        )
    setContent()

    node(CreateTripScreenTestTags.OFFLINE_BANNER)
        .assertTextContains("You were offline")
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    node(CreateTripScreenTestTags.ERROR_BANNER).assertDoesNotExist()
    node(CreateTripScreenTestTags.UNCERTAIN_BANNER).assertDoesNotExist()
    node(CreateTripScreenTestTags.PUBLISH_BUTTON).assertIsEnabled().assertTextContains("Try again")
    state = state.copy(isOffline = false)
    node(CreateTripScreenTestTags.OFFLINE_BANNER).assertDoesNotExist()
    node(CreateTripScreenTestTags.UNCERTAIN_BANNER).assertExists()
    // A new trip refused offline also offers a retry.
    state = READY.copy(isOffline = true)
    node(CreateTripScreenTestTags.OFFLINE_BANNER).assertExists()
    node(CreateTripScreenTestTags.PUBLISH_BUTTON).assertTextContains("Try again")
  }

  /** Publishes 18:30–19:30 tomorrow next to a published 18:00–19:00 trip of the same user. */
  private fun publishOverlappingTrip(): FakeTripRepository {
    val existing =
        Trip(
            "existing",
            "me",
            STORE,
            Instant.parse("2026-10-06T16:00:00Z"),
            HANDOFF,
            TripStatus.PUBLISHED,
            NOW,
            NOW,
            returnAt = Instant.parse("2026-10-06T17:00:00Z"),
        )
    val repository =
        FakeTripRepository(currentUserId = "me", now = { NOW }, initialTrips = listOf(existing))
    val viewModel =
        CreateTripViewModel(
            repository,
            SavedStateHandle(),
            "me",
            MutableStateFlow(true),
            Clock.fixed(NOW, ZONE),
        )
    composeTestRule.setContent { CreateTripScreen(viewModel, {}, {}) }
    composeTestRule.runOnIdle {
      viewModel.setStore(STORE)
      viewModel.setDate(TODAY.plusDays(1))
      viewModel.setTime(LocalTime.of(18, 30))
      viewModel.setReturnTime(LocalTime.of(19, 30))
      viewModel.setCapacity("1")
      viewModel.setHandoffLocation(HANDOFF)
    }
    node(CreateTripScreenTestTags.PUBLISH_BUTTON).performClick()
    composeTestRule.onNodeWithText(string(R.string.create_trip_overlap_title)).assertIsDisplayed()
    return repository
  }

  private fun string(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

  private fun storedTripCount(repository: FakeTripRepository) = runBlocking {
    (repository.getMyTrips() as RepositoryResult.Success).data.size
  }

  @Test
  fun overlapWarning_publishAnywayPublishesTheTrip() {
    val repository = publishOverlappingTrip()

    node(CreateTripScreenTestTags.OVERLAP_PUBLISH_ANYWAY).performClick()

    composeTestRule.onNodeWithText(string(R.string.create_trip_overlap_title)).assertDoesNotExist()
    composeTestRule.runOnIdle { assertEquals(2, storedTripCount(repository)) }
  }

  @Test
  fun overlapWarning_goBackKeepsTheFormUnpublished() {
    val repository = publishOverlappingTrip()

    node(CreateTripScreenTestTags.OVERLAP_GO_BACK).performClick()

    composeTestRule.onNodeWithText(string(R.string.create_trip_overlap_title)).assertDoesNotExist()
    node(CreateTripScreenTestTags.PUBLISH_BUTTON).assertIsEnabled()
    composeTestRule.runOnIdle { assertEquals(1, storedTripCount(repository)) }
  }

  @Test
  fun screen_confirmsThePublicationBeforeLeaving() {
    val repository = FakeTripRepository(currentUserId = "me", now = { NOW })
    val viewModel =
        CreateTripViewModel(
            repository,
            SavedStateHandle(),
            "me",
            MutableStateFlow(true),
            Clock.fixed(NOW, ZONE),
        )
    val notified = mutableListOf<Trip>()
    var onScreen by mutableStateOf(true)
    // Like navigation would, the callback removes the screen.
    composeTestRule.setContent {
      if (onScreen) {
        CreateTripScreen(
            viewModel,
            {},
            {
              notified += it
              onScreen = false
            },
        )
      }
    }
    composeTestRule.runOnIdle {
      viewModel.setStore(STORE)
      viewModel.setDate(TODAY.plusDays(1))
      viewModel.setTime(LocalTime.of(18, 30))
      viewModel.setReturnTime(LocalTime.of(19, 30))
      viewModel.setCapacity("1")
      viewModel.setHandoffLocation(HANDOFF)
    }

    // Drive the clock by hand so the snackbar can be observed before it times out.
    composeTestRule.mainClock.autoAdvance = false
    node(CreateTripScreenTestTags.PUBLISH_BUTTON).performClick()
    composeTestRule.mainClock.advanceTimeBy(1_000)
    composeTestRule.onNodeWithText("Trip published").assertExists()
    assertEquals(emptyList<Trip>(), notified)
    composeTestRule.mainClock.advanceTimeBy(10_000)
    composeTestRule.mainClock.autoAdvance = true

    composeTestRule.runOnIdle {
      val stored = runBlocking { (repository.getMyTrips() as RepositoryResult.Success).data }
      assertEquals(listOf(viewModel.uiState.value.publishedTrip), stored)
      assertEquals(stored, notified)
    }
    composeTestRule.onNodeWithTag(CreateTripScreenTestTags.PUBLISH_BUTTON).assertDoesNotExist()
  }

  @Test
  fun uncertainIntent_survivesASavedStateRoundTripAndRetriesWithItsTripId() {
    val repository =
        FakeTripRepository(currentUserId = "me", now = { NOW }).apply {
          forcedError = TripError.NetworkError
        }
    val clock = Clock.fixed(NOW, ZONE)
    val firstHandle = SavedStateHandle()
    CreateTripViewModel(repository, firstHandle, "me", MutableStateFlow(true), clock).apply {
      setStore(STORE)
      setDate(TODAY.plusDays(1))
      setTime(LocalTime.of(18, 30))
      setReturnTime(LocalTime.of(19, 30))
      setCapacity("1")
      setHandoffLocation(HANDOFF)
      publish()
    }
    shadowOf(Looper.getMainLooper()).idle()

    // Process death: Android writes the saved state to a parcel and reads it back.
    val parcel = Parcel.obtain()
    parcel.writeBundle(firstHandle.savedStateProvider().saveState())
    parcel.setDataPosition(0)
    val restoredHandle =
        SavedStateHandle.createHandle(parcel.readBundle(javaClass.classLoader), null)
    parcel.recycle()
    val tripId = restoredHandle.get<List<String>>("createTripPendingIntent")!![1]

    repository.forcedError = null
    val restored =
        CreateTripViewModel(repository, restoredHandle, "me", MutableStateFlow(true), clock)
    assertTrue(restored.uiState.value.hasUncertainPublication)
    restored.publish()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(tripId, restored.uiState.value.publishedTrip?.id)
  }

  /** Renders the content like the ViewModel would and logs the forwarded actions. */
  private fun setContent() {
    composeTestRule.setContent {
      CreateTripContent(
          state = state,
          onBack = { events += "back" },
          onStoreSelected = { events += "store ${it.name}" },
          onDateSelected = { events += "date $it" },
          onTimeSelected = { events += "time $it" },
          onReturnTimeSelected = { events += "return $it" },
          onHandoffLocationSelected = { events += "handoff ${it.name}" },
          onPublish = { events += "publish" },
          onCapacityChanged = { events += "capacity $it" },
          today = TODAY,
      )
    }
  }

  /**
   * Renders the form as the app does, inside [AppScaffold], with a 48 dp status bar and a 24 dp
   * navigation bar, so padding added on top of the scaffold's shows up.
   */
  private fun setContentOnPhone() {
    lateinit var view: View
    composeTestRule.setContent {
      view = LocalView.current
      AppScaffold(CommandoScreens.CreateTrip, AppMode.Commando, {}, {}, {}) { padding ->
        CreateTripContent(
            state = state,
            onBack = {},
            onStoreSelected = {},
            onDateSelected = {},
            onTimeSelected = {},
            onReturnTimeSelected = {},
            onHandoffLocationSelected = {},
            onPublish = {},
            today = TODAY,
            modifier = Modifier.padding(padding),
        )
      }
    }
    composeTestRule.runOnUiThread {
      val px = { dp: Int -> (dp * view.resources.displayMetrics.density).toInt() }
      ViewCompat.dispatchApplyWindowInsets(
          view,
          WindowInsetsCompat.Builder()
              .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, px(48), 0, 0))
              .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, px(24)))
              .build(),
      )
    }
    composeTestRule.waitForIdle()
  }

  /**
   * Return location and its help text come last; on the first frame, without scrolling, both must
   * end above the publish button.
   */
  private fun assertLastFieldVisibleAbovePublish() {
    val publish =
        composeTestRule
            .onNodeWithTag(CreateTripScreenTestTags.PUBLISH_BUTTON)
            .getUnclippedBoundsInRoot()
    listOf(
            composeTestRule.onNodeWithTag(CreateTripScreenTestTags.HANDOFF_LOCATION_FIELD),
            composeTestRule.onNodeWithText(string(R.string.create_trip_handoff_helper)),
        )
        .forEach {
          val bottom = it.getUnclippedBoundsInRoot().bottom
          assertTrue("$bottom > ${publish.top}", bottom <= publish.top)
        }
  }

  /** Finds a node by tag and scrolls the form to it when it is inside the scrollable area. */
  private fun node(tag: String): SemanticsNodeInteraction =
      composeTestRule.onNodeWithTag(tag).also { runCatching { it.performScrollTo() } }

  private fun option(name: String) = node(CreateTripScreenTestTags.locationOption(name))

  private companion object {
    val ZONE: ZoneId = ZoneId.of("Europe/Zurich")
    val NOW: Instant = Instant.parse("2026-10-05T10:00:00Z")
    val TODAY: LocalDate = LocalDate.of(2026, 10, 5)
    val STORE = TripLocations.stores[0]
    val HANDOFF = TripLocations.handoffPoints[0]

    val READY =
        CreateTripUiState(
            store = STORE,
            date = TODAY,
            time = LocalTime.of(17, 30),
            returnTime = LocalTime.of(18, 30),
            capacity = "3",
            handoffLocation = HANDOFF,
            canPublish = true,
        )

    val ERROR_TAGS =
        listOf(
            CreateTripScreenTestTags.STORE_ERROR,
            CreateTripScreenTestTags.DATE_ERROR,
            CreateTripScreenTestTags.TIME_ERROR,
            CreateTripScreenTestTags.HANDOFF_LOCATION_ERROR,
        )
    val FIELD_TAGS = CreateTripScreenTestTags.run {
      listOf(
          locationOption(STORE.name),
          dayOption(0),
          DATE_FIELD,
          TIME_FIELD,
          RETURN_TIME_FIELD,
          locationOption(HANDOFF.name),
          CAPACITY_DECREASE,
          CAPACITY_FIELD,
          CAPACITY_INCREASE,
      )
    }
  }
}
