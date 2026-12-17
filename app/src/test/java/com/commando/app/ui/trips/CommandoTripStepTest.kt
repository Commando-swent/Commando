package com.commando.app.ui.trips

// AI assistance: Claude Code.
import com.commando.app.data.repository.orders.DeliveryStage
import com.commando.app.model.TripStatus
import com.commando.app.model.TripTransition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandoTripStepTest {
  @Test
  fun tripStatusSetsOpenAndDone() {
    assertEquals(CommandoTripStep.OPEN, commandoTripStep(TripStatus.PUBLISHED, emptyList()))
    assertEquals(CommandoTripStep.DONE, commandoTripStep(TripStatus.COMPLETED, emptyList()))
    assertEquals(CommandoTripStep.DONE, commandoTripStep(TripStatus.CANCELLED, emptyList()))
  }

  @Test
  fun inProgressFollowsTheLeastAdvancedOrder() {
    val stages = listOf(DeliveryStage.ARRIVED, DeliveryStage.ON_THE_WAY)
    assertEquals(CommandoTripStep.ON_THE_WAY, commandoTripStep(TripStatus.IN_PROGRESS, stages))
    assertEquals(
        CommandoTripStep.SHOPPING,
        commandoTripStep(TripStatus.IN_PROGRESS, listOf(null, DeliveryStage.ARRIVED)),
    )
    assertEquals(
        CommandoTripStep.ARRIVED,
        commandoTripStep(TripStatus.IN_PROGRESS, listOf(DeliveryStage.ARRIVED)),
    )
  }

  @Test
  fun delayedOrdersKeepThePreviousStep() {
    val delayed = listOf(DeliveryStage.DELAYED, DeliveryStage.DELAYED)
    assertEquals(
        CommandoTripStep.ON_THE_WAY,
        commandoTripStep(TripStatus.IN_PROGRESS, delayed, CommandoTripStep.ON_THE_WAY),
    )
    assertEquals(
        CommandoTripStep.ARRIVED,
        commandoTripStep(
            TripStatus.IN_PROGRESS,
            listOf(DeliveryStage.DELAYED, DeliveryStage.ARRIVED),
            CommandoTripStep.SHOPPING,
        ),
    )
  }

  @Test
  fun eachStepHasOneNextAction() {
    assertEquals(
        CommandoTripAction.Transition(TripTransition.CLOSE),
        CommandoTripStep.OPEN.nextAction,
    )
    assertEquals(
        CommandoTripAction.Deliver(DeliveryStage.ON_THE_WAY),
        CommandoTripStep.SHOPPING.nextAction,
    )
    assertEquals(
        CommandoTripAction.Deliver(DeliveryStage.ARRIVED),
        CommandoTripStep.ON_THE_WAY.nextAction,
    )
    assertEquals(
        CommandoTripAction.Transition(TripTransition.COMPLETE),
        CommandoTripStep.ARRIVED.nextAction,
    )
    assertNull(CommandoTripStep.DONE.nextAction)
  }

  @Test
  fun delayCanBeReportedOnlyBeforeArriving() {
    assertTrue(CommandoTripStep.SHOPPING.canReportDelay)
    assertTrue(CommandoTripStep.ON_THE_WAY.canReportDelay)
    assertFalse(CommandoTripStep.OPEN.canReportDelay)
    assertFalse(CommandoTripStep.ARRIVED.canReportDelay)
    assertFalse(CommandoTripStep.DONE.canReportDelay)
  }

  @Test
  fun completingNeedsSettledOrders() {
    val arrived = OwnerTripProgressState(CommandoTripStep.ARRIVED, online = true)
    assertFalse(arrived.canAdvance)
    assertTrue(arrived.copy(canComplete = true).canAdvance)
    assertFalse(arrived.copy(canComplete = true, busy = true).canAdvance)
    assertFalse(OwnerTripProgressState(CommandoTripStep.SHOPPING).canAdvance)
    assertFalse(OwnerTripProgressState(CommandoTripStep.DONE, online = true).canAdvance)
  }

  @Test
  fun delayOnlyAppliesToOrdersThatAreStillUnderway() {
    assertTrue(canAdvanceDelivery(DeliveryStage.SHOPPING, DeliveryStage.DELAYED))
    assertFalse(canAdvanceDelivery(DeliveryStage.ARRIVED, DeliveryStage.DELAYED))
    assertFalse(canAdvanceDelivery(DeliveryStage.DELAYED, DeliveryStage.DELAYED))
  }
}
