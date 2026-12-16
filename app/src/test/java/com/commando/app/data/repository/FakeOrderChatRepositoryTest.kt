package com.commando.app.data.repository

// AI assistance: OpenAI Codex.
import com.commando.app.data.repository.chat.FakeChatOrder
import com.commando.app.data.repository.chat.FakeOrderChatRepository
import com.commando.app.data.repository.chat.FakeOrderChatStore
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.*
import com.commando.app.model.CHAT_WINDOW_SIZE
import com.commando.app.model.MAX_CHAT_TEXT_LENGTH
import com.commando.app.model.OrderChat
import com.commando.app.model.OrderStatus
import com.commando.app.model.isValidChatText
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class FakeOrderChatRepositoryTest {
  private val sent = RepositoryResult.Success(Unit)
  private val uid = MutableStateFlow<String?>("requester")
  private val orders =
      MutableStateFlow(mapOf("order" to FakeChatOrder("requester", "owner", OrderStatus.ACCEPTED)))
  private val store = FakeOrderChatStore(orders)
  private val repo = FakeOrderChatRepository(store, uid, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))

  @Test
  fun validationAuthorizationAndRetryParity() = runTest {
    assertTrue("😀".repeat(MAX_CHAT_TEXT_LENGTH / 2).isValidChatText())
    for (text in
        listOf(
            "",
            " \n\t\u00a0\u001c",
            "x".repeat(MAX_CHAT_TEXT_LENGTH + 1),
            "😀".repeat(MAX_CHAT_TEXT_LENGTH / 2 + 1),
        )) {
      assertFalse(text.isValidChatText())
      assertEquals(
          RepositoryResult.Error(OrderError.InvalidData),
          repo.sendMessage("order", "id", text),
      )
    }
    for (id in listOf("", ".", "..", "path/id")) {
      assertEquals(
          RepositoryResult.Error(OrderError.InvalidData),
          repo.sendMessage(id, "id", "text"),
      )
      assertEquals(
          RepositoryResult.Error(OrderError.InvalidData),
          repo.sendMessage("order", id, "text"),
      )
      assertEquals(RepositoryResult.Error(OrderError.InvalidData), repo.observeChat(id).first())
    }
    assertEquals(
        RepositoryResult.Error(OrderError.NotFound),
        repo.sendMessage("missing", "id", "text"),
    )
    assertEquals(RepositoryResult.Error(OrderError.NotFound), repo.observeChat("missing").first())
    assertEquals(sent, repo.sendMessage("order", "id", "text"))
    assertFailure(OrderError.InvalidData, repo.sendMessage("order", "id", "changed"))
    for (status in OrderStatus.entries) {
      orders.value = mapOf("order" to orders.value.getValue("order").copy(status = status))
      assertEquals(
          if (status == OrderStatus.PENDING) RepositoryResult.Error(OrderError.PermissionDenied)
          else sent,
          repo.sendMessage("order", "id", "text"),
      )
      val expected =
          if (status.canSendChat) sent else RepositoryResult.Error(OrderError.PermissionDenied)
      assertEquals(expected, repo.sendMessage("order", status.name, "text"))
    }
    uid.value = "owner"
    assertEquals(
        RepositoryResult.Error(OrderError.InvalidData),
        repo.sendMessage("order", "id", "text"),
    )
    uid.value = "outsider"
    assertFailure(OrderError.PermissionDenied, repo.sendMessage("order", "new", "text"))
    assertEquals(
        RepositoryResult.Error(OrderError.PermissionDenied),
        repo.observeChat("order").first(),
    )
    for (user in listOf(null, "")) {
      uid.value = user
      assertFailure(OrderError.NotAuthenticated, repo.sendMessage("order", "new", "text"))
      assertFailure(OrderError.NotAuthenticated, repo.observeChat("order").first())
    }
  }

  @Test
  fun expiryReachesTheLiveChatLikeFirestore() = runTest {
    orders.value =
        mapOf(
            "order" to
                orders.value
                    .getValue("order")
                    .copy(status = OrderStatus.CANCELLED, expiredUnpaid = true)
        )
    assertTrue((repo.observeChat("order").first() as RepositoryResult.Success).data.expiredUnpaid)
  }

  @Test
  fun sharedLiveWindowStableOrderingAndSessionTermination() = runTest {
    val owner = FakeOrderChatRepository(store, MutableStateFlow("owner"))
    assertEquals(
        RepositoryResult.Success(OrderChat(OrderStatus.ACCEPTED, emptyList())),
        owner.observeChat("order").first(),
    )
    val ended = async { repo.observeChat("order").first { it is RepositoryResult.Error } }
    testScheduler.runCurrent()
    for (index in 0..CHAT_WINDOW_SIZE.toInt()) {
      assertEquals(
          sent,
          repo.sendMessage("order", index.toString().padStart(3, '0'), "text"),
      )
    }
    val chat = (owner.observeChat("order").first() as RepositoryResult.Success).data
    assertEquals(CHAT_WINDOW_SIZE.toInt(), chat.messages.size)
    assertEquals("001", chat.messages.first().id)
    uid.value = "owner"
    assertEquals(RepositoryResult.Error(OrderError.NotAuthenticated), ended.await())
    orders.value =
        mapOf("order" to orders.value.getValue("order").copy(status = OrderStatus.PENDING))
    assertEquals(
        RepositoryResult.Error(OrderError.PermissionDenied),
        owner.observeChat("order").first(),
    )
  }

  private val ownerRepo = FakeOrderChatRepository(store, MutableStateFlow("owner"))

  @Test
  fun requesterCannotReportDelay() = runTest {
    assertFailure(OrderError.PermissionDenied, repo.sendDelayNotice("order", "delay", 10))
  }

  @Test
  fun delayPayloadRejectsInvalidDurationsAndMixedText() = runTest {
    for (minutes in listOf(0, -1, MAX_CHAT_DELAY_MINUTES + 1)) {
      assertFailure(OrderError.InvalidData, ownerRepo.sendDelayNotice("order", "delay", minutes))
    }
    assertFalse(isValidChatPayload("ambiguous", 10))
  }

  @Test
  fun ownerDelayIsVisibleToRequesterWithCanonicalPayload() = runTest {
    assertEquals(sent, ownerRepo.sendDelayNotice("order", "delay", MAX_CHAT_DELAY_MINUTES))
    val message =
        (repo.observeChat("order").first() as RepositoryResult.Success).data.messages.single()
    assertEquals(MAX_CHAT_DELAY_MINUTES, message.delayMinutes)
    assertEquals(CHAT_DELAY_FALLBACK, message.text)
  }

  @Test
  fun messageIdentityCannotChangeDurationOrKind() = runTest {
    assertEquals(sent, ownerRepo.sendDelayNotice("order", "delay", MAX_CHAT_DELAY_MINUTES))
    assertFailure(OrderError.InvalidData, ownerRepo.sendDelayNotice("order", "delay", 1))
    assertFailure(OrderError.InvalidData, ownerRepo.sendMessage("order", "delay", "text"))
  }

  @Test
  fun committedDelayRetriesNeverAppendAnotherMessageAfterTerminalTransitions() = runTest {
    assertEquals(sent, ownerRepo.sendDelayNotice("order", "delay", MAX_CHAT_DELAY_MINUTES))
    for (status in OrderStatus.entries.filter { it != OrderStatus.PENDING }) {
      orders.value = mapOf("order" to orders.value.getValue("order").copy(status = status))
      assertEquals(sent, ownerRepo.sendDelayNotice("order", "delay", MAX_CHAT_DELAY_MINUTES))
    }
    assertEquals(
        1,
        (repo.observeChat("order").first() as RepositoryResult.Success).data.messages.size,
    )
  }

  @Test
  fun newDelayNoticesFollowOrderLifecycle() = runTest {
    for (status in OrderStatus.entries) {
      orders.value = mapOf("order" to orders.value.getValue("order").copy(status = status))
      assertEquals(
          if (status.canSendChat) sent else RepositoryResult.Error(OrderError.PermissionDenied),
          ownerRepo.sendDelayNotice("order", status.name, 1),
      )
    }
  }

  @Test
  fun delayNoticesRequireAnActiveTripButCommittedRetriesRemainReadOnly() = runTest {
    for (status in TripStatus.entries) {
      orders.value = mapOf("order" to orders.value.getValue("order").copy(tripStatus = status))
      assertEquals(
          if (status.canReportDelay) sent else RepositoryResult.Error(OrderError.PermissionDenied),
          ownerRepo.sendDelayNotice("order", status.name, 10),
      )
      assertEquals(sent, ownerRepo.sendMessage("order", "text-${status.name}", "hello"))
      if (!status.canReportDelay)
          assertEquals(sent, ownerRepo.sendDelayNotice("order", TripStatus.PUBLISHED.name, 10))
    }
  }

  private fun assertFailure(error: OrderError, result: OrderResult<*>) =
      assertEquals(RepositoryResult.Error(error), result)
}
