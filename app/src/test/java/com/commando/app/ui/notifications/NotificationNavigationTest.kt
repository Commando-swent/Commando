package com.commando.app.ui.notifications

// AI assistance: OpenAI Codex.
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.notifications.NotificationRepository
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.*
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.auth.WelcomeTestTags
import com.commando.app.ui.navigation.*
import com.commando.app.ui.theme.CommandoTheme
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

  private val auth = FakeAuthRepository(FakeAuthRepository.campusUser("alice", "Alice"))
  private val repository = RecordingNotifications(listOf(notice))
  private val requestedOrders = mutableListOf<String>()

  private fun openInbox() {
    compose.setContent {
      CommandoTheme {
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
                  return RepositoryResult.Error(OrderError.NotFound)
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

  private fun orderAction() =
      node(NotificationTestTags.ORDER + notice.event.id)
          .performScrollTo()
          .fetchSemanticsNode()
          .config[SemanticsActions.OnClick]
          .action!!

  private fun back() = compose.runOnIdle {
    compose.activity.onBackPressedDispatcher.onBackPressed()
  }

  @Test
  fun expiredOrderNotificationOpensTheOrderAndMarksItRead() {
    val expired = notice.copy(event = notice.event.copy(type = NotificationEventType.ORDER_EXPIRED))
    repository.entries = listOf(expired)
    openInbox()
    node(NotificationTestTags.ORDER + expired.event.id).performScrollTo().performClick()
    compose.runOnIdle {
      assertEquals(listOf(expired.event.orderId), requestedOrders)
      assertEquals(listOf(expired.event.id), repository.markedIds)
    }
  }

  @Test
  fun unreadOpenNavigatesImmediatelyAndRepeatedClicksPushOnlyOneOrder() {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    openInbox()
    val click = orderAction()
    compose.runOnIdle {
      click()
      click()
    }
    compose.runOnIdle {
      assertEquals(listOf(notice.event.orderId), requestedOrders)
      assertFalse(saved.isCompleted)
    }
    compose.runOnIdle { saved.complete(RepositoryResult.Success(Unit)) }
  }

  @Test
  fun repeatedAlreadyReadClicksCannotPushDuplicateOrderDestinations() {
    repository.entries = listOf(notice.copy(isRead = true))
    openInbox()
    val click = orderAction()
    compose.runOnIdle {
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
  fun returningDuringPendingReadDefersRefreshWithoutCancellingWrite() {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    openInbox()
    openNotice()
    var reads = 0
    compose.runOnIdle { reads = repository.inboxReads }
    back()
    node(NotificationTestTags.ORDER + notice.event.id).performScrollTo().assertIsNotEnabled()
    compose.runOnIdle { assertEquals(reads, repository.inboxReads) }
    compose.runOnIdle { saved.complete(RepositoryResult.Success(Unit)) }
    node(NotificationTestTags.LIST).assertIsDisplayed()
    node(NotificationTestTags.READ + notice.event.id).assertDoesNotExist()
    compose.runOnIdle {
      assertEquals(reads + 1, repository.inboxReads)
      assertEquals(listOf(notice.event.id), repository.markedIds)
      assertEquals(listOf(notice.event.orderId), requestedOrders)
    }
  }

  @Test
  fun readCanCompleteWhileOrderDetailsIsAboveInbox() {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    openInbox()
    openNotice()
    compose.runOnIdle { saved.complete(RepositoryResult.Success(Unit)) }
    compose.runOnIdle {
      assertTrue(repository.entries.single().isRead)
      assertEquals(listOf(notice.event.orderId), requestedOrders)
    }
    node(NotificationTestTags.LIST).assertDoesNotExist()
    back()
    node(NotificationTestTags.READ + notice.event.id).assertDoesNotExist()
    compose.runOnIdle { assertEquals(listOf(notice.event.id), repository.markedIds) }
  }

  @Test
  fun accountSwitchDuringPendingReadCannotRestorePreviousOrderDestination() {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { withContext(NonCancellable) { saved.await() } }
    openInbox()
    openNotice()
    compose.runOnIdle { assertEquals(listOf(notice.event.orderId), requestedOrders) }
    compose.runOnIdle {
      val nextUser = FakeAuthRepository.campusUser("bob", "Bob")
      auth.signInWithEmailResult = Result.success(nextUser)
      runBlocking { auth.signInWithEmail(nextUser.email!!, "unused") }
    }
    node(AppTestTags.PROFILE_BUTTON).assertIsDisplayed()
    compose.runOnIdle { saved.complete(RepositoryResult.Success(Unit)) }
    compose.runOnIdle {
      assertEquals("bob", auth.currentUser?.uid)
      assertEquals(listOf(notice.event.orderId), requestedOrders)
    }
    node(NotificationTestTags.LIST).assertDoesNotExist()
  }

  @Test
  fun failedReadRemainsRetryableOnReturnWithoutNavigatingAgain() {
    repository.mark = { RepositoryResult.Error(OrderError.Unknown) }
    openInbox()
    openNotice()
    compose.runOnIdle { assertEquals(listOf(notice.event.orderId), requestedOrders) }
    back()
    node(NotificationTestTags.READ + notice.event.id).performScrollTo().assertExists()
    compose.runOnIdle { repository.mark = { RepositoryResult.Success(Unit) } }
    node(NotificationTestTags.SAVE_RETRY).performScrollTo().performClick()
    node(NotificationTestTags.READ + notice.event.id).assertDoesNotExist()
    compose.runOnIdle {
      assertEquals(listOf(notice.event.id, notice.event.id), repository.markedIds)
      assertEquals(listOf(notice.event.orderId), requestedOrders)
    }
  }

  @Test
  fun readCompletionAwayPreservesPreferencesAndOpeningWorksAfterReturn() {
    val saved = CompletableDeferred<OrderResult<Unit>>()
    repository.mark = { saved.await() }
    openInbox()
    node(NotificationTestTags.LIST).assertIsDisplayed()
    node(NotificationTestTags.READ + notice.event.id).performScrollTo().performClick()
    node(NotificationTestTags.SETTINGS).performScrollTo().performClick()
    node(NotificationTestTags.NEW_ORDERS).performScrollTo().assertIsDisplayed()
    compose.runOnIdle {
      assertFalse(saved.isCompleted)
      assertTrue(requestedOrders.isEmpty())
      saved.complete(RepositoryResult.Success(Unit))
    }
    compose.runOnIdle {
      assertTrue(repository.entries.single().isRead)
      assertEquals(listOf(notice.event.id), repository.markedIds)
      assertTrue(requestedOrders.isEmpty())
    }
    node(NotificationTestTags.NEW_ORDERS).assertIsDisplayed()
    back()
    node(NotificationTestTags.LIST).assertIsDisplayed()
    openNotice()
    compose.runOnIdle {
      assertEquals(listOf(notice.event.orderId), requestedOrders)
      assertEquals(listOf(notice.event.id), repository.markedIds)
    }
  }

  @Test
  fun rememberedOpenerCannotNavigateWhileActivityIsStopped() {
    repository.entries = listOf(notice.copy(isRead = true))
    openInbox()
    val click = orderAction()
    compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    compose.runOnUiThread { click() }
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    node(NotificationTestTags.LIST).assertIsDisplayed()
    compose.runOnIdle { assertTrue(requestedOrders.isEmpty()) }
  }

  @Test
  fun profileInboxAndPreferencesUseTheRepositoryAndClearOnAccountChange() {
    val auth = FakeAuthRepository(FakeAuthRepository.campusUser("alice", "Alice"))
    val trips = FakeTripRepository("alice")
    var settings = NotificationPreferences()
    val requestedOrders = mutableListOf<String>()
    val notifications =
        object : NotificationRepository {
          override suspend fun getNotifications() = RepositoryResult.Success(listOf(notice))

          override suspend fun markAsRead(notificationId: String) = RepositoryResult.Success(Unit)

          override suspend fun getPreferences() = RepositoryResult.Success(settings)

          override suspend fun updatePreferences(
              newOrders: Boolean?,
              orderDecisions: Boolean?,
          ): OrderResult<Unit> {
            settings =
                settings.copy(
                    newOrders = newOrders ?: settings.newOrders,
                    orderDecisions = orderDecisions ?: settings.orderDecisions,
                )
            return RepositoryResult.Success(Unit)
          }
        }
    val credentials =
        object : GoogleCredentialClient {
          override suspend fun request(context: Context) = null

          override suspend fun clearSession() = Unit
        }
    val restoration = StateRestorationTester(compose)
    restoration.setContent {
      CommandoTheme {
        CommandoApp(
            auth,
            trips,
            credentials,
            orderRepositoryFactory = { uid ->
              object : OrderRepository by FakeOrderRepository(uid, initialOrders = emptyList()) {
                override suspend fun getOrderById(orderId: String): OrderResult<Order> {
                  requestedOrders += orderId
                  return RepositoryResult.Error(OrderError.NotFound)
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
