package com.commando.app.data.repository.chat

// AI assistance: OpenAI Codex.
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.*
import com.commando.app.model.CHAT_WINDOW_SIZE
import com.commando.app.model.ChatMessage
import com.commando.app.model.OrderChat
import com.commando.app.model.OrderStatus
import java.time.Clock
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Trusted fake order context, supplied from test/development fixtures rather than chat input. */
data class FakeChatOrder(
    val requesterId: String,
    val ownerId: String,
    val status: OrderStatus,
    val tripStatus: TripStatus = TripStatus.PUBLISHED,
    val expiredUnpaid: Boolean = false,
)

/** Share one store between participants; updating orders also updates live send eligibility. */
class FakeOrderChatStore(val orders: StateFlow<Map<String, FakeChatOrder>>) {
  private val _messages = MutableStateFlow<Map<String, List<ChatMessage>>>(emptyMap())
  internal val messages = _messages.asStateFlow()

  internal fun append(orderId: String, message: ChatMessage) {
    _messages.value = _messages.value + (orderId to (_messages.value[orderId].orEmpty() + message))
  }

  internal fun respond(orderId: String, message: ChatMessage) {
    _messages.value =
        _messages.value +
            (orderId to
                _messages.value.getValue(orderId).map { if (it.id == message.id) message else it })
  }

  internal val mutex = Mutex()
}

/** Shared fake with the production participant, status, validation and retry contract. */
class FakeOrderChatRepository(
    private val store: FakeOrderChatStore,
    private val currentUserId: StateFlow<String?>,
    private val clock: Clock = Clock.systemUTC(),
) : OrderChatRepository {
  override suspend fun sendMessage(
      orderId: String,
      messageId: String,
      text: String,
  ): OrderResult<Unit> = send(orderId, messageId, text, null)

  override suspend fun sendDelayNotice(orderId: String, messageId: String, minutes: Int) =
      send(orderId, messageId, CHAT_DELAY_FALLBACK, minutes)

  override suspend fun proposeMeetup(orderId: String, messageId: String, proposal: MeetupProposal) =
      send(orderId, messageId, CHAT_MEETUP_FALLBACK, null, proposal)

  override suspend fun respondToMeetup(
      orderId: String,
      messageId: String,
      response: MeetupResponse,
  ): OrderResult<Unit> =
      store.mutex.withLock {
        val uid = currentUserId.value ?: return RepositoryResult.Error(OrderError.NotAuthenticated)
        if (
            !orderId.isDocumentId() ||
                !messageId.isDocumentId() ||
                response == MeetupResponse.PENDING
        )
            return RepositoryResult.Error(OrderError.InvalidData)
        val order =
            store.orders.value[orderId] ?: return RepositoryResult.Error(OrderError.NotFound)
        if (order.requesterId != uid) return RepositoryResult.Error(OrderError.PermissionDenied)
        val message =
            store.messages.value[orderId]?.find { it.id == messageId }
                ?: return RepositoryResult.Error(OrderError.NotFound)
        if (message.senderId == uid) return RepositoryResult.Error(OrderError.PermissionDenied)
        val meetup = message.meetup ?: return RepositoryResult.Error(OrderError.InvalidData)
        if (meetup.response == response) return RepositoryResult.Success(Unit)
        if (meetup.response != MeetupResponse.PENDING)
            return RepositoryResult.Error(OrderError.InvalidData)
        if (
            !order.status.canSendChat ||
                !order.tripStatus.canReportDelay ||
                !meetup.at.isAfter(clock.instant())
        )
            return RepositoryResult.Error(OrderError.PermissionDenied)
        store.respond(
            orderId,
            message.copy(meetup = meetup.copy(response = response, respondedAt = clock.instant())),
        )
        RepositoryResult.Success(Unit)
      }

  private suspend fun send(
      orderId: String,
      messageId: String,
      text: String,
      delay: Int?,
      meetup: MeetupProposal? = null,
  ): OrderResult<Unit> =
      store.mutex.withLock {
        val uid =
            currentUserId.value?.takeIf { it.isDocumentId() }
                ?: return RepositoryResult.Error(OrderError.NotAuthenticated)
        if (
            !orderId.isDocumentId() ||
                !messageId.isDocumentId() ||
                !isValidChatPayload(text, delay, meetup)
        )
            return RepositoryResult.Error(OrderError.InvalidData)
        val accessError = access(orderId, uid)
        if (accessError != null) return RepositoryResult.Error(accessError)
        val messages = store.messages.value[orderId].orEmpty()
        val previous = messages.find { it.id == messageId }
        when {
          previous != null &&
              (previous.senderId != uid ||
                  previous.text != text ||
                  previous.delayMinutes != delay ||
                  previous.meetup?.copy(response = MeetupResponse.PENDING, respondedAt = null) !=
                      meetup) -> RepositoryResult.Error(OrderError.InvalidData)
          previous != null -> RepositoryResult.Success(Unit)
          meetup != null && !meetup.isFuturePending(clock.instant()) ->
              RepositoryResult.Error(OrderError.InvalidData)
          (delay != null || meetup != null) &&
              store.orders.value.getValue(orderId).let {
                it.ownerId != uid || !it.tripStatus.canReportDelay
              } -> RepositoryResult.Error(OrderError.PermissionDenied)
          !store.orders.value.getValue(orderId).status.canSendChat ->
              RepositoryResult.Error(OrderError.PermissionDenied)
          else -> {
            store.append(orderId, ChatMessage(messageId, uid, text, clock.instant(), delay, meetup))
            RepositoryResult.Success(Unit)
          }
        }
      }

  override fun observeChat(orderId: String): Flow<OrderResult<OrderChat>> = flow {
    val uid = currentUserId.value?.takeIf { it.isDocumentId() }
    emitAll(
        combine(store.orders, store.messages, currentUserId) { orders, messages, sessionUid ->
              val error =
                  when {
                    uid == null || sessionUid != uid -> OrderError.NotAuthenticated
                    !orderId.isDocumentId() -> OrderError.InvalidData
                    else -> access(orderId, uid)
                  }
              if (error != null) RepositoryResult.Error(error)
              else
                  RepositoryResult.Success(
                      OrderChat(
                          orders.getValue(orderId).status,
                          messages[orderId]
                              .orEmpty()
                              .sortedWith(compareBy<ChatMessage> { it.createdAt }.thenBy { it.id })
                              .takeLast(CHAT_WINDOW_SIZE.toInt()),
                          expiredUnpaid = orders.getValue(orderId).expiredUnpaid,
                      )
                  )
            }
            .transformWhile {
              emit(it)
              it is RepositoryResult.Success
            }
    )
  }

  private fun access(orderId: String, uid: String): OrderError? {
    val order = store.orders.value[orderId] ?: return OrderError.NotFound
    return if (
        order.status == OrderStatus.PENDING || (uid != order.requesterId && uid != order.ownerId)
    )
        OrderError.PermissionDenied
    else null
  }
}
