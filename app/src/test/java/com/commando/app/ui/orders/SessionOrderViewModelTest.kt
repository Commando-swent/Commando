package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Claude Code: session ended before sign-out (#464).
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import com.commando.app.data.repository.*
import com.commando.app.data.repository.catalogue.ProductRepository
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.model.*
import com.commando.app.model.authentication.AuthUser
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.catalogue.CatalogueViewModel
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionOrderViewModelTest {
  private val store = ViewModelStore()
  private val auth = FakeAuthRepository(AuthUser("alice"))
  private val time = Instant.parse("2030-01-01T12:00:00Z")
  private val trip =
      Trip(
          "trip / % 雪",
          "owner",
          Location("Migros EPFL", 46.5, 6.5),
          time,
          Location("EPFL", 46.5, 6.5),
          TripStatus.PUBLISHED,
          time,
          time,
      )
  private val trips = FakeTripRepository("alice", initialTrips = listOf(trip))
  private val products =
      object : ProductRepository {
        override suspend fun getOrderProducts(productIds: List<String>) =
            listOf(Product("milk", "migros", "Milk", 220)).filter { it.id in productIds }

        override suspend fun getProducts(storeId: String, limit: Int) =
            RepositoryResult.Success(listOf(Product("milk", "migros", "Milk", 220)))

        override suspend fun searchProducts(
            storeId: String,
            query: String,
            cursor: String?,
            limit: Int,
            category: String?,
        ) =
            RepositoryResult.Success(
                ProductPage(listOf(Product("milk", "migros", "Milk", 220)), null)
            )

        override suspend fun getFavouriteProducts(storeId: String) =
            RepositoryResult.Success(FavouriteProducts(emptyList(), emptyList()))

        override suspend fun getCategories(storeId: String) =
            RepositoryResult.Success(emptyList<String>())

        override suspend fun setFavourite(storeId: String, productId: String, favourite: Boolean) =
            RepositoryResult.Success(Unit)
      }

  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    store.clear()
    Dispatchers.resetMain()
  }

  private fun <T : ViewModel> keep(key: String, model: T): T = model.also { store.put(key, it) }

  private fun session() =
      keep(
          "session",
          SessionOrderViewModel("alice", auth, SavedStateHandle()) {
            FakeOrderRepository(it, now = { time }, newId = { "order % 雪" })
          },
      )

  @Test
  fun substitutionChoicesFollowTheBasketOrItsUnsettledIntent() = runTest {
    val session = session()
    val milk = OrderItem("milk", "Milk", 220, 1)
    val photo = ReferencePhoto(byteArrayOf(1))
    val choices =
        SubstitutionDraft(
            mapOf("milk" to SubstitutionPreference.ASK_ME, "eggs" to SubstitutionPreference.SKIP),
            mapOf("milk" to photo),
        )
    val drafts = session.substitutionDrafts
    val cart = session.draftFor(trip.id)
    cart.addItem(milk)
    drafts[trip.id] = choices
    advanceUntilIdle()

    cart.addItem(milk.copy(quantity = 2)) // Eggs is not in the basket.
    advanceUntilIdle()
    assertEquals(choices.only(setOf("milk")), drafts[trip.id])

    // An unsettled order keeps its choices for the retry, even when another trip is opened.
    session.intents.set(trip.id, "order-1" to OrderDraft(trip.id, listOf(milk), 100))
    session.draftFor("other trip")
    advanceUntilIdle()
    assertSame(photo, drafts[trip.id].photos["milk"])

    // Without it, the abandoned basket loses them: adding milk again starts without a photo.
    session.intents.set(trip.id, null)
    session.draftFor("third trip")
    session.draftFor(trip.id).addItem(milk)
    advanceUntilIdle()
    assertEquals(SubstitutionDraft(), drafts[trip.id])
  }

  @Test
  fun signingOutEndsTheSessionIdentityUntilItFails() {
    val session = session()
    session.signingOut = true // Every session repository refuses to write while it is null.
    assertNull(session.currentUserId())
    session.signingOut = false
    assertEquals("alice", session.currentUserId())
  }

  @Test
  fun editingKeepsItsOriginalRevisionWithoutReplacingANewOrderCart() = runTest {
    val session = session()
    val item = OrderItem("milk", "Milk", 220, 1)
    val cart = session.draftFor(trip.id)
    cart.addItem(item)
    val saved = Order("saved", trip.id, "alice", listOf(item), 100, OrderStatus.PENDING, time, 3)
    val edit = session.draftForEdit(saved)
    edit.updateQuantity(item.productId, 3)
    assertNotSame(cart, edit)
    assertSame(edit, session.draftForEdit(saved.copy(revision = 4)))
    assertEquals(3, edit.expectedRevision)
    session.finishEdit(null) // A new order has no edit to finish.
    assertSame(edit, session.draftForEdit(saved))
    session.finishEdit(saved.id)
    assertEquals(listOf(item), cart.draft.value.items)
    auth.signOut()
    assertThrows(IllegalStateException::class.java) { session.draftForEdit(saved) }
  }

  @Test
  fun editDraftRequiresItsLoadedRevisionAndMatchingTrip() {
    val session = session()
    assertThrows(IllegalArgumentException::class.java) { OrderDraftState("") }
    assertThrows(IllegalArgumentException::class.java) {
      ReviewOrderViewModel(
          session.repository,
          session.draftFor(trip.id),
          "saved",
          OrderIntents(SavedStateHandle(), null),
      )
    }
    assertThrows(IllegalArgumentException::class.java) {
      OrderDraftState(trip.id, OrderDraft("different-trip", emptyList()))
    }
  }

  @Test
  fun catalogueReviewListAndDetailsUseOneDraftAndOneSavedOrder() = runTest {
    val session = session()
    val draft = session.draftFor(trip.id)
    val catalogue = keep("catalogue", CatalogueViewModel(trip.id, trips, products, draft))
    runCurrent()
    catalogue.add("milk")
    runCurrent()
    val review =
        keep(
            "review",
            ReviewOrderViewModel(
                session.repository,
                session.draftFor(trip.id),
                intents = OrderIntents(SavedStateHandle(), null),
            ),
        )
    runCurrent()
    review.changeQuantity("milk", 1)
    runCurrent()
    assertEquals(2, catalogue.uiState.value.quantityOf("milk"))
    assertSame(draft, session.draftFor(trip.id))
    val list = keep("list", MyOrdersViewModel(session.repository, trips, "alice"))
    runCurrent()
    assertEquals(MyOrdersUiState.Empty, list.uiState.value)
    review.submit()
    review.submit()
    runCurrent()
    val saved = requireNotNull(review.uiState.value.order)
    assertTrue(draft.draft.value.items.isEmpty())
    assertEquals(trip.id, saved.tripId)
    assertEquals(2, saved.items.single().quantity)
    list.retry()
    runCurrent()
    val row = (list.uiState.value as MyOrdersUiState.Content).rows.single()
    assertEquals(saved, row.order)
    val details = keep("details", OrderDetailsViewModel(row.order.id, session.repository, trips))
    runCurrent()
    assertEquals(OrderDetailsUiState.Content(saved, trip), details.uiState.value)
  }

  @Test
  fun switchingTripClearsDraftAndOldScreensCannotEditOrSubmitIt() = runTest {
    val session = session()
    val draft = session.draftFor(trip.id)
    val catalogue = keep("catalogue", CatalogueViewModel(trip.id, trips, products, draft))
    runCurrent()
    catalogue.add("milk")
    val review =
        keep(
            "review",
            ReviewOrderViewModel(
                session.repository,
                draft,
                intents = OrderIntents(SavedStateHandle(), null),
            ),
        )
    runCurrent()
    assertSame(draft, session.draftFor("another-trip"))
    catalogue.add("milk")
    review.submit()
    runCurrent()
    assertTrue(draft.draft.value.items.isEmpty())
    assertNull(review.uiState.value.order)
    assertEquals(RepositoryResult.Success(emptyList<Order>()), session.repository.getMyOrders())
  }

  @Test
  fun endingSessionClearsDraftAndRevokesOldRepositoryEvenAfterSameAccountReturns() = runTest {
    val first = session()
    val draft = first.draftFor(trip.id)
    draft.addItem(OrderItem("milk", "Milk", 220, 1))
    first.repository.createOrder(draft.draft.value)
    store.clear()
    assertTrue(draft.draft.value.items.isEmpty())
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        first.repository.getMyOrders(),
    )
    assertThrows(IllegalStateException::class.java) { first.draftFor(trip.id) }
    val next = session()
    assertNotSame(first.repository, next.repository)
    assertEquals(RepositoryResult.Success(emptyList<Order>()), next.repository.getMyOrders())
  }

  @Test
  fun changedAccountIsRejectedBeforeTheOldEntryIsDisposed() = runTest {
    val first = session()
    auth.signInWithEmailResult = Result.success(AuthUser("bob"))
    auth.signInWithEmail("", "")
    assertEquals(
        RepositoryResult.Error(OrderError.NotAuthenticated),
        first.repository.getMyOrders(),
    )
    assertThrows(IllegalStateException::class.java) { first.draftFor(trip.id) }
  }
}
