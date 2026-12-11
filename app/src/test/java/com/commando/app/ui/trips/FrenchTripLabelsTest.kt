package com.commando.app.ui.trips

// AI assistance: Claude Code (#592).
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import com.commando.app.R
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.model.TripLocations
import com.commando.app.ui.catalogue.catalogueTrip
import com.commando.app.ui.orders.OrderDraftState
import com.commando.app.ui.orders.OrderIntents
import com.commando.app.ui.orders.ReviewOrderRoute
import com.commando.app.ui.orders.ReviewOrderViewModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Handoff points and the duplicate-name message with a French locale. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-w412dp-h917dp-mdpi")
class FrenchTripLabelsTest {
  @get:Rule val compose = createComposeRule()
  private val bc = TripLocations.handoffPoints.single { it.name == "BC building" }
  private val trip = catalogueTrip("trip", "Migros EPFL").copy(handoffLocation = bc)

  @Test
  fun tripCardsShowTheHandoffPointInFrench() {
    compose.setContent {
      MaterialTheme { AvailableTripsScreen(AvailableTripsUiState.Content(listOf(trip)), {}, {}) }
    }
    compose
        .onNodeWithTag(AvailableTripsScreenTestTags.tripCard("trip"))
        .assert(hasText("Bâtiment BC · Point de remise"))
  }

  @Test
  fun tripDetailsShowTheHandoffPointInFrench() {
    compose.setContent {
      MaterialTheme {
        TripDetailsScreen(TripDetailsUiState.Content(trip), {}, {}, onAddItems = null)
      }
    }
    compose.onNodeWithText("Bâtiment BC").assertExists()
    compose.onNodeWithText("BC building").assertDoesNotExist()
  }

  @Test
  fun reviewOrderShowsTheHandoffPointInFrench() {
    val viewModel =
        ReviewOrderViewModel(
            FakeOrderRepository({ "requester" }),
            OrderDraftState(trip.id),
            intents = OrderIntents(SavedStateHandle(), null),
        )
    compose.setContent { MaterialTheme { ReviewOrderRoute(viewModel, trip, {}, {}, {}) } }
    compose.onNodeWithText("Remise · Bâtiment BC").assertExists()
  }

  @Test
  fun pickerListsHandoffPointsInFrenchAndKeepsProperNames() {
    val picked = mutableListOf<String>()
    compose.setContent {
      MaterialTheme {
        LocationPickerField(
            label = R.string.trips_location_label,
            icon = R.drawable.ic_trip_map_pin,
            selected = bc,
            options = TripLocations.handoffPoints,
            placeholder = R.string.trips_location_placeholder,
            helper = R.string.trips_location_helper,
            helperArgs = listOf(500),
            error = null,
            enabled = true,
            onSelected = { picked += it.name },
            tag = "picker",
            errorTag = "",
        )
      }
    }
    compose.onNodeWithTag("picker").assert(hasText("Bâtiment BC")).performClick()
    compose.onNodeWithText("Rolex Learning Center").assertExists()
    compose.onNodeWithText("Bâtiment SV").assertExists()
    compose.onNodeWithText("Station de métro EPFL").performClick()
    // The stored name stays English, so trips and filters still match.
    compose.runOnIdle { assertEquals(listOf("EPFL metro station"), picked) }
  }

  @Test
  fun aDuplicateSavedSearchNameIsExplainedInFrench() {
    compose.setContent {
      MaterialTheme {
        SavedTripSearches(
            SavedTripSearchUiState(error = TripError.DuplicateName),
            onSave = {},
            onApply = {},
            onRename = { _, _ -> },
            onDelete = {},
        )
      }
    }
    compose
        .onNodeWithTag(SavedTripSearchTestTags.ERROR)
        .assert(hasText("Vous avez déjà une recherche enregistrée avec ce nom.", substring = true))
  }
}
