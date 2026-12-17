package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex.
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.credentials.Credential
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.FakeCommandoPositionRepository
import com.commando.app.data.repository.orders.*
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.*
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.CommandoTripTestTags
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OwnerTripMapCoverageTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val time = Instant.parse("2030-01-01T12:00:00Z")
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
    compose.onNodeWithText("Retry").performClick()
    compose.onNodeWithText("No active trip").assertIsDisplayed()
  }

  @Test
  fun previewFollowsConfirmedStagesWithAReadOnlyStopCard() {
    show(FakeTripRepository("alice", initialTrips = listOf(trip)), withProgress = true)
    compose.onNodeWithText("Migros EPFL").assertIsDisplayed()
    compose.waitUntil(5_000) {
      compose.onAllNodesWithText("1 order").fetchSemanticsNodes().isNotEmpty()
    }
    compose.waitUntil(10_000) {
      compose.onAllNodesWithTag("campus_remaining_route").fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithTag("campus_remaining_route").assertExists()
    compose.runOnIdle { progress.value = RepositoryResult.Success(DeliveryStage.ON_THE_WAY) }
    compose.waitUntil(5_000) {
      compose.onAllNodesWithText("CM building").fetchSemanticsNodes().isNotEmpty()
    }
    compose.runOnIdle { progress.value = RepositoryResult.Success(DeliveryStage.DELAYED) }
    compose.onNodeWithText("Delayed").assertExists()
    compose.runOnIdle { progress.value = RepositoryResult.Success(DeliveryStage.ARRIVED) }
    compose.onNodeWithText("0/1").assertExists()
    compose.onNodeWithTag(CommandoTripTestTags.NEXT_ACTION).assertDoesNotExist()
    compose.onNodeWithText("Manage my trip").performClick()
    compose.onNodeWithText("View orders").performScrollTo().assertIsDisplayed()
  }

  @Test
  fun activeMapWithoutDeliveryProviderKeepsTheManageLink() {
    show(FakeTripRepository("alice", initialTrips = listOf(trip.copy(returnAt = null))))
    compose.onNodeWithTag(CommandoTripTestTags.MAP_PILL).assertDoesNotExist()
    compose.onNodeWithText("CM building").assertIsDisplayed()
    compose.onNodeWithText("Manage my trip").assertIsDisplayed()
  }

  private fun show(trips: TripRepository, withProgress: Boolean = false) {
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
              FakeOrderRepository(it, initialOrders = listOf(order), tripRepository = trips)
            },
            connectivityMonitor = FakeConnectivityMonitor(),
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
