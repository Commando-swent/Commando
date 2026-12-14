package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Observes the selected order while the screen is resumed and clears its fix when it pauses. */
@Composable
internal fun rememberResumedOrderTracking(model: OrderTrackingViewModel): OrderTrackingState {
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  DisposableEffect(model, lifecycle) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) model.start()
      else if (event == Lifecycle.Event.ON_PAUSE) model.stop()
    }
    lifecycle.addObserver(observer)
    onDispose {
      lifecycle.removeObserver(observer)
      model.stop()
    }
  }
  return model.uiState.collectAsState().value
}

/** Stable selectors for the selected-order map. */
object OrderTrackingTestTags {
  const val MARKER = "order_tracking_marker"
}
