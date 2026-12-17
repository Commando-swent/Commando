package com.commando.app.ui.home

// AI assistance: OpenAI Codex.
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.commando.app.R
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.model.CommandoPosition
import com.commando.app.model.Order
import com.commando.app.model.OrderStatus
import com.commando.app.model.Trip
import com.commando.app.model.TripLocations
import com.commando.app.model.TripStatus
import com.commando.app.ui.navigation.AppMode
import com.commando.app.ui.navigation.AppScaffold
import com.commando.app.ui.navigation.CommandoScreens
import com.commando.app.ui.orders.MyOrderRow
import com.commando.app.ui.orders.MyOrdersUiState
import com.commando.app.ui.orders.NegotiationFixture
import com.commando.app.ui.theme.CommandoTheme
import java.io.File
import java.time.Instant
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
class HomeScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun requesterActionCallsFindTrip() {
    var calls = 0
    compose.setContent {
      CommandoTheme {
        AppScaffold(
            CommandoScreens.Home,
            AppMode.Requester,
            onSwitchMode = {},
            onHome = {},
            onProfile = {},
        ) { padding ->
          HomeScreen(AppMode.Requester, Modifier.padding(padding), onFindTrip = { calls++ })
        }
      }
    }
    compose.onNodeWithTag(HomeTestTags.TRIP_ACTION).performClick()
    assertEquals(1, calls)
    saveScreenshot("requester")
  }

  @Test
  fun commandoActionCallsPublishTrip() {
    var calls = 0
    compose.setContent {
      CommandoTheme {
        AppScaffold(
            CommandoScreens.Home,
            AppMode.Commando,
            onSwitchMode = {},
            onHome = {},
            onProfile = {},
        ) { padding ->
          HomeScreen(
              AppMode.Commando,
              modifier = Modifier.padding(padding),
              onPublishTrip = { calls++ },
          )
        }
      }
    }
    compose.onNodeWithTag(HomeTestTags.TRIP_ACTION).performClick()
    assertEquals(1, calls)
    saveScreenshot("commando")
  }

  @Test
  fun unavailableTripDestinationIsDisabled() {
    compose.setContent { CommandoTheme { HomeScreen(AppMode.Requester) } }
    compose.onNodeWithTag(HomeTestTags.TRIP_ACTION).assertIsNotEnabled()
  }

  @Test
  fun requesterCanOpenTheReadyOrderAndSeeAllActiveOrdersFromHome() {
    val order =
        Order("pending", "trip", "requester", emptyList(), 0, OrderStatus.PENDING, Instant.EPOCH)
    val ready = order.copy(id = "ready", status = OrderStatus.READY_FOR_HANDOFF)
    val delivered =
        order.copy(
            id = "delivered",
            status = OrderStatus.DELIVERED,
            createdAt = Instant.EPOCH.plusSeconds(60),
        )
    var opened = ""
    var openedAll = 0
    compose.setContent {
      CommandoTheme {
        AppScaffold(
            CommandoScreens.Home,
            AppMode.Requester,
            {},
            {},
            {},
            onOrders = { openedAll++ },
        ) { padding ->
          HomeScreen(
              AppMode.Requester,
              modifier = Modifier.padding(padding),
              onFindTrip = {},
              requesterOrders =
                  MyOrdersUiState.Content(
                      listOf(order, delivered, ready).map { MyOrderRow(it, null) }
                  ),
              onViewOrder = { opened = it },
          )
        }
      }
    }
    text(R.string.home_current_order).assertIsDisplayed()
    saveScreenshot("requester-current-order")
    text(R.string.order_details_ready_for_handoff).assertIsDisplayed()
    text(R.string.home_order_step_confirmation).assertIsDisplayed()
    text(R.string.home_order_step_shopping).assertIsDisplayed()
    text(R.string.home_order_step_handoff)
        .assertIsDisplayed()
        .assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                compose.activity.getString(R.string.home_order_step_current),
            )
        )
    text(R.string.home_manage_order).performClick()
    compose.runOnIdle { assertEquals(ready.id, opened) }
  }

  @Test
  @Config(qualifiers = "en-rUS-w412dp-h915dp-night-mdpi")
  fun requesterHomePrioritizesACounterofferThatNeedsAReply() {
    val order = NegotiationFixture.order
    val trip = NegotiationFixture.trip
    val newer = order.copy(id = "newer", createdAt = order.createdAt.plusSeconds(1))
    var opened = ""
    compose.setContent {
      CommandoTheme {
        AppScaffold(CommandoScreens.Home, AppMode.Requester, {}, {}, {}) { padding ->
          HomeScreen(
              AppMode.Requester,
              Modifier.padding(padding),
              requesterOrders =
                  MyOrdersUiState.Content(listOf(MyOrderRow(newer, trip), MyOrderRow(order, trip))),
              onViewOrder = { opened = it },
              orderUpdates = mapOf(order.id to HomeOrderUpdate.COUNTEROFFER_TO_REVIEW),
          )
        }
      }
    }
    text(R.string.home_order_counteroffer).assertIsDisplayed()
    saveScreenshot("requester-counteroffer")
    text(R.string.home_manage_order).performClick()
    assertEquals(order.id, opened)
  }

  @Test
  @Config(qualifiers = "en-rUS-w412dp-h915dp-night-mdpi")
  fun commandoHomeShowsWhatNeedsAReplyAndWhatIsWaiting() {
    val order = NegotiationFixture.order
    val trip = NegotiationFixture.trip
    val waiting = order.copy(id = "waiting", createdAt = order.createdAt.plusSeconds(1))
    var opened = ""
    var openedTrip = ""
    compose.setContent {
      CommandoTheme {
        AppScaffold(CommandoScreens.Home, AppMode.Commando, {}, {}, {}) { padding ->
          HomeScreen(
              AppMode.Commando,
              Modifier.padding(padding),
              tripState = HomeTripUiState.Content(trip),
              onManageTrip = { openedTrip = it },
              onPublishTrip = {},
              incomingOrders = listOf(waiting, order),
              orderUpdates =
                  mapOf(
                      waiting.id to HomeOrderUpdate.WAITING_FOR_REQUESTER,
                      order.id to HomeOrderUpdate.COUNTEROFFER_TO_REVIEW,
                  ),
              onViewOrder = { opened = it },
          )
        }
      }
    }
    compose.onNodeWithText("1 order needs action").assertDoesNotExist()
    text(R.string.home_order_counteroffer).assertIsDisplayed()
    saveScreenshot("commando-order-updates")
    text(R.string.trip_details_view_orders).assertDoesNotExist()
    text(R.string.home_manage_trip).performClick()
    assertEquals(trip.id, openedTrip)
  }

  @Test
  fun commandoOrderRowUsesRequesterInitialsAndPersistedStatus() {
    val order = NegotiationFixture.order
    compose.setContent {
      CommandoTheme {
        HomeScreen(
            AppMode.Commando,
            tripState = HomeTripUiState.Content(NegotiationFixture.trip),
            incomingOrders = listOf(order),
            requesterNames = mapOf(order.requesterId to " Ada   Lovelace "),
        )
      }
    }
    compose.onNodeWithText("AL").assertIsDisplayed()
    text(R.string.order_details_pending).assertIsDisplayed()
  }

  @Test
  fun pendingOrderKeepsConfirmationAsTheCurrentStep() {
    showOrderOnPublishedTrip(OrderStatus.PENDING)
    assertProgressStep(R.string.home_order_step_confirmation, R.string.home_order_step_current)
  }

  @Test
  fun acceptedOrderOnPublishedTripCompletesConfirmation() {
    showOrderOnPublishedTrip(OrderStatus.ACCEPTED)
    assertProgressStep(R.string.home_order_step_confirmation, R.string.home_order_step_complete)
    assertProgressStep(R.string.home_order_step_shopping, R.string.home_order_step_current)
  }

  private fun showOrderOnPublishedTrip(status: OrderStatus) {
    val trip =
        Trip(
            "trip",
            "commando",
            TripLocations.stores.first(),
            Instant.EPOCH.plusSeconds(3600),
            TripLocations.handoffPoints.first(),
            TripStatus.PUBLISHED,
            Instant.EPOCH,
            Instant.EPOCH,
        )
    val order = Order("order", trip.id, "requester", emptyList(), 0, status, Instant.EPOCH)
    compose.setContent {
      CommandoTheme {
        HomeScreen(
            mode = AppMode.Requester,
            requesterOrders = MyOrdersUiState.Content(listOf(MyOrderRow(order, trip))),
        )
      }
    }
  }

  private fun assertProgressStep(label: Int, state: Int) {
    text(label)
        .assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                compose.activity.getString(state),
            )
        )
  }

  @Test
  fun previewShowsTheLastKnownCampusPosition() {
    compose.setContent {
      CommandoTheme {
        HomeOrderMapPreview(
            handoff = TripLocations.handoffPoints.first(),
            position = CommandoPosition(46.523, 6.566, 20.0, Instant.now().minusSeconds(45)),
            showArrow = true,
        )
      }
    }

    text(R.string.position_status_last_known).assertIsDisplayed()
    compose
        .onNodeWithContentDescription(compose.activity.getString(R.string.order_tracking_marker))
        .assertIsDisplayed()
  }

  @Test
  fun previewUsesHandoffWhenTheSharedPositionIsOutsideCampus() {
    compose.setContent {
      CommandoTheme {
        HomeOrderMapPreview(
            handoff = TripLocations.handoffPoints.first(),
            position = CommandoPosition(45.0, 6.0, 20.0, Instant.now()),
            showArrow = false,
        )
      }
    }

    text(R.string.home_trip_handoff).assertIsDisplayed()
    compose
        .onNodeWithContentDescription(compose.activity.getString(R.string.order_tracking_marker))
        .assertDoesNotExist()
  }

  @Test
  fun cachedHistoryWithoutAnActiveOrderKeepsTripDiscovery() {
    val delivered =
        Order(
            "delivered",
            "trip",
            "requester",
            emptyList(),
            0,
            OrderStatus.DELIVERED,
            Instant.EPOCH,
        )
    showRequesterFallback(
        MyOrdersUiState.Content(listOf(MyOrderRow(delivered, null)), confirmedAt = Instant.EPOCH)
    )
    saveScreenshot("requester-cached-history")
  }

  @Test
  fun loadingOrdersKeepsTripDiscoveryAvailable() {
    showRequesterFallback(MyOrdersUiState.Loading)
    text(R.string.my_orders_loading).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun orderLoadFailureKeepsTripDiscoveryAvailableAndRetries() {
    var retries = 0
    showRequesterFallback(MyOrdersUiState.Error(OrderError.NetworkError)) { retries++ }
    text(R.string.my_orders_error).performScrollTo().assertIsDisplayed()
    saveScreenshot("requester-order-error")
    text(R.string.trips_retry).performScrollTo().performClick()
    compose.runOnIdle { assertEquals(1, retries) }
  }

  @Test
  fun offlineWithoutSavedOrdersKeepsTripDiscoveryAvailable() {
    showRequesterFallback(MyOrdersUiState.OfflineUnavailable)
    text(R.string.offline_no_copy).performScrollTo().assertIsDisplayed()
  }

  private fun showRequesterFallback(state: MyOrdersUiState, retry: () -> Unit = {}) {
    var searches = 0
    compose.setContent {
      CommandoTheme {
        AppScaffold(
            CommandoScreens.Home,
            AppMode.Requester,
            onSwitchMode = {},
            onHome = {},
            onProfile = {},
            onOrders = {},
        ) { padding ->
          HomeScreen(
              mode = AppMode.Requester,
              modifier = Modifier.padding(padding),
              requesterOrders = state,
              onFindTrip = { searches++ },
              onRetryOrders = retry,
          )
        }
      }
    }
    text(R.string.home_current_order).assertDoesNotExist()
    text(R.string.home_requester_title).assertIsDisplayed()
    compose.onNodeWithTag(HomeTestTags.TRIP_ACTION).performScrollTo().performClick()
    compose.runOnIdle { assertEquals(1, searches) }
  }

  private fun text(id: Int) = compose.onNodeWithText(compose.activity.getString(id))

  private fun saveScreenshot(name: String) {
    val image = compose.onRoot().captureToImage().asAndroidBitmap()
    val file = File("build/reports/home/$name.png")
    file.parentFile?.mkdirs()
    file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }
}
