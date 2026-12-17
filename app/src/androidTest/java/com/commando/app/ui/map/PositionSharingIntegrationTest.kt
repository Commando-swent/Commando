package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import android.Manifest
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.commando.app.R
import com.commando.app.data.location.*
import com.commando.app.data.repository.*
import com.commando.app.data.repository.location.FakeCommandoPositionRepository
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.ratings.context
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.*
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.navigation.*
import com.commando.app.ui.orders.OrderDetailsTestTags
import com.commando.app.ui.profile.ProfileScreen
import com.commando.app.ui.profile.ProfileUiState
import com.commando.app.ui.theme.CommandoTheme
import java.io.File
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Actual Android lifecycle and Compose interactions; injected fixes do not prove GPS acquisition.
 */
@RunWith(AndroidJUnit4::class)
class PositionSharingIntegrationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun foregroundSharingRequiresATapAndStopsOnToggleAndBackground() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.uiAutomation.grantRuntimePermission(
        instrumentation.targetContext.packageName,
        Manifest.permission.ACCESS_COARSE_LOCATION,
    )
    val now = Instant.now()
    val trip = trip("own", "owner", now)
    val identity = MutableStateFlow<String?>("owner")
    val storage = MutableStateFlow<Map<String, CommandoPosition>>(emptyMap())
    val repository = FakeCommandoPositionRepository(identity, positions = storage)
    val location = MutableStateFlow<DeviceLocationResult>(DeviceLocationResult.NoFix)
    var reads = 0
    val model =
        PositionSharingViewModel(
            { repository },
            FakeTripRepository("owner", initialTrips = listOf(trip)),
            object : DeviceLocationProvider {
              override suspend fun currentLocation(): DeviceLocationResult {
                reads++
                return location.value
              }

              override fun locationUpdates() = location.drop(1)
            },
            { identity.value },
            identity,
        )
    compose.runOnUiThread { compose.activity.viewModelStore.put("sharing-device", model) }
    compose.setContent {
      CommandoTheme {
        val (state, toggle) = rememberPositionSharingControl(model)
        AppScaffold(
            CommandoScreens.Profile,
            AppMode.Commando,
            onSwitchMode = {},
            onHome = {},
            onProfile = {},
        ) { padding ->
          ProfileScreen(
              ProfileUiState.Content(null, "owner@epfl.ch"),
              onBack = {},
              onSignOut = {},
              modifier = Modifier.padding(padding),
              locationSharingSettings = { PositionSharingCard(state, toggle) },
          )
        }
      }
    }
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).assertIsOff()
    assertEquals(0, reads)
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).performScrollTo().performClick()
    compose.waitUntil(WAIT_MILLIS) {
      model.uiState.value == PositionSharingState.WaitingForLocation
    }
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).assertIsOn()
    assertTrue(storage.value.isEmpty())
    location.value =
        DeviceLocationResult.Available(
            DeviceLocation(46.521, 6.566, 100f, SystemClock.elapsedRealtime())
        )
    compose.waitUntil(WAIT_MILLIS) { storage.value.containsKey("owner") }
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).assertIsOn()
    screenshot("position-sharing-active.png")
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).performClick()
    compose.waitUntil(WAIT_MILLIS) { storage.value.isEmpty() }
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).assertIsOff()
    compose.onNodeWithTag(PositionSharingTestTags.SHARING_TOGGLE).performClick()
    compose.waitUntil(WAIT_MILLIS) { storage.value.isNotEmpty() }
    UiDevice.getInstance(instrumentation).pressHome()
    compose.waitUntil(WAIT_MILLIS) { storage.value.isEmpty() }
  }

  @Test
  fun requesterUsesTheSameMapForDiscoveryAndOrderTracking() {
    val now = Instant.now()
    val trip = trip("shared-trip", "owner", now).copy(handoffLocation = CAMPUS_DISCOVERY_CENTER)
    val storage = MutableStateFlow<Map<String, CommandoPosition>>(emptyMap())
    val owner = FakeCommandoPositionRepository(MutableStateFlow("owner"), positions = storage)
    val viewer = FakeCommandoPositionRepository(MutableStateFlow("viewer"), positions = storage)
    val order =
        Order(
            "selected-order",
            trip.id,
            "viewer",
            listOf(OrderItem("milk", "Milk", 100, 1)),
            0,
            OrderStatus.ACCEPTED,
            now,
        )
    runBlocking { owner.publish(trip.id, CommandoPosition(46.521, 6.566, 20.0, now)) }
    compose.setContent {
      CommandoTheme {
        CommandoApp(
            repository = FakeAuthRepository(FakeAuthRepository.campusUser("viewer")),
            tripRepository = FakeTripRepository("viewer", initialTrips = listOf(trip)),
            orderRepositoryFactory = { identity ->
              FakeOrderRepository(identity, initialOrders = listOf(order))
            },
            positionRepositoryFactory = { viewer },
        )
      }
    }
    compose.onNodeWithTag(AppTestTags.MAP_BUTTON).performClick()
    compose.onNodeWithTag(TripMapTestTags.NEARBY_MODE).performClick().assertIsSelected()
    compose.onNodeWithTag(LiveMapTags.SUMMARY).assertDoesNotExist()
    compose.onNodeWithTag(LiveMapTags.HANDOFF + "owner").assertIsDisplayed().performClick()
    compose.onNodeWithTag(LiveMapTags.TRIP_DIALOG).assertIsDisplayed()
    compose.onNodeWithTag(LiveMapTags.TRIP + trip.id).assertIsDisplayed()
    compose.onNodeWithTag(LiveMapTags.CLOSE_TRIP_DIALOG).performClick()
    compose.onNodeWithTag(TripMapTestTags.DELIVERIES_MODE).performClick().assertIsSelected()
    compose.onNodeWithTag(LiveMapTags.ORDER + order.id).performScrollTo().performClick()
    compose.onNodeWithTag(OrderDetailsTestTags.TRACK).assertIsDisplayed()
    compose.onNodeWithTag(OrderDetailsTestTags.TRACK).performClick()
    compose.onNodeWithTag(TripMapTestTags.DELIVERIES_MODE).assertIsSelected()
    compose.onNodeWithTag(TripMapTestTags.NEARBY_MODE).assertIsDisplayed()
    compose.onNodeWithTag(LiveMapTags.MARKER + "owner").assertIsDisplayed()
    compose.onNodeWithTag(LiveMapTags.SUMMARY).assertIsDisplayed()
    compose.onNodeWithTag(LiveMapTags.POSITION_STATUS + "owner").assertIsDisplayed()
    screenshot("selected-order-tracking.png")
    runBlocking { owner.stopSharing() }
    compose.waitForIdle()
    compose.onNodeWithTag(LiveMapTags.MARKER + "owner").assertDoesNotExist()
    compose
        .onNodeWithTag(LiveMapTags.POSITION_STATUS + "owner")
        .assertTextEquals(
            InstrumentationRegistry.getInstrumentation()
                .targetContext
                .getString(R.string.live_map_position_missing)
        )
    compose.onNodeWithTag(LiveMapTags.ORDER + order.id).assertIsDisplayed()
    assertTrue(storage.value.isEmpty())
  }

  private fun screenshot(name: String) {
    compose.waitForIdle()
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val output = File(context.getExternalFilesDir(null), name)
    assertTrue(
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).takeScreenshot(output)
    )
  }

  private fun trip(id: String, owner: String, now: Instant) =
      Trip(
          id,
          owner,
          TripLocations.stores.first(),
          now.plusSeconds(3600),
          TripLocations.handoffPoints.first(),
          TripStatus.PUBLISHED,
          now,
          now,
      )

  private companion object {
    const val WAIT_MILLIS = 15_000L
  }
}
