package com.commando.app.data.repository.orders

// AI assistance: OpenAI Codex; trip-owner query (#147), error mapping (#193), Commando cancellation
// (#401), open-order counter (#449): Claude Code. Trusted reliability tracking (#387): OpenAI
// Codex.
// AI assistance: Claude Code, sign-out write gate (#542).
import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.data.repository.common.FirestoreDocument
import com.commando.app.data.repository.common.FirestoreFailure
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.field
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.data.repository.common.observeServerDocuments
import com.commando.app.data.repository.common.requireServerConfirmation
import com.commando.app.data.repository.common.toFirestoreDocument
import com.commando.app.data.repository.common.toFirestoreFailure
import com.commando.app.data.repository.notifications.NotificationFirestoreData
import com.commando.app.data.repository.payments.PaymentFailure
import com.commando.app.data.repository.payments.firestoreFields
import com.commando.app.data.repository.payments.toPayment
import com.commando.app.data.repository.payments.withSettlement
import com.commando.app.data.repository.ratings.context
import com.commando.app.data.repository.trips.FIELD_ACCEPTED_ORDER_COUNT
import com.commando.app.data.repository.trips.FIELD_LAST_ORDER_ID
import com.commando.app.data.repository.trips.FIELD_OPEN_ORDER_COUNT
import com.commando.app.data.repository.trips.ORDER_COUNTER_WRITES_COLLECTION
import com.commando.app.data.repository.trips.TRIPS_COLLECTION
import com.commando.app.model.NotificationEventType
import com.commando.app.model.Order
import com.commando.app.model.OrderDecision
import com.commando.app.model.OrderDraft
import com.commando.app.model.OrderStatus
import com.commando.app.model.Payment
import com.commando.app.model.TripStatus
import com.commando.app.model.authorizesHandoff
import com.commando.app.model.blocksTripCompletion
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await

/** Server-confirmed orders. Inject the session-bound identity supplied by SessionOrderViewModel. */
class OrderRepositoryFirestore
internal constructor(
    private val source: OrderFirestoreDataSource,
    private val currentUserId: () -> String?,
    private val now: () -> Instant = Instant::now,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val expireOrder: suspend (String) -> Unit = { orderId ->
      FirebaseFunctions.getInstance("europe-west6")
          .getHttpsCallable("expireUnpaidOrder")
          .call(mapOf("orderId" to orderId))
          .await()
    },
) : OrderRepository {
  constructor(
      currentUserId: () -> String?,
      firestore: FirebaseFirestore? = null,
  ) : this(
      FirebaseOrderFirestoreDataSource(firestore, currentUserId = currentUserId),
      currentUserId,
  )

  private val submissions = Mutex()

  override fun newOrderId() = newId()

  override suspend fun createOrder(draft: OrderDraft, intentId: String?): OrderResult<Order> =
      submissions.withLock {
        session { uid -> createForSession(draft, intentId ?: newId(), uid) }
      }

  private suspend fun createForSession(
      draft: OrderDraft,
      id: String,
      uid: String,
  ): OrderResult<Order> {
    val input = draft.copy(items = ArrayList(draft.items))
    if (!input.isValid() || !input.tripId.isDocumentId() || !id.isDocumentId()) {
      return failure(OrderError.InvalidData)
    }
    // An earlier attempt may have committed: its order is a success only if it is this intent.
    source.get(id)?.let {
      return sameIntent(decode(it), input, uid)
    }
    val trip = source.getTrip(input.tripId) ?: return failure(OrderError.NotFound)
    if (!sameSession(uid)) return failure(OrderError.NotAuthenticated)
    if (trip["ownerId"] == uid) return failure(OrderError.OwnTrip)
    if (!acceptsOrders(trip)) return failure(OrderError.TripUnavailable)
    val created =
        try {
          source.create(id, input.firestoreFields(uid))
        } catch (error: FirebaseFirestoreException) {
          if (error.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw error
          if (!sameSession(uid)) return failure(OrderError.NotAuthenticated)
          // The trip may have closed between validation and the transaction. Never replay the
          // write.
          return failure(deniedCreationError(input.tripId))
        }
    return sameIntent(decode(created), input, uid)
  }

  private fun acceptsOrders(trip: Map<String, Any?>): Boolean {
    val departure = trip["scheduledAt"] as? Timestamp ?: return false
    // Older trips need a server-side backfill. Never assume they have zero open orders.
    return trip["status"] == TripStatus.PUBLISHED.name &&
        departure.toInstant() > now() &&
        FIELD_OPEN_ORDER_COUNT in trip
  }

  private suspend fun deniedCreationError(tripId: String): OrderError {
    val latest =
        try {
          source.getTrip(tripId)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          // A failed diagnostic read does not change the original, definitive refusal.
          return OrderError.PermissionDenied
        }
    return if (latest == null || !acceptsOrders(latest)) OrderError.TripUnavailable
    else OrderError.PermissionDenied
  }

  private suspend fun sameIntent(stored: OrderResult<Order>, input: OrderDraft, uid: String) =
      when {
        stored !is RepositoryResult.Success -> stored
        !sameSession(uid) -> failure(OrderError.NotAuthenticated)
        stored.data.resolvesIntent(uid, input) -> stored
        else -> failure(OrderError.InvalidData)
      }

  override suspend fun getMyOrders(): OrderResult<List<Order>> =
      session(distinguishNetworkFailure = true) { uid ->
        val orders =
            source.getMine(uid).map {
              it.toOrder() ?: return@session failure(OrderError.InvalidData)
            }
        if (orders.any { it.requesterId != uid })
            return@session failure(OrderError.PermissionDenied)
        RepositoryResult.Success(orders.sortedWith(NEWEST_ORDER_FIRST))
      }

  override fun observeMyOrders(): Flow<OrderResult<List<Order>>?> = flow {
    val uid = currentUserId()
    if (uid.isNullOrBlank()) {
      emit(failure(OrderError.NotAuthenticated))
      return@flow
    }
    emitAll(
        source
            .observeMine(uid)
            .map { documents ->
              if (currentUserId() != uid) failure(OrderError.NotAuthenticated)
              else if (documents == null) null
              else {
                val orders = documents.map { it.toOrder() }
                when {
                  null in orders -> failure(OrderError.InvalidData)
                  orders.filterNotNull().any { it.requesterId != uid } ->
                      failure(OrderError.PermissionDenied)
                  else ->
                      RepositoryResult.Success(
                          orders.filterNotNull().sortedWith(NEWEST_ORDER_FIRST)
                      )
                }
              }
            }
            .catch { error ->
              if (error is CancellationException || error !is Exception) throw error
              emit(failure(error.toOrderError()))
            }
    )
  }

  override fun observeOrder(orderId: String): Flow<OrderResult<Order>?> = flow {
    val uid = currentUserId()
    if (uid.isNullOrBlank()) {
      emit(failure(OrderError.NotAuthenticated))
      return@flow
    }
    if (!orderId.isDocumentId()) {
      emit(failure(OrderError.InvalidData))
      return@flow
    }
    emitAll(
        source
            .observeOrder(orderId, uid)
            .map { documents -> recoverObservedOrder(documents, uid, orderId) }
            .catch { error ->
              if (error is CancellationException || error !is Exception) throw error
              emit(failure(error.toOrderError()))
            }
    )
  }

  private suspend fun recoverObservedOrder(
      documents: List<OrderFirestoreDocument>?,
      uid: String,
      orderId: String,
  ): OrderResult<Order>? =
      try {
        observedOrder(documents, uid, orderId)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        if (!sameSession(uid)) failure(OrderError.NotAuthenticated)
        else failure(error.toOrderError())
      }

  private suspend fun observedOrder(
      documents: List<OrderFirestoreDocument>?,
      uid: String,
      orderId: String,
  ): OrderResult<Order>? {
    if (!sameSession(uid)) return failure(OrderError.NotAuthenticated)
    if (documents == null) return null
    if (documents.isEmpty()) return failure(OrderError.NotFound)
    val order = documents.singleOrNull()?.toOrder()
    if (order == null || order.id != orderId) return failure(OrderError.InvalidData)
    val participant =
        order.requesterId == uid || source.getTrip(order.tripId)?.get("ownerId") == uid
    return when {
      !sameSession(uid) -> failure(OrderError.NotAuthenticated)
      !participant -> failure(OrderError.PermissionDenied)
      else -> RepositoryResult.Success(order)
    }
  }

  override suspend fun editOrder(
      orderId: String,
      draft: OrderDraft,
      expectedRevision: Int,
  ): OrderResult<Order> = session { uid ->
    val input = draft.copy(items = ArrayList(draft.items))
    if (
        !orderId.isDocumentId() ||
            !input.tripId.isDocumentId() ||
            !input.isValid() ||
            expectedRevision < 0
    )
        return@session failure(OrderError.InvalidData)
    val order =
        source.edit(orderId, uid, input, expectedRevision).toOrder()
            ?: return@session failure(OrderError.InvalidData)
    if (order.id != orderId || order.requesterId != uid || order.tripId != input.tripId)
        return@session failure(OrderError.InvalidData)
    order.editResult(input, expectedRevision)
  }

  override suspend fun getOrderById(orderId: String): OrderResult<Order> = session { uid ->
    if (!orderId.isDocumentId()) return@session failure(OrderError.InvalidData)
    val document = source.get(orderId) ?: return@session failure(OrderError.NotFound)
    if (!sameSession(uid)) return@session failure(OrderError.NotAuthenticated)
    val order = document.toOrder() ?: return@session failure(OrderError.InvalidData)
    if (order.requesterId != uid && source.getTrip(order.tripId)?.get("ownerId") != uid) {
      return@session failure(OrderError.PermissionDenied)
    }
    RepositoryResult.Success(order)
  }

  override fun observeOrdersForTrip(tripId: String): Flow<OrderResult<List<Order>>?> = flow {
    val uid = currentUserId()
    if (uid.isNullOrBlank()) {
      emit(failure(OrderError.NotAuthenticated))
      return@flow
    }
    if (!tripId.isDocumentId()) {
      emit(failure(OrderError.InvalidData))
      return@flow
    }
    emitAll(
        source
            .observeForTrip(tripId, uid)
            .map { documents ->
              if (!sameSession(uid)) return@map failure(OrderError.NotAuthenticated)
              val owner = source.getTrip(tripId)?.get("ownerId")
              when {
                !sameSession(uid) -> failure(OrderError.NotAuthenticated)
                owner != uid -> failure(OrderError.PermissionDenied)
                documents == null -> null
                else -> decodeObservedTripOrders(documents, tripId)
              }
            }
            .catch { error -> emit(tripObservationFailure(error)) }
    )
  }

  private fun tripObservationFailure(error: Throwable): OrderResult<Nothing> {
    if (error is CancellationException || error !is Exception) throw error
    val category = error.toFirestoreFailure()
    return failure(
        if (category == FirestoreFailure.NETWORK_UNAVAILABLE) OrderError.NetworkError
        else category.toOrderError()
    )
  }

  private fun decodeObservedTripOrders(
      documents: List<OrderFirestoreDocument>,
      tripId: String,
  ): OrderResult<List<Order>> {
    val orders = documents.map { it.toOrder() ?: return failure(OrderError.InvalidData) }
    if (orders.any { it.tripId != tripId }) return failure(OrderError.PermissionDenied)
    return RepositoryResult.Success(orders.sortedWith(NEWEST_ORDER_FIRST))
  }

  /** Checks trip ownership, then reads the trip's orders from the server; see the interface. */
  override suspend fun getOrdersForTrip(tripId: String): OrderResult<List<Order>> =
      // An unreachable server is NetworkError, so Incoming orders may show its session copy (#621).
      session(distinguishNetworkFailure = true) { uid ->
        if (!tripId.isDocumentId()) return@session failure(OrderError.InvalidData)
        // Rules enforce ownership independently; this check also covers a readable PUBLISHED trip.
        if (source.getTrip(tripId)?.get("ownerId") != uid) {
          return@session failure(OrderError.PermissionDenied)
        }
        if (!sameSession(uid)) return@session failure(OrderError.NotAuthenticated)
        val documents = source.getForTrip(tripId)
        val orders = documents.map {
          it.toOrder() ?: return@session failure(OrderError.InvalidData)
        }
        if (orders.any { it.tripId != tripId }) return@session failure(OrderError.PermissionDenied)
        RepositoryResult.Success(orders.sortedWith(NEWEST_ORDER_FIRST))
      }

  override suspend fun decideOrder(
      orderId: String,
      decision: OrderDecision,
      expectedRevision: Int,
  ): OrderResult<Order> =
      runTransition(orderId, OrderStatus.PENDING, decision.targetStatus(), expectedRevision) { uid
        ->
        source.decide(orderId, uid, decision, expectedRevision)
      }

  override suspend fun markReadyForHandoff(orderId: String): OrderResult<Order> =
      runTransition(orderId, OrderStatus.ACCEPTED, OrderStatus.READY_FOR_HANDOFF) { uid ->
        source.markReadyForHandoff(orderId, uid)
      }

  override suspend fun cancelAcceptedOrder(orderId: String): OrderResult<Order> =
      runTransition(orderId, OrderStatus.ACCEPTED, OrderStatus.CANCELLED) { uid ->
        source.cancelAccepted(orderId, uid)
      }

  override suspend fun expireUnpaidOrder(orderId: String): OrderResult<Order> = session { uid ->
    if (!orderId.isDocumentId()) return@session failure(OrderError.InvalidData)
    try {
      expireOrder(orderId)
    } catch (exception: FirebaseFunctionsException) {
      return@session failure(
          when (exception.code) {
            FirebaseFunctionsException.Code.UNAUTHENTICATED -> OrderError.NotAuthenticated
            FirebaseFunctionsException.Code.PERMISSION_DENIED -> OrderError.PermissionDenied
            FirebaseFunctionsException.Code.NOT_FOUND -> OrderError.NotFound
            FirebaseFunctionsException.Code.FAILED_PRECONDITION -> OrderError.ExpiryUnavailable
            else -> OrderError.Unknown
          }
      )
    }
    if (!sameSession(uid)) return@session failure(OrderError.NotAuthenticated)
    getOrderById(orderId)
  }

  /** Confirms receipt for the persisted requester; see [OrderRepository.confirmReceipt]. */
  override suspend fun confirmReceipt(orderId: String): OrderResult<Order> =
      runTransition(orderId, OrderStatus.READY_FOR_HANDOFF, OrderStatus.DELIVERED) { uid ->
        source.confirmReceipt(orderId, uid)
      }

  private suspend fun runTransition(
      orderId: String,
      from: OrderStatus,
      target: OrderStatus,
      expectedRevision: Int? = null,
      update: suspend (String) -> OrderFirestoreDocument,
  ): OrderResult<Order> = session { uid ->
    if (!orderId.isDocumentId() || (expectedRevision != null && expectedRevision < 0))
        return@session failure(OrderError.InvalidData)
    val order = update(uid).toOrder() ?: return@session failure(OrderError.InvalidData)
    if (order.id != orderId) return@session failure(OrderError.InvalidData)
    order.transitionResult(from, target, expectedRevision)
  }

  override suspend fun cancelOrder(orderId: String): OrderResult<Order> =
      runTransition(orderId, OrderStatus.PENDING, OrderStatus.CANCELLED) { uid ->
        source.cancel(orderId, uid)
      }

  private suspend fun <T> session(
      distinguishNetworkFailure: Boolean = false,
      action: suspend (String) -> OrderResult<T>,
  ): OrderResult<T> {
    currentCoroutineContext().ensureActive()
    val uid =
        currentUserId()?.takeIf { it.isNotBlank() } ?: return failure(OrderError.NotAuthenticated)
    return try {
      val result = action(uid)
      if (sameSession(uid)) result else failure(OrderError.NotAuthenticated)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (exception: Exception) {
      currentCoroutineContext().ensureActive()
      if (!sameSession(uid)) return failure(OrderError.NotAuthenticated)
      if (exception is TripFullException) return failure(OrderError.TripFull)
      if (exception is HandoffPaymentNotConfirmed) return failure(OrderError.PaymentNotConfirmed)
      val error = exception.toFirestoreFailure()
      failure(
          if (distinguishNetworkFailure && error == FirestoreFailure.NETWORK_UNAVAILABLE)
              OrderError.NetworkError
          else error.toOrderError()
      )
    }
  }

  private suspend fun sameSession(uid: String): Boolean {
    currentCoroutineContext().ensureActive()
    return currentUserId() == uid
  }
}

/** Order transport alias; [toOrder] validates the shared raw document against the order schema. */
internal typealias OrderFirestoreDocument = FirestoreDocument

/**
 * Persistence boundary for raw order snapshots; repositories validate input and decoded results.
 *
 * Reads use the server. Transactions authorize owners against the latest order/trip, and authorize
 * editing, cancellation and receipt confirmation against the persisted requester. Implementations
 * throw storage failures; the repository maps them after checking the active session.
 */
internal interface OrderFirestoreDataSource {
  /**
   * Authorizes the stored requester, reads the trip and edits eligible orders in one transaction.
   */
  suspend fun edit(
      id: String,
      requesterId: String,
      draft: OrderDraft,
      expectedRevision: Int,
  ): OrderFirestoreDocument

  /**
   * Creates the order, its placement event and trip counter in one transaction only if [id] is
   * absent, then confirms the server snapshot. A transaction is never queued offline.
   */
  suspend fun create(id: String, data: Map<String, Any?>): OrderFirestoreDocument

  /** Server snapshot, or null for a readable missing document; denied reads still throw. */
  suspend fun get(id: String): OrderFirestoreDocument?

  /** Server query filtered by the persisted requester; the repository applies shared ordering. */
  suspend fun getMine(uid: String): List<OrderFirestoreDocument>

  fun observeForTrip(tripId: String, uid: String): Flow<List<OrderFirestoreDocument>?> =
      kotlinx.coroutines.flow.emptyFlow()

  /** Server read of every order whose `tripId` is [tripId]; the rules restrict it to the owner. */
  suspend fun getForTrip(tripId: String): List<OrderFirestoreDocument>

  fun observeMine(uid: String): Flow<List<OrderFirestoreDocument>?> = flow {
    error("Live orders unsupported")
  }

  fun observeOrder(id: String, uid: String): Flow<List<OrderFirestoreDocument>?> =
      kotlinx.coroutines.flow.emptyFlow()

  /** Server trip fields used for creation eligibility and associated-owner authorization. */
  suspend fun getTrip(id: String): Map<String, Any?>?

  /** Atomically authorizes the owner and publishes a decision event only for a new decision. */
  suspend fun decide(
      id: String,
      ownerId: String,
      decision: OrderDecision,
      expectedRevision: Int,
  ): OrderFirestoreDocument

  /** Owner-only ACCEPTED → READY_FOR_HANDOFF; repeats return a stored snapshot without writing. */
  suspend fun markReadyForHandoff(id: String, ownerId: String): OrderFirestoreDocument

  /** Owner-only ACCEPTED → CANCELLED with its event; repeats return a stored snapshot. */
  suspend fun cancelAccepted(id: String, ownerId: String): OrderFirestoreDocument

  /** Authorizes the stored requester before atomically cancelling or returning a stored outcome. */
  suspend fun cancel(id: String, requesterId: String): OrderFirestoreDocument

  /** Authorizes the persisted requester before returning any transition outcome. */
  suspend fun confirmReceipt(id: String, requesterId: String): OrderFirestoreDocument
}

/**
 * Firebase implementation of [OrderFirestoreDataSource], preserving server reads and atomic events.
 *
 * @param instance Firebase client; null resolves the default application lazily.
 * @param currentUserId Optional session-bound identity checked alongside Firebase Auth on retries.
 */
internal class FirebaseOrderFirestoreDataSource(
    private val instance: FirebaseFirestore? = null,
    private val writes: FirestoreWriteGate = FirestoreWriteGate.process,
    private val currentUserId: (() -> String?)? = null,
) : OrderFirestoreDataSource {
  private val firestore
    get() = instance ?: FirebaseFirestore.getInstance()

  private val orders
    get() = firestore.collection("orders")

  override suspend fun create(id: String, data: Map<String, Any?>): OrderFirestoreDocument {
    val ref = orders.document(id)
    val tripId = data.getValue("tripId") as String
    // Read outside the transaction: the trip is not a precondition, so concurrent orders on one
    // trip do not conflict over it (the counter update is a server-side increment).
    val recipient =
        tripReference(tripId).get(Source.SERVER).await().getString("ownerId")
            ?: throw FirebaseFirestoreException(
                "Order creation failed",
                FirebaseFirestoreException.Code.NOT_FOUND,
            )
    // The gate refuses the hand-off once sign-out has started (#542). The callback may rerun: it
    // only reads and writes, and an existing order is left untouched for the caller to compare.
    writes
        .enqueue {
          firestore.runTransaction { transaction ->
            if (transaction.get(ref).exists()) return@runTransaction
            transaction.set(ref, data)
            transaction.set(
                firestore
                    .collection(NotificationFirestoreData.EVENTS)
                    .document(NotificationEventType.ORDER_PLACED.eventId(id)),
                publishedEvent(id, recipient, NotificationEventType.ORDER_PLACED),
            )
            transaction.update(tripReference(tripId), openOrderCountMove(1))
            transaction.set(counterWitness(tripId), mapOf(FIELD_LAST_ORDER_ID to id))
          }
        }
        .await()
    return checkNotNull(get(ref.id))
  }

  override suspend fun get(id: String): OrderFirestoreDocument? =
      orders
          .document(id)
          .get(Source.SERVER)
          .await()
          .also { it.metadata.requireServerConfirmation() }
          .takeIf { it.exists() }
          ?.let { it.toFirestoreDocument() }

  override suspend fun getMine(uid: String) = whereEqualTo("requesterId", uid)

  override suspend fun getForTrip(tripId: String) = whereEqualTo("tripId", tripId)

  override fun observeForTrip(tripId: String, uid: String) =
      orders.whereEqualTo("tripId", tripId).observeServerDocuments(firestore, uid)

  override fun observeMine(uid: String) =
      orders.whereEqualTo("requesterId", uid).observeServerDocuments(firestore, uid)

  override fun observeOrder(id: String, uid: String) =
      kotlinx.coroutines.flow.callbackFlow {
        trySend(null)
        val auth = FirebaseAuth.getInstance(firestore.app)
        val registration =
            orders.document(id).addSnapshotListener(
                java.util.concurrent.Executor { it.run() },
                com.google.firebase.firestore.MetadataChanges.INCLUDE,
            ) { snapshot, error ->
              when {
                auth.currentUser?.uid != uid ->
                    close(
                        FirebaseFirestoreException(
                            "Session ended",
                            FirebaseFirestoreException.Code.UNAUTHENTICATED,
                        )
                    )
                error != null -> close(error)
                snapshot == null || snapshot.metadata.isFromCache -> trySend(null)
                // Retain the previous confirmation; never emit this client's local write overlay.
                snapshot.metadata.hasPendingWrites() -> Unit
                else ->
                    trySend(
                        if (snapshot.exists()) listOf(snapshot.toFirestoreDocument())
                        else emptyList()
                    )
              }
            }
        val session = FirebaseAuth.AuthStateListener {
          if (it.currentUser?.uid != uid)
              close(
                  FirebaseFirestoreException(
                      "Session ended",
                      FirebaseFirestoreException.Code.UNAUTHENTICATED,
                  )
              )
        }
        auth.addAuthStateListener(session)
        awaitClose {
          registration.remove()
          auth.removeAuthStateListener(session)
        }
      }

  private suspend fun whereEqualTo(field: String, value: String) =
      orders
          .whereEqualTo(field, value)
          .get(Source.SERVER)
          .await()
          .also { it.metadata.requireServerConfirmation() }
          .documents
          .map { it.toFirestoreDocument() }

  override suspend fun getTrip(id: String) =
      firestore
          .collection("trips")
          .document(id)
          .get(Source.SERVER)
          .await()
          .takeIf { it.exists() }
          ?.data

  override suspend fun decide(
      id: String,
      ownerId: String,
      decision: OrderDecision,
      expectedRevision: Int,
  ): OrderFirestoreDocument =
      transitionOrder(
          id,
          ownerId,
          OrderStatus.PENDING,
          decision.targetStatus(),
          expectedRevision = expectedRevision,
      )

  /**
   * Reads both mutable eligibility documents before writing; Firestore retries conflicting reads.
   */
  override suspend fun edit(
      id: String,
      requesterId: String,
      draft: OrderDraft,
      expectedRevision: Int,
  ): OrderFirestoreDocument {
    val context = currentCoroutineContext()
    val database = firestore
    fun ensureSession() {
      context.ensureActive()
      ensureDecisionIdentity(database.app, requesterId)
    }
    ensureSession()
    fun attempt(write: Boolean) = database.runTransaction { transaction ->
      ensureSession()
      val ref = database.collection("orders").document(id)
      val stored = transaction.readOrder(ref, requesterId, requester = true)
      if (stored.data["tripId"] != draft.tripId)
          throw transitionError(FirebaseFirestoreException.Code.INVALID_ARGUMENT)
      if (!write || stored.data["status"] != OrderStatus.PENDING.name) return@runTransaction stored
      transaction.requireEditableTrip(database, draft.tripId, requesterId)
      val fields = stored.editFields(draft) ?: return@runTransaction stored
      if (stored.staleRevision(expectedRevision)) return@runTransaction stored
      ensureSession()
      transaction.update(ref, fields)
      stored.copy(data = stored.data + fields)
    }
    return try {
      attempt(true).await()
    } catch (denied: FirebaseFirestoreException) {
      if (denied.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw denied
      attempt(false).await().also {
        ensureSession()
        it.requireEditConflict(expectedRevision, denied)
      }
    }
  }

  /** A denied write is recoverable only when a competing revision or status is now persisted. */
  private fun OrderFirestoreDocument.requireEditConflict(
      expected: Int,
      denied: FirebaseFirestoreException,
  ) {
    if (!hasEditConflict(expected)) throw denied
  }

  /** Identical retries are read-only; changing content advances the persisted revision once. */
  private fun OrderFirestoreDocument.editFields(draft: OrderDraft): Map<String, Any>? {
    val order = checkNotNull(toOrder())
    val revision =
        when (val result = order.nextEditRevision(draft)) {
          is RepositoryResult.Success -> result.data ?: return null
          is RepositoryResult.Error ->
              throw transitionError(FirebaseFirestoreException.Code.INVALID_ARGUMENT)
        }
    return draft.firestoreEditFields(revision)
  }

  /** Reads trip eligibility inside the transaction so a concurrent closure forces a retry. */
  private fun Transaction.requireEditableTrip(
      database: FirebaseFirestore,
      tripId: String,
      uid: String,
  ) {
    val trip =
        try {
          get(database.collection("trips").document(tripId))
        } catch (denied: FirebaseFirestoreException) {
          if (denied.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw denied
          throw transitionError(FirebaseFirestoreException.Code.INVALID_ARGUMENT)
        }
    if (!trip.exists() || !trip.data.orEmpty().isEditableOrderTrip(uid, Instant.now()))
        throw transitionError(FirebaseFirestoreException.Code.INVALID_ARGUMENT)
  }

  override suspend fun markReadyForHandoff(id: String, ownerId: String): OrderFirestoreDocument =
      transitionOrder(id, ownerId, OrderStatus.ACCEPTED, OrderStatus.READY_FOR_HANDOFF)

  override suspend fun cancelAccepted(id: String, ownerId: String): OrderFirestoreDocument =
      transitionOrder(id, ownerId, OrderStatus.ACCEPTED, OrderStatus.CANCELLED)

  override suspend fun confirmReceipt(id: String, requesterId: String): OrderFirestoreDocument =
      transitionOrder(id, requesterId, OrderStatus.READY_FOR_HANDOFF, OrderStatus.DELIVERED, true)

  private suspend fun transitionOrder(
      id: String,
      uid: String,
      from: OrderStatus,
      target: OrderStatus,
      requester: Boolean = false,
      expectedRevision: Int? = null,
  ): OrderFirestoreDocument {
    val context = currentCoroutineContext()
    val database = firestore
    // Every transition verifies Firebase identity and the session-bound repository identity.
    fun ensureSession() {
      context.ensureActive()
      ensureDecisionIdentity(database.app, uid)
    }
    ensureSession()
    fun attempt(
        write: Boolean,
        countLateCancellation: Boolean = false,
    ) = database.runTransaction { transaction ->
      ensureSession()
      val ref = database.collection("orders").document(id)
      val plan =
          transaction.prepareTransition(
              ref,
              TransitionRequest(uid, from, target, requester, write, expectedRevision),
          )
      // Retried callbacks authorize current persisted data before writing.
      ensureSession()
      if (plan.changesOrder) {
        transaction.applyOrderTransition(
            ref,
            plan.document,
            target,
            plan.ownerId,
            notifyRequester = !requester,
            countLateCancellation,
            plan.acceptedOrderCount,
        )
      } else {
        plan.document
      }
    }
    suspend fun readBack() = attempt(write = false).await().also { ensureSession() }
    // The owner cannot read the requester's ORDER_ACCEPTED event to select the late path directly.
    // Firestore rules classify cancellation using server-side timing; denial alone proves nothing.
    // A concurrent acceptance makes rules deny a stale capacity count, which Firestore never
    // retries; one fresh transaction re-reads the trip and reports TripFull instead.
    val retryDenied: (suspend () -> OrderFirestoreDocument)? =
        deniedRetryMode(from, target, requester)?.let { late ->
          { attempt(write = true, countLateCancellation = late).await() }
        }
    return try {
          attempt(write = true).await()
        } catch (failure: FirebaseFirestoreException) {
          reconcileFailedTransition(failure, from, target, ::readBack, retryDenied)
        }
        .also { ensureSession() }
  }

  /** Inputs of one order transition attempt; [write] is false for a read-back. */
  private data class TransitionRequest(
      val uid: String,
      val from: OrderStatus,
      val target: OrderStatus,
      val requester: Boolean,
      val write: Boolean,
      val expectedRevision: Int?,
  )

  /** Transactional reads of one attempt; writes happen only when [changesOrder] is true. */
  private data class TransitionPlan(
      val document: OrderFirestoreDocument,
      val changesOrder: Boolean,
      val acceptedOrderCount: Long?,
      val ownerId: String?,
  )

  /**
   * Reads the order and everything its transition depends on in this transaction: the trip place an
   * owner decision reserves or releases (#591), the payment a handoff requires (#420) and the trip
   * owner whose reliability a delivery or cancellation updates.
   */
  private fun Transaction.prepareTransition(
      ref: DocumentReference,
      request: TransitionRequest,
  ): TransitionPlan {
    val (uid, from, target, requester, write, expectedRevision) = request
    val document = readOrder(ref, uid, requester)
    if (!write || !document.canTransition(from, expectedRevision)) {
      return TransitionPlan(document, changesOrder = false, null, null)
    }
    val acceptedOrderCount = if (requester) null else nextAcceptedOrderCount(document, from, target)
    if (from == OrderStatus.ACCEPTED && target == OrderStatus.READY_FOR_HANDOFF) {
      requireHandoffPayment(ref, document)
    }
    val ownerId =
        if (target == OrderStatus.DELIVERED || target == OrderStatus.CANCELLED) {
          readTripOwner(ref, document)
        } else null
    return TransitionPlan(document, changesOrder = true, acceptedOrderCount, ownerId)
  }

  /**
   * Whether an owner decision denied by rules is retried once in a fresh transaction, and whether
   * that retry counts a late cancellation; null means the denial is reconciled without a retry.
   */
  private fun deniedRetryMode(from: OrderStatus, target: OrderStatus, requester: Boolean) =
      when {
        requester -> null
        from == OrderStatus.ACCEPTED && target == OrderStatus.CANCELLED -> true
        from == OrderStatus.PENDING && target == OrderStatus.ACCEPTED -> false
        else -> null
      }

  /** Applies transition writes after all transactional reads and session checks. */
  private fun Transaction.applyOrderTransition(
      ref: DocumentReference,
      document: OrderFirestoreDocument,
      target: OrderStatus,
      ownerId: String?,
      notifyRequester: Boolean,
      countLateCancellation: Boolean,
      acceptedOrderCount: Long?,
  ): OrderFirestoreDocument {
    ownerId?.let {
      if (target == OrderStatus.DELIVERED || countLateCancellation) {
        recordReliability(ref, it, target == OrderStatus.DELIVERED)
      }
      if (target == OrderStatus.CANCELLED) {
        setCancellationEvents(ref, document, it)
      }
    }
    val status = target.name
    update(ref, "status", status)
    if (notifyRequester && target != OrderStatus.CANCELLED) setDecisionEvent(ref, document, target)
    val tripId = document.data.getValue("tripId") as String
    val tripUpdates = mutableMapOf<String, Any>()
    acceptedOrderCount?.let { tripUpdates[FIELD_ACCEPTED_ORDER_COUNT] = it }
    if (!target.blocksTripCompletion()) tripUpdates.putAll(openOrderCountMove(-1))
    if (tripUpdates.isNotEmpty()) {
      update(tripReference(tripId), tripUpdates)
      set(counterWitness(tripId), mapOf(FIELD_LAST_ORDER_ID to ref.id))
    }
    return document.copy(data = document.data + ("status" to status))
  }

  /** Legacy trips remain unlimited; capacity trips reserve/release in this order transaction. */
  private fun Transaction.nextAcceptedOrderCount(
      order: OrderFirestoreDocument,
      from: OrderStatus,
      target: OrderStatus,
  ): Long? {
    val accepts = from == OrderStatus.PENDING && target == OrderStatus.ACCEPTED
    val releases = from == OrderStatus.ACCEPTED && target == OrderStatus.CANCELLED
    if (!accepts && !releases) return null
    val tripId =
        order.data.field<String>("tripId")
            ?: throw transitionError(FirebaseFirestoreException.Code.INVALID_ARGUMENT)
    val trip = get(tripReference(tripId))
    val capacity = trip.getLong("capacity") ?: return null
    val accepted =
        trip.getLong(FIELD_ACCEPTED_ORDER_COUNT)
            ?: throw transitionError(FirebaseFirestoreException.Code.INVALID_ARGUMENT)
    if (capacity <= 0 || accepted < 0 || accepted > capacity) {
      throw transitionError(FirebaseFirestoreException.Code.INVALID_ARGUMENT)
    }
    if (accepts) {
      if (trip.getString("status") != TripStatus.PUBLISHED.name) {
        throw transitionError(FirebaseFirestoreException.Code.FAILED_PRECONDITION)
      }
      if (accepted == capacity) throw TripFullException()
    }
    if (releases && accepted == 0L) {
      throw transitionError(FirebaseFirestoreException.Code.INVALID_ARGUMENT)
    }
    return accepted + if (accepts) 1 else -1
  }

  /**
   * Reads payment and refund in the handoff transaction, so a concurrent payment, refund or stale
   * UI state retries or rejects it instead of committing (#420). Malformed payments never
   * authorize.
   */
  private fun Transaction.requireHandoffPayment(
      ref: DocumentReference,
      document: OrderFirestoreDocument,
  ) {
    fun read(collection: String) = get(ref.firestore.collection(collection).document(ref.id))
    val stored = read("payments")
    val payment =
        try {
          if (stored.exists()) stored.toFirestoreDocument().toPayment() else null
        } catch (_: PaymentFailure) {
          null
        }
    val order = document.toOrder() ?: throw HandoffPaymentNotConfirmed()
    val settlement = read("orderSettlements")
    if (read("refunds").exists() || !settlementAuthorizesHandoff(payment, order, settlement)) {
      throw HandoffPaymentNotConfirmed()
    }
  }

  /** Mirrors matchesHandoffSettlement in firestore.rules for the transaction's persisted reads. */
  private fun settlementAuthorizesHandoff(
      payment: Payment?,
      order: Order,
      settlement: DocumentSnapshot,
  ): Boolean {
    if (payment?.provider != "stripe" || !payment.authorizesHandoff(order)) return false
    return try {
      payment.withSettlement(order, settlement.toFirestoreDocument()).finalAmountCents != null
    } catch (_: PaymentFailure) {
      false
    }
  }

  /**
   * Resolves the persisted owner within the transaction, before session revalidation and writes.
   */
  private fun Transaction.readTripOwner(
      ref: DocumentReference,
      order: OrderFirestoreDocument,
  ): String {
    val tripId = order.data.getValue("tripId") as String
    return get(ref.firestore.collection("trips").document(tripId)).getString("ownerId")
        ?: throw transitionError(FirebaseFirestoreException.Code.INVALID_ARGUMENT)
  }

  /**
   * Runs only after the SDK transaction task fails. Firestore already retries transient errors
   * within its bounded attempt budget; a successful SDK retry never reaches this recovery path. A
   * final cancellation transport failure can still follow a commit, so reauthorize through the
   * read-only [readBack] without replaying the write. If connectivity is still unavailable, that
   * read fails too and its error propagates. An unchanged order preserves the original failure;
   * changed states are classified by the existing repository. A denial still permits the
   * server-validated late alternative, and a denied acceptance one fresh capacity read.
   */
  private suspend fun reconcileFailedTransition(
      failure: FirebaseFirestoreException,
      from: OrderStatus,
      target: OrderStatus,
      readBack: suspend () -> OrderFirestoreDocument,
      retryDenied: (suspend () -> OrderFirestoreDocument)?,
  ): OrderFirestoreDocument {
    if (failure.code != FirebaseFirestoreException.Code.PERMISSION_DENIED)
        return reconcileCancellationTransportFailure(failure, from, target, readBack)
    val persisted = readBack()
    if (persisted.data["status"] != from.name) return persisted
    if (retryDenied == null) throw failure
    return try {
      retryDenied()
    } catch (retryFailure: FirebaseFirestoreException) {
      if (retryFailure.code != FirebaseFirestoreException.Code.PERMISSION_DENIED)
          return reconcileCancellationTransportFailure(retryFailure, from, target, readBack)
      readBack().also { if (it.data["status"] == from.name) throw failure }
    }
  }

  /** Only a failed cancellation write permits recovery; a failed recovery read propagates. */
  private suspend fun reconcileCancellationTransportFailure(
      failure: FirebaseFirestoreException,
      from: OrderStatus,
      target: OrderStatus,
      readBack: suspend () -> OrderFirestoreDocument,
  ): OrderFirestoreDocument {
    if (
        target != OrderStatus.CANCELLED ||
            failure.toFirestoreFailure() != FirestoreFailure.NETWORK_UNAVAILABLE
    )
        throw failure
    return readBack().also { if (it.data["status"] == from.name) throw failure }
  }

  /**
   * Adds one terminal commitment in the order transaction. Rules validate the transform against the
   * persisted transition; callers never supply totals or a cancellation classification. The witness
   * is write-only to clients so authenticated summary reads expose counts alone.
   */
  private fun Transaction.recordReliability(
      ref: DocumentReference,
      ownerId: String,
      completed: Boolean,
  ) {
    set(
        ref.firestore.collection("reliabilitySummaries").document(ownerId),
        mapOf(
            "completedCount" to FieldValue.increment(if (completed) 1L else 0L),
            "lateCancellationCount" to FieldValue.increment(if (completed) 0L else 1L),
        ),
        SetOptions.merge(),
    )
    set(
        ref.firestore.collection("reliabilitySummaryWrites").document(ownerId),
        mapOf("lastOrderId" to ref.id),
    )
  }

  // Requester and owner cancellation publish the same terminal event set.
  override suspend fun cancel(id: String, requesterId: String): OrderFirestoreDocument =
      transitionOrder(id, requesterId, OrderStatus.PENDING, OrderStatus.CANCELLED, requester = true)

  /** Verifies Firebase and session identities on each transaction attempt. */
  private fun ensureDecisionIdentity(app: FirebaseApp, uid: String) {
    if (
        FirebaseAuth.getInstance(app).currentUser?.uid != uid ||
            (currentUserId != null && currentUserId.invoke() != uid)
    ) {
      throw transitionError(FirebaseFirestoreException.Code.UNAUTHENTICATED)
    }
  }

  private fun Transaction.readOrder(
      ref: DocumentReference,
      uid: String,
      requester: Boolean,
  ): OrderFirestoreDocument {
    val stored = get(ref)
    if (!stored.exists()) throw transitionError(FirebaseFirestoreException.Code.NOT_FOUND)
    val document = stored.toFirestoreDocument()
    val order =
        document.toOrder()
            ?: throw transitionError(FirebaseFirestoreException.Code.INVALID_ARGUMENT)
    val authorized =
        if (requester) {
          order.requesterId == uid
        } else {
          val trip = get(ref.firestore.collection("trips").document(order.tripId))
          trip.exists() && trip.getString("ownerId") == uid && order.requesterId != uid
        }
    if (!authorized) {
      throw transitionError(FirebaseFirestoreException.Code.PERMISSION_DENIED)
    }
    return document
  }

  private fun tripReference(tripId: String) =
      firestore.collection(TRIPS_COLLECTION).document(tripId)

  /** The trip counter move the rules require with each order creation and settlement (#449). */
  private fun openOrderCountMove(delta: Long) =
      mapOf(FIELD_OPEN_ORDER_COUNT to FieldValue.increment(delta))

  /** Private document naming the order that moves the counter, so the trip exposes no order ID. */
  private fun counterWitness(tripId: String) =
      firestore.collection(ORDER_COUNTER_WRITES_COLLECTION).document(tripId)

  private fun transitionError(code: FirebaseFirestoreException.Code) =
      FirebaseFirestoreException("Order transition failed", code)

  private fun Transaction.setDecisionEvent(
      ref: DocumentReference,
      order: OrderFirestoreDocument,
      target: OrderStatus,
  ) {
    val type =
        when (target) {
          OrderStatus.ACCEPTED -> NotificationEventType.ORDER_ACCEPTED
          OrderStatus.REJECTED -> NotificationEventType.ORDER_REJECTED
          OrderStatus.CANCELLED -> NotificationEventType.ORDER_CANCELLED
          OrderStatus.READY_FOR_HANDOFF -> NotificationEventType.ORDER_READY_FOR_HANDOFF
          else -> error("No decision notification for $target")
        }
    set(
        ref.firestore.collection(NotificationFirestoreData.EVENTS).document(type.eventId(ref.id)),
        publishedEvent(ref.id, order.data.getValue("requesterId") as String, type),
    )
  }

  /** Adds both immutable recipient events to the terminal order/counter transaction. */
  private fun Transaction.setCancellationEvents(
      ref: DocumentReference,
      order: OrderFirestoreDocument,
      ownerId: String,
  ) {
    val type = NotificationEventType.ORDER_CANCELLED
    setDecisionEvent(ref, order, OrderStatus.CANCELLED)
    set(
        ref.firestore
            .collection(NotificationFirestoreData.EVENTS)
            .document(type.eventId(ref.id, ownerId)),
        publishedEvent(ref.id, ownerId, type),
    )
  }

  private fun publishedEvent(id: String, recipient: String, type: NotificationEventType) =
      mapOf(
          NotificationFirestoreData.ORDER_ID to id,
          NotificationFirestoreData.RECIPIENT_ID to recipient,
          NotificationFirestoreData.TYPE to type.name,
          NotificationFirestoreData.OCCURRED_AT to FieldValue.serverTimestamp(),
      )
}

/**
 * Domain rejection surviving the SDK transaction callback; mapped to
 * [OrderError.PaymentNotConfirmed].
 */
internal class HandoffPaymentNotConfirmed : RuntimeException()

internal class TripFullException : RuntimeException()

private fun failure(error: OrderError) = RepositoryResult.Error(error)

/**
 * Maps the shared classifier from #209 to Order's existing errors, also used by notifications and
 * checklist persistence. Network/IO failures remain Unknown; wrapped causes are not unwrapped.
 * Coroutine cancellation must be rethrown by the calling session guard before reaching this mapper.
 */
internal fun Exception.toOrderError(): OrderError = toFirestoreFailure().toOrderError()

/** Keeps Order-specific outcomes separate from Trip/Product, including authentication failures. */
internal fun FirestoreFailure.toOrderError(): OrderError =
    when (this) {
      FirestoreFailure.UNAUTHENTICATED -> OrderError.NotAuthenticated
      FirestoreFailure.PERMISSION_DENIED -> OrderError.PermissionDenied
      FirestoreFailure.NOT_FOUND -> OrderError.NotFound
      FirestoreFailure.INVALID_DATA -> OrderError.InvalidData
      FirestoreFailure.NETWORK_UNAVAILABLE,
      FirestoreFailure.UNKNOWN -> OrderError.Unknown
    }

private fun decode(document: OrderFirestoreDocument): OrderResult<Order> =
    document.toOrder()?.let { RepositoryResult.Success(it) } ?: failure(OrderError.InvalidData)
