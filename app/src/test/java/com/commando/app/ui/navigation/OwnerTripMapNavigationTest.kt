package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex.
import android.Manifest
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.credentials.Credential
import androidx.test.core.app.ApplicationProvider
import com.commando.app.R
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.location.DeviceLocationProvider
import com.commando.app.data.location.DeviceLocationResult
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.FakeCommandoPositionRepository
import com.commando.app.data.repository.orders.*
import com.commando.app.data.repository.ratings.FakeRatingRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.*
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.map.MapNextStopCard
import com.commando.app.ui.map.MapTripPill
import com.commando.app.ui.map.rememberMinutesUntil
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.CommandoTripStep
import com.commando.app.ui.trips.CommandoTripTestTags
import com.commando.app.ui.trips.OwnerTripProgressState
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OwnerTripMapNavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val time = Instant.now().plusSeconds(600)
  private val trip =
      Trip(
          "map-run",
          "alice",
          Location("Migros EPFL", 46.526 - .47888 * .010, 6.559 + .23439 * .014),
          time,
          Location("CM building", 46.526 - .42238 * .010, 6.559 + .25584 * .014),
          TripStatus.IN_PROGRESS,
          time,
          time,
          returnAt = time.plusSeconds(3600),
      )
  private val order =
      Order(
          "map-order",
          trip.id,
          "bob",
          listOf(OrderItem("milk", "Milk", 230, 1)),
          100,
          OrderStatus.ACCEPTED,
          time,
      )
  private val auth = FakeAuthRepository(FakeAuthRepository.campusUser("alice"))
  private val progress =
      MutableStateFlow<OrderResult<DeliveryStage?>>(
          RepositoryResult.Success(DeliveryStage.SHOPPING)
      )
  private val deliveries =
      object : DeliveryProgressRepository {
        override fun observe(orderId: String) = progress

        override suspend fun update(orderId: String, state: DeliveryStage): OrderResult<Unit> =
            error("The map is read-only")
      }

  @Test
  fun absentOrUnconfirmedRunShowsLoadingAndRetryThenEmptyState() {
    val response = CompletableDeferred<Unit>()
    var failed = true
    val delegate = FakeTripRepository("alice")
    val trips =
        object : TripRepository by delegate {
          override suspend fun getMyTrips():
              com.commando.app.data.repository.trips.TripResult<List<Trip>> {
            response.await()
            return if (failed) RepositoryResult.Error(TripError.Unknown)
            else RepositoryResult.Success(emptyList())
          }
        }
    show(trips)
    compose.waitForIdle()
    compose.runOnIdle { response.complete(Unit) }
    compose.runOnIdle { failed = false }
    compose.onNodeWithText(text(R.string.trips_retry)).performClick()
    compose.onNodeWithText(text(R.string.map_no_current_trip)).assertIsDisplayed()
  }

  @Test
  fun previewFollowsConfirmedStagesWithAReadOnlyStopCard() {
    show(FakeTripRepository("alice", initialTrips = listOf(trip)), withProgress = true)
    compose.onNodeWithText(trip.store.name).assertIsDisplayed()
    compose.waitUntil(5_000) {
      compose
          .onAllNodesWithText(
              compose.activity.resources.getQuantityString(
                  R.plurals.commando_trip_figure_orders,
                  1,
                  1,
              )
          )
          .fetchSemanticsNodes()
          .isNotEmpty()
    }
    compose.waitUntil(10_000) {
      compose.onAllNodesWithTag("campus_remaining_route").fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithTag("campus_remaining_route").assertExists()
    val image = compose.onRoot().captureToImage().asAndroidBitmap()
    val file = File("build/reports/live-map/owner-trip.png")
    file.parentFile?.mkdirs()
    file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    compose.runOnIdle { progress.value = RepositoryResult.Success(DeliveryStage.ON_THE_WAY) }
    compose.waitUntil(5_000) {
      compose.onAllNodesWithText(trip.handoffLocation.name).fetchSemanticsNodes().isNotEmpty()
    }
    compose.runOnIdle { progress.value = RepositoryResult.Success(DeliveryStage.DELAYED) }
    compose.onNodeWithText(text(R.string.delivery_delayed)).assertExists()
    compose.runOnIdle { progress.value = RepositoryResult.Success(DeliveryStage.ARRIVED) }
    compose.onNodeWithText(text(R.string.commando_trip_figure_ratio, 0, 1)).assertExists()
    compose.onNodeWithTag(CommandoTripTestTags.NEXT_ACTION).assertDoesNotExist()
    compose.onNodeWithText(text(R.string.home_manage_trip)).performClick()
    compose
        .onNodeWithText(text(R.string.trip_details_view_orders))
        .performScrollTo()
        .assertIsDisplayed()
  }

  @Test
  fun activeMapWithoutDeliveryProviderKeepsTheManageLink() {
    show(FakeTripRepository("alice", initialTrips = listOf(trip.copy(returnAt = null))))
    compose.onNodeWithTag(CommandoTripTestTags.MAP_PILL).assertDoesNotExist()
    compose.waitUntil(5_000) {
      compose
          .onAllNodesWithText(text(R.string.map_trip_route_preview))
          .fetchSemanticsNodes()
          .isNotEmpty()
    }
    compose.onNodeWithText(trip.handoffLocation.name).assertIsDisplayed()
    compose.onNodeWithText(text(R.string.home_manage_trip)).assertIsDisplayed()
  }

  @Test
  fun positionTurnsTheTripPreviewIntoARemainingWalk() {
    shadowOf(ApplicationProvider.getApplicationContext<Application>())
        .grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
    progress.value = RepositoryResult.Success(DeliveryStage.ON_THE_WAY)
    val source = DeviceLocationProvider {
      DeviceLocationResult.Available(
          DeviceLocation(
              trip.store.latitude,
              trip.store.longitude,
              10f,
              SystemClock.elapsedRealtime(),
          )
      )
    }
    show(
        FakeTripRepository("alice", initialTrips = listOf(trip.copy(returnAt = null))),
        true,
        source,
    )
    compose.waitUntil(10_000) {
      compose.onAllNodesWithTag("campus_remaining_route").fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithText(trip.handoffLocation.name).assertIsDisplayed()
    compose.onNodeWithText(text(R.string.map_trip_route_preview)).assertDoesNotExist()
  }

  @Test
  fun completedServerTripIsRemovedFromTheMap() {
    val done = CompletableDeferred<Unit>()
    val delegate = FakeTripRepository("alice", initialTrips = listOf(trip))
    var completed = false
    val trips =
        object : TripRepository by delegate {
          override suspend fun getMyTrips() =
              if (completed) RepositoryResult.Success(emptyList()) else delegate.getMyTrips()

          override suspend fun getTripById(
              tripId: String
          ): com.commando.app.data.repository.trips.TripResult<Trip> {
            done.await()
            completed = true
            return RepositoryResult.Success(trip.copy(status = TripStatus.COMPLETED))
          }
        }
    show(trips, withProgress = true)
    compose.onNodeWithText(trip.store.name).assertIsDisplayed()
    compose.runOnIdle { done.complete(Unit) }
    compose.onNodeWithText(text(R.string.map_no_current_trip)).assertIsDisplayed()
  }

  @Test
  fun mapCardShowsPendingOrdersAndTimerDisappearsWhenDone() {
    val state = mutableStateOf(OwnerTripProgressState(CommandoTripStep.OPEN, hasPending = true))
    var now = Instant.EPOCH
    val expiry = mutableStateOf<Instant?>(now.plusSeconds(120))
    compose.mainClock.autoAdvance = false
    compose.setContent {
      CommandoTheme {
        Column {
          MapTripPill(
              state.value.step,
              delayed = state.value.step == CommandoTripStep.DONE,
              rememberMinutesUntil(expiry.value) { now },
          )
          MapNextStopCard(state.value, "Store", false, null, null, {})
        }
      }
    }
    compose.mainClock.advanceTimeByFrame()
    compose.onNodeWithText(text(R.string.commando_trip_minutes_left, 2)).assertExists()
    compose.onNodeWithText(text(R.string.home_order_pending)).assertExists()
    now = checkNotNull(expiry.value)
    compose.mainClock.advanceTimeBy(61_000)
    compose.onNodeWithText(text(R.string.commando_trip_minutes_left, 0)).assertExists()
    compose.mainClock.autoAdvance = true
    compose.runOnIdle {
      state.value = state.value.copy(step = CommandoTripStep.DONE, hasPending = false)
    }
    compose.waitForIdle()
    compose.onNodeWithText(text(R.string.commando_trip_minutes_left, 0)).assertDoesNotExist()
    compose.runOnIdle { expiry.value = null }
    compose.onNodeWithText(text(R.string.commando_trip_minutes_left, 0)).assertDoesNotExist()
  }

  @Test
  fun inProgressTripWithNoOrdersDoesNotShowAHandoffTotal() {
    show(
        FakeTripRepository("alice", initialTrips = listOf(trip)),
        withProgress = true,
        hasOrder = false,
    )
    compose.waitUntil(5_000) {
      compose.onAllNodesWithText("Arrived").fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithText("handed over").assertDoesNotExist()
    compose.onNodeWithText(trip.handoffLocation.name).assertIsDisplayed()
  }

  private fun text(id: Int, vararg args: Any): String = compose.activity.getString(id, *args)

  private fun show(
      trips: TripRepository,
      withProgress: Boolean = false,
      locationProvider: DeviceLocationProvider? = null,
      hasOrder: Boolean = true,
  ) {
    compose.setContent {
      CommandoTheme {
        CommandoApp(
            auth,
            trips,
            object : GoogleCredentialClient {
              override suspend fun request(context: Context): Credential? = null

              override suspend fun clearSession() {}
            },
            orderRepositoryFactory = {
              FakeOrderRepository(
                  it,
                  initialOrders = if (hasOrder) listOf(order) else emptyList(),
                  tripRepository = trips,
              )
            },
            ratingRepositoryFactory = { FakeRatingRepository(it, FakeOrderRepository(it), trips) },
            connectivityMonitor = FakeConnectivityMonitor(),
            locationProvider = locationProvider,
            deliveryFactory = if (withProgress) ({ _ -> deliveries }) else null,
            positionRepositoryFactory = {
              FakeCommandoPositionRepository(MutableStateFlow("alice"))
            },
        )
      }
    }
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).performClick()
    compose.onNodeWithTag(AppTestTags.MAP_BUTTON).performClick()
  }
}
