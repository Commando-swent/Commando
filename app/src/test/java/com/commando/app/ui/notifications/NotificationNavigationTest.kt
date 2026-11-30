package com.commando.app.ui.notifications

// AI assistance: OpenAI Codex.
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.*
import com.commando.app.data.repository.FakeOrderRepository
import com.commando.app.data.repository.FakeTripRepository
import com.commando.app.data.repository.NotificationRepository
import com.commando.app.data.repository.OrderError
import com.commando.app.data.repository.OrderRepository
import com.commando.app.data.repository.OrderResult
import com.commando.app.model.*
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.auth.WelcomeTestTags
import com.commando.app.ui.navigation.*
import com.commando.app.ui.theme.SampleAppTheme
import java.time.Instant
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Full Profile → inbox/preferences → order navigation with account-scoped injected repositories.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w398dp-h844dp-mdpi")
class NotificationNavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val notice =
      OrderNotification(
          OrderNotificationEvent(
              "order / % 雪",
              "alice",
              NotificationEventType.ORDER_ACCEPTED,
              Instant.EPOCH,
          )
      )

  private fun node(tag: String) = compose.onNodeWithTag(tag)

  private val auth = FakeAuthRepository(AuthUser("alice", "Alice", "alice@example.com"))
  private val repository = RecordingNotifications(listOf(notice))
  private val requestedOrders = mutableListOf<String>()

  private fun openInbox() {
    compose.setContent {
      SampleAppTheme {
        CommandoApp(
            auth,
            FakeTripRepository("alice"),
            object : GoogleCredentialClient {
              override suspend fun request(context: Context) = null

              override suspend fun clearSession() = Unit
            },
            orderRepositoryFactory = { uid ->
              object : OrderRepository by FakeOrderRepository(uid, initialOrders = emptyList()) {
                override suspend fun getOrderById(orderId: String): OrderResult<Order> {
                  requestedOrders += orderId
                  return OrderResult.Error(OrderError.NotFound)
                }
              }
            },
            notificationRepositoryFactory = { repository },
            connectivityMonitor = FakeConnectivityMonitor(),
        )
      }
    }
    node(AppTestTags.PROFILE_BUTTON).performClick()
    node(NotificationTestTags.INBOX).performScrollTo().performClick()
  }

  private fun openNotice() =
      node(NotificationTestTags.ORDER + notice.event.id).performScrollTo().performClick()

  private fun back() = compose.runOnIdle {
    compose.activity.onBackPressedDispatcher.onBackPressed()
  }

  @Test
  fun delayedConfirmationAndRepeatedTapsProduceOneNavigation() {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    openInbox()
    openNotice()
    openNotice()
    compose.runOnIdle { assertTrue(requestedOrders.isEmpty()) }
    compose.runOnIdle { saved.complete(OrderResult.Success(Unit)) }
    compose.runOnIdle {
      assertEquals(listOf(notice.event.orderId), requestedOrders)
      assertEquals(listOf(notice.event.id), repository.markedIds)
    }
  }

  @Test
  fun repeatedAlreadyReadClicksCannotPushDuplicateOrderDestinations() {
    repository.entries = listOf(notice.copy(isRead = true))
    openInbox()
    node(NotificationTestTags.ORDER + notice.event.id).performScrollTo().performSemanticsAction(
        SemanticsActions.OnClick
    ) { click ->
      click()
      click()
    }
    compose.runOnIdle { assertEquals(listOf(notice.event.orderId), requestedOrders) }
    back()
    node(NotificationTestTags.LIST).assertIsDisplayed()
    compose.runOnIdle { assertTrue(repository.markedIds.isEmpty()) }
  }

  @Test
  fun distinctNotificationIdsOpenTheirOrdersAndBackRefreshesTheInbox() {
    val other = notice.copy(event = notice.event.copy(orderId = "other"), isRead = true)
    repository.entries = listOf(notice.copy(isRead = true), other)
    openInbox()
    openNotice()
    var reads = 0
    compose.runOnIdle { reads = repository.inboxReads }
    back()
    node(NotificationTestTags.ORDER + other.event.id).performScrollTo().performClick()
    compose.runOnIdle {
      assertTrue(repository.inboxReads > reads)
      assertEquals(listOf(notice.event.orderId, other.event.orderId), requestedOrders)
      assertTrue(repository.markedIds.isEmpty())
    }
  }

  @Test
  fun leavingAndReturningBeforeConfirmationDiscardsTheOldOpenIntent() {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    openInbox()
    openNotice()
    node(NotificationTestTags.SETTINGS).performScrollTo().performClick()
    node(NotificationTestTags.BACK).performClick()
    compose.runOnIdle { saved.complete(OrderResult.Success(Unit)) }
    node(NotificationTestTags.LIST).assertIsDisplayed()
    compose.runOnIdle { assertTrue(requestedOrders.isEmpty()) }
    openNotice()
    compose.runOnIdle { assertEquals(listOf(notice.event.orderId), requestedOrders) }
  }

  @Test
  fun confirmationWhileAwayCannotReplaceThePreferencesDestination() {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    openInbox()
    openNotice()
    node(NotificationTestTags.SETTINGS).performScrollTo().performClick()
    compose.runOnIdle { saved.complete(OrderResult.Success(Unit)) }
    node(NotificationTestTags.NEW_ORDERS).assertExists()
    compose.runOnIdle { assertTrue(requestedOrders.isEmpty()) }
    node(NotificationTestTags.BACK).performClick()
    node(NotificationTestTags.READ + notice.event.id).assertDoesNotExist()
    compose.runOnIdle { assertEquals(listOf(notice.event.id), repository.markedIds) }
  }

  @Test
  fun accountSwitchDuringConfirmationCannotOpenThePreviousAccountsOrder() {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { withContext(NonCancellable) { saved.await() } }
    openInbox()
    openNotice()
    compose.runOnIdle {
      val nextUser = AuthUser("bob", "Bob", "bob@example.com")
      auth.signInWithEmailResult = Result.success(nextUser)
      runBlocking { auth.signInWithEmail(nextUser.email!!, "unused") }
    }
    node(AppTestTags.PROFILE_BUTTON).assertIsDisplayed()
    compose.runOnIdle { saved.complete(OrderResult.Success(Unit)) }
    compose.runOnIdle {
      assertEquals("bob", auth.currentUser?.uid)
      assertTrue(requestedOrders.isEmpty())
    }
    node(NotificationTestTags.LIST).assertDoesNotExist()
  }

  @Test
  fun profileInboxAndPreferencesUseTheRepositoryAndClearOnAccountChange() {
    val auth = FakeAuthRepository(AuthUser("alice", "Alice", "alice@example.com"))
    val trips = FakeTripRepository("alice")
    var settings = NotificationPreferences()
    val requestedOrders = mutableListOf<String>()
    val notifications =
        object : NotificationRepository {
          override suspend fun getNotifications() = OrderResult.Success(listOf(notice))

          override suspend fun markAsRead(notificationId: String) = OrderResult.Success(Unit)

          override suspend fun getPreferences() = OrderResult.Success(settings)

          override suspend fun updatePreferences(
              newOrders: Boolean?,
              orderDecisions: Boolean?,
          ): OrderResult<Unit> {
            settings =
                settings.copy(
                    newOrders = newOrders ?: settings.newOrders,
                    orderDecisions = orderDecisions ?: settings.orderDecisions,
                )
            return OrderResult.Success(Unit)
          }
        }
    val credentials =
        object : GoogleCredentialClient {
          override suspend fun request(context: Context) = null

          override suspend fun clearSession() = Unit
        }
    val restoration = StateRestorationTester(compose)
    restoration.setContent {
      SampleAppTheme {
        CommandoApp(
            auth,
            trips,
            credentials,
            orderRepositoryFactory = { uid ->
              object : OrderRepository by FakeOrderRepository(uid, initialOrders = emptyList()) {
                override suspend fun getOrderById(orderId: String): OrderResult<Order> {
                  requestedOrders += orderId
                  return OrderResult.Error(OrderError.NotFound)
                }
              }
            },
            notificationRepositoryFactory = { notifications },
            connectivityMonitor = FakeConnectivityMonitor(),
        )
      }
    }
    node(AppTestTags.PROFILE_BUTTON).performClick()
    node(NotificationTestTags.PREFERENCES).performScrollTo().performClick()
    node(NotificationTestTags.NEW_ORDERS).performScrollTo().performClick()
    node(NotificationTestTags.NEW_ORDERS).assertIsOff()
    restoration.emulateSavedInstanceStateRestore()
    node(NotificationTestTags.NEW_ORDERS).assertIsOff()
    node(NotificationTestTags.BACK).performClick()
    node(NotificationTestTags.PREFERENCES).performScrollTo().performClick()
    node(NotificationTestTags.NEW_ORDERS).assertIsOff()
    node(NotificationTestTags.BACK).performClick()
    node(NotificationTestTags.INBOX).performScrollTo().performClick()
    node(NotificationTestTags.ORDER + notice.event.id).performScrollTo().performClick()
    compose.runOnIdle { assertEquals(listOf(notice.event.orderId), requestedOrders) }
    compose.runOnIdle { auth.signOut() }
    node(WelcomeTestTags.SCREEN).assertIsDisplayed()
    node(NotificationTestTags.ROW + notice.event.id).assertDoesNotExist()
  }
}
