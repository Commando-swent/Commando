package com.commando.app.data.repository.location

// AI assistance: OpenAI Codex; Claude Code for PositionUnavailableException (#463).
import com.commando.app.model.CommandoPosition
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest

/**
 * The network failed or timed out. Nothing was queued, but a timed-out write may still have been
 * applied; publishing again only replaces it with a fresher position, so retrying later is safe.
 */
class PositionUnavailableException : Exception()

/** One shared position per commando; consumers must cancel observation when their session ends. */
interface CommandoPositionRepository {
  /**
   * Replaces the owner's position for owned eligible [tripId]; offline:
   * [PositionUnavailableException].
   */
  suspend fun publish(tripId: String, position: CommandoPosition)

  /**
   * Explicit per-publication discovery opt-in; ordinary publish remains private to active orders.
   */
  suspend fun publishForDiscovery(tripId: String, position: CommandoPosition) {
    error("Discovery publication unsupported")
  }

  /**
   * Observes only explicitly discoverable positions on this eligible trip. Null means unavailable,
   * including revoked discovery access; transport and session failures terminate the flow.
   */
  fun observeDiscovery(ownerId: String, tripId: String): Flow<CommandoPosition?> = flow {
    error("Discovery observation unsupported")
  }

  /** Deletes the owner's position; call and await before signing out while still authenticated. */
  suspend fun stopSharing()

  /**
   * Observes one owner, never a collection scan. Supply an active [orderId] for requester tracking.
   * Null means absent/unconfirmed/expired; authorization and transport failures terminate the flow.
   */
  fun observe(ownerId: String, orderId: String? = null): Flow<CommandoPosition?>
}

/** Expires an unchanged snapshot too; a quiet stream must not leave a stale marker visible. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun Flow<CommandoPosition?>.freshPositions(clock: Clock): Flow<CommandoPosition?> =
    transformLatest { position ->
      val now = clock.instant()
      val fresh = position?.takeIf { it.isFresh(now) }
      emit(fresh)
      if (fresh != null) {
        delay(Duration.between(now, fresh.capturedAt.plus(CommandoPosition.MAX_AGE)).toMillis())
        emit(null)
      }
    }
