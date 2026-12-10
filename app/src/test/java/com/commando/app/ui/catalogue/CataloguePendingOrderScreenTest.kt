package com.commando.app.ui.catalogue

// AI assistance: Claude Code (pending order lock, #620).
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.OrderItem
import com.commando.app.ui.orders.OrderDraftState
import com.commando.app.ui.theme.CommandoTheme
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp-mdpi")
class CataloguePendingOrderScreenTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun aPendingOrderShowsTheLockAndContinuesToReviewWithAnEmptyBasket() {
    val trip = catalogueTrip("trip-1", "Migros EPFL")
    val vm =
        CatalogueViewModel(
            trip.id,
            FakeTripRepository("owner", initialTrips = listOf(trip)),
            StubProductRepository(RepositoryResult.Success(migrosProducts(1..3))),
            OrderDraftState(trip.id),
            0,
            pendingIntent = flowOf(true),
        )
    var continued = 0
    compose.setContent {
      CommandoTheme { CatalogueRoute(vm, onBack = {}, onContinue = { continued++ }) }
    }
    compose
        .onNodeWithTag(CatalogueTestTags.PENDING_ORDER)
        .assertTextContains("may already be sent", substring = true)
    compose.onNodeWithTag(CatalogueTestTags.CONTINUE).assertIsEnabled().performClick()
    compose.runOnIdle { assertEquals(1, continued) }
  }

  @Test
  fun aPendingOrderDisablesAddPlusAndMinusInBothTabs() {
    val product = migrosProducts(1..1).single()
    var state by
        mutableStateOf(
            CatalogueUiState(
                trip = catalogueTrip("trip-1", "Migros EPFL"),
                content = CatalogueContent.Loaded(listOf(product)),
                favourites = FavouritesContent.Loaded(listOf(product)),
                pendingOrder = true,
            )
        )
    compose.setContent {
      CommandoTheme { CatalogueScreen(state, {}, {}, {}, {}, {}, {}, {}, {}, {}) }
    }
    compose.onNodeWithTag(CatalogueTestTags.add(product.id)).assertIsNotEnabled()
    state = state.copy(tab = CatalogueTab.FAVOURITES)
    compose.onNodeWithTag(CatalogueTestTags.add(product.id)).assertIsNotEnabled()
    state = state.copy(items = listOf(OrderItem(product.id, product.name, 100, quantity = 2)))
    compose.onNodeWithTag(CatalogueTestTags.increase(product.id)).assertIsNotEnabled()
    compose.onNodeWithTag(CatalogueTestTags.decrease(product.id)).assertIsNotEnabled()
    state = state.copy(pendingOrder = false)
    compose.onNodeWithTag(CatalogueTestTags.increase(product.id)).assertIsEnabled()
    compose.onNodeWithTag(CatalogueTestTags.decrease(product.id)).assertIsEnabled()
  }
}
