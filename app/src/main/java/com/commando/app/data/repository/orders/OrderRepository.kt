package com.commando.app.data.repository.orders

// AI assistance: Claude Code (#147, Commando cancellation #401); OpenAI Codex (cancellation
// contract and KDoc).

import com.commando.app.model.Order
import com.commando.app.model.OrderDecision
import com.commando.app.model.OrderDraft
import com.commando.app.model.OrderStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Inject the SAME session-scoped repository into Review, My Orders and Order Details. */
interface OrderRepository {
  /** Observe confirmed requester orders; null means unconfirmed, never an empty list. */
  fun observeMyOrders(): Flow<OrderResult<List<Order>>?> = flow { error("Live orders unsupported") }

  /** Participant-only confirmed order updates; null invalidates unconfirmed cached state. */
  fun observeOrder(orderId: String): Flow<OrderResult<Order>?> = kotlinx.coroutines.flow.emptyFlow()

  /**
   * Derives requester identity from the session; never clears the caller's draft. Returns
   * [OrderError.OwnTrip] when the persisted trip belongs to that requester and
   * [OrderError.TripUnavailable] when the trip no longer accepts new orders or lacks its required
   * counter. Backend ownership restrictions remain authoritative even when UI validation is
   * bypassed.
   *
   * A non-null [intentId] becomes the order ID: retrying with the same ID and data never creates a
   * second order, and the same ID with other data, or another account's, is refused (#620). Callers
   * that must survive an uncertain result keep it with the exact data (docs/offline-writes.md);
   * null picks a new ID.
   */
  suspend fun createOrder(draft: OrderDraft, intentId: String? = null): OrderResult<Order>

  /** A fresh ID for a new order intent, kept by the caller before the first attempt (#620). */
  fun newOrderId(): String = java.util.UUID.randomUUID().toString()

  /**
   * Atomically edits the persisted requester's PENDING order on an open, upcoming trip. Items and
   * commission change with an incremented revision; identity, trip, creation time and status remain
   * immutable. A competing final transition returns AlreadyDecided with the stored order. Retrying
   * the same edit is safe; after an uncertain failure callers may reload by ID to reconcile server
   * state. An ended session returns NotAuthenticated even if the server already committed.
   * Concurrent edits of the same revision cannot overwrite each other: the loser receives
   * AlreadyDecided with the persisted winner. Identical retries are read-only.
   *
   * @param orderId Existing order document ID, never a document path.
   * @param draft Valid replacement items and commission with the original trip ID.
   * @param expectedRevision Required revision displayed when editing began; legacy orders have
   *   revision zero.
   * @return Updated order or a typed failure; totals are derived from the replacement items.
   * @throws kotlinx.coroutines.CancellationException If the caller is cancelled; a committed server
   *   write cannot be undone by cancelling the coroutine.
   */
  suspend fun editOrder(
      orderId: String,
      draft: OrderDraft,
      expectedRevision: Int,
  ): OrderResult<Order>

  /**
   * Current requester's orders, newest first; equal timestamps are ordered by ID. Firestore reports
   * [OrderError.NetworkError] when the snapshot cannot be confirmed, including pending writes.
   */
  suspend fun getMyOrders(): OrderResult<List<Order>>

  /**
   * Allows the requester or authenticated owner of the associated Trip; unrelated users are denied.
   * The Firestore read rejects cached data and pending writes as an unavailable result.
   */
  suspend fun getOrderById(orderId: String): OrderResult<Order>

  /** Owner-only confirmed incoming orders; null means the snapshot is unconfirmed. */
  fun observeOrdersForTrip(tripId: String): Flow<OrderResult<List<Order>>?> =
      kotlinx.coroutines.flow.emptyFlow()

  /**
   * Orders of [tripId] for the authenticated owner of that Trip, newest first; equal timestamps are
   * ordered by ID. Requesters and unrelated users are denied, even for orders they placed.
   * Firestore rejects an unconfirmed snapshot before decoding, so incoming orders and the shopping
   * checklist never render a local overlay as settled server state. An unreachable server is
   * [OrderError.NetworkError].
   */
  suspend fun getOrdersForTrip(tripId: String): OrderResult<List<Order>>

  /**
   * Trip owner only; [expectedRevision] is the revision displayed to the owner. A stale revision
   * returns AlreadyDecided with the latest snapshot before writing. Every caller must supply its
   * displayed revision, including zero for legacy unedited orders. Identical final decisions are
   * read-only; opposite decisions also return AlreadyDecided.
   */
  suspend fun decideOrder(
      orderId: String,
      decision: OrderDecision,
      expectedRevision: Int,
  ): OrderResult<Order>

  /**
   * Trip owner only, excluding self-orders; atomically changes only ACCEPTED to READY_FOR_HANDOFF.
   * Authorization precedes read-only repeats and AlreadyDecided conflicts containing persisted
   * state. Ended sessions cannot receive results; cancellation cannot undo a committed transition.
   * The same transaction requires a confirmed, unrefunded payment matching the order and its stored
   * total, otherwise returns [OrderError.PaymentNotConfirmed] without writing (#420).
   */
  suspend fun markReadyForHandoff(orderId: String): OrderResult<Order>

  /**
   * Cancels an accepted order on behalf of the owner of its trip, when they can no longer fulfil
   * it.
   *
   * Trip owner only, excluding self-orders. Atomically changes only [OrderStatus.ACCEPTED] to
   * [OrderStatus.CANCELLED] and publishes `ORDER_CANCELLED` events to both the requester and
   * persisted trip owner. Their server time is the trusted cancellation time. Authorized CANCELLED
   * repeats return Success without writing; other statuses return [OrderError.AlreadyDecided] with
   * the persisted order. Firestore also records late cancellations atomically in the trip owner's
   * reliability counts. Server rules apply the grace boundary from
   * [com.commando.app.model.isPenaltyFreeCancellation]; missing historical acceptance evidence is
   * penalty-free. A denied write does not classify an order as late: a bounded alternative must
   * independently pass timing, refund and access rules.
   *
   * @param orderId Firestore document ID; blank IDs and document paths are invalid.
   * @return Persisted order or typed failure, including [OrderError.NotAuthenticated] for ended
   *   sessions and [OrderError.PermissionDenied] for requesters and unrelated users.
   */
  suspend fun cancelAcceptedOrder(orderId: String): OrderResult<Order>

  /** Closes a due, definitively unpaid order as its owner and returns the persisted result. */
  suspend fun expireUnpaidOrder(orderId: String): OrderResult<Order>

  /**
   * Cancels the authenticated requester's pending order without deleting its history.
   *
   * Authorizes the persisted requester. Only [OrderStatus.PENDING] changes to
   * [OrderStatus.CANCELLED]; other fields stay immutable. Repeats succeed without writing;
   * conflicts return [OrderError.AlreadyDecided] with the persisted winner.
   *
   * @param orderId Firestore document ID; blank IDs and document paths are invalid.
   * @return Persisted order or typed failure, including [OrderError.NotAuthenticated] for ended
   *   sessions and [OrderError.PermissionDenied] for other users. Retry uncertain commits by ID.
   * @throws kotlinx.coroutines.CancellationException When the calling coroutine is cancelled.
   *   Cancelling the coroutine cannot undo a server commit.
   */
  suspend fun cancelOrder(orderId: String): OrderResult<Order>

  /**
   * Authenticated requester only; atomically changes READY_FOR_HANDOFF to DELIVERED, preserving
   * every other field. Authorized repeats at DELIVERED return Success without writing; other
   * statuses return AlreadyDecided with the persisted order. Authorization precedes both outcomes.
   * Firestore increments the trip owner's completed reliability count in the same transaction;
   * repeated confirmation does not increment it again. Customer-star ratings remain separate.
   */
  suspend fun confirmReceipt(orderId: String): OrderResult<Order>
}

/** Shared list order of every order query. */
internal val NEWEST_ORDER_FIRST: Comparator<Order> =
    compareByDescending<Order> { it.createdAt }.thenBy { it.id }

/** The two requester-visible decision targets; authorization remains in the repository. */
internal fun OrderDecision.targetStatus(): OrderStatus =
    when (this) {
      OrderDecision.ACCEPT -> OrderStatus.ACCEPTED
      OrderDecision.REJECT -> OrderStatus.REJECTED
    }
