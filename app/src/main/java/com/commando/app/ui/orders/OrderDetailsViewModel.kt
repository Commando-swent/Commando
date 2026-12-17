package com.commando.app.ui.orders

// AI assistance: OpenAI Codex (session guard, offline rating and deadline clock #710).
// Cancellation (#402) and the payment-read block before cancelling (#621): Claude Code.
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.catalogue.ProductRepository
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.PaymentResult
import com.commando.app.data.repository.payments.ProviderCheckout
import com.commando.app.data.repository.ratings.RatingError
import com.commando.app.data.repository.ratings.RatingRepository
import com.commando.app.data.repository.ratings.RatingResult
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.MAX_RATING_COMMENT_LENGTH
import com.commando.app.model.NewRating
import com.commando.app.model.Order
import com.commando.app.model.OrderDecision
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.Payment
import com.commando.app.model.PaymentStatus
import com.commando.app.model.Product
import com.commando.app.model.Rating
import com.commando.app.model.RefundStatus
import com.commando.app.model.Trip
import com.commando.app.model.TripStatus
import com.commando.app.model.authorizesHandoff
import com.commando.app.model.isActiveForTracking
import com.commando.app.model.normalizeRatingComment
import com.commando.app.ui.common.runUiOperation
import com.commando.app.ui.session.SessionGuard
import java.time.Instant
import kotlin.time.toKotlinDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Waits for the latest deadline in the caller's scope. Null cancels the previous wait. */
internal suspend fun <T> MutableStateFlow<T>.onDeadline(
    now: () -> Instant,
    deadlineOf: (T) -> Instant?,
    reached: (T) -> T,
) {
  map(deadlineOf).distinctUntilChanged().collectLatest { deadline ->
    if (deadline == null) return@collectLatest
    delay(java.time.Duration.between(now(), deadline).toKotlinDuration())
    update { if (deadlineOf(it) == deadline) reached(it) else it }
  }
}

private fun Order.paymentDeadlinePassed(now: () -> Instant = Instant::now): Boolean =
    paymentDueAt?.let { now() >= it } == true

/** Mutually exclusive feedback for the latest order-status operation. */
sealed interface OrderMutationState {
  data object Idle : OrderMutationState

  data object Saving : OrderMutationState

  data object Saved : OrderMutationState

  data class Failed(val error: OrderError) : OrderMutationState
}

internal val RATING_SCORE_RANGE = 1..5

/** Transient receipt feedback, independent of the submitted rating loaded with order details. */
data class RatingDialogState(
    val visible: Boolean = false,
    /** Selected score in 1..5; 0 means no selection. */
    val score: Int = 0,
    val comment: String = "",
    val submitting: Boolean = false,
    val error: RatingError? = null,
    val submitted: Boolean = false,
) {
  /** Matches repository normalization: blank comments are absent before length validation. */
  val commentTooLong: Boolean
    get() = (normalizeRatingComment(comment)?.length ?: 0) > MAX_RATING_COMMENT_LENGTH

  /** Only unexpected failures can be retried within this receipt flow. */
  val terminalError: Boolean
    get() = error != null && error != RatingError.Unknown

  /** Input validity is independent of submission progress and repository errors. */
  val valid: Boolean
    get() = score in RATING_SCORE_RANGE && !commentTooLong
}

sealed class OrderDetailsUiState {
  /** Only dated orders replace the whole panel when provider data is refreshed. */
  internal fun requiresOrderReload() = this is Content && order.paymentDueAt != null

  data object Loading : OrderDetailsUiState()

  data class Content(
      val order: Order,
      val trip: Trip,
      val viewerId: String? = null,
      val mutation: OrderMutationState = OrderMutationState.Idle,
      /** Repository-confirmed requester feedback; absent while loading or unavailable. */
      val submittedRating: Rating? = null,
      /**
       * Latest participant-authorized payment read; null while loading or when unconfigured.
       * Refresh and cancellation preflight reconcile this value before checking the refund.
       */
      val payment: PaymentResult<Payment?>? = null,
      val live: Boolean = true,
      val cachedAt: Instant? = null,
      val refund: RefundUiState = RefundUiState.Hidden,
      val providerCheckout: Boolean = false,
      /**
       * The ViewModel supplies its clock's snapshot; the default preserves standalone UI callers.
       */
      val deadlinePassed: Boolean = order.paymentDeadlinePassed(),
      /** Retained payment is display-only while refresh failed; sensitive actions stay disabled. */
      val paymentRefreshError: PaymentError? = null,
  ) : OrderDetailsUiState() {
    private val isEligibleOwner: Boolean
      get() =
          live &&
              viewerId != null &&
              viewerId == trip.ownerId &&
              order.tripId == trip.id &&
              order.requesterId != trip.ownerId

    /** A live trip owner can attach photos through handoff, until delivery. */
    internal val canAttachReceipt: Boolean
      get() =
          isEligibleOwner &&
              order.status in listOf(OrderStatus.ACCEPTED, OrderStatus.READY_FOR_HANDOFF)

    /** Requester-only entry point; the tracking repository independently checks access. */
    val canTrack: Boolean
      get() =
          live &&
              viewerId != null &&
              viewerId == order.requesterId &&
              order.tripId == trip.id &&
              order.status.isActiveForTracking()

    /** The repository independently authorizes these persisted participants. */
    val isChatParticipant: Boolean
      get() =
          viewerId != null &&
              order.tripId == trip.id &&
              (viewerId == order.requesterId || viewerId == trip.ownerId)

    val canOpenChat: Boolean
      get() = isChatParticipant && order.status != OrderStatus.PENDING

    val canDecide: Boolean
      get() = isEligibleOwner && order.status == OrderStatus.PENDING

    private val isHandoffStage: Boolean
      get() =
          isEligibleOwner &&
              order.status == OrderStatus.ACCEPTED &&
              refund != RefundUiState.Loading &&
              (refund as? RefundUiState.Content)?.refund == null

    /** Loading or unreadable payments never enable handoff; the repository re-checks it (#420). */
    private val paymentAuthorizesHandoff: Boolean
      get() {
        val stored = (payment as? RepositoryResult.Success)?.data
        return paymentRefreshError == null &&
            (!providerCheckout || stored?.provider == "stripe") &&
            stored.authorizesHandoff(order)
      }

    /** An unsettled payment must be resolved before cancellation. */
    val paymentUnresolved: Boolean
      get() =
          providerCheckout &&
              (payment as? RepositoryResult.Success)?.data?.status.let {
                it == PaymentStatus.PENDING || it == PaymentStatus.UNCERTAIN
              }

    val canMarkReadyForHandoff: Boolean
      get() = isHandoffStage && paymentAuthorizesHandoff

    /** The owner sees the handoff action disabled, with its reason, until payment is confirmed. */
    val awaitsHandoffPayment: Boolean
      get() = isHandoffStage && !paymentAuthorizesHandoff && (!deadlinePassed || paymentUnresolved)

    /**
     * Presentation eligibility; the repository independently authorizes the persisted requester.
     */
    val canConfirmReceipt: Boolean
      get() =
          live &&
              !viewerId.isNullOrBlank() &&
              viewerId == order.requesterId &&
              order.tripId == trip.id &&
              order.status == OrderStatus.READY_FOR_HANDOFF

    /** Presentation eligibility; session validity and the one-time offer are checked separately. */
    val canRate: Boolean
      get() =
          live &&
              !viewerId.isNullOrBlank() &&
              viewerId == order.requesterId &&
              order.tripId == trip.id &&
              order.requesterId != trip.ownerId &&
              order.status == OrderStatus.DELIVERED

    val isSaving: Boolean
      get() = mutation == OrderMutationState.Saving

    val canExpire: Boolean
      get() =
          isEligibleOwner &&
              order.status == OrderStatus.ACCEPTED &&
              deadlinePassed &&
              payment is RepositoryResult.Success &&
              payment.data?.status.let { it == null || it == PaymentStatus.FAILED }

    /** Requester checkout entry; fails closed until the persisted payment was read. */
    val canPay: Boolean
      get() =
          live &&
              !viewerId.isNullOrBlank() &&
              viewerId == order.requesterId &&
              order.tripId == trip.id &&
              order.status == OrderStatus.ACCEPTED &&
              !deadlinePassed &&
              payment is RepositoryResult.Success &&
              payment.data?.status != PaymentStatus.CONFIRMED

    /**
     * Presentation eligibility only; [OrderRepository.cancelOrder] enforces persisted ownership.
     */
    val canCancel: Boolean
      get() =
          live &&
              viewerId != null &&
              viewerId == order.requesterId &&
              order.tripId == trip.id &&
              order.status == OrderStatus.PENDING

    /**
     * Owner-only presentation eligibility for cancelling an accepted order;
     * [OrderRepository.cancelAcceptedOrder] enforces persisted ownership and status.
     */
    val canCancelAccepted: Boolean
      get() =
          isEligibleOwner &&
              order.status == OrderStatus.ACCEPTED &&
              !paymentUnresolved &&
              paymentRefreshError == null &&
              // Require fresh payment evidence after reconnecting (#621).
              (!providerCheckout || payment is RepositoryResult.Success) &&
              (!deadlinePassed ||
                  (payment as? RepositoryResult.Success)?.data?.status == PaymentStatus.CONFIRMED)

    /** Editing is requester-only and additionally requires an open trip. */
    val canEdit: Boolean
      get() = canCancel && trip.status == TripStatus.PUBLISHED && viewerId != trip.ownerId
  }

  data object NotFound : OrderDetailsUiState()

  data object OfflineUnavailable : OrderDetailsUiState()

  data object SessionEnded : OrderDetailsUiState()

  sealed class Error : OrderDetailsUiState() {
    data class OrderFailure(val error: OrderError) : Error()

    data class TripFailure(val error: TripError) : Error()
  }
}

/**
 * Loads an authorized order before its trip; repositories own all access decisions.
 *
 * [ratingRepositoryFactory] is invoked lazily when ratings are first needed, using an identity
 * permanently invalidated by an observed session change. Existing order-only callers may omit it;
 * rating operations require a configured factory, supplied by the production navigation route.
 */
class OrderDetailsViewModel(
    private val orderId: String,
    private val orderRepository: OrderRepository,
    private val tripRepository: TripRepository,
    private val currentUserId: () -> String? = { null },
    sessionChanges: Flow<String?> = emptyFlow(),
    ratingRepositoryFactory: ((() -> String?) -> RatingRepository)? = null,
    paymentRepositoryFactory: ((() -> String?) -> PaymentRepository)? = null,
    private val cache: SessionCache? = null,
    private val online: StateFlow<Boolean>? = null,
    private val productRepository: Lazy<ProductRepository>? = null,
    /** Current time used for deadline snapshots and waits; injectable for deterministic tests. */
    private val now: () -> Instant = Instant::now,
) : ViewModel() {
  private val mutableState = MutableStateFlow<OrderDetailsUiState>(OrderDetailsUiState.Loading)
  val uiState: StateFlow<OrderDetailsUiState> = mutableState.asStateFlow()
  private val mutableProductPhotos = MutableStateFlow<Map<String, Product>>(emptyMap())
  val productPhotos = mutableProductPhotos.asStateFlow()
  private var photoJob: Job? = null
  private var photoRequestIds = emptyList<String>()
  private val mutableRating = MutableStateFlow(RatingDialogState())
  val ratingState: StateFlow<RatingDialogState> = mutableRating.asStateFlow()
  private var ratingOffered = false
  private var ratingUncertain = false
  private val detailsKey = orderDetailsKey(orderId)
  private val observationRetries = MutableStateFlow(0L)
  private val observationsAllowed = MutableStateFlow(true)
  private var readJob: Job? = null
  private val isLoading: Boolean
    get() = readJob?.isActive == true

  private val isOffline: Boolean
    get() = online?.value == false

  private val ratingsConfigured = ratingRepositoryFactory != null
  private var ratingSubmitJob: Job? = null
  private var ratingReadJob: Job? = null
  private var ratingReadGeneration = 0L
  private var paymentReadJob: Job? = null

  private val session = SessionGuard(currentUserId)
  // One session-bound instance, as for ratings, shared by payment status and refunds (#407).
  private val paymentRepository = paymentRepositoryFactory?.invoke {
    if (session.hasEnded()) null else session.initialUserId
  }
  internal val usesProvider = paymentRepository is ProviderCheckout
  private val ratingRepository: RatingRepository by lazy {
    checkNotNull(ratingRepositoryFactory) { "Rating repository factory is required" }
        .invoke { if (session.hasEnded()) null else session.initialUserId }
  }

  private val refunds = paymentRepository?.let { repository ->
    OrderRefundController(
        orderId,
        repository,
        { if (session.hasEnded()) null else session.initialUserId },
        viewModelScope,
    ) { refund ->
      val current = mutableState.value as? OrderDetailsUiState.Content
      if (current?.live == true && !isOffline && !endSessionIfChanged())
          mutableState.value = current.copy(refund = refund)
    }
  }

  init {
    viewModelScope.launch {
      mutableState.onDeadline(
          now,
          { (it as? OrderDetailsUiState.Content)?.order?.paymentDueAt },
      ) {
        (it as OrderDetailsUiState.Content).copy(deadlinePassed = true)
      }
    }
    viewModelScope.launch {
      sessionChanges.collect { userId ->
        if (session.hasEnded(userId)) {
          observationsAllowed.value = false
          refunds?.endSession()
          invalidateRatingRead()
          invalidatePaymentRead()
          clearItemPhotos()
          mutableState.value = OrderDetailsUiState.SessionEnded
          mutableRating.value = RatingDialogState()
        }
      }
    }
    (paymentRepository as? ProviderCheckout)?.let { checkout ->
      viewModelScope.launch { checkout.changes(orderId).collect { refreshProviderPayment() } }
    }
    online?.let {
      viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
        it.drop(1).collect { connected -> if (connected) load() else offline() }
      }
    }
    load()
  }

  /** Hydrates missing photos when the item list is open. Confirmed photos survive collapse. */
  fun loadItemPhotos() {
    val repository = productRepository ?: return
    if (endSessionIfChanged() || isOffline) return
    val content = mutableState.value as? OrderDetailsUiState.Content ?: return
    if (!content.live) return
    val missing =
        content.order.items.map(OrderItem::productId).filterNot(productPhotos.value::containsKey)
    if (missing.isEmpty() || (photoJob?.isActive == true && photoRequestIds == missing)) return
    photoJob?.cancel()
    photoRequestIds = missing
    photoJob = viewModelScope.launch {
      val photos =
          runUiOperation(onFailure = { emptyList() }) { repository.value.getOrderProducts(missing) }
      ensureActive()
      if (!endSessionIfChanged()) {
        val current = mutableState.value as? OrderDetailsUiState.Content
        val active = current?.order?.items.orEmpty().mapTo(mutableSetOf(), OrderItem::productId)
        mutableProductPhotos.update { saved ->
          saved + photos.filter { it.id in active && it.id in missing }.associateBy(Product::id)
        }
      }
    }
  }

  private fun clearItemPhotos() {
    photoJob?.cancel()
    mutableProductPhotos.value = emptyMap()
  }

  /** Collected only by the visible route; cancellation removes the repository listener. */
  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  internal fun observeOrderUpdates(returningFromPicker: Boolean = false): Job =
      viewModelScope.launch {
        var pickerReturn = returningFromPicker
        combine(observationRetries, observationsAllowed, online ?: flowOf(true)) {
                _,
                allowed,
                connected ->
              allowed to connected
            }
            .flatMapLatest { (allowed, connected) ->
              if (!allowed) emptyFlow()
              else if (!connected) flowOf(null)
              else
                  flow<OrderResult<Order>?> {
                    try {
                      emitAll(orderRepository.observeOrder(orderId))
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                      throw cancelled
                    } catch (_: Exception) {
                      emit(RepositoryResult.Error(OrderError.Unknown))
                    }
                  }
            }
            .distinctUntilChanged()
            .collectLatest { result ->
              // Firestore always emits null on subscription, even online. Reconfirm from the
              // server on picker return. A newer snapshot supersedes this read via collectLatest.
              val initial = pickerReturn
              pickerReturn = false
              applyObservedOrder(reconfirmOrder(result, initial))
            }
      }

  private suspend fun reconfirmOrder(
      result: OrderResult<Order>?,
      pickerReturn: Boolean,
  ): OrderResult<Order>? {
    if (!pickerReturn || result != null || isOffline) return result
    return try {
      orderRepository.getOrderById(orderId)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
  }

  private suspend fun applyObservedOrder(result: OrderResult<Order>?) {
    if (endSessionIfChanged()) return
    if (isOffline || result == null) {
      offline()
      return
    }
    if (result is RepositoryResult.Error) {
      readJob?.cancel()
      invalidateRatingRead()
      mutableRating.value = RatingDialogState()
      invalidatePaymentRead()
      mutableState.value =
          rememberDetails(
              if (result.error == OrderError.NotFound) OrderDetailsUiState.NotFound
              else OrderDetailsUiState.Error.OrderFailure(result.error)
          )
      return
    }
    // A snapshot captured before a pending read/mutation completes may already be superseded.
    val deferred =
        readJob?.isActive == true ||
            (mutableState.value as? OrderDetailsUiState.Content)?.isSaving == true
    readJob?.join()
    uiState.first { (it as? OrderDetailsUiState.Content)?.isSaving != true }
    ratingState.first { !it.visible }
    currentCoroutineContext().ensureActive()
    if (endSessionIfChanged() || isOffline) return
    val current = mutableState.value as? OrderDetailsUiState.Content
    val observed = (result as RepositoryResult.Success).data
    if (current == null || current.order.tripId != observed.tripId) {
      load()
      readJob?.join()
      return
    }
    if (current.order == observed && current.live) return
    val confirmed =
        current.copy(
            order = observed,
            live = true,
            cachedAt = null,
            mutation = OrderMutationState.Idle,
            submittedRating = null,
            payment = null,
            refund = RefundUiState.Hidden,
            paymentRefreshError = null,
            deadlinePassed = observed.paymentDueAt?.let { Instant.now() >= it } == true,
        )
    if (deferred) {
      load(current to confirmed)
      readJob?.join()
      return
    }
    invalidateRatingRead()
    invalidatePaymentRead()
    mutableState.value = rememberDetails(confirmed)
    loadPayment()
    loadSubmittedRating()
  }

  private fun offline() {
    readJob?.cancel()
    invalidateRatingRead()
    invalidatePaymentRead()
    mutableRating.value = RatingDialogState()
    val current = mutableState.value as? OrderDetailsUiState.Content
    mutableState.value =
        if (endSessionIfChanged()) OrderDetailsUiState.SessionEnded
        else
            cachedDetails()?.copy(mutation = current?.mutation ?: OrderMutationState.Idle)
                ?: OrderDetailsUiState.OfflineUnavailable
  }

  private fun cachedDetails(): OrderDetailsUiState.Content? =
      cache?.get(detailsKey)?.let {
        OrderDetailsUiState.Content(
            it.value.first,
            it.value.second,
            session.initialUserId,
            live = false,
            cachedAt = it.confirmedAt,
            deadlinePassed = it.value.first.paymentDeadlinePassed(now),
        )
      }

  private fun rememberDetails(state: OrderDetailsUiState): OrderDetailsUiState {
    if (cache == null) return state
    return when {
      state is OrderDetailsUiState.Content ->
          if (cache.put(detailsKey, state.order to state.trip)) state
          else OrderDetailsUiState.SessionEnded
      state == OrderDetailsUiState.Error.OrderFailure(OrderError.Unknown) ||
          state == OrderDetailsUiState.Error.TripFailure(TripError.NetworkError) ||
          state == OrderDetailsUiState.Error.TripFailure(TripError.Unknown) ->
          cachedDetails() ?: state
      else -> {
        cache.remove(detailsKey)
        state
      }
    }
  }

  /**
   * Reloads order details and eligible submitted feedback without interrupting the rating dialog.
   */
  fun retry() {
    observationRetries.value++
    load()
  }

  /** Reloads dated orders with their payment when returning from another screen. */
  internal fun refreshOrderAndPayment() {
    if (mutableState.value.requiresOrderReload()) load() else refreshProviderPayment()
  }

  private fun load(
      confirmedFallback: Pair<OrderDetailsUiState.Content, OrderDetailsUiState.Content>? = null
  ) {
    if (isOffline) {
      offline()
      return
    }
    val content = mutableState.value as? OrderDetailsUiState.Content
    // Only a displayed dialog can hold a refresh to preserve its input.
    if (isLoading || session.ended || content?.isSaving == true) return
    if (content?.live == true && mutableRating.value.visible) return
    val retainSettlement =
        usesProvider &&
            (content?.payment as? RepositoryResult.Success)?.data?.settlement?.status?.let {
              it != RefundStatus.CONFIRMED
            } == true
    // Set before launching so rapid retries cannot start simultaneous loads.
    invalidateRatingRead()
    invalidatePaymentRead()
    // The resumed listener can race an order mutation. Keep the picker and upload alive only
    // while both snapshots still authorize this owner. The server read still decides the final
    // state.
    if (
        confirmedFallback == null ||
            !confirmedFallback.first.canAttachReceipt ||
            !confirmedFallback.second.canAttachReceipt
    ) {
      mutableState.value = OrderDetailsUiState.Loading
    }
    val job =
        viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
          val state = fetchOrder().withConfirmedFallback(confirmedFallback)
          currentCoroutineContext().ensureActive()
          if (endSessionIfChanged()) return@launch
          val refreshed =
              if (retainSettlement && state is OrderDetailsUiState.Content && state.live)
                  state.copy(
                      payment = content.payment,
                      refund =
                          content.refund.takeUnless { it == RefundUiState.Loading }
                              ?: RefundUiState.Hidden,
                      paymentRefreshError = content.paymentRefreshError,
                  )
              else state
          mutableState.value = rememberDetails(refreshed)
          if ((mutableState.value as? OrderDetailsUiState.Content)?.live == true) {
            loadPayment(loadRefund = !retainSettlement, reconcileSettlement = retainSettlement)
            loadSubmittedRating()
          }
        }
    readJob = job
    job.start()
  }

  private fun OrderDetailsUiState.withConfirmedFallback(
      confirmed: Pair<OrderDetailsUiState.Content, OrderDetailsUiState.Content>?
  ): OrderDetailsUiState =
      if (confirmed != null && isTransientReadFailure())
          reconcileOrderConfirmations(confirmed.first, confirmed.second)
      else this

  private fun OrderDetailsUiState.isTransientReadFailure(): Boolean =
      this == OrderDetailsUiState.Error.OrderFailure(OrderError.Unknown) ||
          this == OrderDetailsUiState.Error.OrderFailure(OrderError.NetworkError) ||
          this == OrderDetailsUiState.Error.TripFailure(TripError.Unknown) ||
          this == OrderDetailsUiState.Error.TripFailure(TripError.NetworkError)

  private fun endSessionIfChanged(): Boolean {
    if (session.hasEnded()) {
      observationsAllowed.value = false
      refunds?.endSession()
      invalidateRatingRead()
      invalidatePaymentRead()
      clearItemPhotos()
      mutableState.value = OrderDetailsUiState.SessionEnded
      mutableRating.value = RatingDialogState()
      return true
    }
    return false
  }

  private fun invalidateRatingRead() {
    ratingReadGeneration++
    ratingReadJob?.cancel()
    ratingReadJob = null
  }

  private fun invalidatePaymentRead() {
    refunds?.cancelRead()
    paymentReadJob?.cancel()
    paymentReadJob = null
  }

  /** Reconciles payment status through one session-bound read before optional refund feedback. */
  private fun loadPayment(loadRefund: Boolean = true, reconcileSettlement: Boolean = false) {
    val content = mutableState.value as? OrderDetailsUiState.Content ?: return
    val repository = paymentRepository ?: return
    val viewer = session.initialUserId
    if (viewer == null || (viewer != content.order.requesterId && viewer != content.trip.ownerId)) {
      return
    }
    if (endSessionIfChanged() || paymentReadJob?.isActive == true) return
    if (loadRefund) {
      refunds?.cancelRead()
      mutableState.value = content.copy(refund = RefundUiState.Loading)
    }
    paymentReadJob = viewModelScope.launch {
      if (reconcileSettlement && !recoverSettlement(repository)) return@launch
      val result = readPayment(repository)
      currentCoroutineContext().ensureActive()
      if (endSessionIfChanged()) return@launch
      val current = mutableState.value as? OrderDetailsUiState.Content ?: return@launch
      val updated = current.withPaymentRead(result, reconcileSettlement)
      mutableState.value = updated
      if (loadRefund) refunds?.load(result, updated.canCancel || updated.canCancelAccepted)
    }
  }

  /** Keeps retry context on refresh failure and clears it after a successful read. */
  private fun OrderDetailsUiState.Content.withPaymentRead(
      result: PaymentResult<Payment?>,
      retainSettlement: Boolean,
  ): OrderDetailsUiState.Content {
    if (retainSettlement && result is RepositoryResult.Error)
        return copy(paymentRefreshError = result.error)
    val confirmedSettlement =
        usesProvider &&
            (result as? RepositoryResult.Success)?.data?.let {
              it.status == PaymentStatus.CONFIRMED &&
                  it.settlement?.status == RefundStatus.CONFIRMED
            } == true
    val obsoleteHandoffRefund =
        (mutation as? OrderMutationState.Failed)?.error.let {
          it == OrderError.HandoffRefundPending || it == OrderError.HandoffRefundFailed
        }
    return copy(
        payment = result,
        paymentRefreshError = null,
        mutation =
            if (confirmedSettlement && obsoleteHandoffRefund) OrderMutationState.Idle else mutation,
    )
  }

  /** Stops the payment read if recovery fails or its session is no longer current. */
  private suspend fun recoverSettlement(repository: PaymentRepository): Boolean {
    val recovery =
        try {
          repository.getRefund(orderId)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (failure: Exception) {
          currentCoroutineContext().ensureActive()
          RepositoryResult.Error(PaymentError.UNKNOWN)
        }
    currentCoroutineContext().ensureActive()
    if (endSessionIfChanged()) return false
    if (recovery !is RepositoryResult.Error) return true
    val current = mutableState.value as? OrderDetailsUiState.Content ?: return false
    mutableState.value = current.copy(paymentRefreshError = recovery.error)
    return false
  }

  /** Reconciles the shared provider status without interrupting other order actions. */
  internal fun refreshProviderPayment() {
    if (!usesProvider || endSessionIfChanged() || isOffline) return
    val content = mutableState.value as? OrderDetailsUiState.Content ?: return
    if (content.live && !content.isSaving && content.order.status == OrderStatus.ACCEPTED)
        loadPayment(
            loadRefund = false,
            reconcileSettlement =
                (content.payment as? RepositoryResult.Success)?.data?.settlement?.status?.let {
                  it != RefundStatus.CONFIRMED
                } == true,
        )
  }

  /** Re-reads payment and refund status without submitting a second operation. */
  fun refreshRefund() {
    if (endSessionIfChanged() || isOffline) return
    val content = mutableState.value as? OrderDetailsUiState.Content ?: return
    if (content.live && !content.isSaving) loadPayment()
  }

  private fun loadSubmittedRating() {
    val content = mutableState.value as? OrderDetailsUiState.Content ?: return
    if (
        !ratingsConfigured ||
            !content.canRate ||
            content.order.id != orderId ||
            content.submittedRating != null ||
            ratingReadJob?.isActive == true ||
            endSessionIfChanged()
    )
        return
    val generation = ratingReadGeneration
    ratingReadJob = viewModelScope.launch {
      if (endSessionIfChanged() || generation != ratingReadGeneration) return@launch
      val result =
          try {
            ratingRepository.getRatingForOrder(orderId)
          } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            RepositoryResult.Error(RatingError.Unknown)
          }
      currentCoroutineContext().ensureActive()
      if (endSessionIfChanged() || generation != ratingReadGeneration) return@launch
      if (result is RepositoryResult.Success) publishSubmittedRating(result.data)
    }
  }

  private fun publishSubmittedRating(rating: Rating?) {
    val content = mutableState.value as? OrderDetailsUiState.Content ?: return
    if (content.canRate && content.order.id == orderId && rating?.orderId == orderId)
        mutableState.value = content.copy(submittedRating = rating)
  }

  /** Saves an eligible owner's decision; concurrent taps are ignored until it finishes. */
  fun decide(decision: OrderDecision) =
      saveOrder(isAllowed = { it.canDecide }) {
        orderRepository.decideOrder(orderId, decision, it.order.revision)
      }

  /** Marks an accepted order ready, displaying only repository-confirmed status and feedback. */
  fun markReadyForHandoff() =
      saveOrder(
          isAllowed = { it.canMarkReadyForHandoff },
          onSuccess = { if (usesProvider) loadPayment() },
      ) {
        val prepared = (paymentRepository as? ProviderCheckout)?.prepareHandoff(orderId)
        if (prepared is RepositoryResult.Error) prepared
        else orderRepository.markReadyForHandoff(orderId)
      }

  /**
   * Submits a confirmed cancellation: a pending order for its requester, or an accepted order for
   * the trip owner.
   *
   * The screen asks for confirmation before calling this action. Repeated taps while saving are
   * ignored. Only the repository result updates the displayed order; a recoverable failure keeps
   * the last confirmed content for retry, and a conflict displays the persisted winner. Results
   * arriving after the session ends are discarded.
   */
  fun cancel() =
      saveOrder(isAllowed = { it.canCancel || it.canCancelAccepted }) {
        if (!refundAllowsCancellation()) return@saveOrder null
        if (it.canCancelAccepted) orderRepository.cancelAcceptedOrder(orderId)
        else orderRepository.cancelOrder(orderId)
      }

  /** Requests server-validated, penalty-free closure of an unpaid order. */
  fun expireUnpaidOrder() =
      saveOrder(isAllowed = { it.canExpire }) { orderRepository.expireUnpaidOrder(orderId) }

  private suspend fun refundAllowsCancellation(): Boolean {
    paymentReadJob?.join()
    if (endSessionIfChanged() || isOffline) return false
    val controller = refunds ?: return true
    loadPayment(loadRefund = false)
    paymentReadJob?.join()
    if (endSessionIfChanged() || isOffline) return false
    val payment = (mutableState.value as? OrderDetailsUiState.Content)?.payment ?: return false
    return controller.beforeCancellation(payment)
  }

  /**
   * Confirms receipt using repository-confirmed status, offering rating once after eligible
   * success.
   */
  fun confirmReceipt() =
      saveOrder(
          isAllowed = { it.canConfirmReceipt },
          onSuccess = { order ->
            val content = mutableState.value as? OrderDetailsUiState.Content
            if (!ratingOffered && order.id == orderId && content?.canRate == true) {
              ratingOffered = true
              mutableRating.value = RatingDialogState(visible = true)
            }
          },
      ) {
        orderRepository.confirmReceipt(orderId)
      }

  /** Selects an editable score in 1..5; invalid scores cannot clear the current selection. */
  fun selectScore(score: Int) {
    if (endSessionIfChanged()) return
    val state = mutableRating.value
    if (state.visible && !state.submitting && !state.terminalError && score in RATING_SCORE_RANGE)
        mutableRating.value = state.copy(score = score, error = null)
  }

  /** Preserves editable comment text verbatim; validation follows repository normalization. */
  fun updateComment(comment: String) {
    if (endSessionIfChanged()) return
    val state = mutableRating.value
    if (state.visible && !state.submitting && !state.terminalError)
        mutableRating.value = state.copy(comment = comment, error = null)
  }

  /** Dismisses an idle dialog without changing the already confirmed delivery. */
  fun dismissRating() {
    if (endSessionIfChanged()) return
    if (!mutableRating.value.submitting)
        mutableRating.value = mutableRating.value.copy(visible = false)
  }

  /**
   * Retries only Unknown failures, reconciling uncertain writes before attempting another write.
   */
  fun submitRating() {
    if (
        endSessionIfChanged() ||
            isOffline ||
            (mutableState.value as? OrderDetailsUiState.Content)?.live != true
    )
        return
    val state = mutableRating.value
    if (!state.visible || ratingSubmitJob?.isActive == true || !state.valid || state.terminalError)
        return
    invalidateRatingRead()
    val submitting = state.copy(submitting = true, error = null)
    mutableRating.value = submitting
    val job =
        viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
          val result =
              try {
                reconcileOrSubmit(NewRating(orderId, state.score, state.comment))
              } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                RepositoryResult.Error(RatingError.Unknown)
              }
          currentCoroutineContext().ensureActive()
          finishRatingSubmission(submitting, result)
        }
    ratingSubmitJob = job
    job.start()
  }

  private fun finishRatingSubmission(
      submitting: RatingDialogState,
      result: RatingResult<Rating>,
  ) {
    if (endSessionIfChanged()) return
    when (result) {
      is RepositoryResult.Success -> {
        invalidateRatingRead()
        publishSubmittedRating(result.data)
      }
      is RepositoryResult.Error -> {
        // Uncertain-write reconciliation already read and published any existing feedback.
        if (result.error == RatingError.AlreadyRated && !ratingUncertain) loadSubmittedRating()
      }
    }
    // A disconnect closes the dialog. The write still settles so uncertainty can be reconciled.
    if (isOffline || mutableRating.value !== submitting) return
    mutableRating.value =
        when (result) {
          is RepositoryResult.Success ->
              submitting.copy(visible = false, submitting = false, submitted = true)
          is RepositoryResult.Error ->
              submitting.copy(
                  visible = result.error != RatingError.AlreadyRated,
                  submitting = false,
                  error = result.error,
              )
        }
  }

  private suspend fun reconcileOrSubmit(input: NewRating): RatingResult<Rating> {
    if (ratingUncertain) {
      when (val existing = ratingRepository.getRatingForOrder(orderId)) {
        is RepositoryResult.Error -> return existing
        is RepositoryResult.Success ->
            existing.data?.let { saved ->
              currentCoroutineContext().ensureActive()
              if (endSessionIfChanged()) return RepositoryResult.Error(RatingError.NotAuthenticated)
              publishSubmittedRating(saved)
              return if (
                  saved.orderId == input.orderId &&
                      saved.score == input.score &&
                      saved.comment == normalizeRatingComment(input.comment)
              )
                  RepositoryResult.Success(saved)
              else RepositoryResult.Error(RatingError.AlreadyRated)
            }
      }
      currentCoroutineContext().ensureActive()
      if (endSessionIfChanged()) return RepositoryResult.Error(RatingError.NotAuthenticated)
    }
    // An exception may arrive after the server commits, so assume uncertainty before submitting.
    ratingUncertain = true
    return ratingRepository.submitRating(input).also {
      ratingUncertain = it == RepositoryResult.Error(RatingError.Unknown)
    }
  }

  private fun saveOrder(
      isAllowed: (OrderDetailsUiState.Content) -> Boolean,
      onSuccess: (Order) -> Unit = {},
      save: suspend (OrderDetailsUiState.Content) -> OrderResult<Order>?,
  ) {
    if (endSessionIfChanged()) return
    val content = mutableState.value as? OrderDetailsUiState.Content ?: return
    if (isOffline || !isAllowed(content) || content.isSaving || isLoading) return
    mutableState.value = content.copy(mutation = OrderMutationState.Saving)
    viewModelScope.launch {
      val result =
          try {
            save(content)
          } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            RepositoryResult.Error(OrderError.Unknown)
          }
      currentCoroutineContext().ensureActive()
      if (!endSessionIfChanged()) finishOrderMutation(content, result, onSuccess)
    }
  }

  private fun finishOrderMutation(
      original: OrderDetailsUiState.Content,
      result: OrderResult<Order>?,
      onSuccess: (Order) -> Unit,
  ) {
    if (result == null) {
      releaseCancellation()
      return
    }
    cache?.remove(detailsKey)
    cache?.remove(historyKey(original.order.requesterId))
    // Preserve payment/refund feedback received while the mutation was running.
    val latest = mutableState.value as? OrderDetailsUiState.Content ?: return
    mutableState.value = mutationResult(latest, result)
    // A stale payment status may have allowed the attempt; show the persisted one.
    if (result == RepositoryResult.Error(OrderError.PaymentNotConfirmed)) loadPayment()
    if (result is RepositoryResult.Success && latest.live) onSuccess(result.data)
    if (!latest.live && !isOffline) load()
  }

  private fun releaseCancellation() {
    val current = mutableState.value as? OrderDetailsUiState.Content ?: return
    mutableState.value = current.copy(mutation = OrderMutationState.Idle)
    if (!current.live && !isOffline) load()
  }

  private fun mutationResult(
      content: OrderDetailsUiState.Content,
      result: OrderResult<Order>,
  ): OrderDetailsUiState =
      when (result) {
        is RepositoryResult.Success ->
            content.copy(
                order = result.data,
                mutation = OrderMutationState.Saved,
                deadlinePassed = result.data.paymentDeadlinePassed(now),
            )
        is RepositoryResult.Error ->
            when (val error = result.error) {
              OrderError.NotFound -> OrderDetailsUiState.NotFound
              OrderError.NotAuthenticated,
              OrderError.PermissionDenied -> OrderDetailsUiState.Error.OrderFailure(error)
              is OrderError.AlreadyDecided ->
                  content.copy(
                      order = error.persistedOrder,
                      mutation = OrderMutationState.Failed(error),
                      deadlinePassed = error.persistedOrder.paymentDeadlinePassed(now),
                  )
              else -> content.copy(mutation = OrderMutationState.Failed(error))
            }
      }

  private suspend fun fetchOrder(): OrderDetailsUiState {
    val result =
        try {
          orderRepository.getOrderById(orderId)
        } catch (_: Exception) {
          currentCoroutineContext().ensureActive()
          return OrderDetailsUiState.Error.OrderFailure(OrderError.Unknown)
        }
    currentCoroutineContext().ensureActive()
    return when (result) {
      is RepositoryResult.Success -> fetchTrip(result.data)
      is RepositoryResult.Error ->
          if (result.error == OrderError.NotFound) OrderDetailsUiState.NotFound
          else OrderDetailsUiState.Error.OrderFailure(result.error)
    }
  }

  private suspend fun fetchTrip(order: Order): OrderDetailsUiState {
    val result =
        try {
          tripRepository.getTripById(order.tripId)
        } catch (_: Exception) {
          currentCoroutineContext().ensureActive()
          return OrderDetailsUiState.Error.TripFailure(TripError.Unknown)
        }
    currentCoroutineContext().ensureActive()
    return when (result) {
      is RepositoryResult.Success ->
          OrderDetailsUiState.Content(
              order,
              result.data,
              session.initialUserId,
              providerCheckout = usesProvider,
              deadlinePassed = order.paymentDeadlinePassed(now),
          )
      is RepositoryResult.Error -> OrderDetailsUiState.Error.TripFailure(result.error)
    }
  }

  /** The repository re-checks the participant filtered by [loadPayment]. */
  private suspend fun readPayment(repository: PaymentRepository): PaymentResult<Payment?> {
    return try {
      repository.getPayment(orderId)
    } catch (_: Exception) {
      currentCoroutineContext().ensureActive()
      RepositoryResult.Error(PaymentError.UNKNOWN)
    }
  }
}

internal const val ORDER_DETAILS_CACHE_PREFIX = "order-details/"

internal fun orderDetailsKey(id: String) =
    SessionCache.key<Pair<Order, Trip>>("$ORDER_DETAILS_CACHE_PREFIX$id")
