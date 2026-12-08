package com.commando.app.ui.catalogue

// AI assistance: Claude Code (pending order lock, #620).
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.commando.app.data.repository.FakeTripRepository
import com.commando.app.data.repository.ProductResult
import com.commando.app.ui.orders.OrderDraftState
import com.commando.app.ui.theme.SampleAppTheme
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
            StubProductRepository(ProductResult.Success(migrosProducts(1..3))),
            OrderDraftState(trip.id),
            0,
            pendingIntent = flowOf(true),
        )
    var continued = 0
    compose.setContent {
      SampleAppTheme { CatalogueRoute(vm, onBack = {}, onContinue = { continued++ }) }
    }
    compose
        .onNodeWithTag(CatalogueTestTags.PENDING_ORDER)
        .assertTextContains("may already be sent", substring = true)
    compose.onNodeWithTag(CatalogueTestTags.CONTINUE).assertIsEnabled().performClick()
    compose.runOnIdle { assertEquals(1, continued) }
  }
}
