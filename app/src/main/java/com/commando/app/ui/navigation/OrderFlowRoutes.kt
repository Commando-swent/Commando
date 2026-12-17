package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex (#323). Claude Code moved Review Order and its helpers here (#379).
// AI assistance: Claude Code for the substitution choices and reference photos (#490, #579).
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.catalogue.ProductRepository
import com.commando.app.data.repository.catalogue.ProductRepositoryFirestore
import com.commando.app.data.repository.common.PhotoEncoder
import com.commando.app.data.repository.orders.SubstitutionRepositoryFirestore
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.ui.catalogue.CatalogueRoute
import com.commando.app.ui.catalogue.CatalogueViewModel
import com.commando.app.ui.orders.OrderFlowDraft
import com.commando.app.ui.orders.ReviewOrderRoute
import com.commando.app.ui.orders.ReviewOrderViewModel
import com.commando.app.ui.orders.SessionOrderViewModel
import com.commando.app.ui.orders.SubstitutionChoiceRow
import com.commando.app.ui.orders.SubstitutionChoicesViewModel
import com.commando.app.ui.orders.SubstitutionSaveStatusPanel
import com.commando.app.ui.trips.TripDetailsScreen
import com.commando.app.ui.trips.TripDetailsUiState
import com.commando.app.ui.trips.TripDetailsViewModel
import com.commando.app.ui.trips.formatTripDeparture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Registers Catalogue and Review Order. Both entries edit the same draft, kept in the authenticated
 * order session, so Back from Review returns to Catalogue with the selection intact.
 */
internal fun NavGraphBuilder.orderFlowRoutes(
    navController: NavHostController,
    orders: SessionOrderViewModel,
    tripRepository: TripRepository,
    productRepository: ProductRepository?,
    online: StateFlow<Boolean> = MutableStateFlow(true),
    cache: SessionCache?,
) {
  catalogueRoute(navController, orders, tripRepository, productRepository, online, cache)
  reviewOrderRoute(navController, orders, tripRepository, online, productRepository)
}

private fun NavGraphBuilder.catalogueRoute(
    navController: NavHostController,
    orders: SessionOrderViewModel,
    tripRepository: TripRepository,
    productRepository: ProductRepository?,
    online: StateFlow<Boolean>,
    cache: SessionCache?,
) {
  composable(
      route = CommandoScreens.Catalogue.route,
      arguments = orderFlowArguments(),
  ) { entry ->
    val tripId =
        requireRouteArgument(entry.arguments, CommandoScreens.TRIP_ID_ARGUMENT, "Catalogue")
    val editId: String? = entry.arguments?.getString(CommandoScreens.EDIT_ORDER_ARGUMENT)
    OrderFlowDraft(orders, tripRepository, tripId, editId, { navController.popBackStack() }) { draft
      ->
      // This entry stays on the back stack behind Review, so returning keeps the selection.
      val catalogueViewModel: CatalogueViewModel =
          viewModel(viewModelStoreOwner = entry) {
            CatalogueViewModel(
                tripId,
                tripRepository,
                productRepository ?: ProductRepositoryFirestore(),
                draft,
                cache = cache,
                online = online,
                // Only new orders keep an intent; an edit never locks on one.
                pendingIntent = if (editId == null) orders.pendingIntent(tripId) else flowOf(false),
            )
          }
      CatalogueRoute(
          viewModel = catalogueViewModel,
          onBack = {
            orders.finishEdit(editId)
            navController.popBackStack()
          },
          onContinue = { trip ->
            navController.navigate(CommandoScreens.reviewOrderRoute(trip.id, editId)) {
              launchSingleTop = true
            }
          },
      )
    }
  }
}

private fun NavGraphBuilder.reviewOrderRoute(
    navController: NavHostController,
    orders: SessionOrderViewModel,
    tripRepository: TripRepository,
    online: StateFlow<Boolean>,
    productRepository: ProductRepository?,
) {
  composable(
      route = CommandoScreens.ReviewOrder.route,
      arguments = orderFlowArguments(),
  ) { entry ->
    val tripId =
        requireRouteArgument(entry.arguments, CommandoScreens.TRIP_ID_ARGUMENT, "Review Order")
    // Review renders the whole Trip, so the destination reloads it from its own ID rather than
    // carrying a Trip that activity recreation would lose.
    val tripViewModel: TripDetailsViewModel =
        viewModel(viewModelStoreOwner = entry) { TripDetailsViewModel(tripRepository, tripId) }
    val tripState by tripViewModel.uiState.collectAsState()
    val editId: String? = entry.arguments?.getString(CommandoScreens.EDIT_ORDER_ARGUMENT)
    // Every exit that stays inside the flow goes back to the retained Catalogue entry.
    val popBack: () -> Unit = { navController.popBackStack() }
    OrderFlowDraft(orders, tripRepository, tripId, editId, popBack) { draft ->
      // The same draft holder as the Catalogue entry; there is no second editable cart.
      val reviewOrderViewModel: ReviewOrderViewModel =
          viewModel(viewModelStoreOwner = entry) {
            // The intent is kept in the session, so leaving Review or process death keeps it
            // (#620).
            ReviewOrderViewModel(
                orders.repository,
                draft,
                editId,
                orders.intents,
                online,
            )
          }
      // New orders only (#490): editing a placed order does not change its saved choices.
      val resolver = LocalContext.current.applicationContext.contentResolver
      val choices: SubstitutionChoicesViewModel? =
          if (editId == null)
              viewModel(viewModelStoreOwner = entry) {
                SubstitutionChoicesViewModel(
                    // Lazy: no Firebase instance until something is written.
                    lazy { SubstitutionRepositoryFirestore(orders::currentUserId) },
                    reviewOrderViewModel.uiState.map { it.order },
                    PhotoEncoder(resolver)::encode,
                    // Kept by the session: leaving Review and retrying keeps the choices.
                    orders.substitutionDrafts,
                    tripId,
                )
              }
          else null
      val openOrders = {
        orders.finishEdit(editId)
        navController.openSavedOrder(editId)
      }
      val locale = LocalConfiguration.current.locales[0]
      when (val state = tripState) {
        // Before submission, Back and Add Products return to the retained Catalogue.
        is TripDetailsUiState.Content ->
            ReviewOrderRoute(
                viewModel = reviewOrderViewModel,
                previewProduct = draft::previewProduct,
                loadProducts = { ids ->
                  (productRepository ?: ProductRepositoryFirestore()).getOrderProducts(ids)
                },
                trip = state.trip,
                onBack = {
                  if (reviewOrderViewModel.uiState.value.order != null) openOrders() else popBack()
                },
                onAddProducts = popBack,
                // Both exits from confirmation discard the submitted draft's screens.
                onViewOrders = { openOrders() },
                tripSubtitle = formatTripDeparture(state.trip.scheduledAt, locale),
                isDemo = orders.isDemo,
                onBrowseTrips = {
                  draft.prepareTripRecovery()
                  navController.navigate(CommandoScreens.AvailableTrips.name) {
                    popUpTo(CommandoScreens.AvailableTrips.name) { inclusive = true }
                    launchSingleTop = true
                  }
                },
                itemDetails = { item, enabled ->
                  choices?.let { SubstitutionChoiceRow(it, item, enabled) }
                },
                confirmationDetails = { choices?.let { SubstitutionSaveStatusPanel(it) } },
            )
        // Reuse Trip Details for the loading and failure states of the same lookup.
        else ->
            TripDetailsScreen(
                state = state,
                onRetry = tripViewModel::retry,
                onBack = popBack,
                onAddItems = null,
            )
      }
    }
  }
}

/** Catalogue and Review carry the same trip and optional persisted edit identity. */
private fun orderFlowArguments() =
    listOf(
        navArgument(CommandoScreens.TRIP_ID_ARGUMENT) { type = NavType.StringType },
        navArgument(CommandoScreens.EDIT_ORDER_ARGUMENT) {
          type = NavType.StringType
          nullable = true
          defaultValue = null
        },
    )

/** Replaces a saved edit's details entry while preserving its caller, including My Orders. */
private fun NavHostController.openSavedOrder(editId: String?) {
  val target = editId?.let(CommandoScreens::orderDetailsRoute) ?: CommandoScreens.MyOrders.name
  navigate(target) {
    if (editId != null) popUpTo(target) { inclusive = true } else popUpTo(CommandoScreens.Home.name)
    launchSingleTop = true
  }
}
