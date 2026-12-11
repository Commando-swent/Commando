package com.commando.app.ui.navigation

// AI assistance: Claude Code (#557).
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.HandoffDetailsRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.OrderStatus
import com.commando.app.ui.orders.HandoffDetailsViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp")
class HandoffEntryTest {
  @get:Rule val compose = createComposeRule()
  private var text = "Room CE 1 515"
  private val owner =
      object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle
          get() = registry
      }
  private val repository =
      object : HandoffDetailsRepository {
        override suspend fun get(orderId: String): OrderResult<String> =
            RepositoryResult.Success(text)

        override suspend fun save(orderId: String, instructions: String): OrderResult<Unit> =
            RepositoryResult.Success(Unit)
      }

  @Test
  fun returningToTheScreenReadsTheLatestInstructions() {
    owner.registry.currentState = Lifecycle.State.RESUMED
    val model =
        HandoffDetailsViewModel(
            "order",
            repository,
            { "owner" },
            emptyFlow(),
            MutableStateFlow(true),
        )
    compose.setContent {
      CompositionLocalProvider(LocalLifecycleOwner provides owner) {
        HandoffEntry(model, OrderStatus.ACCEPTED, isRequester = false)
      }
    }
    compose.onNodeWithText("Room CE 1 515").assertExists()
    // The requester changes the room while the Commando is in the chat.
    text = "Room BC 410"
    compose.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
    compose.onNodeWithText("Room CE 1 515").assertExists()
    compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
    compose.onNodeWithText("Room BC 410").assertExists()
  }

  @Test
  fun returningFromTheChatReadsTheLatestInstructions() {
    owner.registry.currentState = Lifecycle.State.RESUMED
    val model =
        HandoffDetailsViewModel(
            "order",
            repository,
            { "owner" },
            emptyFlow(),
            MutableStateFlow(true),
        )
    var shown by mutableStateOf(true)
    compose.setContent {
      CompositionLocalProvider(LocalLifecycleOwner provides owner) {
        if (shown) HandoffEntry(model, OrderStatus.ACCEPTED, isRequester = false)
      }
    }
    compose.onNodeWithText("Room CE 1 515").assertExists()
    // Opening the chat stops the screen and removes the card from the composition.
    compose.runOnIdle {
      owner.registry.currentState = Lifecycle.State.CREATED
      shown = false
    }
    text = "Room BC 410"
    compose.runOnIdle {
      owner.registry.currentState = Lifecycle.State.RESUMED
      shown = true
    }
    compose.onNodeWithText("Room BC 410").assertExists()
  }
}
