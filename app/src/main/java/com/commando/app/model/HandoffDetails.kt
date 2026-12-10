package com.commando.app.model

// AI assistance: Claude Code (#557).

/** Mirrors the limit in firestore.rules (`orders/{orderId}/handoff/details`); change both. */
const val MAX_HANDOFF_INSTRUCTIONS_LENGTH = 200

/** Orders whose participants can read private handoff instructions, and the requester edit them. */
val OrderStatus.sharesHandoffDetails: Boolean
  get() = this == OrderStatus.ACCEPTED || this == OrderStatus.READY_FOR_HANDOFF
