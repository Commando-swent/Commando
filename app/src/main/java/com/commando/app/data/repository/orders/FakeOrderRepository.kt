package com.commando.app.data.repository.orders

// AI assistance: OpenAI Codex (requester cancellation, pending-order editing and live feeds).
// AI assistance: Claude Code for the trip-owner query (#147).
// AI assistance: Claude Code for refusing orders on non-published trips (#233) and Commando
// cancellation of accepted orders (#401).
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.field
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.Order
import com.commando.app.model.OrderDecision
import com.commando.app.model.OrderDraft
import com.commando.app.model.OrderStatus
import com.commando.app.model.PaymentStatus
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.model.authorizesHandoff
import com.commando.app.model.matchesOrder
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Shares orders within one instance only; never persists data or enforces Firebase security. Inject
 * the shared [tripRepository] to enable owner reads and reject self-orders during creation. Without
 * that lookup, creation retains standalone fixture behavior and owner reads are denied. Handoff
 * reads [paymentRepository] as the current user, like production; without it, every order is
 * unpaid.
 */
class FakeOrderRepository(
    private val currentUserId: () -> String?,
    initialOrders: List<Order> = emptyList(),
    private val now: () -> Instant = Instant::now,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val tripRepository: TripRepository? = null,
    private val paymentRepository: PaymentRepository? = null,
) : OrderRepository {
  private val changes = MutableStateFlow(0L)

  override fun observeMyOrders() = flow {
    val uid = currentUserId()
    emitAll(
        changes.map {
          if (uid == null || currentUserId() != uid)
              RepositoryResult.Error(OrderError.NotAuthenticated)
          else getMyOrders()
        }
    )
  }

  override fun observeOrder(orderId: String) = flow {
    val uid = currentUserId()
    emitAll(
        changes.map {
          if (uid == null || currentUserId() != uid)
              RepositoryResult.Error(OrderError.NotAuthenticated)
          else getOrderById(orderId)
        }
    )
  }

  private val mutex = Mutex()
  private val orders = linkedMapOf<String, Order>()

  /** Deterministic failure injection: authenticated operations fail before accessing storage. */
  @Volatile
  var forcedError: OrderError? = null
    set(value) {
      field = value
      changes.value += 1
    }

  init {
    initialOrders.forEach { order ->
      require(order.id.isNotBlank() && order.requesterId.isNotBlank())
      require(OrderDraft(order.tripId, order.items, order.commissionCents).isValid())
      require(!orders.containsKey(order.id)) { "Duplicate fixture order ID" }
      orders[order.id] = order.snapshot()
    }
  }

  override fun newOrderId() = newId()

  override suspend fun createOrder(draft: OrderDraft, intentId: String?): OrderResult<Order> =
      withSession { userId ->
        val input = draft.copy(items = ArrayList(draft.items))
        if (!input.isValid() || intentId?.isDocumentId() == false) {
          return@withSession RepositoryResult.Error(OrderError.InvalidData)
        }
        // Same contract as Firestore: another account's order is unreadable (rules deny the get),
        // and an existing order is this intent's result only if it resolves it.
        intentId
            ?.let { orders[it] }
            ?.let { stored ->
              return@withSession when {
                stored.requesterId != userId -> RepositoryResult.Error(OrderError.PermissionDenied)
                stored.resolvesIntent(userId, input) -> RepositoryResult.Success(stored.snapshot())
                else -> RepositoryResult.Error(OrderError.InvalidData)
              }
            }
        val tripError = creationTripError(input.tripId, userId)
        if (tripError != null) return@withSession RepositoryResult.Error(tripError)
        val id = intentId ?: newId()
        if (id.isBlank() || orders.containsKey(id)) {
          return@withSession RepositoryResult.Error(OrderError.Unknown)
        }
        val order =
            Order(
                id = id,
                requesterId = userId,
                tripId = input.tripId,
                items = input.items,
                commissionCents = input.commissionCents,
                status = OrderStatus.PENDING,
                createdAt = now(),
            )
        orders[id] = order
        changes.value += 1
        RepositoryResult.Success(order.snapshot())
      }

  override suspend fun getMyOrders(): OrderResult<List<Order>> = withSession { userId ->
    RepositoryResult.Success(
        orders.values
            .filter { it.requesterId == userId }
            .sortedWith(NEWEST_ORDER_FIRST)
            .map { it.snapshot() }
    )
  }

  /** Editing requires a trip lookup, unlike standalone creation fixtures. */
  override suspend fun editOrder(
      orderId: String,
      draft: OrderDraft,
      expectedRevision: Int,
  ): OrderResult<Order> = withSession { uid ->
    val input = draft.copy(items = ArrayList(draft.items))
    if (!orderId.isDocumentId() || !input.isValid() || expectedRevision < 0)
        return@withSession RepositoryResult.Error(OrderError.InvalidData)
    val stored = orders[orderId] ?: return@withSession RepositoryResult.Error(OrderError.NotFound)
    if (stored.requesterId != uid)
        return@withSession RepositoryResult.Error(OrderError.PermissionDenied)
    if (stored.tripId != input.tripId)
        return@withSession RepositoryResult.Error(OrderError.InvalidData)
    if (stored.status != OrderStatus.PENDING)
        return@withSession RepositoryResult.Error(OrderError.AlreadyDecided(stored.snapshot()))
    val tripError = editingTripError(stored.tripId, uid)
    if (tripError != null) return@withSession RepositoryResult.Error(tripError)
    stored.applyEdit(input, expectedRevision)
  }

  /** Applies an authorized edit under the repository mutex; identical retries remain read-only. */
  private fun Order.applyEdit(input: OrderDraft, expectedRevision: Int): OrderResult<Order> {
    if (items == input.items && commissionCents == input.commissionCents)
        return RepositoryResult.Success(snapshot())
    if (revision != expectedRevision)
        return RepositoryResult.Error(OrderError.AlreadyDecided(snapshot()))
    if (revision == Int.MAX_VALUE) return RepositoryResult.Error(OrderError.InvalidData)
    val updated =
        copy(items = input.items, commissionCents = input.commissionCents, revision = revision + 1)
    orders[id] = updated
    changes.value += 1
    return RepositoryResult.Success(updated.snapshot())
  }

  /** Fails closed when the associated trip cannot be verified in the same session. */
  private suspend fun editingTripError(tripId: String, uid: String): OrderError? {
    val result = lookupTrip(tripId, uid)
    if (result is RepositoryResult.Error)
        return when (result.error) {
          OrderError.NotAuthenticated,
          OrderError.Unknown -> result.error
          else -> OrderError.InvalidData
        }
    val trip = (result as? RepositoryResult.Success)?.data
    return if (
        trip == null ||
            trip.id != tripId ||
            trip.ownerId == uid ||
            trip.status != TripStatus.PUBLISHED ||
            trip.scheduledAt <= now()
    )
        OrderError.InvalidData
    else null
  }

  override suspend fun getOrderById(orderId: String): OrderResult<Order> = withSession { userId ->
    if (orderId.isBlank()) return@withSession RepositoryResult.Error(OrderError.InvalidData)
    val order = orders[orderId] ?: return@withSession RepositoryResult.Error(OrderError.NotFound)
    if (userId != order.requesterId) {
      val error = tripOwnerAccessError(order.tripId, userId)
      if (error != null) return@withSession RepositoryResult.Error(error)
    }
    RepositoryResult.Success(order.snapshot())
  }

  /** Same contract as [OrderRepository.getOrdersForTrip]; ownership comes from [tripRepository]. */
  override suspend fun getOrdersForTrip(tripId: String): OrderResult<List<Order>> =
      withSession { userId ->
        if (tripId.isBlank()) return@withSession RepositoryResult.Error(OrderError.InvalidData)
        val error = tripOwnerAccessError(tripId, userId)
        if (error != null) return@withSession RepositoryResult.Error(error)
        RepositoryResult.Success(
            orders.values
                .filter { it.tripId == tripId }
                .sortedWith(NEWEST_ORDER_FIRST)
                .map { it.snapshot() }
        )
      }

  override fun observeOrdersForTrip(tripId: String) = flow {
    val uid = currentUserId()
    emitAll(
        changes.map {
          if (uid == null || currentUserId() != uid)
              RepositoryResult.Error(OrderError.NotAuthenticated)
          else getOrdersForTrip(tripId)
        }
    )
  }

  override suspend fun decideOrder(
      orderId: String,
      decision: OrderDecision,
      expectedRevision: Int,
  ): OrderResult<Order> =
      transitionOrder(orderId, OrderStatus.PENDING, decision.targetStatus(), expectedRevision)

  override suspend fun markReadyForHandoff(orderId: String): OrderResult<Order> =
      transitionOrder(orderId, OrderStatus.ACCEPTED, OrderStatus.READY_FOR_HANDOFF)

  override suspend fun cancelAcceptedOrder(orderId: String): OrderResult<Order> =
      transitionOrder(orderId, OrderStatus.ACCEPTED, OrderStatus.CANCELLED)

  override suspend fun expireUnpaidOrder(orderId: String): OrderResult<Order> = withSession { uid ->
    if (!orderId.isDocumentId()) return@withSession RepositoryResult.Error(OrderError.InvalidData)
    val order = orders[orderId] ?: return@withSession RepositoryResult.Error(OrderError.NotFound)
    val denied = tripOwnerAccessError(order.tripId, uid)
    if (denied != null || order.requesterId == uid)
        return@withSession RepositoryResult.Error(denied ?: OrderError.PermissionDenied)
    if (order.expiredUnpaid) return@withSession RepositoryResult.Success(order.snapshot())
    val payment = paymentRepository?.getPayment(orderId) ?: RepositoryResult.Success(null)
    if (currentUserId() != uid)
        return@withSession RepositoryResult.Error(OrderError.NotAuthenticated)
    val refund = paymentRepository?.getRefund(orderId) ?: RepositoryResult.Success(null)
    if (currentUserId() != uid)
        return@withSession RepositoryResult.Error(OrderError.NotAuthenticated)
    if (
        orders[orderId] != order ||
            order.status != OrderStatus.ACCEPTED ||
            order.paymentDueAt?.let { now() >= it } != true ||
            payment !is RepositoryResult.Success ||
            refund != RepositoryResult.Success(null) ||
            payment.data?.let {
              it.status != PaymentStatus.FAILED ||
                  it.provider != "stripe" ||
                  !it.matchesOrder(order) ||
                  it.settlement != null ||
                  it.finalAmountCents != null
            } == true
    )
        return@withSession RepositoryResult.Error(OrderError.ExpiryUnavailable)
    val closed = order.copy(status = OrderStatus.CANCELLED, expiredUnpaid = true)
    orders[orderId] = closed
    changes.value += 1
    RepositoryResult.Success(closed.snapshot())
  }

  override suspend fun confirmReceipt(orderId: String): OrderResult<Order> = withSession { userId ->
    if (!orderId.isDocumentId()) return@withSession RepositoryResult.Error(OrderError.InvalidData)
    val order = orders[orderId] ?: return@withSession RepositoryResult.Error(OrderError.NotFound)
    if (order.requesterId != userId) {
      return@withSession RepositoryResult.Error(OrderError.PermissionDenied)
    }
    val persisted =
        if (order.status == OrderStatus.READY_FOR_HANDOFF) {
          order.copy(status = OrderStatus.DELIVERED).also {
            orders[orderId] = it
            changes.value += 1
          }
        } else order
    val snapshot = persisted.snapshot()
    if (snapshot.status == OrderStatus.DELIVERED) RepositoryResult.Success(snapshot)
    else RepositoryResult.Error(OrderError.AlreadyDecided(snapshot))
  }

  private suspend fun transitionOrder(
      orderId: String,
      from: OrderStatus,
      target: OrderStatus,
      expectedRevision: Int? = null,
  ): OrderResult<Order> = withSession { userId ->
    if (!orderId.isDocumentId()) return@withSession RepositoryResult.Error(OrderError.InvalidData)
    val order = orders[orderId] ?: return@withSession RepositoryResult.Error(OrderError.NotFound)
    // Requester access never bypasses trip ownership, including for final decisions.
    val error = tripOwnerAccessError(order.tripId, userId)
    currentCoroutineContext().ensureActive()
    if (currentUserId() != userId)
        return@withSession RepositoryResult.Error(OrderError.NotAuthenticated)
    if (error != null || order.requesterId == userId) {
      return@withSession RepositoryResult.Error(error ?: OrderError.PermissionDenied)
    }
    val rejection =
        order.decisionRevisionError(from, expectedRevision)
            ?: handoffPaymentError(order, from, target)
    if (rejection != null) return@withSession RepositoryResult.Error(rejection)
    val persisted =
        if (order.status == from) {
          order.copy(status = target).also {
            orders[orderId] = it
            changes.value += 1
          }
        } else order
    val snapshot = persisted.snapshot()
    if (snapshot.status == target) RepositoryResult.Success(snapshot)
    else RepositoryResult.Error(OrderError.AlreadyDecided(snapshot))
  }

  /** Only a new handoff needs the payment; repeats and other transitions keep their outcomes. */
  private suspend fun handoffPaymentError(order: Order, from: OrderStatus, target: OrderStatus) =
      if (
          from == OrderStatus.ACCEPTED &&
              target == OrderStatus.READY_FOR_HANDOFF &&
              order.status == from &&
              !confirmsHandoff(order)
      )
          OrderError.PaymentNotConfirmed
      else null

  /** Mirrors the Firestore handoff check: a matching confirmed payment and no refund (#420). */
  private suspend fun confirmsHandoff(order: Order): Boolean {
    val payments = paymentRepository ?: return false
    val payment = (payments.getPayment(order.id) as? RepositoryResult.Success)?.data
    return payments.getRefund(order.id) == RepositoryResult.Success(null) &&
        payment.authorizesHandoff(order)
  }

  /** Checks displayed content only before a new decision, preserving authorized final retries. */
  private fun Order.decisionRevisionError(from: OrderStatus, expected: Int?): OrderError? =
      when {
        expected == null -> null
        expected < 0 -> OrderError.InvalidData
        status == from && revision != expected -> OrderError.AlreadyDecided(snapshot())
        else -> null
      }

  override suspend fun cancelOrder(orderId: String): OrderResult<Order> = withSession { userId ->
    if (!orderId.isDocumentId()) return@withSession RepositoryResult.Error(OrderError.InvalidData)
    val order = orders[orderId] ?: return@withSession RepositoryResult.Error(OrderError.NotFound)
    if (order.requesterId != userId) {
      return@withSession RepositoryResult.Error(OrderError.PermissionDenied)
    }
    currentCoroutineContext().ensureActive()
    if (currentUserId() != userId)
        return@withSession RepositoryResult.Error(OrderError.NotAuthenticated)
    val persisted =
        if (order.status == OrderStatus.PENDING) {
          order.copy(status = OrderStatus.CANCELLED).also {
            orders[orderId] = it
            changes.value += 1
          }
        } else order
    val snapshot = persisted.snapshot()
    if (snapshot.status == OrderStatus.CANCELLED) RepositoryResult.Success(snapshot)
    else RepositoryResult.Error(OrderError.AlreadyDecided(snapshot))
  }

  private suspend fun creationTripError(tripId: String, userId: String): OrderError? {
    return when (val result = lookupTrip(tripId, userId)) {
      null -> null
      is RepositoryResult.Error -> result.error
      is RepositoryResult.Success -> {
        val trip = result.data
        when {
          trip.id != tripId -> OrderError.InvalidData
          trip.ownerId == userId -> OrderError.OwnTrip
          trip.status != TripStatus.PUBLISHED || trip.scheduledAt <= now() ->
              OrderError.TripUnavailable
          else -> null
        }
      }
    }
  }

  /** Shared lookup checks the session after suspension and preserves cancellation. */
  private suspend fun lookupTrip(tripId: String, uid: String): OrderResult<Trip>? {
    val source = tripRepository ?: return null
    val result =
        try {
          source.getTripById(tripId)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          currentCoroutineContext().ensureActive()
          return RepositoryResult.Error(
              if (currentUserId() != uid) OrderError.NotAuthenticated else OrderError.Unknown
          )
        }
    currentCoroutineContext().ensureActive()
    if (currentUserId() != uid) return RepositoryResult.Error(OrderError.NotAuthenticated)
    return when (result) {
      is RepositoryResult.Success -> RepositoryResult.Success(result.data)
      is RepositoryResult.Error ->
          RepositoryResult.Error(
              when (result.error) {
                TripError.NotFound -> OrderError.NotFound
                TripError.PermissionDenied -> OrderError.PermissionDenied
                else -> OrderError.Unknown
              }
          )
    }
  }

  private suspend fun tripOwnerAccessError(tripId: String, userId: String): OrderError? {
    // Resolve ownership from the associated Trip, never from UI role or caller-supplied owner ID.
    val trip =
        try {
          tripRepository?.getTripById(tripId)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          currentCoroutineContext().ensureActive()
          return OrderError.Unknown
        }
    currentCoroutineContext().ensureActive()
    val associatedTrip =
        when (trip) {
          is RepositoryResult.Success -> trip.data
          else -> return OrderError.PermissionDenied
        }
    // A lookup can suspend while the authenticated account changes.
    return if (
        currentUserId() != userId || associatedTrip.id != tripId || associatedTrip.ownerId != userId
    ) {
      OrderError.PermissionDenied
    } else {
      null
    }
  }

  private suspend fun <T> withSession(action: suspend (String) -> OrderResult<T>): OrderResult<T> {
    currentCoroutineContext().ensureActive()
    return mutex.withLock {
      currentCoroutineContext().ensureActive()
      val userId = currentUserId()
      val error = forcedError
      when {
        userId.isNullOrBlank() -> RepositoryResult.Error(OrderError.NotAuthenticated)
        error != null -> RepositoryResult.Error(error)
        else -> action(userId)
      }
    }
  }

  private fun Order.snapshot() = copy(items = ArrayList(items))
}
