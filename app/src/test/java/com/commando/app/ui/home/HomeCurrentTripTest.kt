package com.commando.app.ui.home

// AI assistance: OpenAI Codex.
import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.*
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.navigation.*
import com.commando.app.ui.theme.CommandoTheme
import java.io.File
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeCurrentTripTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val googleCredentials =
      object : GoogleCredentialClient {
        override suspend fun request(context: Context) = null

        override suspend fun clearSession() {}
      }
  private val now = Instant.now()
  private val trip =
      Trip(
          "current",
          "alice",
          Location("Migros · Coop", 46.52, 6.63),
          now.plusSeconds(3600),
          Location("Rolex Learning Center", 46.52, 6.57),
          TripStatus.PUBLISHED,
          now,
          now,
      )

  @Test
  fun publishedTripShowsRealDataAndPassesItsIdToManagement() {
    var selected: String? = null
    compose.setContent {
      CommandoTheme {
        AppScaffold(CommandoScreens.Home, AppMode.Commando, {}, {}, {}) { padding ->
          HomeScreen(
              AppMode.Commando,
              Modifier.padding(padding),
              onPublishTrip = {},
              tripState = HomeTripUiState.Content(trip),
              onManageTrip = { selected = it },
          )
        }
      }
    }
    compose.onNodeWithText("Your trip").assertIsDisplayed()
    compose.onNodeWithText(trip.store.name).assertIsDisplayed()
    compose.onNodeWithText(trip.handoffLocation.name).assertIsDisplayed()
    compose
        .onNodeWithText(compose.activity.getString(com.commando.app.R.string.home_trip_open))
        .assertIsDisplayed()
    compose.onNodeWithTag(HomeTestTags.EMPTY_STATE_TITLE).assertDoesNotExist()
    compose.onNodeWithTag(HomeTestTags.MANAGE_TRIP).performClick()
    assertEquals(trip.id, selected)
    val file = File("build/reports/home/current-trip.png").apply { parentFile!!.mkdirs() }
    file.outputStream().use {
      compose
          .onRoot()
          .captureToImage()
          .asAndroidBitmap()
          .compress(Bitmap.CompressFormat.PNG, 100, it)
    }
  }

  @Test
  fun ongoingTripShowsShoppingStatusAndUnavailableActionsAreDisabled() {
    compose.setContent {
      CommandoTheme {
        HomeScreen(
            AppMode.Commando,
            tripState = HomeTripUiState.Content(trip.copy(status = TripStatus.IN_PROGRESS)),
        )
      }
    }
    compose.onNodeWithText("Your trip").assertIsDisplayed()
    compose.onNodeWithText("Shopping now").assertIsDisplayed()
    compose.onNodeWithTag(HomeTestTags.MANAGE_TRIP).assertIsNotEnabled()
    compose.onNodeWithTag(HomeTestTags.TRIP_ACTION).assertDoesNotExist()
  }

  @Test
  fun changingAccountDoesNotReuseThePreviousUsersTrip() = runTest {
    val auth = FakeAuthRepository(FakeAuthRepository.campusUser("alice"))
    val aliceTrips = FakeTripRepository("alice", { now }, listOf(trip))
    val trips =
        object : TripRepository by aliceTrips {
          override suspend fun getMyTrips(): TripResult<List<Trip>> =
              FakeTripRepository(requireNotNull(auth.currentUser).uid, { now }, listOf(trip))
                  .getMyTrips()
        }
    compose.setContent { CommandoTheme { CommandoApp(auth, trips, googleCredentials) } }
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).performClick()
    compose.onNodeWithTag(HomeTestTags.CURRENT_TRIP).assertIsDisplayed()
    auth.signInWithEmailResult = Result.success(FakeAuthRepository.campusUser("bob"))
    auth.signInWithEmail("", "")
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).performClick()
    compose.onNodeWithTag(HomeTestTags.CURRENT_TRIP).assertDoesNotExist()
    compose.onNodeWithText("Heading to the shop soon?").assertIsDisplayed()
  }

  @Test
  fun returningFromProfileReloadsTheTripAndSignOutRemovesIt() {
    val auth = FakeAuthRepository(FakeAuthRepository.campusUser("alice"))
    val trips = FakeTripRepository("alice", { now }, listOf(trip))
    compose.setContent { CommandoTheme { CommandoApp(auth, trips, googleCredentials) } }
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).performClick()
    compose.onNodeWithTag(HomeTestTags.CURRENT_TRIP).assertIsDisplayed()
    compose.onNodeWithTag(AppTestTags.PROFILE_BUTTON).performClick()
    trips.forcedError = com.commando.app.data.repository.trips.TripError.NetworkError
    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.onNodeWithTag(HomeTestTags.RETRY).assertIsDisplayed()
    trips.forcedError = null
    compose.onNodeWithTag(HomeTestTags.RETRY).performClick()
    compose.onNodeWithTag(HomeTestTags.CURRENT_TRIP).assertIsDisplayed()
    compose.onNodeWithTag(AppTestTags.PROFILE_BUTTON).performClick()
    compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_BUTTON).performClick()
    compose.onNodeWithTag(HomeTestTags.CURRENT_TRIP).assertDoesNotExist()
    compose.onNodeWithTag(com.commando.app.ui.auth.WelcomeTestTags.SCREEN).assertIsDisplayed()
  }
}
