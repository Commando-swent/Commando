package com.commando.app.ui.chat

// AI assistance: OpenAI Codex.
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.commando.app.MainDispatcherRule
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.*
import com.commando.app.data.repository.chat.OrderChatRepository
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.ratings.context
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Authorization, lifecycle cleanup and uncertain outcomes exercise the real ViewModel. */
@OptIn(ExperimentalCoroutinesApi::class)
class OrderChatViewModelTest {
  @get:Rule val main = MainDispatcherRule()
  private val user = MutableStateFlow<String?>("requester")
  private val now = Instant.parse("2030-01-01T12:00:00Z")
  private val store = TripLocations.stores.first()
  private val handoff = TripLocations.handoffPoints.first()
  private val items = listOf(OrderItem("milk", "Milk", 100, 1))
  private val trip = Trip("trip", "owner", store, now, handoff, TripStatus.IN_PROGRESS, now, now)
  private var order = Order("order", trip.id, "requester", items, 0, OrderStatus.ACCEPTED, now)
  private var load: suspend () -> OrderResult<Order> = { RepositoryResult.Success(order) }
  private var tripResult: TripResult<Trip> = RepositoryResult.Success(trip)
  private val history =
      MutableStateFlow<OrderResult<OrderChat>>(
          RepositoryResult.Success(OrderChat(order.status, emptyList()))
      )
  private var observe: () -> Flow<OrderResult<OrderChat>> = { history }
  private val delays = mutableListOf<Pair<String, Int>>()
  private val requests = mutableListOf<Pair<String, String>>()
  private var write: suspend (String, String) -> OrderResult<Unit> = { _, _ ->
    RepositoryResult.Success(Unit)
  }
  private var subscriptions = 0
  private val repository =
      object : OrderChatRepository {
        override suspend fun proposeMeetup(
            orderId: String,
            messageId: String,
            proposal: com.commando.app.model.MeetupProposal,
        ): OrderResult<Unit> = error("Not used")

        override suspend fun respondToMeetup(
            orderId: String,
            messageId: String,
            response: com.commando.app.model.MeetupResponse,
        ): OrderResult<Unit> = error("Not used")

        override fun observeChat(orderId: String) = flow {
          assertEquals(order.id, orderId)
          subscriptions++
          try {
            emitAll(observe())
          } finally {
            subscriptions--
          }
        }

        override suspend fun sendDelayNotice(
            orderId: String,
            messageId: String,
            minutes: Int,
        ): OrderResult<Unit> {
          delays += messageId to minutes
          return write(messageId, "")
        }

        override suspend fun sendMessage(
            orderId: String,
            messageId: String,
            text: String,
        ): OrderResult<Unit> {
          assertEquals(order.id, orderId)
          requests += messageId to text
          return write(messageId, text)
        }
      }
  private val orders =
      object : OrderRepository by FakeOrderRepository({ user.value }) {
        override suspend fun getOrderById(orderId: String) = load()
      }
  private val trips =
      object : TripRepository by FakeTripRepository("owner") {
        override suspend fun getTripById(tripId: String) = tripResult
      }

  private suspend fun TestScope.withModel(
      saved: SavedStateHandle = SavedStateHandle(),
      start: Boolean = true,
      cache: SessionCache = SessionCache { user.value },
      online: MutableStateFlow<Boolean> = MutableStateFlow(true),
      clock: Clock = Clock.fixed(now, ZoneOffset.UTC),
      block: suspend (OrderChatViewModel) -> Unit,
  ) {
    val store = ViewModelStore()
    val model =
        OrderChatViewModel(
            order.id,
            orders,
            trips,
            repository,
            { user.value },
            user,
            saved,
            cache,
            online,
            clock,
        )
    store.put("chat", model)
    try {
      if (start) startChat(model)
      block(model)
    } finally {
      store.clear()
      runCurrent()
    }
    assertEquals(0, subscriptions)
  }

  private fun TestScope.startChat(model: OrderChatViewModel) {
    model.start()
    runCurrent()
  }

  private fun TestScope.sendDraft(model: OrderChatViewModel, text: String? = null) {
    if (text != null) model.updateDraft(text)
    model.send()
    runCurrent()
  }

  private fun TestScope.publish(status: OrderStatus, message: ChatMessage) {
    history.value = RepositoryResult.Success(OrderChat(status, listOf(message)))
    runCurrent()
  }

  @Test
  fun delayRetryAndRestorationKeepTheSameIdAndPreserveTypedText() = runTest {
    user.value = trip.ownerId
    val saved = SavedStateHandle()
    write = { _, _ -> RepositoryResult.Error(OrderError.Unknown) }
    withModel(saved) { model ->
      model.updateDraft("Keep my typed message")
      for (minutes in listOf(0, MAX_CHAT_DELAY_MINUTES + 1)) model.sendDelay(minutes)
      assertTrue(delays.isEmpty())
      model.sendDelay(12)
      runCurrent()
      assertEquals(12, delays.single().second)
      assertFalse(model.uiState.value.canSendDelay)
    }
    withModel(saved) { model ->
      model.send()
      runCurrent()
      assertEquals(delays.first(), delays.last())
      publish(
          OrderStatus.ACCEPTED,
          ChatMessage(delays.first().first, trip.ownerId, CHAT_DELAY_FALLBACK, now, 13),
      )
      assertEquals(OrderError.Unknown, model.uiState.value.sendError)
      assertEquals("Keep my typed message", model.uiState.value.draft)
      publish(
          OrderStatus.ACCEPTED,
          ChatMessage(delays.first().first, trip.ownerId, CHAT_DELAY_FALLBACK, now, 12),
      )
      assertNull(model.uiState.value.sendError)
      assertEquals("Keep my typed message", model.uiState.value.draft)
      assertTrue(model.uiState.value.canSendDelay)
      assertTrue(requests.isEmpty())
    }
  }

  @Test
  fun expiryWhileTheChatIsOpenShowsAsExpired() = runTest {
    assertFalse(OrderChatUiState().expiredUnpaid)
    withModel { model ->
      assertFalse(model.uiState.value.expiredUnpaid)
      history.value =
          RepositoryResult.Success(
              OrderChat(OrderStatus.CANCELLED, emptyList(), expiredUnpaid = true)
          )
      runCurrent()
      assertFalse(model.uiState.value.context!!.order.expiredUnpaid)
      assertTrue(model.uiState.value.expiredUnpaid)
    }
  }

  @Test
  fun delayRequiresBothAnAuthorizedContextAndAnAvailableConversation() {
    val context = ChatContext(order, trip, trip.ownerId)
    val ready =
        OrderChatUiState(
            context = context,
            chat = OrderChat(order.status, emptyList()),
            loading = false,
        )
    assertTrue(ready.canSendDelay)
    for (blocked in
        listOf(
            ready.copy(context = null),
            ready.copy(context = context.copy(trip = trip.copy(status = TripStatus.CANCELLED))),
            ready.copy(chat = null),
            ready.copy(sending = true),
            ready.copy(sendError = OrderError.Unknown),
        )) {
      assertFalse(blocked.canSendDelay)
    }
  }

  @Test
  fun requesterCannotReportDelay() = runTest {
    withModel { model ->
      model.sendDelay(5)
      runCurrent()
      assertTrue(delays.isEmpty())
    }
  }

  @Test
  fun accountChangeEndsTheDelaySession() = runTest {
    withModel { model ->
      user.value = trip.ownerId
      runCurrent()
      assertEquals(OrderError.NotAuthenticated, model.uiState.value.error)
      model.sendDelay(5)
      assertTrue(delays.isEmpty())
    }
  }

  @Test
  fun terminalOrderPreventsNewOwnerDelayNotices() = runTest {
    user.value = trip.ownerId
    history.value = RepositoryResult.Success(OrderChat(OrderStatus.DELIVERED, emptyList()))
    withModel { model ->
      model.sendDelay(5)
      runCurrent()
      assertTrue(delays.isEmpty())
    }
  }

  @Test
  fun definitiveDelayFailureDoesNotReplaceTheNextTextSend() = runTest {
    user.value = trip.ownerId
    write = { _, _ -> RepositoryResult.Error(OrderError.PermissionDenied) }
    withModel { model ->
      model.updateDraft("typed")
      model.sendDelay(3)
      runCurrent()
      assertEquals(OrderError.PermissionDenied, model.uiState.value.sendError)
      assertTrue(model.uiState.value.canSendDelay)
      write = { _, _ -> RepositoryResult.Success(Unit) }
      model.send()
      runCurrent()
      assertEquals(1, delays.size)
      assertEquals("typed", requests.single().second)
      assertNotEquals(delays.single().first, requests.single().first)
      assertEquals("", model.uiState.value.draft)
      assertNull(model.uiState.value.sendError)
    }
  }

  @Test
  fun definitiveDelayFailureAllowsANewDurationWithANewIdentity() = runTest {
    user.value = trip.ownerId
    write = { _, _ -> RepositoryResult.Error(OrderError.PermissionDenied) }
    withModel { model ->
      model.sendDelay(3)
      runCurrent()
      assertEquals(3, model.uiState.value.failedDelayMinutes)
      write = { _, _ -> RepositoryResult.Success(Unit) }
      model.sendDelay(8)
      runCurrent()
      assertEquals(listOf(3, 8), delays.map { it.second })
      assertNotEquals(delays.first().first, delays.last().first)
      assertNull(model.uiState.value.failedDelayMinutes)
    }
  }

  @Test
  fun validDraftCannotSendBeforeLoadingOrAfterAccessFailure() = runTest {
    user.value = trip.ownerId
    observe = { flow { awaitCancellation() } }
    withModel { model ->
      model.updateDraft("waiting for server permission")
      assertFalse(model.uiState.value.canSend)
      assertFalse(model.uiState.value.canSendDelay)
      model.sendDelay(5)
      model.send()
      assertTrue(delays.isEmpty())
      assertTrue(requests.isEmpty())
      observe = { flowOf(RepositoryResult.Error(OrderError.PermissionDenied)) }
      startChat(model)
      assertEquals(OrderError.PermissionDenied, model.uiState.value.error)
      assertFalse(model.uiState.value.canSend)
      assertFalse(model.uiState.value.canSendDelay)
      model.sendDelay(5)
      model.send()
      assertTrue(delays.isEmpty())
      assertTrue(requests.isEmpty())
    }
  }

  @Test
  fun invalidDraftsCannotBeSubmitted() = runTest {
    withModel(start = false) { model ->
      model.sendDelay(5)
      assertTrue(delays.isEmpty())
      model.send()
      assertTrue(requests.isEmpty())
      startChat(model)
      assertTrue(model.uiState.value.context!!.partnerIsCommando)
      for (invalid in listOf("", " \n", "x".repeat(MAX_CHAT_TEXT_LENGTH + 1))) {
        model.updateDraft(invalid)
        model.send()
        assertFalse(model.uiState.value.canSend)
      }
      assertTrue(requests.isEmpty())
    }
  }

  @Test
  fun duplicateTapsKeepOneInFlightMessage() = runTest {
    withModel { model ->
      val gate = CompletableDeferred<OrderResult<Unit>>()
      write = { _, _ -> gate.await() }
      model.updateDraft("hello")
      model.send()
      sendDraft(model)
      model.updateDraft("must not replace the in-flight text")
      assertEquals("hello", model.uiState.value.draft)
      assertEquals(1, requests.size)
      assertTrue(model.uiState.value.sending)
      assertFalse(model.uiState.value.canEditDraft)
      gate.complete(RepositoryResult.Success(Unit))
      runCurrent()
      assertEquals("", model.uiState.value.draft)
      assertFalse(model.uiState.value.sending)
    }
  }

  @Test
  fun deliveredHistoryRemainsReadOnlyAfterRestart() = runTest {
    withModel { model ->
      history.value = RepositoryResult.Success(OrderChat(OrderStatus.DELIVERED, emptyList()))
      runCurrent()
      model.updateDraft("late")
      model.send()
      assertTrue(requests.isEmpty())
      assertFalse(model.uiState.value.canSend)
      model.stop()
      runCurrent()
      assertNull(model.uiState.value.context)
      assertNull(model.uiState.value.chat)
      startChat(model)
      assertEquals(OrderStatus.DELIVERED, model.uiState.value.chat!!.status)
    }
  }

  @Test
  fun definitiveRejectionUnlocksPreservedDraftAndUsesNewId() = runTest {
    for (error in
        listOf(OrderError.InvalidData, OrderError.PermissionDenied, OrderError.NotFound)) {
      val saved = SavedStateHandle()
      write = { _, _ -> RepositoryResult.Error(error) }
      withModel(saved) { model ->
        sendDraft(model, "rejected")
        assertEquals(error, model.uiState.value.sendError)
        assertEquals("rejected", model.uiState.value.draft)
        assertTrue(model.uiState.value.canEditDraft)
        model.updateDraft("corrected")
        assertNull(model.uiState.value.sendError)
      }
      val rejectedId = requests.last().first
      withModel(saved) { model ->
        assertTrue(model.uiState.value.canEditDraft)
        model.updateDraft("corrected")
        assertNull(model.uiState.value.sendError)
        write = { _, _ -> RepositoryResult.Success(Unit) }
        sendDraft(model)
        assertNotEquals(rejectedId, requests.last().first)
        assertEquals("corrected", requests.last().second)
        assertEquals("", model.uiState.value.draft)
      }
    }
  }

  @Test
  fun retryReusesIdAndRestorationCannotCrossAccounts() = runTest {
    val saved = SavedStateHandle()
    write = { _, _ -> RepositoryResult.Error(OrderError.Unknown) }
    withModel(saved) { model ->
      sendDraft(model, "keep me")
      assertEquals(OrderError.Unknown, model.uiState.value.sendError)
      assertFalse(model.uiState.value.canEditDraft)
      model.updateDraft("do not overwrite an uncertain send")
      assertEquals("keep me", model.uiState.value.draft)
    }
    withModel(saved) { model ->
      write = { _, _ -> RepositoryResult.Success(Unit) }
      sendDraft(model)
      assertEquals(requests.first(), requests.last())
      assertEquals("", model.uiState.value.draft)
      model.updateDraft("private draft")
    }
    user.value = "owner"
    withModel(saved) { model ->
      assertFalse(model.uiState.value.context!!.partnerIsCommando)
      assertEquals("", model.uiState.value.draft)
      user.value = null
      runCurrent()
      assertEquals(OrderError.NotAuthenticated, model.uiState.value.error)
      assertNull(model.uiState.value.context)
      user.value = "owner"
      runCurrent()
      model.start()
      model.updateDraft("ignored")
      assertEquals(OrderError.NotAuthenticated, model.uiState.value.error)
      assertEquals("", model.uiState.value.draft)
    }
  }

  @Test
  fun uncertainCommitIsRecoveredFromMatchingServerMessage() = runTest {
    withModel { model ->
      write = { _, _ -> RepositoryResult.Error(OrderError.Unknown) }
      sendDraft(model, "committed")
      val (id, text) = requests.single()
      publish(OrderStatus.ACCEPTED, ChatMessage(id, "owner", text, now))
      assertEquals(text, model.uiState.value.draft)
      publish(OrderStatus.DELIVERED, ChatMessage(id, "requester", text, now))
      assertEquals("", model.uiState.value.draft)
      assertNull(model.uiState.value.sendError)
      assertFalse(model.uiState.value.sending)
    }
  }

  @Test
  fun boundedOfflineLoadingRetryAndUnexpectedStreamEnd() = runTest {
    observe = { emptyFlow() }
    withModel { model ->
      assertEquals(OrderError.Unknown, model.uiState.value.error)
      observe = { flow { awaitCancellation() } }
      startChat(model)
      advanceTimeBy(OrderChatViewModel.RESPONSE_TIMEOUT_MS)
      runCurrent()
      assertEquals(OrderError.Unknown, model.uiState.value.error)
      assertFalse(model.uiState.value.loading)
      assertEquals(0, subscriptions)
      observe = { history }
      startChat(model)
      assertNull(model.uiState.value.error)
      assertEquals(1, subscriptions)
      model.stop()
      runCurrent()
      advanceTimeBy(OrderChatViewModel.RESPONSE_TIMEOUT_MS)
      runCurrent()
      assertTrue(model.uiState.value.loading)
      assertEquals(0, subscriptions)
    }
  }

  @Test
  fun expiredLoadingAndSendingNeverRestoreSensitiveState() = runTest {
    val gate = CompletableDeferred<OrderResult<Order>>()
    load = { withContext(NonCancellable) { gate.await() } }
    withModel { model ->
      user.value = "outsider"
      runCurrent()
      gate.complete(RepositoryResult.Success(order))
      runCurrent()
      assertEquals(OrderError.NotAuthenticated, model.uiState.value.error)
      assertNull(model.uiState.value.context)
    }
    user.value = "requester"
    load = { RepositoryResult.Success(order) }
    withModel { model ->
      write = { _, _ -> RepositoryResult.Error(OrderError.NotAuthenticated) }
      sendDraft(model, "secret")
      assertEquals(OrderError.NotAuthenticated, model.uiState.value.error)
      assertEquals("", model.uiState.value.draft)
    }
  }

  @Test
  fun permissionContextAndRepositoryFailuresStayTyped() = runTest {
    for (error in
        listOf(
            OrderError.PermissionDenied,
            OrderError.NotFound,
            OrderError.NotAuthenticated,
            OrderError.InvalidData,
        )) {
      load = { RepositoryResult.Error(error) }
      withModel { model -> assertEquals(error, model.uiState.value.error) }
    }
    load = { RepositoryResult.Success(order) }
    for ((error, expected) in
        listOf(
            TripError.NotFound to OrderError.NotFound,
            TripError.PermissionDenied to OrderError.PermissionDenied,
            TripError.Unknown to OrderError.Unknown,
        )) {
      tripResult = RepositoryResult.Error(error)
      withModel { model -> assertEquals(expected, model.uiState.value.error) }
    }
    tripResult = RepositoryResult.Success(trip)
    for (invalid in
        listOf(
            order.copy(status = OrderStatus.PENDING),
            order.copy(tripId = "wrong"),
            order.copy(requesterId = "outsider"),
        )) {
      load = { RepositoryResult.Success(invalid) }
      withModel { model -> assertEquals(OrderError.PermissionDenied, model.uiState.value.error) }
    }
    load = { throw IllegalStateException("offline") }
    withModel { model -> assertEquals(OrderError.Unknown, model.uiState.value.error) }
  }

  @Test
  fun stalledAndThrowingSendsKeepTheirIdAndBackgroundingCancelsThem() = runTest {
    withModel { model ->
      write = { _, _ -> awaitCancellation() }
      sendDraft(model, "pending")
      advanceTimeBy(OrderChatViewModel.RESPONSE_TIMEOUT_MS)
      runCurrent()
      assertEquals(OrderError.Unknown, model.uiState.value.sendError)
      assertEquals("pending", model.uiState.value.draft)
      write = { _, _ -> throw IllegalStateException("connection lost") }
      sendDraft(model)
      assertEquals(requests.first(), requests.last())
      write = { _, _ -> awaitCancellation() }
      sendDraft(model)
      model.stop()
      runCurrent()
      assertFalse(model.uiState.value.sending)
      assertEquals("pending", model.uiState.value.draft)
      startChat(model)
      history.value = RepositoryResult.Error(OrderError.PermissionDenied)
      runCurrent()
      assertEquals(OrderError.PermissionDenied, model.uiState.value.error)
      assertNull(model.uiState.value.chat)
      history.value = RepositoryResult.Success(OrderChat(OrderStatus.DELIVERED, emptyList()))
      startChat(model)
      write = { _, _ -> RepositoryResult.Success(Unit) }
      sendDraft(model)
      assertEquals(requests.first(), requests.last())
      assertEquals("", model.uiState.value.draft)
    }
  }

  @Test
  fun committedSnapshotBeforeFailedAcknowledgementStillClearsTheDraft() = runTest {
    withModel { model ->
      val acknowledgement = CompletableDeferred<OrderResult<Unit>>()
      write = { _, _ -> acknowledgement.await() }
      sendDraft(model, "acknowledged by stream")
      val (id, text) = requests.single()
      publish(OrderStatus.ACCEPTED, ChatMessage(id, "requester", text, now))
      assertTrue(model.uiState.value.sending)
      acknowledgement.complete(RepositoryResult.Error(OrderError.Unknown))
      runCurrent()
      assertEquals("", model.uiState.value.draft)
      assertNull(model.uiState.value.sendError)
    }
  }

  @Test
  fun accountChangesDuringContextStreamAndSendCallbacksAreRejected() = runTest {
    user.value = null
    withModel { model ->
      model.start()
      model.updateDraft("ignored")
      assertEquals(OrderError.NotAuthenticated, model.uiState.value.error)
    }
    user.value = "requester"
    load = {
      user.value = "outsider"
      RepositoryResult.Success(order)
    }
    withModel { model ->
      assertEquals(OrderError.NotAuthenticated, model.uiState.value.error)
      assertNull(model.uiState.value.context)
    }
    user.value = "requester"
    load = { RepositoryResult.Success(order) }
    observe = {
      flow {
        user.value = "outsider"
        emit(RepositoryResult.Success(OrderChat(order.status, emptyList())))
      }
    }
    withModel { model ->
      assertEquals(OrderError.NotAuthenticated, model.uiState.value.error)
      assertNull(model.uiState.value.chat)
    }
    user.value = "requester"
    observe = { history }
    withModel { model ->
      write = { _, _ ->
        user.value = "outsider"
        RepositoryResult.Success(Unit)
      }
      sendDraft(model, "private")
      assertEquals(OrderError.NotAuthenticated, model.uiState.value.error)
      assertEquals("", model.uiState.value.draft)
    }
  }

  @Test
  fun permissionLossWhileSendingCannotRestoreMessagesAndUnknownIdsCannotClearDraft() = runTest {
    withModel { model ->
      val acknowledgement = CompletableDeferred<OrderResult<Unit>>()
      write = { _, _ -> acknowledgement.await() }
      sendDraft(model, "private draft")
      history.value = RepositoryResult.Error(OrderError.PermissionDenied)
      runCurrent()
      acknowledgement.complete(RepositoryResult.Error(OrderError.Unknown))
      runCurrent()
      assertEquals(OrderError.PermissionDenied, model.uiState.value.error)
      assertNull(model.uiState.value.chat)
      val (id, text) = requests.single()
      for (message in
          listOf(
              ChatMessage("unrelated", "requester", text, now),
              ChatMessage(id, "requester", "different", now),
          )) {
        history.value = RepositoryResult.Success(OrderChat(order.status, listOf(message)))
        startChat(model)
        assertEquals(text, model.uiState.value.draft)
      }
    }
  }

  @Test
  fun sessionCacheSurvivesARecreatedChatWhileOffline() = runTest {
    val cache = SessionCache { user.value }
    val saved = SavedStateHandle()
    val message = ChatMessage("confirmed", trip.ownerId, "Meet at EPFL", now)
    history.value = RepositoryResult.Success(OrderChat(order.status, listOf(message)))
    withModel(saved, cache = cache) { it.updateDraft("Unsent draft") }
    load = { error("Offline reopening must not request the server") }
    withModel(
        saved,
        cache = cache,
        online = MutableStateFlow(false),
        clock = Clock.fixed(now.plusSeconds(60), ZoneOffset.UTC),
    ) { model ->
      assertEquals(listOf(message), model.uiState.value.chat!!.messages)
      assertTrue(model.uiState.value.cached)
      assertEquals(now, model.uiState.value.lastConfirmedAt)
      assertEquals("Unsent draft", model.uiState.value.draft)
      model.send()
      model.sendDelay(5)
      assertTrue(requests.isEmpty())
      assertTrue(delays.isEmpty())
      model.updateDraft("Edited offline")
      assertEquals("Edited offline", model.uiState.value.draft)
    }
  }

  @Test
  fun reconnectRevalidatesAccessAndDoesNotAutomaticallySendTheDraft() = runTest {
    val network = MutableStateFlow(true)
    withModel(online = network) { model ->
      model.updateDraft("Keep for manual send")
      network.value = false
      runCurrent()
      assertTrue(model.uiState.value.cached)
      model.send()
      assertTrue(requests.isEmpty())
      network.value = true
      runCurrent()
      assertFalse(model.uiState.value.cached)
      assertTrue(model.uiState.value.canSend)
      assertTrue(requests.isEmpty())
      network.value = false
      runCurrent()
      load = { RepositoryResult.Error(OrderError.PermissionDenied) }
      network.value = true
      runCurrent()
      assertEquals(OrderError.PermissionDenied, model.uiState.value.error)
      assertNull(model.uiState.value.chat)
    }
  }

  @Test
  fun cachedOwnerHistoryCannotSendADelayWithoutServerReconfirmation() = runTest {
    user.value = trip.ownerId
    withModel { model ->
      history.value = RepositoryResult.Error(OrderError.Unknown)
      runCurrent()
      assertTrue(model.uiState.value.online)
      assertTrue(model.uiState.value.cached)
      model.sendDelay(5)
      assertFalse(model.uiState.value.canSendDelay)
      assertTrue(delays.isEmpty())
    }
  }

  @Test
  fun anImmediateDisconnectCannotStageADelayForTheNextTextSend() = runTest {
    user.value = trip.ownerId
    val network = MutableStateFlow(true)
    withModel(online = network) { model ->
      model.updateDraft("Typed text")
      network.value = false
      model.sendDelay(5)
      network.value = true
      runCurrent()
      model.send()
      runCurrent()
      assertTrue(delays.isEmpty())
      assertEquals("Typed text", requests.single().second)
    }
  }

  @Test
  fun aClosedSessionCacheRejectsALateConfirmedSnapshot() = runTest {
    val cache = SessionCache { user.value }
    withModel(cache = cache) { model ->
      cache.close()
      history.value =
          RepositoryResult.Success(OrderChat(OrderStatus.READY_FOR_HANDOFF, emptyList()))
      runCurrent()
      assertEquals(OrderError.NotAuthenticated, model.uiState.value.error)
      assertNull(model.uiState.value.chat)
    }
  }

  @Test
  fun aDifferentOrderCannotReadTheCachedConversation() = runTest {
    val cache = SessionCache { user.value }
    withModel(cache = cache) { assertNotNull(it.uiState.value.chat) }
    order = order.copy(id = "another-order")
    withModel(cache = cache, online = MutableStateFlow(false)) {
      assertNull(it.uiState.value.chat)
      assertFalse(it.uiState.value.canSend)
    }
  }

  @Test
  fun coldOfflineChatHasNoPrivateHistoryAndKeepsTheDraftEditable() = runTest {
    load = { error("Offline entry must not request the server") }
    withModel(online = MutableStateFlow(false)) { model ->
      assertNull(model.uiState.value.chat)
      assertEquals(OrderError.Unknown, model.uiState.value.error)
      assertFalse(model.uiState.value.online)
      model.updateDraft("Write offline")
      assertEquals("Write offline", model.uiState.value.draft)
      assertFalse(model.uiState.value.canSend)
    }
  }

  @Test
  fun unconfirmedSnapshotUsesOnlyPreviouslyConfirmedHistoryAndDisablesSending() = runTest {
    val known = ChatMessage("known", "owner", "Meet at EPFL", now)
    history.value = RepositoryResult.Success(OrderChat(order.status, listOf(known)))
    withModel { model ->
      model.updateDraft("My draft")
      history.value =
          RepositoryResult.Success(
              OrderChat(
                  OrderStatus.DELIVERED,
                  listOf(known.copy(id = "untrusted")),
                  serverConfirmed = false,
              )
          )
      runCurrent()
      assertTrue(model.uiState.value.cached)
      assertEquals(listOf(known), model.uiState.value.chat?.messages)
      assertEquals(now, model.uiState.value.lastConfirmedAt)
      model.send()
      runCurrent()
      assertTrue(requests.isEmpty())
      assertEquals("My draft", model.uiState.value.draft)
    }
  }

  @Test
  fun emptyCacheNeverTurnsUnconfirmedHistoryIntoReadableMessages() = runTest {
    history.value =
        RepositoryResult.Success(
            OrderChat(
                order.status,
                listOf(ChatMessage("cached-sdk", "owner", "private", now)),
                serverConfirmed = false,
            )
        )
    withModel { model ->
      assertNull(model.uiState.value.chat)
      assertTrue(model.uiState.value.loading)
      advanceTimeBy(OrderChatViewModel.RESPONSE_TIMEOUT_MS)
      runCurrent()
      assertEquals(OrderError.Unknown, model.uiState.value.error)
      assertFalse(model.uiState.value.canSend)
    }
  }

  @Test
  fun reconnectRevalidatesStatusBeforeAllowingANewSend() = runTest {
    withModel { model ->
      model.updateDraft("Kept draft")
      history.value = RepositoryResult.Error(OrderError.Unknown)
      runCurrent()
      assertTrue(model.uiState.value.cached)
      history.value = RepositoryResult.Success(OrderChat(OrderStatus.DELIVERED, emptyList()))
      startChat(model)
      assertFalse(model.uiState.value.cached)
      assertEquals(OrderStatus.DELIVERED, model.uiState.value.chat?.status)
      assertFalse(model.uiState.value.canSend)
      assertEquals("Kept draft", model.uiState.value.draft)
      model.send()
      runCurrent()
      assertTrue(requests.isEmpty())
    }
  }

  @Test
  fun uncertainSendCannotRetryFromCacheAndKeepsItsIdAfterReconnect() = runTest {
    write = { _, _ -> RepositoryResult.Error(OrderError.Unknown) }
    withModel { model ->
      sendDraft(model, "same text")
      val initial = requests.single()
      history.value = RepositoryResult.Error(OrderError.Unknown)
      runCurrent()
      model.send()
      runCurrent()
      assertEquals(1, requests.size)
      history.value = RepositoryResult.Success(OrderChat(order.status, emptyList()))
      startChat(model)
      write = { _, _ -> RepositoryResult.Success(Unit) }
      sendDraft(model)
      assertEquals(listOf(initial, initial), requests)
    }
  }

  @Test
  fun authorizationFailureEvictsHistoryBeforeAnyLaterNetworkFailure() = runTest {
    withModel { model ->
      history.value = RepositoryResult.Error(OrderError.PermissionDenied)
      runCurrent()
      assertNull(model.uiState.value.chat)
      load = { RepositoryResult.Error(OrderError.Unknown) }
      startChat(model)
      assertNull(model.uiState.value.chat)
      assertFalse(model.uiState.value.cached)
    }
  }

  @Test
  fun accountSwitchPermanentlyDiscardsCachedHistoryAndDraft() = runTest {
    withModel { model ->
      model.updateDraft("private draft")
      history.value = RepositoryResult.Error(OrderError.Unknown)
      runCurrent()
      user.value = "another"
      runCurrent()
      user.value = "requester"
      startChat(model)
      assertNull(model.uiState.value.chat)
      assertEquals("", model.uiState.value.draft)
      assertEquals(OrderError.NotAuthenticated, model.uiState.value.error)
    }
  }

  @Test
  fun returningToTheSameEntryRetainsHistoryWhenServerConfirmationTimesOut() = runTest {
    withModel { model ->
      model.updateDraft("saved draft")
      model.stop()
      observe = { flow { awaitCancellation() } }
      startChat(model)
      advanceTimeBy(OrderChatViewModel.RESPONSE_TIMEOUT_MS)
      runCurrent()
      assertTrue(model.uiState.value.cached)
      assertEquals("saved draft", model.uiState.value.draft)
      assertNotNull(model.uiState.value.chat)
      assertFalse(model.uiState.value.canSend)
    }
  }

  @Test
  fun sameSessionAuthenticationFailureDoesNotCloseOtherFeaturesCache() = runTest {
    val cache = SessionCache { user.value }
    val otherKey = SessionCache.key<String>("trip-discovery")
    cache.put(otherKey, "Other confirmed feature", now)
    withModel(cache = cache) { model ->
      history.value = RepositoryResult.Error(OrderError.NotAuthenticated)
      runCurrent()
      assertEquals(OrderError.NotAuthenticated, model.uiState.value.error)
      assertNull(model.uiState.value.chat)
      assertEquals("Other confirmed feature", cache.get(otherKey)?.value)
      assertEquals(now, cache.get(otherKey)?.confirmedAt)
      assertTrue(cache.put(otherKey, "Still usable", now.plusSeconds(1)))
      assertEquals("Still usable", cache.get(otherKey)?.value)
    }
    withModel(cache = cache, online = MutableStateFlow(false)) { assertNull(it.uiState.value.chat) }
  }
}
