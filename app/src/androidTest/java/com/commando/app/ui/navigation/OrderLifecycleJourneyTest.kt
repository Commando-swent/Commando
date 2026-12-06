package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex; accepted-order cancel action (#402): Claude Code.
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.StringRes
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.commando.app.R
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.*
import com.commando.app.data.repository.FakeOrderRepository
import com.commando.app.data.repository.FakeRatingRepository
import com.commando.app.data.repository.FakeTripRepository
import com.commando.app.data.repository.OrderError
import com.commando.app.data.repository.OrderRepositoryFirestore
import com.commando.app.data.repository.OrderResult
import com.commando.app.data.repository.ProductRepositoryFirestore
import com.commando.app.data.repository.ShoppingChecklistRepositoryFirestore
import com.commando.app.data.repository.TripRepositoryFirestore
import com.commando.app.data.repository.TripResult
import com.commando.app.data.repository.context
import com.commando.app.model.*
import com.commando.app.model.authentication.AuthRepositoryFirebase
import com.commando.app.ui.auth.AuthTestTags
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.auth.WelcomeTestTags
import com.commando.app.ui.catalogue.CatalogueTestTags
import com.commando.app.ui.home.HomeTestTags
import com.commando.app.ui.orders.*
import com.commando.app.ui.theme.SampleAppTheme
import com.commando.app.ui.trips.*
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Two real emulator accounts drive the production graph/repositories from publication to receipt.
 * Accounts, catalogue data and verified Stripe records are fixtures. All trip and order status
 * transitions go through the app or its repositories. Opt in through firebaseEmulatorHost as in CI.
 * This is not a production Google-login/device trial.
 */
@RunWith(AndroidJUnit4::class)
class OrderLifecycleJourneyTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val context
    get() = InstrumentationRegistry.getInstrumentation().targetContext

  private val store = TripLocations.stores.first { storeIdFor(it.name) != null }
  private val handoff = TripLocations.handoffPoints.first()

  @Test
  fun publishedTripOrderIsAcceptedHandedOffAndPersistedAsDelivered() = runBlocking {
    val host = InstrumentationRegistry.getArguments().getString("firebaseEmulatorHost")
    assumeTrue("Requires Auth/Firestore emulators and firebaseEmulatorHost", !host.isNullOrBlank())
    val clients = mutableListOf<OrderJourneyFirebaseClient>()
    val client = orderJourneyClient(host!!).also(clients::add)
    val password = UUID.randomUUID().toString()
    val ownerEmail = "owner-${UUID.randomUUID()}@epfl.ch"
    val requesterEmail = "requester-${UUID.randomUUID()}@epfl.ch"
    val storeId = requireNotNull(storeIdFor(store.name))
    val documentId = "lifecycle-${UUID.randomUUID()}"
    val product = Product("$storeId:$documentId", storeId, documentId, PRODUCT_PRICE_CENTS)
    try {
      val requesterId = client.auth.signInCampusUser(requesterEmail, password)
      client.auth.signOut()
      val ownerId = client.auth.signInCampusUser(ownerEmail, password)
      client.auth.signOut()
      catalogueFixture(host, storeId, documentId, product)
      val auth = AuthRepositoryFirebase(client.auth)
      val trips = TripRepositoryFirestore(auth, client.firestore)
      val orders = OrderRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)
      val google =
          object : GoogleCredentialClient {
            override suspend fun request(context: Context) = null

            override suspend fun clearSession() = Unit
          }
      val connectivity = FakeConnectivityMonitor()
      compose.setContent {
        SampleAppTheme {
          CommandoApp(
              auth,
              trips,
              google,
              connectivityMonitor = connectivity,
              productRepository = ProductRepositoryFirestore(client.firestore),
              ratingRepositoryFactory = {
                FakeRatingRepository(
                    it,
                    FakeOrderRepository(it),
                    FakeTripRepository("rating-owner"),
                )
              },
              orderRepositoryFactory = { OrderRepositoryFirestore(it, client.firestore) },
              paymentRepositoryFactory = { PaymentRepositoryFirestore(it, client.firestore) },
              checklistRepositoryFactory = {
                ShoppingChecklistRepositoryFirestore(it, client.firestore)
              },
          )
        }
      }
      signIn(ownerEmail, password)
      click(AppTestTags.COMMANDO_MODE)
      click(HomeTestTags.TRIP_ACTION)
      publishTrip()
      awaitTag(HomeTestTags.CURRENT_TRIP)
      val trip = (trips.getMyTrips() as TripResult.Success).data.single()
      assertEquals(ownerId, trip.ownerId)
      assertEquals(store, trip.store)
      assertEquals(handoff, trip.handoffLocation)
      signOut()

      signIn(requesterEmail, password)
      click(AppTestTags.TRIPS_BUTTON)
      val tripCard = AvailableTripsScreenTestTags.tripCard(trip.id)
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
        compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty()
      }
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
        // The signed-in feed can replace the guest list after it first becomes scrollable.
        try {
          compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag(tripCard))
          compose.onNode(hasTestTag(tripCard)).isDisplayed()
        } catch (_: AssertionError) {
          false
        }
      }
      click(tripCard)
      clickText(R.string.trip_details_add_items)
      awaitTag(CatalogueTestTags.SEARCH)
      compose.onNodeWithTag(CatalogueTestTags.SEARCH).performTextReplacement(product.name)
      // Old rows stay visible during debounce; wait for the result of this exact query.
      val results =
          context.resources.getQuantityString(
              R.plurals.catalogue_results,
              1,
              1,
              product.name.uppercase(),
          )
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
        compose.onAllNodesWithText(results).fetchSemanticsNodes().isNotEmpty()
      }
      click(CatalogueTestTags.add(product.id))
      repeat(ORDER_QUANTITY - 1) { click(CatalogueTestTags.increase(product.id)) }
      click(CatalogueTestTags.CONTINUE)
      awaitTag(ReviewOrderTags.SUBMIT)
      click(ReviewOrderTags.SUBMIT)
      awaitText(R.string.order_sent)
      click(ReviewOrderTags.SUBMIT)
      val pending = (orders.getMyOrders() as OrderResult.Success).data.single()
      assertEquals(trip.id, pending.tripId)
      assertEquals(requesterId, pending.requesterId)
      assertEquals(OrderStatus.PENDING, pending.status)
      assertEquals(
          listOf(OrderItem(product.id, product.name, product.priceCents, ORDER_QUANTITY)),
          pending.items,
      )
      openRequesterOrder(pending.id)
      assertStatus(OrderStatus.PENDING)
      assertActions(OrderDetailsTestTags.EDIT, OrderDetailsTestTags.CANCEL)
      connectivity.setOnline(false)
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
        compose.onAllNodesWithTag(OrderDetailsTestTags.EDIT).fetchSemanticsNodes().isEmpty()
      }
      back()
      click(MyOrdersTestTags.ORDER_CARD_PREFIX + pending.id)
      assertStatus(OrderStatus.PENDING)
      compose.onNodeWithTag(OrderDetailsTestTags.CANCEL).assertDoesNotExist()
      connectivity.setOnline(true)
      awaitTag(OrderDetailsTestTags.EDIT)

      assertEquals(
          OrderResult.Error(OrderError.PermissionDenied),
          orders.decideOrder(pending.id, OrderDecision.ACCEPT, pending.revision),
      )
      assertEquals(
          OrderResult.Error(OrderError.PermissionDenied),
          orders.markReadyForHandoff(pending.id),
      )
      assertDeniedStatusWrite(client, pending.id, OrderStatus.ACCEPTED)
      back() // My Orders exposes the Profile tab.
      signOut()

      signIn(ownerEmail, password)
      click(AppTestTags.COMMANDO_MODE)
      click(AppTestTags.TRIPS_BUTTON)
      val ownedTrip = MyTripsTestTags.TRIP_CARD_PREFIX + trip.id
      awaitTag(ownedTrip)
      click(ownedTrip)
      clickText(R.string.trip_details_view_orders)
      val incoming = IncomingOrdersTestTags.ORDER_CARD_PREFIX + pending.id
      awaitTag(incoming)
      click(incoming)
      awaitTag(OrderDetailsTestTags.ACCEPT)
      assertActions(OrderDetailsTestTags.ACCEPT, OrderDetailsTestTags.REJECT)
      assertEquals(
          OrderResult.Error(OrderError.AlreadyDecided(pending)),
          orders.markReadyForHandoff(pending.id),
      )
      assertDeniedStatusWrite(client, pending.id, OrderStatus.READY_FOR_HANDOFF)
      click(OrderDetailsTestTags.ACCEPT)
      assertStatus(OrderStatus.ACCEPTED)
      val tripWithAcceptedOrder = trip.copy(acceptedOrderCount = 1)
      assertEquals(
          pending.copy(status = OrderStatus.ACCEPTED),
          (orders.getOrderById(pending.id) as OrderResult.Success).data,
      )
      // The trip owner may now also cancel the accepted order (#402), but handoff waits for the
      // requester's payment (#420).
      awaitTag(OrderDetailsTestTags.HANDOFF_AWAITS_PAYMENT)
      compose.onNodeWithTag(OrderDetailsTestTags.MARK_READY_FOR_HANDOFF).assertIsNotEnabled()
      compose.onNodeWithTag(OrderDetailsTestTags.CANCEL).assertIsEnabled()
      assertEquals(
          OrderResult.Error(OrderError.PaymentNotConfirmed),
          orders.markReadyForHandoff(pending.id),
      )
      assertDeniedStatusWrite(client, pending.id, OrderStatus.READY_FOR_HANDOFF)
      back() // Incoming Orders owns the shopping-checklist entry point.
      click(IncomingOrdersTestTags.OPEN_CHECKLIST)
      val purchasedTag = ShoppingChecklistTestTags.ITEM_PREFIX + product.id
      awaitTag(purchasedTag)
      compose.onNodeWithTag(purchasedTag).assertIsOff()
      click(purchasedTag)
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
        compose.onAllNodes(hasTestTag(purchasedTag) and isOn()).fetchSemanticsNodes().isNotEmpty()
      }
      assertEquals(
          OrderResult.Success(mapOf(product.id to ORDER_QUANTITY.toLong())),
          ShoppingChecklistRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)
              .getPurchasedQuantities(trip.id),
      )
      back()
      click(incoming)
      // The provider settles while Order Details is open. Refresh if its first read was earlier.
      stripeHandoffFixture(host, pending)
      val paid =
          PaymentRepositoryFirestore({ client.auth.currentUser?.uid }, client.firestore)
              .getPayment(pending.id)
      assertTrue("Commando could not read the Stripe fixture: $paid", paid is PaymentResult.Success)
      assertEquals(PaymentStatus.CONFIRMED, (paid as PaymentResult.Success).data?.status)
      if (
          compose.onAllNodesWithTag(OrderRefundTestTags.REFRESH).fetchSemanticsNodes().isNotEmpty()
      ) {
        click(OrderRefundTestTags.REFRESH)
      } else if (
          compose
              .onAllNodesWithTag(OrderDetailsTestTags.HANDOFF_PAYMENT_REFRESH)
              .fetchSemanticsNodes()
              .isNotEmpty()
      ) {
        click(OrderDetailsTestTags.HANDOFF_PAYMENT_REFRESH)
      }
      assertActions(OrderDetailsTestTags.MARK_READY_FOR_HANDOFF, OrderDetailsTestTags.CANCEL)
      click(OrderDetailsTestTags.MARK_READY_FOR_HANDOFF)
      assertStatus(OrderStatus.READY_FOR_HANDOFF)
      assertActions()
      val ready = pending.copy(status = OrderStatus.READY_FOR_HANDOFF)
      assertEquals(OrderResult.Success(ready), orders.getOrderById(pending.id))
      back() // Incoming Orders
      back() // Trip Details
      back() // My Trips exposes the Profile tab.
      signOut()

      signIn(requesterEmail, password)
      openRequesterOrder(pending.id)
      assertStatus(OrderStatus.READY_FOR_HANDOFF)
      assertActions(OrderDetailsTestTags.CONFIRM_RECEIPT)
      assertEquals(OrderResult.Success(ready), orders.getOrderById(pending.id))
      click(OrderDetailsTestTags.CONFIRM_RECEIPT)
      click(com.commando.app.ui.orders.RatingDialogTestTags.CANCEL)
      assertStatus(OrderStatus.DELIVERED)
      back()
      openRequesterOrder(pending.id)
      assertStatus(OrderStatus.DELIVERED)
      assertActions()
      val delivered = pending.copy(status = OrderStatus.DELIVERED)
      assertEquals(OrderResult.Success(delivered), orders.getOrderById(pending.id))
      // An independent client excludes an optimistic UI or cached-only persistence success.
      val fresh = orderJourneyClient(host).also(clients::add)
      fresh.auth.signInWithEmailAndPassword(requesterEmail, password).await()
      val persisted = OrderRepositoryFirestore({ fresh.auth.currentUser?.uid }, fresh.firestore)
      assertEquals(OrderResult.Success(delivered), persisted.getOrderById(pending.id))
      assertEquals(OrderResult.Success(listOf(delivered)), persisted.getMyOrders())
      assertEquals(
          TripResult.Success(tripWithAcceptedOrder),
          TripRepositoryFirestore(AuthRepositoryFirebase(fresh.auth), fresh.firestore)
              .getTripById(trip.id),
      )
      back()
      signOut()
      signIn(ownerEmail, password)
      click(AppTestTags.COMMANDO_MODE)
      click(AppTestTags.TRIPS_BUTTON)
      click(ownedTrip)
      clickText(R.string.trip_details_view_orders)
      click(incoming)
      assertStatus(OrderStatus.DELIVERED)
      assertActions()
      assertEquals(OrderResult.Success(delivered), orders.getOrderById(pending.id))
      assertEquals(TripResult.Success(tripWithAcceptedOrder), trips.getTripById(trip.id))

      assertEquals(
          OrderStatus.DELIVERED.name,
          fresh.firestore
              .collection("orders")
              .document(pending.id)
              .get(Source.SERVER)
              .await()
              .getString("status"),
      )
    } finally {
      compose.runOnIdle { compose.activity.setContent {} }
      catalogueFixture(host, storeId, documentId, null)
      for (entry in clients.asReversed()) {
        entry.auth.signOut()
        entry.firestore.terminate().await()
        entry.app.delete()
      }
    }
  }

  /** Assert both allowed controls and the absence of controls for other roles/states. */
  private fun assertActions(vararg allowed: String) {
    val actions =
        listOf(
            OrderDetailsTestTags.ACCEPT,
            OrderDetailsTestTags.REJECT,
            OrderDetailsTestTags.EDIT,
            OrderDetailsTestTags.CANCEL,
            OrderDetailsTestTags.MARK_READY_FOR_HANDOFF,
            OrderDetailsTestTags.CONFIRM_RECEIPT,
        )
    for (tag in actions) {
      val node = compose.onNodeWithTag(tag)
      if (tag in allowed) {
        compose.waitUntil("Enabled order action $tag", ORDER_JOURNEY_WAIT_MILLIS) {
          compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        node.assertIsEnabled()
      } else node.assertDoesNotExist()
    }
  }

  /** A forged SDK write must also be rejected by the checked-in Firestore rules. */
  private suspend fun assertDeniedStatusWrite(
      client: OrderJourneyFirebaseClient,
      id: String,
      status: OrderStatus,
  ) {
    try {
      client.firestore.collection("orders").document(id).update("status", status.name).await()
      fail("Unauthorized transition to $status committed")
    } catch (error: FirebaseFirestoreException) {
      assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, error.code)
    }
  }

  private fun signIn(email: String, password: String) {
    awaitTag(WelcomeTestTags.LOGIN)
    click(WelcomeTestTags.LOGIN)
    compose
        .onNodeWithContentDescription(context.getString(R.string.auth_email))
        .performTextReplacement(email)
    compose
        .onNodeWithContentDescription(context.getString(R.string.auth_password))
        .performTextReplacement(password)
    compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
      compose
          .onAllNodes(hasTestTag(AuthTestTags.SUBMIT) and isEnabled())
          .fetchSemanticsNodes()
          .isNotEmpty()
    }
    compose.onNodeWithTag(AuthTestTags.SUBMIT).performScrollTo().performClick()
    awaitTag(NavigationTestTags.HOME_SCREEN)
  }

  private fun signOut() {
    click(AppTestTags.PROFILE_BUTTON)
    click(NavigationTestTags.SIGN_OUT_BUTTON)
    awaitTag(WelcomeTestTags.SCREEN)
  }

  private fun publishTrip() {
    click(CreateTripScreenTestTags.STORE_FIELD)
    click(CreateTripScreenTestTags.locationOption(store.name))
    click(CreateTripScreenTestTags.DATE_FIELD)
    compose
        .onNodeWithContentDescription(
            context.getString(
                androidx.compose.material3.R.string.m3c_date_picker_switch_to_input_mode
            )
        )
        .performClick()
    val locale = context.resources.configuration.locales[0]
    val pattern =
        android.text.format.DateFormat.getDateFormatOrder(context).joinToString("") {
          when (it) {
            'd' -> "dd"
            'M' -> "MM"
            else -> "yyyy"
          }
        }
    compose
        .onNode(
            hasSetTextAction() and hasAnyAncestor(hasTestTag(CreateTripScreenTestTags.DATE_PICKER)),
            useUnmergedTree = true,
        )
        .performTextReplacement(
            LocalDate.now()
                .plusDays(TRIP_DAYS_AHEAD)
                .format(DateTimeFormatter.ofPattern(pattern, locale))
        )
    clickText(R.string.create_trip_dialog_ok)
    click(CreateTripScreenTestTags.TIME_FIELD)
    clickText(R.string.create_trip_dialog_ok)
    compose
        .onNodeWithTag(CreateTripScreenTestTags.CAPACITY_FIELD)
        .performScrollTo()
        .performTextInput("1")
    click(CreateTripScreenTestTags.HANDOFF_LOCATION_FIELD)
    click(CreateTripScreenTestTags.locationOption(handoff.name))
    click(CreateTripScreenTestTags.PUBLISH_BUTTON)
  }

  private fun openRequesterOrder(id: String) {
    click(AppTestTags.ORDERS_BUTTON)
    val tag = MyOrdersTestTags.ORDER_CARD_PREFIX + id
    awaitTag(tag)
    click(tag)
  }

  private fun assertStatus(status: OrderStatus) = awaitText(orderStatusLabel(status))

  private fun awaitTag(tag: String) =
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
      }

  private fun awaitText(@StringRes text: Int) =
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
        compose.onAllNodesWithText(context.getString(text)).fetchSemanticsNodes().isNotEmpty()
      }

  private fun click(tag: String) {
    awaitTag(tag)
    val node = compose.onNodeWithTag(tag)
    if (!node.isDisplayed()) node.performScrollTo()
    node.performClick()
  }

  private fun clickText(@StringRes text: Int) {
    awaitText(text)
    val node = compose.onNodeWithText(context.getString(text))
    if (!node.isDisplayed()) node.performScrollTo()
    node.performClick()
  }

  private fun back() {
    compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.waitForIdle()
  }

  private companion object {
    const val PRODUCT_PRICE_CENTS = 225
    const val ORDER_QUANTITY = 2
    const val TRIP_DAYS_AHEAD = 2L
  }
}
