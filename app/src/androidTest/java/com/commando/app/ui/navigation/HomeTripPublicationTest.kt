package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex.
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.field
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.TripLocations
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.home.HomeTestTags
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.CreateTripScreenTestTags
import com.commando.app.ui.trips.MyTripsTestTags
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real dialogs exercise publication through the navigation root and back to Home. */
@RunWith(AndroidJUnit4::class)
class HomeTripPublicationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun publishingFromHomeShowsTheStoredTripAndMyTripsOpensAFreshForm() {
    val auth = FakeAuthRepository(FakeAuthRepository.campusUser("alice"))
    val trips = FakeTripRepository("alice")
    val google =
        object : GoogleCredentialClient {
          override suspend fun request(context: Context) = null

          override suspend fun clearSession() {}
        }
    compose.setContent {
      CommandoTheme {
        CommandoApp(auth, trips, google, connectivityMonitor = FakeConnectivityMonitor())
      }
    }
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).performClick()
    compose.onNodeWithTag(HomeTestTags.TRIP_ACTION).performScrollTo().performClick()
    field(CreateTripScreenTestTags.locationOption(TripLocations.stores[0].name)).performClick()
    field(CreateTripScreenTestTags.DATE_FIELD).performClick()
    compose.onNodeWithContentDescription("Switch to text input mode").performClick()
    compose
        .onNode(
            hasSetTextAction() and hasAnyAncestor(hasTestTag(CreateTripScreenTestTags.DATE_PICKER)),
            useUnmergedTree = true,
        )
        .performTextReplacement(
            LocalDate.now().plusDays(2).format(DateTimeFormatter.ofPattern("MMddyyyy"))
        )
    compose.onNodeWithText("OK").performClick()
    field(CreateTripScreenTestTags.TIME_FIELD).performClick()
    compose.onNodeWithText("OK").performClick()
    field(CreateTripScreenTestTags.CAPACITY_FIELD).performTextInput("1")
    field(CreateTripScreenTestTags.locationOption(TripLocations.handoffPoints[0].name))
        .performClick()
    compose.onNodeWithTag(CreateTripScreenTestTags.PUBLISH_BUTTON).assertIsEnabled().performClick()
    compose.waitUntil(timeoutMillis = 15_000) {
      compose.onAllNodesWithTag(HomeTestTags.CURRENT_TRIP).fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithTag(HomeTestTags.CURRENT_TRIP).assertIsDisplayed()
    compose.onNodeWithText(TripLocations.stores[0].name).assertIsDisplayed()
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsSelected()
    compose.runOnIdle {
      val stored = runBlocking { (trips.getMyTrips() as RepositoryResult.Success).data }
      assertEquals(1, stored.size)
      assertEquals("alice", stored.single().ownerId)
    }
    compose.onNodeWithTag(HomeTestTags.TRIP_ACTION).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.TRIPS_BUTTON).performClick()
    compose.onNodeWithTag(MyTripsTestTags.PUBLISH_TRIP).performClick()
    compose
        .onNodeWithTag(CreateTripScreenTestTags.locationOption(TripLocations.stores[0].name))
        .assertIsOff()
    compose.onNodeWithTag(CreateTripScreenTestTags.PUBLISH_BUTTON).assertIsNotEnabled()
    compose.onNodeWithTag(CreateTripScreenTestTags.BACK_BUTTON).performClick()
    compose.onNodeWithTag(MyTripsTestTags.PUBLISH_TRIP).assertIsDisplayed()
    compose.onNodeWithTag(AppTestTags.HOME_BUTTON).performClick()
    compose.onNodeWithTag(HomeTestTags.CURRENT_TRIP).assertIsDisplayed()
  }

  private fun field(tag: String) = compose.onNodeWithTag(tag).performScrollTo()
}
