package com.commando.app.ui.trips

// AI assistance: Claude Code.
import com.commando.app.data.repository.orders.DeliveryStage
import com.commando.app.model.TripStatus
import com.commando.app.model.TripTransition

/** Where a Commando is in their own trip, as shown by the stepper and the next-action button. */
enum class CommandoTripStep {
  /** Published, still taking orders. */
  OPEN,
  /** Closed to new orders; the Commando is in the store. */
  SHOPPING,
  /** Left the store with the orders. */
  ON_THE_WAY,
  /** At the handoff point, handing orders over. */
  ARRIVED,
  /** Completed or cancelled. */
  DONE,
}

/** The single write the next-action button performs from a [CommandoTripStep]. */
sealed interface CommandoTripAction {
  /** Changes the trip itself ([TripTransition.CLOSE] or [TripTransition.COMPLETE]). */
  data class Transition(val transition: TripTransition) : CommandoTripAction

  /** Moves the active orders that still need to reach [stage]. */
  data class Deliver(val stage: DeliveryStage) : CommandoTripAction
}

/**
 * Step of a trip from its [status] and the confirmed delivery [stages] of its active orders.
 *
 * The least advanced order sets the step, so the next tap also moves the orders left behind. A
 * missing stage counts as shopping. [DeliveryStage.DELAYED] says nothing about where the Commando
 * is, so delayed orders are ignored and, when every order is delayed, [beforeDelay] is kept.
 */
fun commandoTripStep(
    status: TripStatus,
    stages: Collection<DeliveryStage?>,
    beforeDelay: CommandoTripStep = CommandoTripStep.SHOPPING,
): CommandoTripStep =
    when (status) {
      TripStatus.PUBLISHED -> CommandoTripStep.OPEN
      TripStatus.COMPLETED,
      TripStatus.CANCELLED -> CommandoTripStep.DONE
      TripStatus.IN_PROGRESS -> {
        val known = stages.filter { it != DeliveryStage.DELAYED }
        if (stages.isNotEmpty() && known.isEmpty()) beforeDelay
        else
            known.minOfOrNull { it.step.ordinal }?.let { CommandoTripStep.entries[it] }
                ?: CommandoTripStep.SHOPPING
      }
    }

/** The write that moves the trip past this step; null once the trip is done. */
val CommandoTripStep.nextAction: CommandoTripAction?
  get() =
      when (this) {
        CommandoTripStep.OPEN -> CommandoTripAction.Transition(TripTransition.CLOSE)
        CommandoTripStep.SHOPPING -> CommandoTripAction.Deliver(DeliveryStage.ON_THE_WAY)
        CommandoTripStep.ON_THE_WAY -> CommandoTripAction.Deliver(DeliveryStage.ARRIVED)
        CommandoTripStep.ARRIVED -> CommandoTripAction.Transition(TripTransition.COMPLETE)
        CommandoTripStep.DONE -> null
      }

/** True while the Commando may tell requesters that they are late. */
val CommandoTripStep.canReportDelay: Boolean
  get() = this == CommandoTripStep.SHOPPING || this == CommandoTripStep.ON_THE_WAY

private val DeliveryStage?.step: CommandoTripStep
  get() =
      when (this) {
        DeliveryStage.ON_THE_WAY -> CommandoTripStep.ON_THE_WAY
        DeliveryStage.ARRIVED -> CommandoTripStep.ARRIVED
        DeliveryStage.SHOPPING,
        DeliveryStage.DELAYED,
        null -> CommandoTripStep.SHOPPING
      }

/** A late order can catch up independently of orders already at the handoff point. */
internal fun canAdvanceDelivery(confirmed: DeliveryStage?, target: DeliveryStage): Boolean =
    if (target == DeliveryStage.DELAYED)
        confirmed != DeliveryStage.ARRIVED && confirmed != DeliveryStage.DELAYED
    else confirmed.step < target.step
