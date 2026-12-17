package com.commando.app.ui.trips

// AI assistance: Claude Code for the incoming-orders entry point tests (#147) and the owner's
// close, complete and cancel tests (#233, #449).
// AI assistance: OpenAI Codex for requester ordering availability tests.
import android.graphics.Bitmap
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.ratings.RatingError
import com.commando.app.data.repository.ratings.RatingResult
import com.commando.app.data.repository.trips.TripError
import com.commando.app.model.Location
import com.commando.app.model.RatingSummary
import com.commando.app.model.ReliabilitySummary
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.model.TripTransition
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class TripDetailsScreenTest {
  @get:Rule val compose = createComposeRule()
  private lateinit var originalTimeZone: TimeZone
  private val departure = Instant.parse("2026-10-06T13:00:00Z")
  private val trip =
      Trip(
          id = "migros-trip",
          ownerId = "owner",
          store = Location("Migros", 46.52, 6.63),
          scheduledAt = departure,
          handoffLocation = Location("EPFL", 46.52, 6.57),
          status = TripStatus.PUBLISHED,
          createdAt = departure,
          updatedAt = departure,
      )

  @Before
  fun setUp() {
    originalTimeZone = TimeZone.getDefault()
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
  }

  @After
  fun tearDown() {
    TimeZone.setDefault(originalTimeZone)
  }

  private fun show(
      state: TripDetailsUiState,
      onRetry: () -> Unit = {},
      onBack: () -> Unit = {},
      onAddItems: ((String) -> Unit)? = {},
      largeText: Boolean = false,
      onViewOrders: ((String) -> Unit)? = null,
      ownerControls: TripOwnerControls? = null,
      ratingState: TripRatingUiState? = null,
      onRetryRating: () -> Unit = {},
  ) {
    compose.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(
          LocalDensity provides if (largeText) Density(density = 1f, fontScale = 2f) else density
      ) {
        MaterialTheme {
          TripDetailsScreen(
              state = state,
              onRetry = onRetry,
              onBack = onBack,
              onAddItems = onAddItems,
              onViewOrders = onViewOrders,
              ownerControls = ownerControls,
              ratingState = ratingState,
              onRetryRating = onRetryRating,
          )
        }
      }
    }
  }

  private fun reliability(state: RatingResult<ReliabilitySummary>?, onRetry: () -> Unit = {}) {
    compose.setContent { MaterialTheme { TripReliabilitySummary(state, onRetry) } }
  }

  @Test
  fun establishedReliabilityHasEnglishMergedSemantics() {
    reliability(RepositoryResult.Success(ReliabilitySummary("owner", 4, 1)))
    compose
        .onNodeWithText("Reliability")
        .assertTextEquals("Reliability", "80%", "5 evaluated commitments")
    compose
        .onNodeWithTag(TripReliabilityTestTags.SECTION)
        .assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.LiveRegion,
                androidx.compose.ui.semantics.LiveRegionMode.Polite,
            )
        )
  }

  @Test
  @Config(qualifiers = "fr-rFR")
  fun establishedReliabilityHasFrenchMergedSemantics() {
    reliability(RepositoryResult.Success(ReliabilitySummary("owner", 4, 1)))
    compose
        .onNodeWithText("Fiabilité")
        .assertTextEquals("Fiabilité", "80\u00a0%", "5 engagements évalués")
  }

  @Test
  fun insufficientReliabilityShowsSingularCountWithoutPercentage() {
    reliability(RepositoryResult.Success(ReliabilitySummary("owner", 1, 0)))
    compose
        .onNodeWithText("Reliability")
        .assertTextEquals("Reliability", "Not enough history", "1 evaluated commitment")
  }

  @Test
  fun zeroHistoryShowsCountWithoutInventingNewAccountStatus() {
    reliability(RepositoryResult.Success(ReliabilitySummary("owner", 0, 0)))
    compose
        .onNodeWithText("Reliability")
        .assertTextEquals("Reliability", "No history yet", "0 evaluated commitments")
  }

  @Test
  @Config(qualifiers = "fr-rFR")
  fun zeroHistoryHasFrenchMergedSemantics() {
    reliability(RepositoryResult.Success(ReliabilitySummary("owner", 0, 0)))
    compose
        .onNodeWithText("Fiabilité")
        .assertTextEquals("Fiabilité", "Pas encore d’historique", "0 engagement évalué")
  }

  @Test
  fun unauthenticatedReliabilityHidesRetry() {
    reliability(RepositoryResult.Error(RatingError.NotAuthenticated))
    compose.onNodeWithTag(TripReliabilityTestTags.RETRY).assertDoesNotExist()
  }

  @Test
  fun unauthenticatedStarsHideRetry() {
    show(
        TripDetailsUiState.Content(trip),
        ratingState = TripRatingUiState.Error(RatingError.NotAuthenticated),
    )
    compose.onNodeWithTag(TripRatingTestTags.RETRY).assertDoesNotExist()
  }

  @Test
  fun unavailableReliabilityOffersRetryWithoutInventingACount() {
    var retries = 0
    reliability(RepositoryResult.Error(RatingError.Unknown), onRetry = { retries++ })
    compose
        .onNodeWithText("Reliability")
        .assertTextEquals("Reliability", "Reliability unavailable. Try again.")
    compose.onNodeWithTag(TripReliabilityTestTags.RETRY).performClick()
    compose.runOnIdle { assertEquals(1, retries) }
  }

  @Test
  fun loadingReliabilityHasNoCountOrRetry() {
    reliability(null)
    compose.onNodeWithText("Reliability").assertTextEquals("Reliability", "Loading reliability…")
    compose.onNodeWithTag(TripReliabilityTestTags.RETRY).assertDoesNotExist()
  }

  @Test
  fun missingOfflineTripOffersRetryWithoutShowingPrivateFields() {
    show(TripDetailsUiState.Error(TripError.NetworkError, offlineUnavailable = true))
    compose
        .onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.offline_no_copy))
        .assertExists()
    compose.onNodeWithText(trip.store.name).assertDoesNotExist()
  }

  @Test
  fun cachedTripShowsItsLastKnownStatusAndBlocksOrdering() {
    show(TripDetailsUiState.Content(trip, cachedAt = departure))
    compose
        .onNodeWithText(
            RuntimeEnvironment.getApplication()
                .getString(R.string.offline_confirmed_time, "")
                .trimEnd(),
            substring = true,
        )
        .assertExists()
    compose.onNodeWithTag(MyTripsTestTags.STATUS_PREFIX + trip.id).assertExists()
    compose
        .onNodeWithText(
            RuntimeEnvironment.getApplication().getString(R.string.trip_details_add_items)
        )
        .assertIsNotEnabled()
  }

  @Test
  fun ratingContentEmptyAndLoadingRenderWithoutInventingAZeroAverage() {
    val state = mutableStateOf<TripRatingUiState>(TripRatingUiState.Loading)
    compose.setContent { MaterialTheme { TripRatingSummary(state.value, {}, null) } }
    compose.onNodeWithText("Loading ratings", substring = true).assertIsDisplayed()
    compose.runOnIdle { state.value = TripRatingUiState.Empty }
    compose.onNodeWithText("No ratings yet").assertIsDisplayed()
    compose.onNodeWithContentDescription("0.0", substring = true).assertDoesNotExist()
    for (count in listOf(1, 3)) {
      compose.runOnIdle {
        state.value = TripRatingUiState.Content(RatingSummary("owner", count, 13.0 / 3))
      }
      compose.onNodeWithText("4.3 / 5", substring = true, useUnmergedTree = true).assertExists()
      compose
          .onNodeWithContentDescription(
              "4.3 out of 5 stars, $count ${if (count == 1) "rating" else "ratings"}"
          )
          .assertIsDisplayed()
    }
  }

  @Test
  fun ratingFailureRetriesOnlyRatingsAndLeavesTripActionsUsable() {
    var tripRetries = 0
    var ratingRetries = 0
    var added: String? = null
    var viewed: String? = null
    var backs = 0
    show(
        TripDetailsUiState.Content(trip),
        onRetry = { tripRetries++ },
        onBack = { backs++ },
        onAddItems = { added = it },
        onViewOrders = { viewed = it },
        ratingState = TripRatingUiState.Error(RatingError.Unknown),
        onRetryRating = { ratingRetries++ },
    )
    compose.onNodeWithText("Ratings unavailable. Try again.").performScrollTo().assertIsDisplayed()
    compose.onNodeWithTag(TripRatingTestTags.RETRY).performScrollTo().performClick()
    compose.onNodeWithText("View orders").performScrollTo().performClick()
    compose.onNodeWithText("Add items to this run").performScrollTo().performClick()
    compose.onNodeWithText("Back").performClick()
    compose.runOnIdle {
      assertEquals(1, ratingRetries)
      assertEquals(0, tripRetries)
      assertEquals(trip.id, added)
      assertEquals(trip.id, viewed)
      assertEquals(1, backs)
    }
  }

  @Test
  fun viewOrdersOpensTheExactTripAlongsideTheDisabledCatalogue() {
    val opened = mutableListOf<String>()
    show(TripDetailsUiState.Content(trip), onAddItems = null, onViewOrders = { opened.add(it) })
    compose.onNodeWithText("Add items to this run").assertIsNotEnabled()
    compose
        .onNodeWithText("View orders")
        .performScrollTo()
        .assertIsDisplayed()
        .assertIsEnabled()
        .performClick()
    compose.runOnIdle { assertEquals(listOf(trip.id), opened) }
  }

  @Test
  fun viewOrdersIsHiddenWithoutItsCallback() {
    show(TripDetailsUiState.Content(trip))
    compose.onNodeWithText("Migros").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("View orders").assertDoesNotExist()
  }

  @Test
  fun loadingDisplaysProgressAndBackInvokesCallbackOnce() {
    var backs = 0
    show(TripDetailsUiState.Loading, onBack = { backs++ })
    compose.onNodeWithText("Loading trip details").assertIsDisplayed()
    compose
        .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
        .assertIsDisplayed()
    compose.runOnIdle { assertEquals(0, backs) }
    compose.onNodeWithText("Back").assertIsDisplayed().assertHasClickAction().performClick()
    compose.runOnIdle { assertEquals(1, backs) }
  }

  @Test
  fun contentDisplaysTripDetailsAndAddItemsInvokesCallbackWithExactId() {
    val addedTripIds = mutableListOf<String>()
    show(TripDetailsUiState.Content(trip), onAddItems = { addedTripIds.add(it) })
    compose.onNodeWithText("Migros").performScrollTo().assertIsDisplayed()
    val expectedDeparture =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(Locale.US)
            .withZone(ZoneId.of("UTC"))
            .format(departure)
    compose.onNodeWithText(expectedDeparture).assertIsDisplayed()
    compose.onNodeWithText("EPFL").performScrollTo().assertIsDisplayed()
    compose.runOnIdle { assertEquals(emptyList<String>(), addedTripIds) }
    compose
        .onNodeWithText("Add items to this run")
        .performScrollTo()
        .assertIsDisplayed()
        .assertTextEquals("Add items to this run")
        .assertIsEnabled()
        .assertHasClickAction()
        .performClick()
    compose.runOnIdle { assertEquals(listOf(trip.id), addedTripIds) }
  }

  @Test
  fun publishedTripWithoutAddItemsCallbackShowsDisabledCta() {
    show(TripDetailsUiState.Content(trip), onAddItems = null)
    compose
        .onNodeWithText("Add items to this run")
        .performScrollTo()
        .assertIsDisplayed()
        .assertIsNotEnabled()
        .performTouchInput { click() }
    compose.onNodeWithText("Migros").performScrollTo().assertIsDisplayed()
    compose.onNodeWithText("Add items to this run").assertIsNotEnabled()
    orderText(R.string.trip_details_ordering_offline).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun inProgressAddItemsIsDisabledBecauseAClosedTripRefusesOrders() {
    assertAddItemsDisabled(TripStatus.IN_PROGRESS)
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun closedTripExplainsWhyOrderingIsDisabled() {
    show(TripDetailsUiState.Content(trip.copy(status = TripStatus.IN_PROGRESS)))

    assertOrderingBlocked(R.string.trip_details_ordering_closed)
    saveOrderingScreenshot("closed")
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun fullTripExplainsWhyOrderingIsDisabled() {
    show(TripDetailsUiState.Content(trip.copy(capacity = 1, acceptedOrderCount = 1)))

    assertOrderingBlocked(R.string.trip_details_ordering_full)
    saveOrderingScreenshot("full")
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun cachedTripExplainsWhyOrderingNeedsAConnection() {
    show(TripDetailsUiState.Content(trip, cachedAt = departure))

    assertOrderingBlocked(R.string.trip_details_ordering_offline)
    saveOrderingScreenshot("offline")
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun openTripWithCapacityShowsAnEnabledActionWithoutARestriction() {
    val open = trip.copy(capacity = 2, acceptedOrderCount = 1)
    val selected = mutableListOf<String>()
    show(TripDetailsUiState.Content(open), onAddItems = { selected.add(it) })

    orderText(R.string.trip_details_add_items).performScrollTo().assertIsEnabled().performClick()
    listOf(
            R.string.trip_details_ordering_closed,
            R.string.trip_details_ordering_full,
            R.string.trip_details_ordering_offline,
        )
        .forEach { orderText(it).assertDoesNotExist() }
    compose.runOnIdle { assertEquals(listOf(open.id), selected) }
    saveOrderingScreenshot("open")
  }

  private fun assertOrderingBlocked(message: Int) {
    orderText(R.string.trip_details_add_items).performScrollTo().assertIsNotEnabled()
    orderText(message).performScrollTo().assertIsDisplayed()
  }

  private fun orderText(id: Int) =
      compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(id))

  private fun saveOrderingScreenshot(state: String) {
    val png = File("build/reports/trip-ordering/$state.png")
    png.parentFile?.mkdirs()
    png.outputStream().use {
      compose
          .onRoot()
          .captureToImage()
          .asAndroidBitmap()
          .compress(Bitmap.CompressFormat.PNG, 100, it)
    }
  }

  @Test
  fun ownerSectionIsHiddenWithoutOwnerControls() {
    show(TripDetailsUiState.Content(trip))
    compose.onNodeWithTag(TripOwnerTestTags.TRANSITION).assertDoesNotExist()
  }

  @Test
  fun ownerRequestsTheTransitionMatchingTheStatusAndNoneOnceEnded() {
    val controls = RecordingControls()
    val state = mutableStateOf<TripDetailsUiState>(TripDetailsUiState.Content(trip))
    showOwner(state, controls.build())
    val expected =
        listOf(
            Triple(TripStatus.PUBLISHED, "Close to new orders", TripTransition.CLOSE),
            Triple(TripStatus.IN_PROGRESS, "Complete trip", TripTransition.COMPLETE),
        )
    for ((status, label, transition) in expected) {
      state.value = TripDetailsUiState.Content(trip.copy(status = status))
      compose
          .onNodeWithTag(TripOwnerTestTags.TRANSITION)
          .performScrollTo()
          .assertTextEquals(label)
          .assertIsEnabled()
          .performClick()
      compose.runOnIdle { assertEquals(transition, controls.requested.last()) }
    }
    for (ended in listOf(TripStatus.COMPLETED, TripStatus.CANCELLED)) {
      state.value = TripDetailsUiState.Content(trip.copy(status = ended))
      compose.onNodeWithTag(TripOwnerTestTags.TRANSITION).assertDoesNotExist()
    }
    compose.runOnIdle { assertEquals(2, controls.requested.size) }
  }

  @Test
  fun backIsBlockedOnlyWhileATransitionIsWritten() {
    var backs = 0
    var dispatcher: OnBackPressedDispatcher? = null
    val state =
        mutableStateOf<TripDetailsUiState>(
            TripDetailsUiState.Content(trip, transitionInProgress = true)
        )
    compose.setContent {
      dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
      MaterialTheme {
        TripDetailsScreen(
            state = state.value,
            onRetry = {},
            onBack = { backs++ },
            onAddItems = null,
            ownerControls = RecordingControls().build(),
        )
      }
    }
    // While the write is delayed, neither the Back button nor the system back leaves the screen.
    compose.onNodeWithText("Back").assertIsNotEnabled().performTouchInput { click() }
    compose.runOnIdle {
      assertTrue(checkNotNull(dispatcher).hasEnabledCallbacks())
      checkNotNull(dispatcher).onBackPressed()
      assertEquals(0, backs)
    }

    state.value = TripDetailsUiState.Content(trip.copy(status = TripStatus.IN_PROGRESS))
    compose.onNodeWithText("Back").assertIsEnabled().performClick()
    compose.runOnIdle {
      assertEquals(1, backs)
      assertFalse(checkNotNull(dispatcher).hasEnabledCallbacks())
    }
  }

  @Test
  fun transitionInProgressDisablesTheActions() {
    show(
        TripDetailsUiState.Content(trip, transitionInProgress = true),
        ownerControls = RecordingControls().build(),
    )
    compose.onNodeWithTag(TripOwnerTestTags.TRANSITION).performScrollTo().assertIsNotEnabled()
    compose.onNodeWithTag(TripOwnerTestTags.CANCEL_TRIP).performScrollTo().assertIsNotEnabled()
  }

  @Test
  @Config(qualifiers = "en-rUS-w412dp-h850dp-night-mdpi")
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun managementActionsAppearAboveTheTripDetailsAndCancellation() {
    compose.setContent {
      com.commando.app.ui.theme.CommandoTheme {
        TripDetailsScreen(
            state = TripDetailsUiState.Content(trip),
            onRetry = {},
            onBack = {},
            onAddItems = null,
            onViewOrders = {},
            ownerControls = RecordingControls().build(),
            allowOrdering = false,
        )
      }
    }
    val view = orderText(R.string.trip_details_view_orders).assertIsDisplayed()
    val close = compose.onNodeWithTag(TripOwnerTestTags.TRANSITION).assertIsDisplayed()
    val cancel = compose.onNodeWithTag(TripOwnerTestTags.CANCEL_TRIP)
    assertTrue(view.getUnclippedBoundsInRoot().top < close.getUnclippedBoundsInRoot().top)
    assertTrue(close.getUnclippedBoundsInRoot().top < cancel.getUnclippedBoundsInRoot().top)
    saveOrderingScreenshot("manage-trip")
    cancel.performScrollTo().assertIsDisplayed()
  }

  @Test
  fun ownerCanRequestCancellationOnlyBeforeTheTripStarts() {
    val controls = RecordingControls()
    val state = mutableStateOf<TripDetailsUiState>(TripDetailsUiState.Content(trip))
    showOwner(state, controls.build())
    compose
        .onNodeWithTag(TripOwnerTestTags.CANCEL_TRIP)
        .performScrollTo()
        .assertTextEquals("Cancel trip")
        .assertIsEnabled()
        .performClick()
    compose.runOnIdle { assertEquals(listOf(TripTransition.CANCEL), controls.requested) }
    state.value = TripDetailsUiState.Content(trip, pendingTransition = TripTransition.CANCEL)
    compose.onNodeWithText("Cancel this trip?").assertIsDisplayed()
    compose.onNodeWithText("The trip is withdrawn", substring = true).assertIsDisplayed()
    for (status in listOf(TripStatus.IN_PROGRESS, TripStatus.COMPLETED, TripStatus.CANCELLED)) {
      state.value = TripDetailsUiState.Content(trip.copy(status = status))
      compose.onNodeWithTag(TripOwnerTestTags.CANCEL_TRIP).assertDoesNotExist()
    }
  }

  @Test
  fun confirmationDialogConfirmsOrDismisses() {
    val controls = RecordingControls()
    val state = TripDetailsUiState.Content(trip, pendingTransition = TripTransition.CLOSE)
    show(state, ownerControls = controls.build())
    compose.onNodeWithText("Close this trip?").assertIsDisplayed()
    compose.onNodeWithTag(TripOwnerTestTags.CONFIRM).assertTextEquals("Confirm").performClick()
    compose.onNodeWithTag(TripOwnerTestTags.DISMISS).assertTextEquals("Cancel").performClick()
    compose.runOnIdle { assertEquals(listOf("confirm", "dismiss"), controls.answers) }
  }

  @Test
  fun completeConfirmationExplainsThatItCannotBeUndone() {
    val ended =
        TripDetailsUiState.Content(
            trip.copy(status = TripStatus.IN_PROGRESS),
            pendingTransition = TripTransition.COMPLETE,
        )
    show(ended, ownerControls = RecordingControls().build())
    compose.onNodeWithText("Complete this trip?").assertIsDisplayed()
    compose.onNodeWithText("The trip ends and cannot be reopened.").assertIsDisplayed()
  }

  @Test
  fun transitionErrorsShowTheMatchingMessage() {
    val messages =
        mapOf(
            TripError.OrdersStillOpen to
                "Settle every open order before completing or cancelling the trip.",
            TripError.InvalidTransition to "This trip has changed. Go back and open it again.",
            TripError.NetworkError to
                "Could not reach the server. Check your connection and try again.",
            TripError.Unknown to "Could not update the trip. Try again.",
        )
    val state = mutableStateOf<TripDetailsUiState>(TripDetailsUiState.Content(trip))
    showOwner(state, RecordingControls().build())
    for ((error, message) in messages) {
      state.value = TripDetailsUiState.Content(trip, transitionError = error)
      compose
          .onNodeWithTag(TripOwnerTestTags.TRANSITION_ERROR)
          .performScrollTo()
          .assertTextEquals(message)
    }
  }

  /** Shows Trip Details for [state]; tests change it instead of calling setContent again. */
  private fun showOwner(state: MutableState<TripDetailsUiState>, controls: TripOwnerControls) {
    compose.setContent {
      MaterialTheme {
        TripDetailsScreen(
            state = state.value,
            onRetry = {},
            onBack = {},
            onAddItems = null,
            ownerControls = controls,
        )
      }
    }
  }

  /** Owner controls that record every callback. */
  private class RecordingControls {
    val requested = mutableListOf<TripTransition>()
    val answers = mutableListOf<String>()

    fun build() =
        TripOwnerControls(
            onRequestTransition = { requested.add(it) },
            onConfirmTransition = { answers.add("confirm") },
            onDismissTransition = { answers.add("dismiss") },
        )
  }

  private fun assertAddItemsDisabled(status: TripStatus) {
    val addedTripIds = mutableListOf<String>()
    show(
        TripDetailsUiState.Content(trip.copy(status = status)),
        onAddItems = { addedTripIds.add(it) },
    )
    compose
        .onNodeWithText("Add items to this run")
        .performScrollTo()
        .assertIsDisplayed()
        .assertIsNotEnabled()
        .performTouchInput { click() }
    compose.runOnIdle { assertEquals(emptyList<String>(), addedTripIds) }
  }

  @Test
  fun notFoundDisplaysExactMessageWithoutRetryAndBackWorks() {
    var backs = 0
    var retries = 0
    show(
        TripDetailsUiState.Error(TripError.NotFound),
        onRetry = { retries++ },
        onBack = { backs++ },
    )
    compose
        .onNodeWithText("This trip could not be found.")
        .assertIsDisplayed()
        .assertTextEquals("This trip could not be found.")
    compose.onNodeWithText("Retry").assertDoesNotExist()
    compose.runOnIdle {
      assertEquals(0, backs)
      assertEquals(0, retries)
    }
    compose.onNodeWithText("Back").assertIsDisplayed().assertHasClickAction().performClick()
    compose.runOnIdle {
      assertEquals(1, backs)
      assertEquals(0, retries)
    }
  }

  // AI assistance: OpenAI Codex for the trip details error states (#453).
  @Test
  fun networkErrorDisplaysConnectionMessageAndRetryAndBackWork() {
    var retries = 0
    var backs = 0
    show(
        TripDetailsUiState.Error(TripError.NetworkError),
        onRetry = { retries++ },
        onBack = { backs++ },
    )
    val message = RuntimeEnvironment.getApplication().getString(R.string.trip_details_error_network)
    compose.onNodeWithText(message).assertIsDisplayed()
    compose.runOnIdle {
      assertEquals(0, retries)
      assertEquals(0, backs)
    }
    compose.onNodeWithText("Retry").assertIsDisplayed().assertHasClickAction().performClick()
    compose.runOnIdle {
      assertEquals(1, retries)
      assertEquals(0, backs)
    }
    compose.onNodeWithText("Back").assertIsDisplayed().assertHasClickAction().performClick()
    compose.runOnIdle {
      assertEquals(1, retries)
      assertEquals(1, backs)
    }
  }

  @Test
  fun unknownErrorDisplaysGenericMessage() {
    show(TripDetailsUiState.Error(TripError.Unknown))
    val message = RuntimeEnvironment.getApplication().getString(R.string.trip_details_error)
    compose.onNodeWithText(message).assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "en-rUS-w640dp-h320dp-land-mdpi")
  fun contentAddItemsIsReachableInShortViewportWithLargeText() {
    val addedTripIds = mutableListOf<String>()
    show(
        TripDetailsUiState.Content(trip),
        onAddItems = { addedTripIds.add(it) },
        largeText = true,
    )
    compose.onRoot().assertWidthIsEqualTo(640.dp).assertHeightIsEqualTo(320.dp)
    compose.onNodeWithText("Back").assertIsDisplayed().assertHasClickAction()
    compose.runOnIdle { assertEquals(emptyList<String>(), addedTripIds) }
    val addItems = compose.onNodeWithText("Add items to this run")
    addItems.assertIsNotDisplayed()
    addItems.performScrollTo().assertIsDisplayed().assertHasClickAction().performClick()
    compose.runOnIdle { assertEquals(listOf(trip.id), addedTripIds) }
    compose.onNodeWithText("Back").assertIsDisplayed().assertHasClickAction()
  }

  @Test
  @Config(qualifiers = "en-rUS-w640dp-h320dp-land-mdpi")
  fun errorRetryIsReachableInShortViewportWithLargeText() {
    var retries = 0
    show(
        TripDetailsUiState.Error(TripError.Unknown),
        onRetry = { retries++ },
        largeText = true,
    )
    compose.onRoot().assertWidthIsEqualTo(640.dp).assertHeightIsEqualTo(320.dp)
    compose.onNodeWithText("Back").assertIsDisplayed().assertHasClickAction()
    compose.runOnIdle { assertEquals(0, retries) }
    val retry = compose.onNodeWithText("Retry")
    retry.performScrollTo().assertIsDisplayed().assertHasClickAction().performClick()
    compose.runOnIdle { assertEquals(1, retries) }
    compose.onNodeWithText("Back").assertIsDisplayed().assertHasClickAction()
  }
}
