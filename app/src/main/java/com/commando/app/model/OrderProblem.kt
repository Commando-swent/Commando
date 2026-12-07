package com.commando.app.model

// AI assistance: OpenAI Codex; Claude Code moved the problem model here after review.

/** Longest description a participant may send; mirrored by the `reportOrderProblem` callable. */
const val MAX_PROBLEM_DESCRIPTION_LENGTH = 500

/** Orders a participant may still report: accepted and not yet delivered or closed. */
val REPORTABLE_ORDER_STATUSES = setOf(OrderStatus.ACCEPTED, OrderStatus.READY_FOR_HANDOFF)

/** One stable participant-visible reference per order, resolved only by trusted evidence. */
data class OrderProblem(
    val reference: String,
    val type: ProblemType,
    val description: String,
    val resolved: Boolean,
)

/** Kind of problem a participant reports; stored by name in `orderProblems/{orderId}`. */
enum class ProblemType {
  /** Some purchased items were not handed over. */
  MISSING_ITEMS,
  /** The other participant did not come to the handoff. */
  NO_SHOW,
  /** Any other problem, explained in the description. */
  OTHER,
}
