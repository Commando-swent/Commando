package com.commando.app.ui.orders

// AI assistance: OpenAI Codex.
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class OrderProblemViewModelTest {
  @get:Rule val main = MainDispatcherRule()
  private var writes = 0
  private var user: String? = "owner"
  private val sessions = MutableSharedFlow<String?>()
  private val online = MutableStateFlow(true)
  private val repository =
      object : OrderProblemRepository {
        override fun observe(orderId: String) = flowOf(OrderResult.Success<OrderProblem?>(null))

        override suspend fun report(
            orderId: String,
            type: ProblemType,
            description: String,
        ): OrderResult<Unit> {
          writes++
          return OrderResult.Success(Unit)
        }
      }

  private fun model() = OrderProblemViewModel("order", repository, { user }, sessions, online)

  @Test
  fun offlineCannotSubmit() = runTest {
    val vm = model()
    advanceUntilIdle()
    online.value = false
    advanceUntilIdle()
    vm.report(ProblemType.NO_SHOW, "Nobody here")
    advanceUntilIdle()
    assertEquals(0, writes)
  }

  @Test
  fun accountChangeDiscardsTheReportAndPreventsWrites() = runTest {
    val vm = model()
    advanceUntilIdle()
    user = "other"
    sessions.emit(user)
    advanceUntilIdle()
    vm.report(ProblemType.OTHER, "Issue")
    advanceUntilIdle()
    assertEquals(ProblemState(), vm.state.value)
    assertEquals(0, writes)
  }
}
