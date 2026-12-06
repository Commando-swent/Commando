package com.commando.app.data.repository.orders

// AI assistance: OpenAI Codex; trip-owner query (#147), error mapping (#193), Commando cancellation
// (#401), open-order counter (#449): Claude Code. Trusted reliability tracking (#387): OpenAI
// Codex.
// AI assistance: Claude Code, sign-out write gate (#542).
import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.data.repository.common.FirestoreDocument
import com.commando.app.data.repository.common.FirestoreFailure
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.isDocumentId
import com.commando.app.data.repository.common.observeServerDocuments
import com.commando.app.data.repository.common.requireServerConfirmation
import com.commando.app.data.repository.common.toFirestoreDocument
import com.commando.app.data.repository.common.toFirestoreFailure
import com.commando.app.data.repository.notifications.NotificationFirestoreData
import com.commando.app.data.repository.payments.PaymentFailure
import com.commando.app.data.repository.payments.toPayment
import com.commando.app.data.repository.payments.withSettlement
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
import com.google.firebase.firestore.WriteBatch
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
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
) : OrderRepository {
  constructor(
      currentUserId: () -> String?,
      firestore: FirebaseFirestore? = null,
  ) : this(
      FirebaseOrderFirestoreDataSource(firestore, currentUserId = currentUserId),
      currentUserId,
  )

  private val submissions = Mutex()
  private val pending = mutableMapOf<Pair<String, OrderDraft>, String>()

  override suspend fun createOrder(draft: OrderDraft): OrderResult<Order> = submissions.withLock {
    session { uid -> createForSession(draft, uid) }
  }

  private suspend fun createForSession(draft: OrderDraft, uid: String): OrderResult<Order> {
    val input = draft.copy(items = ArrayList(draft.items))
    if (!input.isValid() || !input.tripId.isDocumentId()) return failure(OrderError.InvalidData)
    val key = uid to input
    // Retain the ID across uncertain writes/confirmation failures, including cancellation.
    pending[key]?.let { id ->
      source.get(id)?.let { document ->
        val result = decode(document)
        if (result is RepositoryResult.Success && sameSession(uid)) pending.remove(key)
        return result
      }
    }
    val trip = source.getTrip(input.tripId) ?: return failure(OrderError.NotFound)
    if (!sameSession(uid)) return failure(OrderError.NotAuthenticated)
    if (trip["ownerId"] == uid) return failure(OrderError.OwnTrip)
    val departure = trip["scheduledAt"] as? Timestamp
    if (trip["status"] != "PUBLISHED" || departure == null || departure.toInstant() <= now()) {
      return failure(OrderError.InvalidData)
    }
    val id = pending.getOrPut(key, newId)
    val result =
        decode(
            source.create(
                id,
                input.firestoreFields(uid),
            )
        )
    if (result is RepositoryResult.Success && sameSession(uid)) pending.remove(key)
    return result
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

  /** Checks trip ownership, then reads the trip's orders from the server; see the interface. */
  override suspend fun getOrdersForTrip(tripId: String): OrderResult<List<Order>> = session { uid ->
    if (!tripId.isDocumentId()) return@session failure(OrderError.InvalidData)
    // Rules enforce ownership independently; this check also covers a readable PUBLISHED trip.
    if (source.getTrip(tripId)?.get("ownerId") != uid) {
      return@session failure(OrderError.PermissionDenied)
    }
    if (!sameSession(uid)) return@session failure(OrderError.NotAuthenticated)
    val documents = source.getForTrip(tripId)
    val orders = documents.map { it.toOrder() ?: return@session failure(OrderError.InvalidData) }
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

  /** Writes the order and placement event atomically, then confirms the server snapshot. */
  suspend fun create(id: String, data: Map<String, Any?>): OrderFirestoreDocument

  /** Server snapshot, or null for a readable missing document; denied reads still throw. */
  suspend fun get(id: String): OrderFirestoreDocument?

  /** Server query filtered by the persisted requester; the repository applies shared ordering. */
  suspend fun getMine(uid: String): List<OrderFirestoreDocument>

  /** Server read of every order whose `tripId` is [tripId]; the rules restrict it to the owner. */
  suspend fun getForTrip(tripId: String): List<OrderFirestoreDocument>

  fun observeMine(uid: String): Flow<List<OrderFirestoreDocument>?> = flow {
    error("Live orders unsupported")
  }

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
    val trip = getTrip(data.getValue("tripId") as String)
    val recipient =
        trip?.get("ownerId") as? String
            ?: throw FirebaseFirestoreException(
                "Order creation failed",
                FirebaseFirestoreException.Code.NOT_FOUND,
            )
    // The trip read above suspends: sign-out may have started, so the gate admits the batch (#542).
    writes
        .enqueue {
          firestore.runBatch { batch ->
            batch.set(ref, data)
            batch.setEvent(id, recipient, NotificationEventType.ORDER_PLACED)
            val tripId = data.getValue("tripId") as String
            batch.update(tripReference(tripId), openOrderCountMove(1))
            batch.set(counterWitness(tripId), mapOf(FIELD_LAST_ORDER_ID to id))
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

  override fun observeMine(uid: String) =
      orders.whereEqualTo("requesterId", uid).observeServerDocuments(firestore, uid)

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
      val document = transaction.readOrder(ref, uid, requester)
      val changesOrder = write && document.canTransition(from, expectedRevision)
      if (changesOrder && from == OrderStatus.ACCEPTED && target == OrderStatus.READY_FOR_HANDOFF) {
        transaction.requireHandoffPayment(ref, document)
      }
      val ownerId =
          if (
              changesOrder && (target == OrderStatus.DELIVERED || target == OrderStatus.CANCELLED)
          ) {
            transaction.readTripOwner(ref, document)
          } else null
      // Retried callbacks authorize current persisted data before writing.
      ensureSession()
      if (changesOrder) {
        transaction.applyOrderTransition(
            ref,
            document,
            target,
            ownerId,
            notifyRequester = !requester,
            countLateCancellation,
        )
      } else document
    }
    suspend fun readBack() = attempt(write = false).await().also { ensureSession() }
    // The owner cannot read the requester's ORDER_ACCEPTED event to select the late path directly.
    // Firestore rules classify cancellation using server-side timing; denial alone proves nothing.
    val retryLateCancellation: (suspend () -> OrderFirestoreDocument)? =
        if (!requester && from == OrderStatus.ACCEPTED && target == OrderStatus.CANCELLED) {
          { attempt(write = true, countLateCancellation = true).await() }
        } else null
    return try {
          attempt(write = true).await()
        } catch (failure: FirebaseFirestoreException) {
          reconcileFailedTransition(failure, from, target, ::readBack, retryLateCancellation)
        }
        .also { ensureSession() }
  }

  /** Applies transition writes after all transactional reads and session checks. */
  private fun Transaction.applyOrderTransition(
      ref: DocumentReference,
      document: OrderFirestoreDocument,
      target: OrderStatus,
      ownerId: String?,
      notifyRequester: Boolean,
      countLateCancellation: Boolean,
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
    if (target != OrderStatus.CANCELLED) {
      if (notifyRequester) setDecisionEvent(ref, document, target)
    }
    if (!target.blocksTripCompletion()) {
      val tripId = document.data.getValue("tripId") as String
      update(tripReference(tripId), openOrderCountMove(-1))
      set(counterWitness(tripId), mapOf(FIELD_LAST_ORDER_ID to ref.id))
    }
    return document.copy(data = document.data + ("status" to status))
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
   * server-validated late alternative.
   */
  private suspend fun reconcileFailedTransition(
      failure: FirebaseFirestoreException,
      from: OrderStatus,
      target: OrderStatus,
      readBack: suspend () -> OrderFirestoreDocument,
      retryLateCancellation: (suspend () -> OrderFirestoreDocument)?,
  ): OrderFirestoreDocument {
    if (failure.code != FirebaseFirestoreException.Code.PERMISSION_DENIED)
        return reconcileCancellationTransportFailure(failure, from, target, readBack)
    val persisted = readBack()
    if (persisted.data["status"] != from.name) return persisted
    if (retryLateCancellation == null) throw failure
    return try {
      retryLateCancellation()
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

  private fun WriteBatch.setEvent(id: String, recipient: String, type: NotificationEventType) {
    set(
        firestore.collection(NotificationFirestoreData.EVENTS).document(type.eventId(id)),
        publishedEvent(id, recipient, type),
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
