package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex.
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.FakeCommandoPositionRepository
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.*
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.catalogue.StubProductRepository
import com.commando.app.ui.map.*
import com.commando.app.ui.orders.OrderDetailsTestTags
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.RecordingRatings
import com.commando.app.ui.trips.discoveryTrip
import java.io.File
import java.time.Instant
import kotlinx.coroutines.flow.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Exercises exact details destinations, automatic modes and session cleanup through the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp-mdpi")
class LiveMapNavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val now = Instant.now()
  private val auth = FakeAuthRepository(FakeAuthRepository.campusUser("viewer"))
  private val trip =
      discoveryTrip(
          "trip % 雪",
          TripLocations.stores.first(),
          TripLocations.handoffPoints.first { it.name == "CM building" },
          now.plusSeconds(3600),
          "alice",
          now,
      )
  private val other = trip.copy(id = "other", ownerId = "bob")
  private val trips =
      FakeTripRepository(
          "viewer",
          initialTrips = listOf(trip.copy(status = TripStatus.COMPLETED), other),
      )

  private fun order(id: String) =
      Order(
          id,
          trip.id,
          "viewer",
          listOf(OrderItem("milk", "Milk", 200, 1)),
          0,
          OrderStatus.PENDING,
          now,
      )

  private val all = listOf(order("one % 雪"), order("two?#"), order("three").copy(tripId = other.id))
  private val feed = MutableStateFlow<OrderResult<List<Order>>?>(RepositoryResult.Success(all))
  private val lookups = mutableListOf<String>()
  private val coordinates =
      MutableStateFlow(
          mapOf(
              "alice" to CommandoPosition(46.5229222, 6.5656983, 20.0, now),
              "bob" to CommandoPosition(46.522, 6.569, 20.0, now),
          )
      )

  private fun showApp() {
    compose.setContent {
      CommandoTheme {
        CommandoApp(
            auth,
            trips,
            productRepository = StubProductRepository(),
            ratingRepositoryFactory = { RecordingRatings(it, mutableListOf()) },
            positionRepositoryFactory = {
              FakeCommandoPositionRepository(
                  MutableStateFlow("viewer"),
                  positions = coordinates,
                  discoveryTrips = MutableStateFlow(mapOf("bob" to other.id)),
              )
            },
            orderRepositoryFactory = { identity ->
              val base = FakeOrderRepository(identity, initialOrders = all, tripRepository = trips)
              object : OrderRepository by base {
                override fun observeMyOrders() = feed

                override suspend fun getOrderById(orderId: String): OrderResult<Order> {
                  lookups += orderId
                  return base.getOrderById(orderId)
                }
              }
            },
            connectivityMonitor = FakeConnectivityMonitor(),
        )
      }
    }
  }

  private fun show() {
    showApp()
    compose.onNodeWithTag(AppTestTags.MAP_BUTTON).performClick()
  }

  private fun back() = compose.runOnIdle {
    compose.activity.onBackPressedDispatcher.onBackPressed()
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun requesterOrderDetailsOpenTheTrackingMap() {
    showApp()
    compose.onNodeWithTag(AppTestTags.ORDERS_BUTTON).performClick()
    compose
        .onNodeWithTag(
            com.commando.app.ui.orders.MyOrdersTestTags.ORDER_CARD_PREFIX + all.first().id
        )
        .performClick()
    compose
        .onNodeWithTag(com.commando.app.ui.orders.OrderDetailsTestTags.TRACK)
        .performScrollTo()
        .performClick()
    compose.onNodeWithTag(LiveMapTags.MARKER + "alice").assertExists()
    compose.onNodeWithTag(TripMapTestTags.DELIVERIES_MODE).assertIsSelected()
    compose.onNodeWithTag(TripMapTestTags.NEARBY_MODE).assertExists()
    compose.onNodeWithTag(LiveMapTags.ORDER + all.first().id).assertExists()
    compose.onNodeWithTag(LiveMapTags.ORDER + all.last().id).assertDoesNotExist()
    val image = compose.onRoot().captureToImage().asAndroidBitmap()
    val file = File("build/reports/live-map/requester-tracking.png")
    file.parentFile?.mkdirs()
    file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    back()
    compose.onNodeWithTag(com.commando.app.ui.orders.OrderDetailsTestTags.TRACK).assertExists()
  }

  @Test
  fun requesterHomeStopsLocationObservationWhilePausedAndResumesIt() {
    showApp()
    compose.waitUntil(5_000) { coordinates.subscriptionCount.value == 1 }

    compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
    compose.waitUntil(5_000) { coordinates.subscriptionCount.value == 0 }
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    compose.waitUntil(5_000) { coordinates.subscriptionCount.value == 1 }

    compose.onNodeWithTag(AppTestTags.TRIPS_BUTTON).performClick()
    compose.waitUntil(5_000) { coordinates.subscriptionCount.value == 0 }
  }

  @Test
  @Config(qualifiers = "en-rUS-w915dp-h412dp-land-mdpi")
  fun landscapePlacesTheMapControlsInAReachableRow() {
    show()
    val controls =
        listOf(
            TripMapTestTags.RELIEF,
            TripMapTestTags.ZOOM_OUT,
            TripMapTestTags.ZOOM_IN,
            TripMapTestTags.LOCATE,
        )
    val positions = controls.map { tag ->
      compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center
    }
    assertTrue(positions.zipWithNext().all { (left, right) -> left.x < right.x })
    compose.onNodeWithTag(TripMapTestTags.ZOOM_OUT).performClick().assertIsNotEnabled()
    compose.onNodeWithTag(TripMapTestTags.ZOOM_IN).performClick()
    compose.onNodeWithTag(TripMapTestTags.ZOOM_OUT).assertIsEnabled()
    compose.onNodeWithTag(TripMapTestTags.RELIEF).performClick().assertIsOn()
    compose.onNodeWithTag(TripMapTestTags.NEARBY_MODE).performClick().assertIsSelected()
  }

  @Test
  fun mapTabOpensBothModesAndOrderFocusReturnsToTheSameMap() {
    show()
    compose.onNodeWithTag(AppTestTags.MAP_BUTTON).assertIsSelected()
    compose.onNodeWithTag(TripMapTestTags.DELIVERIES_MODE).assertIsSelected()
    compose.onNodeWithTag(TripMapTestTags.LOCATE).assertIsDisplayed()
    compose
        .onNodeWithText(compose.activity.getString(com.commando.app.R.string.trip_map_title))
        .assertDoesNotExist()
    val rail =
        listOf(
                TripMapTestTags.RELIEF,
                TripMapTestTags.ZOOM_OUT,
                TripMapTestTags.ZOOM_IN,
                TripMapTestTags.LOCATE,
            )
            .map { compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot.center }
    assertTrue(rail.zipWithNext().all { (before, after) -> before.y < after.y })
    assertTrue(rail.all { it.x == rail.first().x })

    compose.onNodeWithTag(TripMapTestTags.NEARBY_MODE).performClick().assertIsSelected()
    compose.onNodeWithTag(LiveMapTags.TRIP + other.id).assertDoesNotExist()
    compose.onNodeWithTag(LiveMapTags.MARKER + other.ownerId).performClick()
    compose.onNodeWithTag(LiveMapTags.TRIP + other.id).assertExists()
    compose.onNodeWithTag(LiveMapTags.ORDER + all.first().id).assertDoesNotExist()
    compose.onNodeWithTag(LiveMapTags.CLOSE_TRIP_DIALOG).performClick()

    compose.onNodeWithTag(TripMapTestTags.DELIVERIES_MODE).performClick().assertIsSelected()
    compose.onNodeWithTag(LiveMapTags.ORDER + all.first().id).performScrollTo().performClick()
    compose.onNodeWithTag(OrderDetailsTestTags.TRACK).performClick()
    compose.onNodeWithTag(AppTestTags.MAP_BUTTON).assertIsSelected()
    compose.onNodeWithTag(LiveMapTags.MARKER + "alice").assertExists()
    compose.onNodeWithTag(TripMapTestTags.LOCATE).assertIsDisplayed()
    compose.onNodeWithTag(TripMapTestTags.RECENTER_COMMANDO).assertIsDisplayed().performClick()
    compose.waitUntil(5_000) {
      compose.onAllNodesWithTag("campus_remaining_route").fetchSemanticsNodes().isNotEmpty()
    }
    compose.onNodeWithTag("campus_remaining_route").assertIsDisplayed()

    compose.onNodeWithTag(AppTestTags.MAP_BUTTON).performClick()
    compose.onNodeWithTag(TripMapTestTags.DELIVERIES_MODE).assertIsSelected()
    compose.onNodeWithTag(LiveMapTags.MARKER + "alice").assertExists()
    compose.onNodeWithTag(LiveMapTags.ORDER + all.first().id).performScrollTo().performClick()
    compose.onNodeWithTag(OrderDetailsTestTags.TRACK).assertIsDisplayed()
    compose.runOnIdle { assertEquals(all.first().id, lookups.last()) }
  }

  @Test
  fun everyGroupedOrderOpensItsExactDetailsAndLeavingCancelsTheFeed() {
    show()
    compose.onNodeWithTag(LiveMapTags.MARKER + "alice").assertExists()
    compose.onNodeWithTag(LiveMapTags.MARKER + "bob").assertExists()
    for (order in all) {
      compose.onNodeWithTag(LiveMapTags.ORDER + order.id).performScrollTo().performClick()
      compose.onNodeWithTag(OrderDetailsTestTags.TRACK).assertExists()
      compose.runOnIdle {
        assertEquals(order.id, lookups.last())
        assertEquals(0, feed.subscriptionCount.value)
      }
      back()
    }
    compose.runOnIdle { auth.signOut() }
    compose.onNodeWithTag(LiveMapTags.SUMMARY).assertDoesNotExist()
    compose.runOnIdle { assertEquals(0, feed.subscriptionCount.value) }
  }

  @Test
  fun confirmedTerminalOrdersRestoreDiscoveryWithoutShowingUnconfirmedOrFailedFeeds() {
    show()
    compose.runOnIdle { feed.value = null }
    compose.onNodeWithTag(LiveMapTags.MARKER + "alice").assertDoesNotExist()
    compose.onNodeWithTag(LiveMapTags.TRIP + other.id).assertDoesNotExist()
    compose.runOnIdle { feed.value = RepositoryResult.Error(OrderError.Unknown) }
    compose.onNodeWithTag(LiveMapTags.RETRY).assertExists()
    compose.runOnIdle {
      feed.value = RepositoryResult.Success(all.map { it.copy(status = OrderStatus.DELIVERED) })
    }
    compose.onNodeWithTag(LiveMapTags.MARKER + "alice").assertDoesNotExist()
    compose.onNodeWithTag(LiveMapTags.MARKER + other.ownerId).performClick()
    compose.onNodeWithTag(LiveMapTags.TRIP + other.id).performScrollTo().performClick()
    compose.onNodeWithText(other.store.name).assertExists()
    back()
    compose.runOnIdle { feed.value = RepositoryResult.Success(all) }
    compose.onNodeWithTag(LiveMapTags.ORDER + all.first().id).assertExists()
  }
}
