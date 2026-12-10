package com.commando.app.ui.catalogue

// AI assistance: Claude Code (independent tests, #620).
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.commando.app.data.cache.SessionCache
import com.commando.app.data.repository.catalogue.ProductError
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.ui.orders.OrderDraftState
import com.commando.app.ui.theme.CommandoTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp-mdpi")
class CatalogueOfflineScreenTest {
  @get:Rule val compose = createComposeRule()
  private val trip = catalogueTrip("trip-1", "Migros EPFL")
  private val trips = FakeTripRepository("owner", initialTrips = listOf(trip))
  private val products = StubProductRepository(RepositoryResult.Success(migrosProducts(0..120)))
  private val cache = SessionCache { "alice" }
  private val online = MutableStateFlow(true)

  private fun show() {
    val vm =
        CatalogueViewModel(trip.id, trips, products, OrderDraftState(trip.id), 0, cache, online)
    compose.setContent { CommandoTheme { CatalogueRoute(vm, onBack = {}, onContinue = {}) } }
  }

  private val list
    get() = compose.onNodeWithTag(CatalogueTestTags.PRODUCT_LIST)

  @Test
  fun offlineHidesLoadMoreRetryAndSearchButKeepsPagesWithANote() {
    products.pageError = ProductError.NetworkError
    show()
    list.performScrollToNode(hasTestTag(CatalogueTestTags.LOAD_MORE))
    compose.onNodeWithTag(CatalogueTestTags.LOAD_MORE).assertIsEnabled()
    online.value = false
    compose.waitForIdle()
    compose.onNodeWithTag(CatalogueTestTags.LOAD_MORE).assertDoesNotExist()
    compose.onNodeWithText("Couldn’t load more products.").assertExists()
    list.performScrollToNode(hasTestTag(CatalogueTestTags.OFFLINE))
    compose
        .onNodeWithTag(CatalogueTestTags.OFFLINE)
        .assertTextContains("You are offline", substring = true)
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    compose.onNodeWithTag(CatalogueTestTags.SEARCH).assertIsNotEnabled()
    online.value = true
    compose.waitForIdle()
    compose.onNodeWithTag(CatalogueTestTags.OFFLINE).assertDoesNotExist()
    compose.onNodeWithTag(CatalogueTestTags.SEARCH).assertIsEnabled()
  }

  @Test
  fun aSavedCopyShowsItsConfirmedTimeAndNeverLoadsMoreOnScroll() {
    // Confirm the first page in the session cache, then fail the next read.
    val first =
        CatalogueViewModel(trip.id, trips, products, OrderDraftState(trip.id), 0, cache, online)
    compose.waitUntil(5_000) { first.uiState.value.content is CatalogueContent.Loaded }
    products.result = RepositoryResult.Error(ProductError.NetworkError)
    val before = products.requests.size
    show()
    compose.waitForIdle()
    list.performScrollToNode(hasTestTag(CatalogueTestTags.OFFLINE))
    compose
        .onNodeWithTag(CatalogueTestTags.OFFLINE)
        .assertTextContains("Saved copy · Last confirmed", substring = true)
    list.performScrollToNode(hasTestTag(CatalogueTestTags.row("migros:049")))
    compose.waitForIdle()
    assertEquals(before + 1, products.requests.size) // Only the failed first page.
    // Online, the copy can be read again; once confirmed, the note goes away.
    products.result = RepositoryResult.Success(migrosProducts(0..120))
    list.performScrollToNode(hasTestTag(CatalogueTestTags.OFFLINE_RETRY))
    compose.onNodeWithTag(CatalogueTestTags.OFFLINE_RETRY).performClick()
    compose.waitForIdle()
    compose.onNodeWithTag(CatalogueTestTags.OFFLINE).assertDoesNotExist()
  }

  /** A saved empty result keeps its time and Retry, unlike a catalogue never loaded. */
  @Test
  fun aSavedEmptyResultShowsItsConfirmedTimeAndRetry() {
    products.result = RepositoryResult.Success(emptyList())
    val first =
        CatalogueViewModel(trip.id, trips, products, OrderDraftState(trip.id), 0, cache, online)
    compose.waitUntil(5_000) { first.uiState.value.content is CatalogueContent.Loaded }
    products.result = RepositoryResult.Error(ProductError.NetworkError)
    show()
    compose.waitForIdle()
    compose
        .onNodeWithTag(CatalogueTestTags.OFFLINE)
        .assertTextContains("Saved copy · Last confirmed", substring = true)
    compose.onNodeWithTag(CatalogueTestTags.OFFLINE_RETRY).assertIsEnabled()
  }

  /** Offline with no page loaded, search is disabled and the note still says why (#620). */
  @Test
  fun offlineWithoutPagesStillExplainsTheDisabledSearch() {
    products.result = RepositoryResult.Error(ProductError.NetworkError)
    online.value = false
    show()
    compose.waitForIdle()
    compose
        .onNodeWithTag(CatalogueTestTags.OFFLINE)
        .assertTextContains("You are offline", substring = true)
    compose.onNodeWithTag(CatalogueTestTags.SEARCH).assertIsNotEnabled()
  }
}
