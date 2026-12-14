package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex. Account replacement and Orders retry regression (#755 / #670).
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.credentials.Credential
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.PublicProfileTestRepository
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.FakeCommandoPositionRepository
import com.commando.app.data.repository.orders.*
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.*
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.orders.MyOrdersTestTags
import com.commando.app.ui.theme.CommandoTheme
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rUS-w412dp-h917dp-mdpi")
class OrderAccountNavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun replacementAccountCanRetryOrdersWithoutRestartOrPreviousAccountRows() {
    val alice = FakeAuthRepository.campusUser("alice")
    val bob = FakeAuthRepository.campusUser("bob")
    val auth = FakeAuthRepository(alice)
    val now = Instant.parse("2030-01-01T12:00:00Z")
    val trip =
        Trip(
            "trip",
            "owner",
            Location("Migros", 46.52, 6.63),
            now.plusSeconds(3600),
            Location("EPFL", 46.52, 6.57),
            TripStatus.PUBLISHED,
            now,
            now,
        )
    val aliceOrder =
        Order(
            "alice-order",
            trip.id,
            alice.uid,
            listOf(OrderItem("milk", "Milk", 200, 1)),
            0,
            OrderStatus.PENDING,
            now,
        )
    val bobOrder = aliceOrder.copy(id = "bob-order", requesterId = bob.uid)
    val trips = FakeTripRepository("owner", now = { now }, initialTrips = listOf(trip))
    var bobServerUnavailable = true
    val connectivity = FakeConnectivityMonitor()
    val credentials =
        object : GoogleCredentialClient {
          override suspend fun request(context: Context): Credential? = null

          override suspend fun clearSession() {}
        }
    compose.setContent {
      CommandoTheme {
        CommandoApp(
            auth,
            trips,
            credentials,
            orderRepositoryFactory = { identity ->
              val account = identity()
              val stored = FakeOrderRepository(identity, listOf(aliceOrder, bobOrder))
              object : OrderRepository by stored {
                override suspend fun getMyOrders(): OrderResult<List<Order>> =
                    if (account == bob.uid && bobServerUnavailable) {
                      RepositoryResult.Error(OrderError.NetworkError)
                    } else stored.getMyOrders()
              }
            },
            publicProfileRepositoryFactory = { PublicProfileTestRepository() },
            positionRepositoryFactory = {
              FakeCommandoPositionRepository(MutableStateFlow(auth.currentUser?.uid))
            },
            connectivityMonitor = connectivity,
        )
      }
    }
    compose.onNodeWithTag(AppTestTags.ORDERS_BUTTON).performClick()
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + aliceOrder.id).assertExists()
    compose.runOnIdle {
      auth.signInWithEmailResult = Result.success(bob)
      runBlocking { auth.signInWithEmail("", "") }
    }
    compose.onNodeWithTag(AppTestTags.ORDERS_BUTTON).performClick()
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + aliceOrder.id).assertDoesNotExist()
    compose.onNodeWithTag(MyOrdersTestTags.RETRY).assertExists()
    compose.runOnIdle { bobServerUnavailable = false }
    compose.onNodeWithTag(MyOrdersTestTags.RETRY).performClick()
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + bobOrder.id).assertExists()
    compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + aliceOrder.id).assertDoesNotExist()
  }
}
