package com.commando.app.ui.orders

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.commando.app.data.repository.*
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.common.field
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.model.*
import com.commando.app.ui.catalogue.CatalogueTestTags
import com.commando.app.ui.catalogue.StubProductRepository
import com.commando.app.ui.theme.CommandoTheme
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h917dp-mdpi")
class ReviewOrderTest {
  @get:Rule val compose = createComposeRule()
  private val shared = OrderDraftState("trip-1")
  private val fake = FakeOrderRepository({ "requester" }, newId = { "order-1" })
  private lateinit var vm: ReviewOrderViewModel
  private val events = mutableListOf<String>()
  private val store = Location("Migros", 46.52, 6.57)
  private val spot = Location("EPFL", 46.52, 6.56)
  private val time = Instant.parse("2030-01-01T12:00:00Z")
  private val trip = Trip("trip-1", "owner", store, time, spot, TripStatus.PUBLISHED, time, time)

  private fun photosReview(products: StubProductRepository): ReviewOrderViewModel =
      ReviewOrderViewModel(
          fake,
          shared,
          intents = OrderIntents(SavedStateHandle(), null),
          loadProducts = products::getOrderProducts,
      )

  @Test
  fun reviewShowsBasketAndRestoredPhotos() {
    shared.addProduct(Product("migros:milk", "migros", "Milk", 220, "https://example.org/milk.jpg"))
    shared.addItem(OrderItem("migros:tea", "Tea", 350, 1))
    val products = StubProductRepository(successfulPhotos("tea"))
    vm = photosReview(products)
    compose.setContent { CommandoTheme { ReviewOrderRoute(vm, trip, {}, {}, events::add) } }
    compose.onAllNodesWithTag(CatalogueTestTags.PRODUCT_IMAGE).assertCountEquals(2)
    assertEquals(listOf(listOf("migros:tea")), products.orderProductRequests)
  }

  @Test
  fun editingAndReopeningReviewReuseRestoredPhotos() {
    shared.addItem(OrderItem("migros:tea", "Tea", 350, 1))
    shared.addItem(OrderItem("migros:milk", "Milk", 220, 1))
    val products = StubProductRepository(successfulPhotos("tea", "milk"))
    vm = photosReview(products)
    compose.setContent { CommandoTheme { ReviewOrderRoute(vm, trip, {}, {}, events::add) } }
    compose.onAllNodesWithTag(CatalogueTestTags.PRODUCT_IMAGE).assertCountEquals(2)
    compose.runOnIdle {
      shared.updateQuantity("migros:tea", 2)
      shared.removeProduct("migros:milk")
    }
    compose.onAllNodesWithTag(CatalogueTestTags.PRODUCT_IMAGE).assertCountEquals(1)
    compose.runOnIdle {
      val reopened = photosReview(products)
      assertEquals(setOf("migros:tea"), reopened.uiState.value.products.keys)
    }
    compose.waitForIdle()
    assertEquals(listOf(listOf("migros:tea", "migros:milk")), products.orderProductRequests)
  }

  @Test
  fun photoPreviewIsDisabledWhileSubmittingAnOrder() {
    val gate = CompletableDeferred<Unit>()
    val repository =
        object : OrderRepository by fake {
          override suspend fun createOrder(
              draft: OrderDraft,
              intentId: String?,
          ): OrderResult<Order> {
            gate.await()
            return fake.createOrder(draft, intentId)
          }
        }
    shared.addProduct(Product("migros:milk", "migros", "Milk", 220, "https://example.org/milk.jpg"))
    show(repository = repository, item = shared.draft.value.items.single())
    val photo = compose.onNodeWithTag(CatalogueTestTags.PRODUCT_IMAGE)
    photo.performScrollTo().assertIsEnabled().assertWidthIsAtLeast(48.dp)
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).performClick()
    photo.assertIsNotEnabled()
    gate.complete(Unit)
  }

  @Test
  fun ignoresLookupResultsForAnItemRemovedWhileLoading() {
    val gate = CompletableDeferred<List<Product>>()
    shared.addItem(OrderItem("migros:tea", "Tea", 350, 1))
    vm =
        ReviewOrderViewModel(
            fake,
            shared,
            intents = OrderIntents(SavedStateHandle(), null),
            loadProducts = { gate.await() },
        )
    compose.setContent { CommandoTheme { ReviewOrderRoute(vm, trip, {}, {}, events::add) } }
    compose.runOnIdle {
      shared.removeProduct("migros:tea")
      gate.complete(successfulPhotos("tea").data)
    }
    compose.runOnIdle {
      assertTrue(vm.uiState.value.products.isEmpty())
      assertTrue(
          shared
              .previewProducts(OrderDraft(trip.id, listOf(OrderItem("migros:tea", "Tea", 350, 1))))
              .isEmpty()
      )
    }
  }

  @Test
  fun ignoresLookupResultsAfterSwitchingTrips() {
    val gate = CompletableDeferred<List<Product>>()
    shared.addItem(OrderItem("migros:tea", "Tea", 350, 1))
    vm =
        ReviewOrderViewModel(
            fake,
            shared,
            intents = OrderIntents(SavedStateHandle(), null),
            loadProducts = { gate.await() },
        )
    compose.setContent { CommandoTheme { ReviewOrderRoute(vm, trip, {}, {}, events::add) } }
    compose.runOnIdle {
      shared.startTrip("new-trip")
      shared.addItem(OrderItem("migros:tea", "Tea", 350, 1))
      gate.complete(successfulPhotos("tea").data)
    }
    compose.runOnIdle {
      assertFalse(vm.uiState.value.tripMatches)
      assertTrue(vm.uiState.value.products.isEmpty())
    }
  }

  private fun successfulPhotos(vararg names: String) =
      RepositoryResult.Success(
          names.map { Product("migros:$it", "migros", it, 100, "https://example.org/$it.jpg") }
      )

  private fun show(
      repository: OrderRepository = fake,
      displayedTrip: Trip = trip,
      item: OrderItem = OrderItem("milk", "Milk", 220, 2),
  ) {
    shared.addItem(item)
    shared.updateCommission(150)
    vm = ReviewOrderViewModel(repository, shared, intents = OrderIntents(SavedStateHandle(), null))
    compose.setContent {
      CommandoTheme {
        ReviewOrderRoute(
            vm,
            displayedTrip,
            { events.add("back") },
            { events.add("catalogue") },
            events::add,
            onBrowseTrips = { events.add("browse") },
            tripSubtitle =
                com.commando.app.ui.trips.formatTripDeparture(
                    displayedTrip.scheduledAt,
                    androidx.compose.ui.platform.LocalConfiguration.current.locales[0],
                ),
        )
      }
    }
  }

  @Test
  @Config(qualifiers = "fr-rCH-w412dp-h917dp-mdpi")
  fun frenchReviewDisplaysTheStoredPackageSize() {
    val milk = OrderItem("milk", "Lait", 220, 2, sizeText = "1,5 l")
    show(item = milk)

    val resources = org.robolectric.RuntimeEnvironment.getApplication().resources
    val label =
        resources.getString(
            com.commando.app.R.string.order_product_with_size,
            milk.name,
            milk.sizeText,
        )
    compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
  }

  private fun captureOwnTripError(locale: String) {
    val file = java.io.File("build/reports/own-trip-error/$locale.png")
    file.parentFile?.mkdirs()
    file.outputStream().use {
      compose
          .onRoot()
          .captureToImage()
          .asAndroidBitmap()
          .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
    }
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Config(qualifiers = "fr-rCH-w412dp-h917dp-mdpi")
  fun ownTripRestrictionIsLocalizedInFrench() {
    fake.forcedError = OrderError.OwnTrip
    show()
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).performClick()
    compose
        .onNodeWithTag(ReviewOrderTags.ERROR)
        .assertTextEquals("Vous ne pouvez pas commander sur votre propre trajet.")
    captureOwnTripError("fr")
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Config(qualifiers = "en-rUS-w412dp-h917dp-mdpi")
  fun ownTripErrorExplainsRestrictionAndBrowsePreservesDraft() {
    fake.forcedError = OrderError.OwnTrip
    show()
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).performClick()
    compose
        .onNodeWithTag(ReviewOrderTags.ERROR)
        .assertTextEquals("You cannot order from your own trip.")
    captureOwnTripError("en")
    compose.onNodeWithTag(ReviewOrderTags.BROWSE).assertIsDisplayed().performClick()
    compose.runOnIdle {
      assertEquals(listOf("browse"), events)
      assertEquals(2, shared.draft.value.items.single().quantity)
      assertEquals(150, shared.draft.value.commissionCents)
      assertNull(vm.uiState.value.order)
    }
  }

  @Test
  fun multiStoreBasketNamesEachStoreAndSubmitsStoreScopedProductIds() {
    shared.addItem(OrderItem("migros:1", "Oat drink", 220, 1))
    shared.addItem(OrderItem("coop:1", "Oat drink", 210, 1))
    shared.updateCommission(150)
    vm = ReviewOrderViewModel(fake, shared, intents = OrderIntents(SavedStateHandle(), null))
    val multi = trip.copy(storeIds = listOf("migros", "coop"))
    compose.setContent { CommandoTheme { ReviewOrderRoute(vm, multi, {}, {}, events::add) } }
    compose.onNodeWithText("Migros, Coop").assertExists()
    compose.onNodeWithText("Migros").assertExists()
    compose.onNodeWithText("Coop").assertExists()
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).performClick()
    compose.runOnIdle {
      assertEquals(
          listOf("migros:1", "coop:1"),
          vm.uiState.value.order!!.items.map { it.productId },
      )
    }
  }

  @Test
  fun staleQuantityActionCannotRestoreARemovedItemOrChangeOtherItems() {
    show()
    compose.runOnIdle {
      shared.addItem(OrderItem("bread", "Bread", 300, 1))
      shared.updateQuantity("milk", 0)
      val remaining = shared.draft.value
      vm.changeQuantity("milk", 1)
      assertEquals(remaining, shared.draft.value)
    }
  }

  @Test
  fun quantityIncreaseCannotOverflowAndInvalidTotalBlocksSubmission() {
    show()
    compose.runOnIdle {
      shared.updateQuantity("milk", Int.MAX_VALUE)
      vm.changeQuantity("milk", 1)
      assertEquals(Int.MAX_VALUE, shared.draft.value.items.single().quantity)
    }
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).assertIsNotEnabled()
    assertNull(vm.uiState.value.productsCents)
  }

  @Test
  fun oversizedDraftCannotReachRepositoryAndCanBeCorrectedWithoutLosingItems() {
    repeat(MAX_ORDER_PRODUCTS) { shared.addItem(OrderItem("p$it", "Product $it", 100, 1)) }
    var calls = 0
    val repo =
        object : OrderRepository by fake {
          override suspend fun createOrder(
              draft: OrderDraft,
              intentId: String?,
          ): OrderResult<Order> {
            calls++
            return fake.createOrder(draft, intentId)
          }
        }
    show(repo) // Adds milk: six different products, including a quantity of two.
    compose
        .onNodeWithTag(ReviewOrderTags.ERROR)
        .assertTextEquals("Maximum distinct products per order: 5. Remove a product to continue.")
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).assertIsNotEnabled().performClick()
    compose.runOnIdle {
      vm.submit()
      assertEquals(0, calls)
      assertEquals(6, shared.draft.value.items.size)
    }
    compose.onNodeWithTag("decrease_p4").performScrollTo().performClick()
    compose.onNodeWithTag(ReviewOrderTags.ERROR).assertDoesNotExist()
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).assertIsEnabled().performClick()
    compose.waitUntil { vm.uiState.value.order != null && !vm.uiState.value.saving }
    compose.runOnIdle {
      val saved = checkNotNull(vm.uiState.value.order)
      assertEquals(1, calls)
      assertEquals(5, saved.items.size)
      assertEquals(2, saved.items.single { it.productId == "milk" }.quantity)
      assertTrue(shared.draft.value.items.isEmpty())
    }
  }

  @Test
  fun editingAndBackUseTheCatalogueDraftAndCheckedTotals() {
    show()
    compose.onNodeWithTag("increase_milk").performClick()
    compose.onNodeWithTag(ReviewOrderTags.TOTAL).assertTextContains("CHF 8.10")
    compose.onNodeWithContentDescription("Back").performClick()
    compose.runOnIdle { assertEquals(3, shared.draft.value.items.single().quantity) }
    val field = compose.onNodeWithTag(ReviewOrderTags.COMMISSION)
    listOf("-1", "", "1.501", "2147483648").forEach {
      field.performTextReplacement(it)
      compose.onNodeWithTag(ReviewOrderTags.SUBMIT).assertIsNotEnabled()
    }
    field.performTextReplacement("1,50")
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).assertIsEnabled()
    compose.runOnIdle { shared.updateQuantity("milk", Int.MAX_VALUE) }
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).assertIsNotEnabled()
    compose
        .onNodeWithText("The order total is invalid or too large. Reduce the quantities.")
        .assertExists()
  }

  @Test
  fun unauthenticatedCreationExplainsThatTheUserMustSignIn() =
      assertCreationFailure(
          OrderError.NotAuthenticated,
          com.commando.app.R.string.order_session_error,
      )

  @Test
  fun invalidCreationPreservesTheBasketAndOffersRecovery() =
      assertCreationFailure(OrderError.InvalidData, com.commando.app.R.string.order_failure_help)

  @Test
  fun forbiddenCreationPreservesTheBasketAndOffersRecovery() =
      assertCreationFailure(
          OrderError.PermissionDenied,
          com.commando.app.R.string.order_access_denied,
      )

  @Test
  fun productLimitScrollsOnceAndRestoringTheScreenKeepsTheNewScrollPosition() {
    repeat(MAX_ORDER_PRODUCTS) { shared.addItem(OrderItem("p$it", "Product $it", 100, 1)) }
    vm = ReviewOrderViewModel(fake, shared, intents = OrderIntents(SavedStateHandle(), null))
    val restoration = StateRestorationTester(compose)
    restoration.setContent { CommandoTheme { ReviewOrderRoute(vm, trip, {}, {}, {}) } }
    val commission = compose.onNodeWithTag(ReviewOrderTags.COMMISSION)
    commission.performScrollTo()
    compose.runOnIdle { shared.addItem(OrderItem("extra", "Extra", 100, 1)) }
    compose.onNodeWithTag(ReviewOrderTags.ERROR).assertIsDisplayed()
    commission.performScrollTo().assertIsDisplayed()
    restoration.emulateSavedInstanceStateRestore()
    commission.assertIsDisplayed()
    compose.onNodeWithTag(ReviewOrderTags.ERROR).assertIsNotDisplayed()
  }

  @Test
  fun unavailableTripOffersAnotherTripWithoutResubmitting() {
    fake.forcedError = OrderError.TripUnavailable
    show()
    compose.onNodeWithTag(ReviewOrderTags.COMMISSION).performScrollTo()
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).performClick()
    compose
        .onNodeWithTag(ReviewOrderTags.ERROR)
        .assertIsDisplayed()
        .assertTextEquals(
            org.robolectric.RuntimeEnvironment.getApplication()
                .getString(com.commando.app.R.string.order_trip_unavailable)
        )
    compose.onNodeWithTag(ReviewOrderTags.BROWSE).performClick()
    compose.runOnIdle {
      assertEquals(listOf("browse"), events)
      assertEquals(2, shared.draft.value.items.single().quantity)
      assertEquals(150, shared.draft.value.commissionCents)
    }
  }

  private fun assertCreationFailure(failure: OrderError, message: Int) {
    fake.forcedError = failure
    show()
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).performClick()
    compose
        .onNodeWithTag(ReviewOrderTags.ERROR)
        .performScrollTo()
        .assertTextEquals(org.robolectric.RuntimeEnvironment.getApplication().getString(message))
    compose.runOnIdle { assertEquals(2, shared.draft.value.items.single().quantity) }
  }

  @Test
  fun errorKeepsDraftAndRetryClearsOnlyAfterSaveThenReturnsId() {
    fake.forcedError = OrderError.Unknown
    show()
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).performClick()
    // Unknown may follow a commit: the basket is locked with Retry instead of an error (#620).
    compose
        .onNodeWithTag(ReviewOrderTags.HELP)
        .assertTextContains("We could not confirm", substring = true)
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).assertTextContains("Retry saving")
    compose.runOnIdle {
      assertEquals(2, shared.draft.value.items.single().quantity)
      fake.forcedError = null
    }
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).performClick()
    compose.onNodeWithText("Your order is sent").assertExists()
    compose.onNodeWithTag(ReviewOrderTags.TOTAL).assertTextContains("CHF 5.90")
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).performClick()
    compose.runOnIdle {
      assertTrue(shared.draft.value.items.isEmpty())
      assertEquals(listOf("order-1"), events)
    }
  }

  @Test
  fun pendingSaveBlocksDuplicateWritesAndDoesNotClearAnotherTrip() {
    val gate = CompletableDeferred<Unit>()
    var calls = 0
    val repo =
        object : OrderRepository by fake {
          override suspend fun createOrder(
              draft: OrderDraft,
              intentId: String?,
          ): OrderResult<Order> {
            calls++
            gate.await()
            return fake.createOrder(draft, intentId)
          }
        }
    show(repo)
    val submitted = shared.draft.value
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).performClick().assertIsNotEnabled()
    compose.onNodeWithTag(ReviewOrderTags.COMMISSION).assertIsNotEnabled()
    compose.runOnIdle {
      vm.submit()
      vm.changeQuantity("milk", 1)
      vm.updateCommission("9")
      assertEquals(1, calls)
      assertEquals(2, shared.draft.value.items.single().quantity)
      shared.startTrip("trip-2")
      shared.addItem(OrderItem("bread", "Bread", 340, 1))
      gate.complete(Unit)
    }
    compose.waitUntil { vm.uiState.value.order != null && !vm.uiState.value.saving }
    compose.onNodeWithText("Your order is sent").assertExists()
    compose.onNodeWithTag(ReviewOrderTags.ERROR).assertDoesNotExist()
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).assertIsEnabled()
    compose.runOnIdle {
      val saved = checkNotNull(vm.uiState.value.order)
      assertEquals(submitted.tripId, saved.tripId)
      assertEquals(submitted.items, saved.items)
      assertEquals(submitted.commissionCents, saved.commissionCents)
      assertEquals("trip-2", shared.draft.value.tripId)
      assertEquals(listOf(OrderItem("bread", "Bread", 340, 1)), shared.draft.value.items)
      assertEquals(0, shared.draft.value.commissionCents)
    }
  }

  @Test
  fun switchedEmptyTripBlocksCatalogueAndSubmission() {
    show()
    compose.runOnIdle { shared.startTrip("trip-2") }
    compose.onNodeWithTag(ReviewOrderTags.ERROR).assertExists()
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).assertIsNotEnabled().performClick()
    compose.runOnIdle {
      vm.submit()
      assertTrue(events.isEmpty())
      assertNull(vm.uiState.value.order)
    }
  }

  @Test
  fun mismatchedHostTripBlocksSubmissionAndEdits() {
    show(displayedTrip = trip.copy(id = "wrong-trip"))
    compose.onNodeWithTag(ReviewOrderTags.ERROR).assertExists()
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).assertIsNotEnabled().performClick()
    compose.onNodeWithTag(ReviewOrderTags.COMMISSION).assertIsNotEnabled()
    compose.onNodeWithTag("increase_milk").assertIsNotEnabled()
    compose.runOnIdle { assertNull(vm.uiState.value.order) }
  }

  @Test
  fun removalAndEmptyStateReturnToCatalogue() {
    show()
    compose.onNodeWithTag("decrease_milk").performClick().performClick()
    compose.onNodeWithText("Your order is empty").assertExists()
    compose.onNodeWithTag(ReviewOrderTags.SUBMIT).performClick()
    compose.runOnIdle {
      assertEquals(listOf("catalogue"), events)
      assertNull(vm.uiState.value.order)
    }
  }
}
