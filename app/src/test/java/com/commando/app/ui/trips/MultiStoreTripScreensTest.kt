package com.commando.app.ui.trips

// AI assistance: Claude Code (#592).
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.commando.app.model.TripStatus
import com.commando.app.ui.catalogue.CatalogueScreen
import com.commando.app.ui.catalogue.CatalogueTestTags
import com.commando.app.ui.catalogue.CatalogueUiState
import com.commando.app.ui.catalogue.catalogueTrip
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp-mdpi")
class MultiStoreTripScreensTest {
  @get:Rule val compose = createComposeRule()
  private val legacy = catalogueTrip("legacy", "Migros EPFL")
  private val open =
      legacy.copy(
          id = "open",
          storeIds = listOf("migros", "coop"),
          capacity = 3,
          acceptedOrderCount = 1,
          returnAt = legacy.scheduledAt.plusSeconds(3_600),
      )
  private val full = open.copy(id = "full", acceptedOrderCount = 3)

  @Test
  fun cardsShowStoresReturnAndPlacesLeftAndFullTripsStayOpenable() {
    val selected = mutableListOf<String>()
    compose.setContent {
      MaterialTheme {
        AvailableTripsScreen(
            AvailableTripsUiState.Content(listOf(open, full, legacy)),
            {},
            { selected += it },
        )
      }
    }
    val openCard = compose.onNodeWithTag(AvailableTripsScreenTestTags.tripCard("open"))
    openCard.assert(hasText("Migros EPFL, Coop")).assert(hasText("2 places left"))
    openCard.assert(hasText("Back by", substring = true))
    compose
        .onNodeWithTag(AvailableTripsScreenTestTags.tripCard("full"))
        .assert(hasText("Full · no places left"))
        .performClick()
    val legacyCard = compose.onNodeWithTag(AvailableTripsScreenTestTags.tripCard("legacy"))
    legacyCard.assert(hasText("Migros EPFL")).assert(!hasText("place", substring = true))
    legacyCard.assert(!hasText("Back by", substring = true))
    compose.runOnIdle { assertEquals(listOf("full"), selected) }
  }

  @Test
  fun detailsDisableOrderingOnlyForFullOrClosedTrips() {
    var state by mutableStateOf<TripDetailsUiState>(TripDetailsUiState.Content(full))
    compose.setContent { MaterialTheme { TripDetailsScreen(state, {}, {}, onAddItems = {}) } }
    compose.onNodeWithText("Migros EPFL, Coop").assertExists()
    compose.onNodeWithText("Return time").assertExists()
    compose.onNodeWithText("Full · no places left").assertExists()
    addItems().assertIsNotEnabled()

    state = TripDetailsUiState.Content(open)
    compose.onNodeWithText("2 places left").assertExists()
    addItems().assertIsEnabled()

    // Legacy trips keep unlimited ordering and show no capacity or return rows.
    state = TripDetailsUiState.Content(legacy)
    compose.onNodeWithText("Availability").assertDoesNotExist()
    compose.onNodeWithText("Return time").assertDoesNotExist()
    addItems().assertIsEnabled()

    state = TripDetailsUiState.Content(legacy.copy(status = TripStatus.CANCELLED))
    compose.onNodeWithText("Closed to new orders").assertExists()
    addItems().assertIsNotEnabled()
  }

  @Test
  fun catalogueOffersStoreTabsOnlyForMultiStoreTrips() {
    var state by mutableStateOf(CatalogueUiState(trip = open, selectedStoreId = "coop"))
    val picked = mutableListOf<String>()
    compose.setContent {
      MaterialTheme {
        CatalogueScreen(
            state,
            {},
            {},
            {},
            {},
            {},
            {},
            {},
            {},
            {},
            browseActions =
                com.commando.app.ui.catalogue.CatalogueBrowseActions(onSelectStore = picked::add),
        )
      }
    }
    compose.onNodeWithTag(CatalogueTestTags.store("coop")).assertIsSelected()
    compose.onNodeWithTag(CatalogueTestTags.store("migros")).assertIsNotSelected().performClick()
    compose.runOnIdle { assertEquals(listOf("migros"), picked) }

    state = CatalogueUiState(trip = legacy)
    compose.onNodeWithTag(CatalogueTestTags.store("migros")).assertDoesNotExist()
  }

  private fun addItems() = compose.onNodeWithText("Add items to this run").performScrollTo()
}
