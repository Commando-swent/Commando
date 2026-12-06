package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Scripted boundary, not an emulator E2E test.
import androidx.lifecycle.SavedStateHandle
import com.commando.app.MainDispatcherRule
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderNegotiationRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.OfferStatus
import com.commando.app.model.OrderDecision
import com.commando.app.model.OrderNegotiation
import com.commando.app.model.OrderOffer
import com.commando.app.model.OrderStatus
import com.commando.app.model.OrderTerms
import java.time.Clock
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal abstract class NegotiationViewModelTestBase {
  @get:Rule val main = MainDispatcherRule()
  protected val initial = NegotiationFixture.snapshot
  protected val terms = NegotiationFixture.terms.copy(feeCents = 450, location = "Esplanade")
  protected val counter = initial.copy(offer = OrderOffer(1, initial.trip.ownerId, terms))
  protected val agreed =
      counter.copy(
          status = OfferStatus.AGREED,
          order =
              initial.order.copy(status = OrderStatus.ACCEPTED, commissionCents = terms.feeCents),
      )
  protected var user: String? = initial.trip.ownerId
  protected val sessions = MutableSharedFlow<String?>()
  protected val online = MutableStateFlow(true)
  protected val saved = SavedStateHandle()
  protected var identity: (() -> String?)? = null
  protected val confirmed = mutableListOf<OrderNegotiation>()
  protected val writes = mutableListOf<PendingNegotiation>()
  protected var reads = 0
  protected var read: suspend () -> OrderResult<OrderNegotiation> = {
    RepositoryResult.Success(initial)
  }
  protected var write: suspend () -> OrderResult<OrderNegotiation> = {
    RepositoryResult.Success(counter)
  }
  protected val repository =
      object : OrderNegotiationRepository {
        override suspend fun get(orderId: String): OrderResult<OrderNegotiation> {
          assertEquals(initial.order.id, orderId)
          reads++
          return read()
        }

        override suspend fun propose(
            orderId: String,
            operationId: String,
            expectedRevision: Int,
            terms: OrderTerms,
        ): OrderResult<OrderNegotiation> {
          assertEquals(initial.order.id, orderId)
          writes += PendingNegotiation(operationId, expectedRevision, terms)
          return write()
        }

        override suspend fun respond(
            orderId: String,
            operationId: String,
            expectedRevision: Int,
            decision: OrderDecision,
        ): OrderResult<OrderNegotiation> {
          assertEquals(initial.order.id, orderId)
          writes += PendingNegotiation(operationId, expectedRevision, decision = decision)
          return write()
        }
      }

  protected fun model() =
      OrderNegotiationViewModel(
          initial.order.id,
          { scoped ->
            identity = scoped
            repository
          },
          { user },
          saved,
          online,
          sessions,
          Clock.fixed(NegotiationFixture.now, ZoneOffset.UTC),
          confirmed::add,
      )

  protected fun content(vm: OrderNegotiationViewModel) =
      vm.uiState.value as OrderNegotiationState.Content

  protected fun TestScope.loaded() = model().also { advanceUntilIdle() }
}
