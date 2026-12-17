package com.commando.app.ui.navigation

// AI assistance: Claude Code moved the order destinations out of CommandoApp (#378) and added
// the replacement sheet to the shopping checklist (#655).
// AI assistance: OpenAI Codex (receipt picker lifecycle).
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.commando.app.data.repository.catalogue.ProductRepository
import com.commando.app.data.repository.catalogue.ProductRepositoryFirestore
import com.commando.app.data.repository.common.PhotoEncoder
import com.commando.app.data.repository.orders.DeliveryProgressRepository
import com.commando.app.data.repository.orders.HandoffDetailsRepository
import com.commando.app.data.repository.orders.OrderProblemRepository
import com.commando.app.data.repository.orders.ReceiptPhotoEncoder
import com.commando.app.data.repository.orders.ReceiptRepository
import com.commando.app.data.repository.orders.SubstitutionRepository
import com.commando.app.data.repository.orders.SubstitutionRepositoryFirestore
import com.commando.app.data.repository.payments.PaymentRepository
import com.commando.app.data.repository.ratings.RatingRepository
import com.commando.app.model.OfferStatus
import com.commando.app.model.OrderStatus
import com.commando.app.ui.orders.CheckoutScreen
import com.commando.app.ui.orders.CheckoutViewModel
import com.commando.app.ui.orders.DeliveryProgressPanel
import com.commando.app.ui.orders.DeliveryProgressViewModel
import com.commando.app.ui.orders.HandoffDetailsPanel
import com.commando.app.ui.orders.HandoffDetailsViewModel
import com.commando.app.ui.orders.IncomingOrdersScreen
import com.commando.app.ui.orders.IncomingOrdersViewModel
import com.commando.app.ui.orders.MyOrdersScreen
import com.commando.app.ui.orders.MyOrdersViewModel
import com.commando.app.ui.orders.OrderDetailsScreen
import com.commando.app.ui.orders.OrderDetailsUiState
import com.commando.app.ui.orders.OrderDetailsViewModel
import com.commando.app.ui.orders.OrderNegotiationIntegration
import com.commando.app.ui.orders.OrderNegotiationPanel
import com.commando.app.ui.orders.OrderNegotiationState
import com.commando.app.ui.orders.OrderNegotiationViewModel
import com.commando.app.ui.orders.OrderProblemPanel
import com.commando.app.ui.orders.OrderProblemViewModel
import com.commando.app.ui.orders.ProblemOrder
import com.commando.app.ui.orders.ReceiptEntry
import com.commando.app.ui.orders.ReceiptViewModel
import com.commando.app.ui.orders.ReplacementAnswerPanel
import com.commando.app.ui.orders.ReplacementAnswerViewModel
import com.commando.app.ui.orders.ReplacementProposalViewModel
import com.commando.app.ui.orders.ReplacementSheet
import com.commando.app.ui.orders.ShoppingChecklistScreen
import com.commando.app.ui.orders.ShoppingChecklistViewModel
import com.commando.app.ui.orders.refreshAfterNegotiation
import com.commando.app.ui.orders.withNegotiation
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

/** Set by chat and checkout on return so Order Details reloads the persisted order. */
internal const val ORDER_DETAILS_REFRESH_REQUESTED = "refreshOrderAfterChat"

// AI assistance: OpenAI Codex grouped the app graph callbacks without changing route behavior.
/** Session-aware repository factories and navigation action supplied by the app graph. */
internal data class OrdersRouteCallbacks(
    val ratingRepositoryFactory: (() -> String?) -> RatingRepository,
    val paymentRepositoryFactory: ((() -> String?) -> PaymentRepository)?,
    val onBrowseTrips: () -> Unit,
    val deliveryFactory: ((() -> String?) -> DeliveryProgressRepository)?,
    val problemFactory: ((() -> String?) -> OrderProblemRepository)?,
    val handoffFactory: ((() -> String?) -> HandoffDetailsRepository)? = null,
    val receiptFactory: ((() -> String?) -> ReceiptRepository)? = null,
    /** Substitution reads and answers (#657); null hides the requester's replacements. */
    val replacementFactory: ((() -> String?) -> SubstitutionRepository)? = null,
)

/**
 * Registers My Orders, Order Details, Incoming Orders and the Shopping Checklist. Every order
 * ViewModel reads the [session]'s repositories, so signing out discards them with the session.
 * [userId] is the signed-in requester. [callbacks] supplies session-aware repository factories and
 * the action that leaves an empty My Orders for the trips list. A null payment factory hides the
 * payment status and checkout, and refunds (#407) reuse the same payment repository.
 */
internal fun NavGraphBuilder.ordersRoutes(
    navController: NavHostController,
    session: SessionDependencies,
    userId: String,
    myOrders: MyOrdersViewModel,
    callbacks: OrdersRouteCallbacks,
    online: StateFlow<Boolean>,
    negotiation: OrderNegotiationIntegration? = null,
    products: ProductRepository? = null,
) {
  val (
      ratingRepositoryFactory,
      paymentRepositoryFactory,
      onBrowseTrips,
      deliveryFactory,
      problemFactory,
      handoffFactory) =
      callbacks
  val orders = session.orders
  val tripRepository = session.trips
  composable(route = CommandoScreens.MyOrders.name) {
    RefreshMyOrdersWhileVisible(myOrders)
    MyOrdersScreen(
        viewModel = myOrders,
        requesterId = userId,
        onOrderClick = navController::openOrderDetails,
        onBrowseTrips = onBrowseTrips,
        isDemo = orders.isDemo,
    )
  }
  composable(
      route = CommandoScreens.OrderDetails.route,
      arguments =
          listOf(navArgument(CommandoScreens.ORDER_ID_ARGUMENT) { type = NavType.StringType }),
  ) { entry ->
    val orderId =
        requireRouteArgument(entry.arguments, CommandoScreens.ORDER_ID_ARGUMENT, "Order Details")
    val model: OrderDetailsViewModel =
        viewModel(viewModelStoreOwner = entry) {
          OrderDetailsViewModel(
              orderId,
              orders.repository,
              tripRepository,
              orders::currentUserId,
              orders.sessionChanges,
              ratingRepositoryFactory = ratingRepositoryFactory,
              paymentRepositoryFactory = paymentRepositoryFactory,
              cache = session.cache,
              online = online,
          )
        }
    RefreshOrderAfterChat(entry, model)
    val progress: DeliveryProgressViewModel? = deliveryFactory?.let { factory ->
      viewModel(viewModelStoreOwner = entry) {
        DeliveryProgressViewModel(
            orderId,
            factory(orders::currentUserId),
            orders::currentUserId,
            orders.sessionChanges,
            online,
        )
      }
    }
    val handoff: HandoffDetailsViewModel? = handoffFactory?.let { factory ->
      viewModel(viewModelStoreOwner = entry) {
        HandoffDetailsViewModel(
            orderId,
            factory(orders::currentUserId),
            orders::currentUserId,
            orders.sessionChanges,
            online,
            session.cache,
        )
      }
    }
    val problems: OrderProblemViewModel? = problemFactory?.let { factory ->
      viewModel(viewModelStoreOwner = entry) {
        OrderProblemViewModel(
            orderId,
            factory(orders::currentUserId),
            orders::currentUserId,
            orders.sessionChanges,
            online,
            model.uiState.map { state ->
              (state as? OrderDetailsUiState.Content)?.let {
                ProblemOrder(it.order.status, it.live)
              }
            },
        )
      }
    }
    val state by model.uiState.collectAsState()
    val context = LocalContext.current
    val encoder =
        remember(context) {
          ReceiptPhotoEncoder(
              context.applicationContext.contentResolver,
              cameraAuthority = "${context.packageName}.receipt-files",
          )
        }
    val receipt: ReceiptViewModel? =
        callbacks.receiptFactory?.let { factory ->
          viewModel(viewModelStoreOwner = entry) {
            ReceiptViewModel(
                orderId,
                factory,
                orders::currentUserId,
                orders.sessionChanges,
                model.uiState,
                encoder::encode,
            )
          }
        }
    LifecycleResumeEffect(model, receipt) {
      val observation = model.observeOrderUpdates(receipt?.photoInProgress == true)
      onPauseOrDispose { observation.cancel() }
    }
    val negotiationModel: OrderNegotiationViewModel? = negotiation?.let { integration ->
      viewModel(viewModelStoreOwner = entry) {
        OrderNegotiationViewModel(
            orderId,
            integration.repositoryFactory,
            orders::currentUserId,
            createSavedStateHandle(),
            online,
            orders.sessionChanges,
            onConfirmed = { snapshot ->
              receipt.refreshAfterNegotiation(snapshot.order, snapshot.trip, model::retry)
            },
        )
      }
    }
    negotiationModel?.let { RefreshOnResume(it, it::refresh) }
    if (model.usesProvider) {
      RefreshProviderOrderOnResume(model, receipt, model::refreshOrderAndPayment)
    }
    receipt?.let { RefreshOnResume(it, it::refresh) }
    val replacements: ReplacementAnswerViewModel? =
        callbacks.replacementFactory?.let { factory ->
          viewModel(viewModelStoreOwner = entry) {
            ReplacementAnswerViewModel(
                orderId,
                lazy { factory(orders::currentUserId) },
                orders::currentUserId,
                orders.sessionChanges,
                model.uiState,
            )
          }
        }
    replacements?.let { RefreshOnResume(it, it::refresh) }
    val ratingState by model.ratingState.collectAsState()
    val offerState =
        negotiationModel?.uiState?.collectAsStateWithLifecycle()?.value
            as? OrderNegotiationState.Content
    val currentOrder = (state as? OrderDetailsUiState.Content)?.order
    // A counteroffer advances the order revision. Acceptance changes status at the same revision.
    // Keep the read separate from retries so receiving an update never repeats a write.
    val staleOffer =
        currentOrder != null &&
            offerState != null &&
            offerState.snapshot.status == OfferStatus.OPEN &&
            offerState.snapshot.order.status == OrderStatus.PENDING &&
            currentOrder.id == offerState.snapshot.order.id &&
            (currentOrder.revision > offerState.snapshot.order.revision ||
                (currentOrder.revision == offerState.snapshot.order.revision &&
                    currentOrder.status != OrderStatus.PENDING))
    LaunchedEffect(negotiationModel, staleOffer, currentOrder?.revision, currentOrder?.status) {
      if (staleOffer) negotiationModel?.refresh()
    }
    val agreed =
        currentOrder != null &&
            offerState?.snapshot?.let {
              it.status == OfferStatus.AGREED &&
                  it.order.id == currentOrder.id &&
                  it.order.revision == currentOrder.revision
            } == true
    val catalog = remember(products) { lazy { products ?: ProductRepositoryFirestore() } }
    OrderDetailsScreen(
        loadProducts = { ids -> catalog.value.getOrderProducts(ids) },
        agreedNegotiation = agreed,
        receipt = receipt?.let { controller -> { ReceiptEntry(controller) } },
        replacements =
            replacements?.let { controller ->
              {
                val answers by controller.state.collectAsState()
                ReplacementAnswerPanel(answers, controller::answer, controller::refresh)
              }
            },
        handoff =
            handoff?.let { controller ->
              {
                (state as? OrderDetailsUiState.Content)?.order?.let {
                  HandoffEntry(
                      controller,
                      it.status,
                      isRequester = it.requesterId == userId,
                      embedded = true,
                  )
                }
              }
            },
        problem =
            problems?.let { controller ->
              {
                val reportState by controller.state.collectAsState()
                if (reportState.visible)
                    OrderProblemPanel(reportState, controller::report, controller::retry)
              }
            },
        delivery =
            progress?.let { controller ->
              {
                val deliveryState by controller.state.collectAsState()
                val content = state as? OrderDetailsUiState.Content
                if (
                    content?.order?.status in
                        listOf(OrderStatus.ACCEPTED, OrderStatus.READY_FOR_HANDOFF)
                )
                    DeliveryProgressPanel(
                        deliveryState,
                        content?.trip?.ownerId == userId,
                        controller::update,
                        controller::retry,
                    )
              }
            },
        state = state,
        ratingState = ratingState,
        onRatingScore = model::selectScore,
        onRatingComment = model::updateComment,
        onRatingSubmit = model::submitRating,
        onRatingDismiss = model::dismissRating,
        onBack = { navController.popBackStack() },
        onRetry = model::retry,
        onDecision = model::decide,
        onExpire = model::expireUnpaidOrder,
        onMarkReadyForHandoff = model::markReadyForHandoff,
        onCancel = model::cancel,
        onRefundRefresh = model::refreshRefund,
        onPaymentRefresh = if (model.usesProvider) model::refreshOrderAndPayment else null,
        onConfirmReceipt = model::confirmReceipt,
        onChat = {
          navController.navigate(CommandoScreens.orderChatRoute(orderId)) { launchSingleTop = true }
        },
        onTrack = { navController.openOrderTracking(orderId) },
        onEdit = { navController.openOrderEdit(model.uiState.value, orderId) },
        onPay =
            paymentRepositoryFactory?.let {
              {
                navController.navigate(CommandoScreens.checkoutRoute(orderId)) {
                  launchSingleTop = true
                }
              }
            },
        negotiation =
            negotiationModel?.let { controller ->
              {
                NegotiationEntry(
                    controller,
                    embedded = agreed,
                    // Same persisted-payment guard as the Pay button: hidden once confirmed.
                    canPay = (state as? OrderDetailsUiState.Content)?.canPay == true,
                    onCheckout =
                        paymentRepositoryFactory?.let {
                          {
                            navController.navigate(CommandoScreens.checkoutRoute(orderId)) {
                              launchSingleTop = true
                            }
                          }
                        },
                )
              }
            },
    )
  }
  if (paymentRepositoryFactory != null)
      checkoutRoute(navController, session, paymentRepositoryFactory, negotiation, online)
  composable(
      route = CommandoScreens.IncomingOrders.route,
      arguments =
          listOf(navArgument(CommandoScreens.TRIP_ID_ARGUMENT) { type = NavType.StringType }),
  ) { entry ->
    val tripId =
        requireRouteArgument(entry.arguments, CommandoScreens.TRIP_ID_ARGUMENT, "Incoming Orders")
    // The resume observer loads on entry and refreshes after a decision in Order Details.
    val incomingOrdersViewModel: IncomingOrdersViewModel =
        viewModel(viewModelStoreOwner = entry) {
          IncomingOrdersViewModel(
              orders.repository,
              tripId,
              loadImmediately = false,
              publicProfiles = session.publicProfiles,
              currentUserId = orders::currentUserId,
              sessionChanges = orders.sessionChanges,
              cache = session.cache,
              online = online,
          )
        }
    RefreshOnResume(incomingOrdersViewModel, incomingOrdersViewModel::refresh)
    LifecycleResumeEffect(incomingOrdersViewModel) {
      val observation = incomingOrdersViewModel.observeOrderUpdates()
      onPauseOrDispose { observation.cancel() }
    }
    IncomingOrdersScreen(
        viewModel = incomingOrdersViewModel,
        onOrderClick = navController::openOrderDetails,
        onOpenChecklist = {
          navController.navigate(CommandoScreens.shoppingChecklistRoute(tripId)) {
            launchSingleTop = true
          }
        },
    )
  }
  composable(
      route = CommandoScreens.ShoppingChecklist.route,
      arguments =
          listOf(navArgument(CommandoScreens.TRIP_ID_ARGUMENT) { type = NavType.StringType }),
  ) { entry ->
    val tripId =
        requireRouteArgument(
            entry.arguments,
            CommandoScreens.TRIP_ID_ARGUMENT,
            "Shopping Checklist",
        )
    // Reloading on resume picks up orders accepted while the checklist was in the background.
    val checklist: ShoppingChecklistViewModel =
        viewModel(viewModelStoreOwner = entry) {
          ShoppingChecklistViewModel(
              orders.repository,
              session.checklists,
              tripId,
              cache = session.cache,
              online = online,
          )
        }
    val resolver = LocalContext.current.applicationContext.contentResolver
    val replacements: ReplacementProposalViewModel =
        viewModel(viewModelStoreOwner = entry) {
          ReplacementProposalViewModel(
              // Lazy: no Firebase instance until an item is marked unavailable.
              lazy { SubstitutionRepositoryFirestore(orders::currentUserId) },
              PhotoEncoder(resolver)::encode,
          )
        }
    RefreshOnResume(checklist, checklist::refresh)
    // While shown, the list follows the requesters' answers to its pending proposals.
    LifecycleResumeEffect(checklist) {
      checklist.followProposals()
      onPauseOrDispose { checklist.stopFollowingProposals() }
    }
    ShoppingChecklistScreen(viewModel = checklist, onItemUnavailable = replacements::open)
    // A sent proposal shows on its row with its status, so the list reloads on close.
    ReplacementSheet(replacements, onClosed = checklist::refresh)
  }
}

/** Checkout always reloads its order details on return, whichever way the user leaves. */
private fun NavGraphBuilder.checkoutRoute(
    navController: NavHostController,
    session: SessionDependencies,
    paymentRepositoryFactory: (() -> String?) -> PaymentRepository,
    negotiation: OrderNegotiationIntegration?,
    online: StateFlow<Boolean>,
) {
  composable(
      route = CommandoScreens.Checkout.route,
      arguments =
          listOf(navArgument(CommandoScreens.ORDER_ID_ARGUMENT) { type = NavType.StringType }),
  ) { entry ->
    val orderId =
        requireRouteArgument(entry.arguments, CommandoScreens.ORDER_ID_ARGUMENT, "Checkout")
    val orders = session.orders
    val model: CheckoutViewModel =
        viewModel(viewModelStoreOwner = entry) {
          CheckoutViewModel(
              orderId,
              orders.repository,
              session.trips,
              paymentRepositoryFactory,
              orders::currentUserId,
              orders.sessionChanges,
          )
        }
    val negotiationModel: OrderNegotiationViewModel? = negotiation?.let { integration ->
      viewModel(viewModelStoreOwner = entry) {
        OrderNegotiationViewModel(
            orderId,
            integration.repositoryFactory,
            orders::currentUserId,
            createSavedStateHandle(),
            online,
            orders.sessionChanges,
        )
      }
    }
    negotiationModel?.let { RefreshOnResume(it, it::refresh) }
    if (model.usesProvider) {
      RefreshOnResume(model, model::refresh)
      LocalCheckoutProviderPresenter.current(model)
    }
    // A double tap must not pop Order Details as well.
    val leave = dropUnlessResumed {
      navController.previousBackStackEntry
          ?.savedStateHandle
          ?.set(
              ORDER_DETAILS_REFRESH_REQUESTED,
              true,
          )
      navController.popBackStack()
    }
    BackHandler(onBack = leave)
    val state by model.uiState.collectAsState()
    val offerState = negotiationModel?.uiState?.collectAsStateWithLifecycle()?.value
    CheckoutScreen(
        state = offerState?.let { state.withNegotiation(it) } ?: state,
        onBack = leave,
        onSelectMethod = model::selectMethod,
        onPay = model::pay,
        onCancelAttempt = model::cancelAttempt.takeIf { model.usesProvider },
        onRefresh = {
          model.refresh()
          negotiationModel?.refresh()
        },
    )
  }
}

/** Refreshes provider data on resume without interrupting attachment on dated orders. */
@Composable
internal fun RefreshProviderOrderOnResume(
    key: Any,
    receipt: ReceiptViewModel?,
    refreshOrder: () -> Unit,
) {
  RefreshOnResume(key) {
    if (receipt == null) refreshOrder() else receipt.refreshOrderWhenReceiptIdle(refreshOrder)
  }
}

/** My Orders and Incoming Orders open the same details page without stacking copies of it. */
internal fun NavHostController.openOrderDetails(orderId: String) {
  navigate(CommandoScreens.orderDetailsRoute(orderId)) { launchSingleTop = true }
}

/** Opens the same selected-order map from Home and Order Details. */
internal fun NavHostController.openOrderTracking(orderId: String) {
  navigate(CommandoScreens.orderTrackingRoute(orderId)) { launchSingleTop = true }
}

/**
 * Opens Catalogue to edit [orderId] when the latest [state] still allows it. The button is only
 * shown for an editable order, but the order may change (for example, accepted) before the tap.
 */
internal fun NavHostController.openOrderEdit(state: OrderDetailsUiState, orderId: String) {
  val content = state as? OrderDetailsUiState.Content ?: return
  if (!content.canEdit) return
  navigate(CommandoScreens.catalogueRoute(content.order.tripId, orderId)) { launchSingleTop = true }
}

/** Returns the [name] argument of [screen]'s route, with a clear message if it is missing. */
internal fun requireRouteArgument(arguments: Bundle?, name: String, screen: String): String =
    requireNotNull(arguments?.getString(name)) { "$screen requires the $name argument" }

/** Consumes the chat return signal without reloading unrelated order-detail entries. */
@Composable
private fun RefreshOrderAfterChat(entry: NavBackStackEntry, model: OrderDetailsViewModel) {
  val refreshAfterChat by
      entry.savedStateHandle.getStateFlow(ORDER_DETAILS_REFRESH_REQUESTED, false).collectAsState()
  LaunchedEffect(refreshAfterChat) {
    if (refreshAfterChat) {
      entry.savedStateHandle[ORDER_DETAILS_REFRESH_REQUESTED] = false
      model.retry()
    }
  }
}

/**
 * Private handoff card (#557). It reads again on each resume, so a participant coming back from the
 * chat or another app does not act on an outdated meeting point.
 */
@Composable
internal fun HandoffEntry(
    model: HandoffDetailsViewModel,
    status: OrderStatus,
    isRequester: Boolean,
    embedded: Boolean = false,
) {
  RefreshOnResume(model, model::resume)
  val state by model.state.collectAsState()
  HandoffDetailsPanel(
      state,
      status,
      isRequester,
      onStart = model::start,
      onEdit = model::edit,
      onDraft = model::updateDraft,
      onCancel = model::cancelEdit,
      onSave = model::save,
      onRetry = model::retry,
      embedded = embedded,
  )
}

/**
 * Consume readiness only in the active screen, using its current navigation callback. [canPay]
 * comes from the persisted payment read, so a confirmed payment no longer offers checkout here; the
 * payment card's "View payment" opens the receipt instead.
 */
@Composable
private fun NegotiationEntry(
    model: OrderNegotiationViewModel,
    canPay: Boolean,
    onCheckout: (() -> Unit)?,
    embedded: Boolean = false,
) {
  val state by model.uiState.collectAsStateWithLifecycle()
  val navigate by rememberUpdatedState(onCheckout)
  val owner = LocalLifecycleOwner.current
  LaunchedEffect(model, owner) {
    owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      model.uiState.collect { current ->
        if (current is OrderNegotiationState.Content && current.checkoutReady && navigate != null) {
          navigate?.invoke()
          model.onCheckoutHandled()
        }
      }
    }
  }
  OrderNegotiationPanel(
      state,
      model::propose,
      model::respond,
      model::retry,
      embedded = embedded,
      onCheckout =
          if (
              onCheckout != null &&
                  canPay &&
                  (state as? OrderNegotiationState.Content)?.snapshot?.checkoutOrder != null
          )
              { _, _ -> model.checkout() }
          else null,
  )
}

/**
 * Refreshes the shared order list on return and after connectivity changes on the visible route.
 */
@Composable
internal fun RefreshMyOrdersWhileVisible(model: MyOrdersViewModel) {
  val owner = LocalLifecycleOwner.current
  RefreshOnResume(model, model::retry)
  LaunchedEffect(owner, model) {
    owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { model.observeConnectivity() }
  }
}
