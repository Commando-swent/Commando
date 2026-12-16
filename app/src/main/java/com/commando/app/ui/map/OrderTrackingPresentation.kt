package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import com.commando.app.R
import com.commando.app.model.CommandoPosition
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.math.ceil
import kotlinx.coroutines.delay

private val LIVE_POSITION_WINDOW = Duration.ofSeconds(30)

/** Presentation shared by the status card, marker and camera; stale fixes fail closed. */
internal data class OrderTrackingPresentation(
    @param:StringRes val message: Int,
    val fix: CommandoPosition? = null,
    val accuracyMeters: Int? = null,
    val canRecenter: Boolean = false,
    val canRetry: Boolean = false,
    val loading: Boolean = false,
)

/** Derives display values from the original capture time, never from the last UI refresh. */
internal fun orderTrackingPresentation(
    state: OrderTrackingState,
    now: Instant,
): OrderTrackingPresentation =
    when (state) {
      OrderTrackingState.Loading ->
          OrderTrackingPresentation(R.string.order_tracking_loading, loading = true)
      OrderTrackingState.Unavailable ->
          OrderTrackingPresentation(R.string.order_tracking_error, canRetry = true)
      is OrderTrackingState.Position -> {
        val fix = state.fix?.takeIf { it.isFresh(now) }
        if (fix == null)
            OrderTrackingPresentation(R.string.order_tracking_unavailable, canRetry = true)
        else {
          val onMap = fix.campusPosition() != null
          OrderTrackingPresentation(
              message =
                  when {
                    !onMap -> R.string.order_tracking_off_map
                    fix.isLive(now) -> R.string.position_status_live
                    else -> R.string.position_status_last_known
                  },
              fix = fix,
              accuracyMeters = ceil(fix.accuracyMeters).toInt(),
              canRecenter = onMap,
          )
        }
      }
    }

internal fun CommandoPosition.isLive(now: Instant): Boolean =
    isFresh(now) && now < capturedAt.plus(LIVE_POSITION_WINDOW)

/** Refresh only at the two moments when the displayed status can change. */
@Composable
internal fun positionStatusTime(
    position: CommandoPosition?,
    clock: Clock = Clock.systemUTC(),
): State<Instant> =
    key(position, clock) {
      produceState(clock.instant()) {
        if (position == null || !position.isFresh(value)) return@produceState
        for (boundary in
            listOf(
                position.capturedAt.plus(LIVE_POSITION_WINDOW),
                position.capturedAt.plus(CommandoPosition.MAX_AGE),
            )) {
          val remaining = Duration.between(clock.instant(), boundary)
          if (remaining > Duration.ZERO) delay(remaining.toMillis() + 1)
          value = clock.instant()
        }
      }
    }
