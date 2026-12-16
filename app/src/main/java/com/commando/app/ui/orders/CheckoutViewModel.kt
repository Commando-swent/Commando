package com.commando.app.ui.orders

// AI assistance: Claude Code (checkout UI, #419), OpenAI Codex (Stripe checkout).
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.payments.PaymentError
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.payments.ProviderCheckout
import com.commando.app.data.repository.payments.StripeCheckoutOptions
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.model.OrderStatus
import com.commando.app.model.Payment
import com.commando.app.model.PaymentMethod
import com.commando.app.model.PaymentStatus
import com.commando.app.ui.common.LoadingGuard
import com.commando.app.ui.session.SessionGuard
import java.time.Instant
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** Payment rejections that mean the stored order changed; checkout re-reads it. */
private val STALE_ORDER =
    setOf(PaymentError.INELIGIBLE, PaymentError.PERMISSION_DENIED, PaymentError.NOT_FOUND)

/** Credentials passed in memory to the Stripe SDK for one presentation. */
internal class StripeCheckoutPresentation(val publishableKey: String, val clientSecret: String)

/**
 * Loads the persisted order total and payment for its requester and opens checkout.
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
    private val now: () -> Instant = Instant::now,
) : ViewModel() {
  private val mutableState = MutableStateFlow<CheckoutUiState>(CheckoutUiState.Loading)
  val uiState: StateFlow<CheckoutUiState> = mutableState.asStateFlow()
  private val session = SessionGuard(currentUserId)
  // PaymentRepository contract: the identity becomes null for good once this session ends.
  private val payments = paymentRepositoryFactory {
    if (session.hasEnded()) null else session.initialUserId
  }
  private val provider = payments as? ProviderCheckout
  private var providerOptions: StripeCheckoutOptions? = null
  private val presentations = Channel<StripeCheckoutPresentation>(Channel.CONFLATED)
  internal val providerPresentations = presentations.receiveAsFlow()
  internal val usesProvider = provider != null
  private var providerFailed = false
  private val loading = LoadingGuard()
  // Main-thread signals: coalesce notifications while preserving the sheet-completion notice.
  private var reloadRequested = false
  private var pendingProviderCompletion = false
  // Last confirmed receipt for this order and session; cleared when the session ends.
  private var confirmed: CheckoutUiState.Content? = null

  init {
    viewModelScope.launch {
      mutableState.onDeadline(now, { (it as? CheckoutUiState.Content)?.order?.paymentDueAt }) {
        (it as CheckoutUiState.Content).copy(deadlineElapsed = true)
      }
    }
    viewModelScope.launch { sessionChanges.collect { if (session.hasEnded(it)) endSession() } }
    provider?.let { checkout ->
      viewModelScope.launch { checkout.changes(orderId).collect { refresh() } }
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
    if (
        content.canPay &&
            !content.methodLocked &&
            !(usesProvider && content.needsReconciliation) &&
            (content.providerMethods == null || method in content.providerMethods)
    )
        mutableState.value = content.copy(selectedMethod = method, error = null)
  }

  /**
   * Submits or retries once; taps while processing or after confirmation are ignored. A stored
   * PENDING or UNCERTAIN payment is only reconciled by re-reading it, never by a new attempt.
   */
  fun pay() {
    if (endIfChanged()) return
    val content = mutableState.value as? CheckoutUiState.Content ?: return
    if (content.deadlinePassedAt(now())) return load()
    if (!content.canPay) return
    provider?.let {
      return payWithProvider(content, it)
    }
    if (content.methodLocked) return load()
    mutableState.value = content.copy(processing = true, error = null)
    viewModelScope.launch {
      val result =
          guarded { payments.processPayment(orderId, content.method) }
              ?: RepositoryResult.Error(PaymentError.UNKNOWN)
      currentCoroutineContext().ensureActive()
      if (endIfChanged()) return@launch
      // The stored order moved on (e.g. cancelled): show it instead of offering a dead retry.
      if (result is RepositoryResult.Error && result.error in STALE_ORDER) return@launch load()
      mutableState.value =
          when (result) {
            is RepositoryResult.Success ->
                content.copy(
                    payment = result.data,
                    selectedMethod = result.data.method,
                    processing = false,
                )
            is RepositoryResult.Error ->
                if (result.error == PaymentError.NOT_AUTHENTICATED) CheckoutUiState.SessionEnded
                else content.copy(processing = false, error = result.error)
          }
    }
  }

  /** Releases only the current Stripe attempt, then reads its authoritative status. */
  internal fun cancelAttempt() {
    val checkout = provider ?: return
    val content = mutableState.value as? CheckoutUiState.Content ?: return
    if (endIfChanged() || content.processing || !content.methodLocked) return
    mutableState.value = content.copy(processing = true, error = null)
    viewModelScope.launch {
      val result = guarded { checkout.cancelAttempt(orderId) }
      if (endIfChanged()) return@launch
      if (result is RepositoryResult.Success) load()
      else {
        val current = mutableState.value as? CheckoutUiState.Content ?: return@launch
        mutableState.value = current.copy(error = PaymentError.UNKNOWN, processing = false)
      }
    }
  }

  private fun payWithProvider(content: CheckoutUiState.Content, provider: ProviderCheckout) {
    val options = providerOptions ?: return
    if (!content.canResumeProvider) return
    providerFailed = false
    mutableState.value = content.copy(processing = true, error = null, providerFailed = false)
    viewModelScope.launch {
      val result =
          guarded { provider.start(orderId, content.method) }
              ?: RepositoryResult.Error(PaymentError.UNKNOWN)
      currentCoroutineContext().ensureActive()
      if (endIfChanged()) return@launch
      when (result) {
        is RepositoryResult.Success -> {
          val secret = result.data.clientSecret
          if (secret == null) {
            load(waitingForProvider = true)
          } else {
            presentations.trySend(StripeCheckoutPresentation(options.publishableKey, secret))
          }
        }
        is RepositoryResult.Error ->
            when (result.error) {
              PaymentError.NOT_AUTHENTICATED -> endSession()
              in STALE_ORDER -> load()
              else ->
                  mutableState.value =
                      (mutableState.value as? CheckoutUiState.Content ?: return@launch).copy(
                          processing = false,
                          error = result.error,
                      )
            }
      }
    }
  }

  /** The payment sheet only prompts a server read. It never declares an order paid. */
  internal fun providerReturned(failed: Boolean, completed: Boolean = false) {
    if (endIfChanged()) return
    providerFailed = failed
    load(waitingForProvider = completed)
  }

  /** Reject a queued presentation after sign-out or after the active checkout was cleared. */
  internal fun canPresentProvider(now: Instant = this.now()): Boolean {
    if (endIfChanged()) return false
    val content = mutableState.value as? CheckoutUiState.Content ?: return false
    if (content.deadlinePassedAt(now)) {
      load()
      return false
    }
    return content.processing
  }

  private fun load(waitingForProvider: Boolean = false) {
    if (endIfChanged()) return
    reloadRequested = true
    pendingProviderCompletion = pendingProviderCompletion || waitingForProvider
    loading.launch(
        scope = viewModelScope,
        onStart = { mutableState.value = CheckoutUiState.Loading },
        operation = { reconcile() },
    )
  }

  /** Reads until no server change superseded the last read, then publishes that read once. */
  private suspend fun reconcile() {
    do {
      reloadRequested = false
      val state = retainConfirmed(fetch())
      currentCoroutineContext().ensureActive()
      if (endIfChanged()) return
      // A server change superseded this read. Reconcile before exposing actionable content.
      if (!reloadRequested) {
        mutableState.value =
            if (state is CheckoutUiState.Content && pendingProviderCompletion && state.methodLocked)
                state.copy(providerNeedsRefresh = true)
            else state
      }
    } while (reloadRequested)
    pendingProviderCompletion = false
  }

  /**
   * Remembers a confirmed read for this order and session, including one superseded before it was
   * shown, and restores it only when a later read fails transiently. Access denial
   * ([accessDenied]), sign-out, a missing order and an ineligible requester clear it instead.
   */
  private fun retainConfirmed(state: CheckoutUiState): CheckoutUiState {
    when {
      state is CheckoutUiState.Content && state.payment?.status == PaymentStatus.CONFIRMED ->
          confirmed = state
      state == CheckoutUiState.LoadFailed -> return confirmed ?: state
      state !is CheckoutUiState.Content -> confirmed = null
    }
    return state
  }

  private suspend fun fetch(): CheckoutUiState {
    val order =
        when (val result = guarded { orderRepository.getOrderById(orderId) }) {
          is RepositoryResult.Success -> result.data
          is RepositoryResult.Error ->
              return when (result.error) {
                OrderError.NotFound -> CheckoutUiState.NotFound
                OrderError.NotAuthenticated -> CheckoutUiState.SessionEnded
                OrderError.PermissionDenied -> accessDenied()
                else -> CheckoutUiState.LoadFailed
              }
          null -> return CheckoutUiState.LoadFailed
        }
    if (order.requesterId != session.initialUserId) return CheckoutUiState.Ineligible
    val trip =
        when (val result = guarded { tripRepository.getTripById(order.tripId) }) {
          is RepositoryResult.Success -> result.data
          is RepositoryResult.Error ->
              return if (result.error == TripError.PermissionDenied) accessDenied()
              else CheckoutUiState.LoadFailed
          null -> return CheckoutUiState.LoadFailed
        }
    // Same rule as Order Details' Pay entry: never charge against a mismatched trip.
    if (trip.id != order.tripId) return CheckoutUiState.Ineligible
    val payment: Payment? =
        when (val result = guarded { payments.getPayment(orderId) }) {
          is RepositoryResult.Success -> result.data
          is RepositoryResult.Error -> return paymentLoadFailure(result.error)
          null -> return CheckoutUiState.LoadFailed
        }
    // A confirmed payment stays viewable as a receipt after the order moves on.
    val payable = order.status == OrderStatus.ACCEPTED || payment?.status == PaymentStatus.CONFIRMED
    if (!payable && !order.expiredUnpaid) return CheckoutUiState.Ineligible
    val overdue = order.paymentDueAt?.let { now() >= it } == true
    val content = CheckoutUiState.Content(order, trip, payment, deadlineElapsed = overdue)
    if (provider == null || content.deadlinePassed || payment?.status == PaymentStatus.CONFIRMED)
        return content
    return loadProviderOptions(content, provider)
  }

  private suspend fun loadProviderOptions(
      content: CheckoutUiState.Content,
      checkout: ProviderCheckout,
  ): CheckoutUiState {
    val options =
        providerOptions
            ?: when (val result = guarded { checkout.options() }) {
              is RepositoryResult.Success -> result.data.also { providerOptions = it }
              is RepositoryResult.Error -> return paymentLoadFailure(result.error)
              null -> return CheckoutUiState.LoadFailed
            }
    val available = options.methods
    val previous = content.payment?.method
    return content.copy(
        selectedMethod =
            when {
              previous != null && previous in available -> previous
              PaymentMethod.CARD in available -> PaymentMethod.CARD
              else -> available.firstOrNull() ?: PaymentMethod.CARD
            },
        providerMethods = available,
        providerFailed = providerFailed,
    )
  }

  private fun paymentLoadFailure(error: PaymentError): CheckoutUiState =
      when (error) {
        PaymentError.NOT_AUTHENTICATED -> CheckoutUiState.SessionEnded
        PaymentError.PERMISSION_DENIED -> accessDenied()
        else -> CheckoutUiState.LoadFailed
      }

  /**
   * The server refused access: drop the retained receipt so neither this denial nor a later
   * transient failure can show it again. The screen keeps its existing retryable failure state.
   */
  private fun accessDenied(): CheckoutUiState {
    confirmed = null
    return CheckoutUiState.LoadFailed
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
    endSession()
    return true
  }

  private fun endSession() {
    reloadRequested = false
    pendingProviderCompletion = false
    confirmed = null
    presentations.tryReceive()
    providerOptions = null
    mutableState.value = CheckoutUiState.SessionEnded
  }
}
