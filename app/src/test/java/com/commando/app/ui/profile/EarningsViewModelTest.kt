package com.commando.app.ui.profile

// AI assistance: OpenAI Codex (#571).
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.payments.EarningsStatus
import com.commando.app.data.repository.payments.OrderEarnings
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EarningsViewModelTest {
  @get:Rule val mainDispatcher = MainDispatcherRule()

  @Test
  fun refreshLoadsSettledAmountAndRetainsProviderStatus() = runTest {
    val orders =
        listOf(
            OrderEarnings("sent", 975, EarningsStatus.SENT, Instant.EPOCH),
            OrderEarnings("pending", 525, EarningsStatus.PENDING, Instant.EPOCH),
        )
    val model = EarningsViewModel { orders }
    model.refresh()
    advanceUntilIdle()

    val state = model.uiState.value as EarningsState.Content
    assertEquals(orders, state.orders)
    assertEquals(1500L, state.totalCents)
    assertEquals(525L, state.pendingCents)
  }

  @Test
  fun retryRecoversFromRepositoryFailure() = runTest {
    var unavailable = true
    val model = EarningsViewModel {
      check(!unavailable)
      emptyList()
    }
    model.refresh()
    advanceUntilIdle()
    assertEquals(EarningsState.Unavailable, model.uiState.value)

    unavailable = false
    model.refresh()
    advanceUntilIdle()
    assertEquals(EarningsState.Content(emptyList()), model.uiState.value)
  }

  @Test
  fun overlappingRefreshesShareOneReadAndCancellationDoesNotBlockAnotherRefresh() = runTest {
    val cancelRead = CompletableDeferred<Unit>()
    var loads = 0
    val model = EarningsViewModel {
      if (++loads == 1) {
        cancelRead.await()
        throw CancellationException("Earnings request cancelled")
      }
      emptyList()
    }
    model.refresh()
    model.refresh()
    advanceUntilIdle()
    assertEquals(1, loads)
    cancelRead.complete(Unit)
    advanceUntilIdle()
    assertEquals(EarningsState.Loading, model.uiState.value)
    model.refresh()
    advanceUntilIdle()
    assertEquals(2, loads)
    assertEquals(EarningsState.Content(emptyList()), model.uiState.value)
  }
}
