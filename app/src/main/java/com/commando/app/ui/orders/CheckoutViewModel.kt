package com.commando.app.ui.orders

// AI assistance: Claude Code (checkout UI, #419).
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.OrderError
import com.commando.app.data.repository.OrderRepository
import com.commando.app.data.repository.OrderResult
import com.commando.app.data.repository.PaymentError
import com.commando.app.data.repository.PaymentRepository
import com.commando.app.data.repository.PaymentResult
import com.commando.app.data.repository.TripRepository
import com.commando.app.data.repository.TripResult
import com.commando.app.model.OrderStatus
import com.commando.app.model.Payment
import com.commando.app.model.PaymentMethod
import com.commando.app.model.PaymentStatus
import com.commando.app.ui.session.SessionGuard
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

/** Payment rejections that mean the stored order changed; checkout re-reads it. */
private val STALE_ORDER =
    setOf(PaymentError.INELIGIBLE, PaymentError.PERMISSION_DENIED, PaymentError.NOT_FOUND)

/**
 * Loads the persisted order total and payment for its requester and submits simulated payments.
 *
 * Amount, identity and eligibility are re-derived by the repository; this ViewModel only prevents
 * duplicate submissions while one is in flight and discards results once the session changes.
 */
class CheckoutViewModel(
    private val orderId: String,
    private val orderRepository: OrderRepository,
    private val tripRepository: TripRepository,
    paymentRepositoryFactory: (() -> String?) -> PaymentRepository,
    currentUserId: () -> String?,
    sessionChanges: Flow<String?> = emptyFlow(),
) : ViewModel() {
  private val mutableState = MutableStateFlow<CheckoutUiState>(CheckoutUiState.Loading)
  val uiState: StateFlow<CheckoutUiState> = mutableState.asStateFlow()
  private val session = SessionGuard(currentUserId)
  // PaymentRepository contract: the identity becomes null for good once this session ends.
  private val payments = paymentRepositoryFactory {
    if (session.hasEnded()) null else session.initialUserId
  }
  private var loading = false

  init {
    viewModelScope.launch {
      sessionChanges.collect {
        if (session.hasEnded(it)) mutableState.value = CheckoutUiState.SessionEnded
      }
    }
    load()
  }

  /** Re-reads the persisted order and payment; ignored while a payment is processing. */
  fun refresh() {
    if ((mutableState.value as? CheckoutUiState.Content)?.processing == true) return
    load()
  }

  /**
   * Changes the method of the next payment attempt. Ignored unless checkout is payable and no
   * stored PENDING or UNCERTAIN payment locks its method.
   */
  fun selectMethod(method: PaymentMethod) {
    if (endIfChanged()) return
    val content = mutableState.value as? CheckoutUiState.Content ?: return
    if (content.canPay && !content.methodLocked)
        mutableState.value = content.copy(selectedMethod = method, error = null)
  }

  /**
   * Submits or retries once; taps while processing or after confirmation are ignored. A stored
   * PENDING or UNCERTAIN payment is only reconciled by re-reading it, never by a new attempt.
   */
  fun pay() {
    if (endIfChanged()) return
    val content = mutableState.value as? CheckoutUiState.Content ?: return
    if (!content.canPay) return
    if (content.methodLocked) return load()
    mutableState.value = content.copy(processing = true, error = null)
    viewModelScope.launch {
      val result =
          guarded { payments.processPayment(orderId, content.method) }
              ?: PaymentResult.Error(PaymentError.UNKNOWN)
      currentCoroutineContext().ensureActive()
      if (endIfChanged()) return@launch
      // The stored order moved on (e.g. cancelled): show it instead of offering a dead retry.
      if (result is PaymentResult.Error && result.error in STALE_ORDER) return@launch load()
      mutableState.value =
          when (result) {
            is PaymentResult.Success ->
                content.copy(
                    payment = result.data,
                    selectedMethod = result.data.method,
                    processing = false,
                )
            is PaymentResult.Error ->
                if (result.error == PaymentError.NOT_AUTHENTICATED) CheckoutUiState.SessionEnded
                else content.copy(processing = false, error = result.error)
          }
    }
  }

  private fun load() {
    if (loading || endIfChanged()) return
    loading = true
    mutableState.value = CheckoutUiState.Loading
    viewModelScope.launch {
      try {
        val state = fetch()
        currentCoroutineContext().ensureActive()
        if (!endIfChanged()) mutableState.value = state
      } finally {
        loading = false
      }
    }
  }

  private suspend fun fetch(): CheckoutUiState {
    val order =
        when (val result = guarded { orderRepository.getOrderById(orderId) }) {
          is OrderResult.Success -> result.data
          is OrderResult.Error ->
              return when (result.error) {
                OrderError.NotFound -> CheckoutUiState.NotFound
                OrderError.NotAuthenticated -> CheckoutUiState.SessionEnded
                else -> CheckoutUiState.LoadFailed
              }
          null -> return CheckoutUiState.LoadFailed
        }
    if (order.requesterId != session.initialUserId) return CheckoutUiState.Ineligible
    val trip =
        when (val result = guarded { tripRepository.getTripById(order.tripId) }) {
          is TripResult.Success -> result.data
          else -> return CheckoutUiState.LoadFailed
        }
    // Same rule as Order Details' Pay entry: never charge against a mismatched trip.
    if (trip.id != order.tripId) return CheckoutUiState.Ineligible
    val payment: Payment? =
        when (val result = guarded { payments.getPayment(orderId) }) {
          is PaymentResult.Success -> result.data
          is PaymentResult.Error ->
              return if (result.error == PaymentError.NOT_AUTHENTICATED)
                  CheckoutUiState.SessionEnded
              else CheckoutUiState.LoadFailed
          null -> return CheckoutUiState.LoadFailed
        }
    // A confirmed payment stays viewable as a receipt after the order moves on.
    val payable = order.status == OrderStatus.ACCEPTED || payment?.status == PaymentStatus.CONFIRMED
    return if (payable) CheckoutUiState.Content(order, trip, payment)
    else CheckoutUiState.Ineligible
  }

  /**
   * Converts unexpected repository exceptions to null without swallowing cancellation. Kept local:
   * checkout wraps order, trip and payment results, while existing helpers (such as
   * `NotificationsViewModel.request`) are each tied to one result type.
   */
  private suspend fun <T> guarded(read: suspend () -> T): T? =
      try {
        read()
      } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
      }

  private fun endIfChanged(): Boolean {
    if (!session.hasEnded()) return false
    mutableState.value = CheckoutUiState.SessionEnded
    return true
  }
}
