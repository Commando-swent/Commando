package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex.
import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.commando.app.R
import com.commando.app.data.repository.*
import com.commando.app.data.repository.catalogue.ProductRepository
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderError
import com.commando.app.data.repository.orders.OrderRepositoryFirestore
import com.commando.app.data.repository.ratings.FakeRatingRepository
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.TripRepositoryFirestore
import com.commando.app.model.*
import com.commando.app.model.authentication.AuthRepositoryFirebase
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.catalogue.CatalogueTestTags
import com.commando.app.ui.orders.*
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.AvailableTripsScreenTestTags
import com.google.firebase.firestore.*
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Opt in with firebaseEmulatorHost=10.0.2.2; never contacts a production project. */
@RunWith(AndroidJUnit4::class)
class PersistentOrderJourneyTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun confirmedOrderSurvivesFreshFirebaseClient() = runBlocking {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val host = InstrumentationRegistry.getArguments().getString("firebaseEmulatorHost")
    assumeTrue(
        "Requires running Auth/Firestore emulators and firebaseEmulatorHost",
        !host.isNullOrBlank(),
    )
    val clients = mutableListOf<OrderJourneyFirebaseClient>()
    try {
      val first = orderJourneyClient(host!!).also(clients::add)
      val email = "android-${UUID.randomUUID()}@epfl.ch"
      val password = "emulator-password"
      first.auth.signInCampusUser(email, password)
      val auth = AuthRepositoryFirebase(first.auth)
      val uid = auth.currentUser!!.uid
      val trips = TripRepositoryFirestore(auth, first.firestore)
      val owner = orderJourneyClient(host).also(clients::add)
      owner.auth.signInCampusUser()
      val ownerTrips = TripRepositoryFirestore(AuthRepositoryFirebase(owner.auth), owner.firestore)
      val place = Location("Migros ${uid.take(8)}", 46.52, 6.57)
      val trip =
          (ownerTrips.publishTrip(NewTrip(place, Instant.now().plusSeconds(600), place))
                  as RepositoryResult.Success)
              .data
      assertNotEquals(uid, trip.ownerId)
      val milk = Product("milk", "migros", "Milk", 220, sizeText = "1 l")
      val packageSize = requireNotNull(milk.sizeText)
      val products =
          object : ProductRepository {
            override suspend fun getOrderProducts(productIds: List<String>) =
                listOf(milk).filter { it.id in productIds }

            override suspend fun getProducts(storeId: String, limit: Int) =
                RepositoryResult.Success(listOf(milk))

            override suspend fun searchProducts(
                storeId: String,
                query: String,
                cursor: String?,
                limit: Int,
                category: String?,
            ) = RepositoryResult.Success(ProductPage(listOf(milk), null))

            override suspend fun getFavouriteProducts(storeId: String) =
                RepositoryResult.Success(FavouriteProducts(emptyList(), emptyList()))

            override suspend fun getCategories(storeId: String) =
                RepositoryResult.Success(emptyList<String>())

            override suspend fun setFavourite(
                storeId: String,
                productId: String,
                favourite: Boolean,
            ) = RepositoryResult.Success(Unit)
          }
      val google =
          object : GoogleCredentialClient {
            override suspend fun request(context: Context) = null

            override suspend fun clearSession() {}
          }
      compose.setContent {
        CommandoTheme {
          CommandoApp(
              auth,
              trips,
              google,
              productRepository = products,
              ratingRepositoryFactory = {
                FakeRatingRepository(
                    it,
                    FakeOrderRepository(it),
                    FakeTripRepository("rating-owner"),
                )
              },
              orderRepositoryFactory = { OrderRepositoryFirestore(it, first.firestore) },
          )
        }
      }
      compose.onNodeWithTag(AppTestTags.TRIPS_BUTTON).performClick()
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
        compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty()
      }
      val tripCard = hasTestTag(AvailableTripsScreenTestTags.tripCard(trip.id))
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
        // Wait for the authenticated feed, rather than the initially scrollable guest list.
        try {
          compose.onNode(hasScrollToIndexAction()).performScrollToNode(tripCard)
          compose.onNode(tripCard).isDisplayed()
        } catch (_: AssertionError) {
          false
        }
      }
      compose.onNode(tripCard).performClick()
      awaitText(instrumentation.targetContext.getString(R.string.trip_details_add_items))
      compose
          .onNodeWithText(instrumentation.targetContext.getString(R.string.trip_details_add_items))
          .performScrollTo()
          .performClick()
      val productRow = hasTestTag(CatalogueTestTags.row(milk.id))
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
        // In landscape the header can occupy the full catalogue viewport.
        try {
          compose.onNodeWithTag(CatalogueTestTags.PRODUCT_LIST).performScrollToNode(productRow)
          compose.onNode(productRow).isDisplayed()
        } catch (_: AssertionError) {
          false
        }
      }
      compose.onNodeWithText(packageSize, substring = true).assertIsDisplayed()
      compose.onNodeWithTag(CatalogueTestTags.add(milk.id)).performClick()
      compose.onNodeWithTag(CatalogueTestTags.CONTINUE).performClick()
      awaitText(instrumentation.targetContext.getString(R.string.order_review))
      compose.onNodeWithText(packageSize, substring = true).performScrollTo().assertIsDisplayed()
      compose.onNodeWithTag(ReviewOrderTags.SUBMIT).performClick()
      awaitText(instrumentation.targetContext.getString(R.string.order_sent))
      compose
          .onNodeWithText(instrumentation.targetContext.getString(R.string.order_view))
          .performClick()
      val saved =
          (OrderRepositoryFirestore({ uid }, first.firestore).getMyOrders()
                  as RepositoryResult.Success)
              .data
              .single()
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
        compose
            .onAllNodesWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + saved.id)
            .fetchSemanticsNodes()
            .isNotEmpty()
      }
      compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + saved.id).performClick()
      awaitText(instrumentation.targetContext.getString(R.string.order_details_title))
      compose
          .onNodeWithTag(com.commando.app.ui.orders.OrderDetailsTestTags.ITEMS)
          .performScrollTo()
          .performClick()
      awaitText(packageSize, substring = true)
      compose.onNodeWithText(packageSize, substring = true).performScrollTo().assertIsDisplayed()
      assertEquals(packageSize, saved.items.single().sizeText)
      assertEquals(
          RepositoryResult.Success(saved),
          OrderRepositoryFirestore({ owner.auth.currentUser?.uid }, owner.firestore)
              .getOrderById(saved.id),
      )
      instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
        File(instrumentation.targetContext.cacheDir, "persistent-order.png").outputStream().use {
          bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
      }
      val fresh = orderJourneyClient(host).also(clients::add)
      fresh.auth.signInWithEmailAndPassword(email, password).await()
      val reloaded = OrderRepositoryFirestore({ fresh.auth.currentUser?.uid }, fresh.firestore)
      assertEquals(RepositoryResult.Success(saved), reloaded.getOrderById(saved.id))
      assertEquals(RepositoryResult.Success(listOf(saved)), reloaded.getMyOrders())
      fresh.auth.signOut()
      fresh.auth.signInAnonymously().await()
      assertEquals(RepositoryResult.Success(emptyList<Order>()), reloaded.getMyOrders())
      assertEquals(
          RepositoryResult.Error(OrderError.PermissionDenied),
          reloaded.getOrderById(saved.id),
      )
    } finally {
      compose.runOnIdle { compose.activity.setContent {} }
      for (client in clients.asReversed()) {
        client.auth.signOut()
        client.firestore.terminate().await()
        client.app.delete()
      }
    }
  }

  private fun awaitText(text: String, substring: Boolean = false) =
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
        compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
      }
}
