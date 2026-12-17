package com.commando.app.ui.navigation

// AI assistance: Claude Code (characterization tests for trip routes, #322; owner earnings, #301).
// AI assistance: OpenAI Codex for offline owner controls regression coverage.
// AI assistance: OpenAI Codex for same-store opaque trip navigation regression coverage (#466).
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.credentials.Credential
import androidx.test.core.app.ApplicationProvider
import com.commando.app.R
import com.commando.app.data.connectivity.FakeConnectivityMonitor
import com.commando.app.data.repository.PublicProfileTestRepository
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.orders.DeliveryProgressRepository
import com.commando.app.data.repository.orders.DeliveryStage
import com.commando.app.data.repository.orders.FakeOrderRepository
import com.commando.app.data.repository.orders.OrderRepository
import com.commando.app.data.repository.orders.OrderResult
import com.commando.app.data.repository.ratings.FakeRatingRepository
import com.commando.app.data.repository.ratings.RatingError
import com.commando.app.data.repository.ratings.RatingRepository
import com.commando.app.data.repository.ratings.RatingResult
import com.commando.app.data.repository.trips.FakeTripRepository
import com.commando.app.data.repository.trips.SavedTripSearchRepositoryLocal
import com.commando.app.data.repository.trips.TripError
import com.commando.app.data.repository.trips.TripRepository
import com.commando.app.data.repository.trips.TripResult
import com.commando.app.model.Location
import com.commando.app.model.Order
import com.commando.app.model.OrderItem
import com.commando.app.model.OrderStatus
import com.commando.app.model.RatingSummary
import com.commando.app.model.StoreFilter
import com.commando.app.model.Trip
import com.commando.app.model.TripSearchCriteria
import com.commando.app.model.TripStatus
import com.commando.app.model.TripTransition
import com.commando.app.model.authentication.FakeAuthRepository
import com.commando.app.ui.auth.GoogleCredentialClient
import com.commando.app.ui.home.HomeTestTags
import com.commando.app.ui.orders.IncomingOrdersTestTags
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.AvailableTripsScreenTestTags
import com.commando.app.ui.trips.CommandoTripTestTags
import com.commando.app.ui.trips.CreateTripScreenTestTags
import com.commando.app.ui.trips.MyTripsTestTags
import com.commando.app.ui.trips.TripEarningsTestTags
import com.commando.app.ui.trips.TripOwnerTestTags
import com.commando.app.ui.trips.TripRatingTestTags
import com.commando.app.ui.trips.TripReliabilityTestTags
import com.commando.app.ui.trips.TripSearchTestTags
import com.commando.app.ui.trips.discoveryTrip
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Pins the trip destinations' behavior through the public [CommandoApp] entry point. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rUS-w320dp-h800dp-mdpi")
class TripRoutesNavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val time = Instant.parse("2030-01-01T12:00:00Z")
  private val migros =
      discoveryTrip(
          "migros",
          Location("Migros Ecublens", 46.52, 6.63),
          Location("First handoff", 46.52, 6.57),
          time,
          "alice",
      )
  private val coop =
      migros.copy(
          id = "coop",
          store = Location("Coop Renens", 46.53, 6.64),
          storeIds = listOf("coop"),
      )
  // Same chain as the preset, but over 1 km from CE building, so only the point hides it.
  private val farCoop = coop.copy(id = "far-coop", handoffLocation = Location("Far", 46.53, 6.58))
  private val requesterCoop = coop.copy(ownerId = "carol")
  private val carolsCoop = requesterCoop.copy(id = "carols-coop")

  private val coopOrder =
      Order(
          "order-coop",
          coop.id,
          "bob",
          listOf(OrderItem("milk", "Milk", 220, 1)),
          150,
          OrderStatus.PENDING,
          time,
      )

  private val readyOrder =
      coopOrder.copy(id = "order-ready", status = OrderStatus.READY_FOR_HANDOFF)

  /** Trip IDs of every orders-by-trip query, i.e. every earnings or incoming-orders load. */
  private val tripQueries = mutableListOf<String>()
  // Lets a test act as the requester on the same repository the app uses.
  private var actingUser: String? = null
  private lateinit var orderRepository: FakeOrderRepository

  private val credentials =
      object : GoogleCredentialClient {
        override suspend fun request(context: Context): Credential? = null

        override suspend fun clearSession() {}
      }

  private val publicProfiles = PublicProfileTestRepository()
  private val connectivity = FakeConnectivityMonitor()

  private fun show(
      trips: TripRepository,
      ratingResult: RatingResult<RatingSummary>? = null,
      delivery: DeliveryProgressRepository? = null,
      includeOrders: Boolean = true,
  ) {
    val presets =
        SavedTripSearchRepositoryLocal(
            ApplicationProvider.getApplicationContext(),
            { "alice" },
            ioDispatcher = Dispatchers.Unconfined,
        )
    runBlocking { presets.saveSearch("Coop only", TripSearchCriteria(StoreFilter.COOP)) }
    val orders =
        listOf(
                coopOrder,
                coopOrder.copy(id = "order-migros", tripId = migros.id),
                coopOrder.copy(id = "order-delivered", status = OrderStatus.DELIVERED),
                readyOrder,
            )
            .takeIf { includeOrders }
            .orEmpty()
    compose.setContent {
      CommandoTheme {
        CommandoApp(
            FakeAuthRepository(FakeAuthRepository.campusUser("alice")),
            trips,
            credentials,
            orderRepositoryFactory = { session ->
              val fake =
                  FakeOrderRepository({ actingUser ?: session() }, orders, tripRepository = trips)
              orderRepository = fake
              object : OrderRepository by fake {
                override suspend fun getOrdersForTrip(tripId: String): OrderResult<List<Order>> {
                  tripQueries += tripId
                  return fake.getOrdersForTrip(tripId)
                }
              }
            },
            savedSearchRepositoryFactory = { presets },
            publicProfileRepositoryFactory = { publicProfiles },
            ratingRepositoryFactory = {
              val ratings = FakeRatingRepository(it, FakeOrderRepository(it), trips)
              object : RatingRepository by ratings {
                override suspend fun getRatingSummary(
                    commandoId: String
                ): RatingResult<RatingSummary> =
                    ratingResult ?: ratings.getRatingSummary(commandoId)
              }
            },
            connectivityMonitor = connectivity,
            deliveryFactory = delivery?.let { repository -> { _ -> repository } },
        )
      }
    }
  }

  private fun trips(vararg trips: Trip) =
      FakeTripRepository("alice", now = { time.minusSeconds(60) }, initialTrips = trips.toList())

  private fun click(tag: String) = compose.onNodeWithTag(tag).performClick()

  private fun scrollTo(tag: String) {
    compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))
  }

  private fun scrollAndClick(tag: String) {
    scrollTo(tag)
    click(tag)
  }

  private fun string(id: Int, vararg args: Any) = compose.activity.getString(id, *args)

  private fun addItems() =
      compose.onNodeWithText(string(R.string.trip_details_add_items)).performScrollTo()

  private fun earnings() = compose.onNodeWithTag(TripEarningsTestTags.AMOUNT)

  private fun openCoopAsOwner() {
    click(AppTestTags.HOME_BUTTON)
    click(AppTestTags.COMMANDO_MODE)
    click(AppTestTags.TRIPS_BUTTON)
    click(MyTripsTestTags.TRIP_CARD_PREFIX + coop.id)
  }

  private fun viewOrders() = compose.onNodeWithText(string(R.string.trip_details_view_orders))

  private fun confirmDialog() =
      compose.onNodeWithText(string(R.string.create_trip_dialog_ok)).performClick()

  private fun openCoopAsRequester(trip: Trip = requesterCoop) {
    scrollAndClick(AvailableTripsScreenTestTags.tripCard(trip.id))
    addItems().assertIsEnabled()
    viewOrders().assertDoesNotExist()
    compose.onNodeWithTag(TripOwnerTestTags.TRANSITION).assertDoesNotExist()
    compose.onNodeWithTag(TripEarningsTestTags.CARD).assertDoesNotExist()
  }

  @Test
  fun selectingSecondSameStoreTripOpensItsDetails() {
    val selected =
        migros.copy(
            id = "second/trip ?#%+",
            scheduledAt = time.plusSeconds(3600),
            handoffLocation = Location("Second handoff", 46.52, 6.57),
        )
    val originalTimeZone = TimeZone.getDefault()
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    try {
      val formatter =
          DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
              .withLocale(Locale.US)
              .withZone(ZoneId.of("UTC"))
      show(trips(migros.copy(ownerId = "carol"), selected.copy(ownerId = "carol")))
      click(AppTestTags.TRIPS_BUTTON)

      scrollAndClick(AvailableTripsScreenTestTags.tripCard(selected.id))

      compose.onNodeWithText(string(R.string.trip_details_back)).assertIsDisplayed()
      compose.onNodeWithTag(AvailableTripsScreenTestTags.tripCard(selected.id)).assertDoesNotExist()
      compose.onNodeWithText(selected.store.name).performScrollTo().assertIsDisplayed()
      compose
          .onNodeWithText(formatter.format(selected.scheduledAt))
          .performScrollTo()
          .assertIsDisplayed()
      compose.onNodeWithText(selected.handoffLocation.name).performScrollTo().assertIsDisplayed()
      compose.onNodeWithText(formatter.format(migros.scheduledAt)).assertDoesNotExist()
      compose.onNodeWithText(migros.handoffLocation.name).assertDoesNotExist()
    } finally {
      TimeZone.setDefault(originalTimeZone)
    }
  }

  @Test
  fun modeDecidesTripDetailsActionsAndViewOrdersOpensTheSelectedTrip() {
    show(trips(migros, coop, carolsCoop))
    click(AppTestTags.TRIPS_BUTTON)
    openCoopAsRequester(carolsCoop)
    click(AppTestTags.BACK_BUTTON)

    openCoopAsOwner()
    compose.onNodeWithTag(TripOwnerTestTags.TRANSITION).assertExists()
    // Only the delivered order's commission counts, not the pending or ready ones.
    earnings().assertTextEquals("CHF 1.50")
    compose.onNodeWithText(string(R.string.trip_details_add_items)).assertDoesNotExist()
    viewOrders().performScrollTo().performClick()
    compose.onNodeWithTag(IncomingOrdersTestTags.ORDER_CARD_PREFIX + coopOrder.id).assertExists()
    compose
        .onNodeWithTag(IncomingOrdersTestTags.ORDER_CARD_PREFIX + "order-migros")
        .assertDoesNotExist()
    click(AppTestTags.BACK_BUTTON)
    viewOrders().assertExists()
    click(AppTestTags.BACK_BUTTON)

    click(AppTestTags.HOME_BUTTON)
    click(AppTestTags.REQUESTER_MODE)
    click(AppTestTags.TRIPS_BUTTON)
    openCoopAsRequester(carolsCoop)
  }

  @Test
  fun cachedOwnerTripKeepsIncomingOrdersNavigationAndHidesLiveOwnerActions() {
    show(trips(migros, coop))
    openCoopAsOwner()
    compose.onNodeWithTag(TripOwnerTestTags.TRANSITION).assertExists()

    compose.runOnIdle { connectivity.setOnline(false) }

    compose.onNodeWithTag(TripOwnerTestTags.TRANSITION).assertDoesNotExist()
    earnings().assertDoesNotExist()
    viewOrders().performScrollTo().performClick()
    compose.onNodeWithText(string(R.string.incoming_orders_title)).assertExists()
  }

  @Test
  fun ownerControlsStayVisibleAndDisabledWhenAnInFlightWriteLosesConnection() {
    val fake = trips(coop)
    val transitionGate = CompletableDeferred<Unit>()
    show(
        object : TripRepository by fake {
          override suspend fun transitionTrip(
              tripId: String,
              transition: TripTransition,
          ): TripResult<Trip> {
            transitionGate.await()
            return fake.transitionTrip(tripId, transition)
          }
        }
    )
    openCoopAsOwner()
    val transition = compose.onNodeWithTag(TripOwnerTestTags.TRANSITION)
    val back = compose.onNodeWithText(string(R.string.trip_details_back))
    transition.performScrollTo().performClick()
    click(TripOwnerTestTags.CONFIRM)

    compose.runOnIdle { connectivity.setOnline(false) }

    transition.assertIsNotEnabled()
    viewOrders().assertIsNotEnabled()
    back.assertIsNotEnabled()

    compose.runOnIdle { transitionGate.complete(Unit) }

    transition.assertDoesNotExist()
    viewOrders().assertIsEnabled()
    back.assertIsEnabled()
  }

  @Test
  fun cachedRequesterTripKeepsTheKnownPublicNameWithoutEnablingOrdering() {
    publicProfiles.name = "Alice Commando"
    show(trips(migros, requesterCoop))
    click(AppTestTags.TRIPS_BUTTON)
    openCoopAsRequester()
    compose.onNodeWithText("Alice Commando").assertExists()

    compose.runOnIdle { connectivity.setOnline(false) }

    compose.onNodeWithText("Alice Commando").assertExists()
    addItems().assertIsNotEnabled()
    viewOrders().assertDoesNotExist()
  }

  @Test
  fun cachedRequesterTripKeepsAnAlreadyLoadedRating() {
    show(
        trips(requesterCoop),
        RepositoryResult.Success(RatingSummary(requesterCoop.ownerId, 2, 4.5)),
    )
    click(AppTestTags.TRIPS_BUTTON)
    openCoopAsRequester()
    val count =
        compose.activity.resources.getQuantityString(R.plurals.trip_details_rating_count, 2, 2)
    val rating =
        compose.onNodeWithContentDescription(
            string(R.string.trip_details_rating_description, "4.5", count)
        )
    rating.assertExists()

    compose.runOnIdle { connectivity.setOnline(false) }

    rating.assertExists()
    compose.onNodeWithTag(TripReliabilityTestTags.SECTION).assertDoesNotExist()
  }

  @Test
  fun cachedRequesterTripKeepsNameWithoutShowingFailedRatingRetry() {
    publicProfiles.name = "Alice Commando"
    show(trips(requesterCoop), RepositoryResult.Error(RatingError.Unknown))
    click(AppTestTags.TRIPS_BUTTON)
    openCoopAsRequester()
    compose.onNodeWithTag(TripRatingTestTags.RETRY).assertExists()

    compose.runOnIdle { connectivity.setOnline(false) }

    compose.onNodeWithText("Alice Commando").assertExists()
    compose.onNodeWithTag(TripRatingTestTags.RETRY).assertDoesNotExist()
  }

  @Test
  fun cachedTripStillBlocksOrderingWhenServerIsUnreachableAfterReconnect() {
    val fake = trips(requesterCoop)
    show(fake)
    click(AppTestTags.TRIPS_BUTTON)
    openCoopAsRequester()
    compose.runOnIdle { connectivity.setOnline(false) }
    addItems().assertIsNotEnabled()

    compose.runOnIdle {
      fake.forcedError = TripError.NetworkError
      connectivity.setOnline(true)
    }

    addItems().assertIsNotEnabled()
    compose.onNodeWithText(coop.store.name).assertExists()
  }

  @Test
  fun returningFromIncomingOrdersRefreshesReleasedTripCapacity() {
    var current = coop.copy(capacity = 3, acceptedOrderCount = 2)
    val stored = trips(migros, current)
    show(
        object : TripRepository by stored {
          override suspend fun getTripById(tripId: String): TripResult<Trip> =
              if (tripId == current.id) RepositoryResult.Success(current)
              else stored.getTripById(tripId)
        }
    )
    openCoopAsOwner()
    fun places(count: Int) =
        compose.activity.resources.getQuantityString(R.plurals.trips_places_left, count, count)
    compose.onNodeWithText(places(1)).assertExists()
    viewOrders().performScrollTo().performClick()
    // Expiry already released persisted capacity while Trip Details was on the back stack.
    compose.runOnIdle { current = current.copy(acceptedOrderCount = 1) }
    click(AppTestTags.BACK_BUTTON)
    compose.onNodeWithText(places(2)).assertExists()
    compose.onNodeWithText(places(1)).assertDoesNotExist()
  }

  @Test
  fun tripDetailsShowsConfirmedProgressAndAsksBeforeCompleting() {
    val active = coop.copy(status = TripStatus.IN_PROGRESS)
    val trips = trips(migros, active)
    val unusedDelivery =
        object : DeliveryProgressRepository {
          override fun observe(orderId: String) = error("There are no active orders")

          override suspend fun update(orderId: String, state: DeliveryStage): OrderResult<Unit> =
              error("Completing an empty trip must not update an order")
        }
    show(trips, delivery = unusedDelivery, includeOrders = false)
    openCoopAsOwner()
    val next = compose.onNodeWithTag(CommandoTripTestTags.NEXT_ACTION)
    compose.onNodeWithTag(CommandoTripTestTags.STEPPER).assertExists()
    compose.onNodeWithTag(CommandoTripTestTags.STATUS_CHIP).assertExists()
    next.performScrollTo().assertIsEnabled().performClick()
    compose.onNodeWithTag(TripOwnerTestTags.DISMISS).performClick()

    next.performClick()
    compose.onNodeWithTag(TripOwnerTestTags.CONFIRM).performClick()
    next.assertDoesNotExist()
    compose.runOnIdle {
      val stored = runBlocking { trips.getTripById(active.id) } as RepositoryResult.Success
      assertEquals(TripStatus.COMPLETED, stored.data.status)
    }
  }

  @Test
  fun earningsReloadWhenTheOwnerComesBackToTripDetails() {
    show(trips(migros, coop))
    openCoopAsOwner()
    earnings().assertTextEquals("CHF 1.50")
    viewOrders().performScrollTo().performClick()
    // The requester confirms receipt while the owner is away from Trip Details.
    actingUser = readyOrder.requesterId
    runBlocking { orderRepository.confirmReceipt(readyOrder.id) }
    actingUser = null
    click(AppTestTags.BACK_BUTTON)
    earnings().assertTextEquals("CHF 3.00")
  }

  @Test
  fun earningsAreQueriedOnlyForTheOwnerInCommandoMode() {
    show(trips(migros, coop, carolsCoop))
    click(AppTestTags.TRIPS_BUTTON)
    // The signed-in user's own trip never appears in the orderable list.
    scrollTo(AvailableTripsScreenTestTags.tripCard(carolsCoop.id))
    compose.onNodeWithTag(AvailableTripsScreenTestTags.tripCard(coop.id)).assertDoesNotExist()
    click(AvailableTripsScreenTestTags.tripCard(carolsCoop.id))
    addItems().assertIsEnabled()
    compose.onNodeWithTag(TripEarningsTestTags.CARD).assertDoesNotExist()
    compose.runOnIdle { assertEquals(emptyList<String>(), tripQueries) }
    click(AppTestTags.BACK_BUTTON)
    openCoopAsOwner()
    earnings().assertTextEquals("CHF 1.50")
    compose.runOnIdle { assertEquals(listOf(coop.id), tripQueries) }
  }

  @Test
  fun appliedPresetAndDeliveryPointSurviveTripDetails() {
    show(trips(migros.copy(ownerId = "carol"), requesterCoop, farCoop.copy(ownerId = "carol")))
    click(HomeTestTags.TRIP_ACTION)
    scrollAndClick(AvailableTripsScreenTestTags.LOCATION_FIELD)
    click(CreateTripScreenTestTags.locationOption("CE building"))
    scrollAndClick(TripSearchTestTags.TOGGLE)
    compose.onNodeWithText("Coop only").performScrollTo().performClick()
    val active =
        string(
            R.string.trips_filters_active,
            string(R.string.trips_store_coop),
        )
    val assertFiltered = {
      scrollTo(TripSearchTestTags.TOGGLE)
      compose.onNodeWithTag(TripSearchTestTags.TOGGLE).assert(hasText(active))
      scrollTo(AvailableTripsScreenTestTags.LOCATION_FIELD)
      compose
          .onNodeWithTag(AvailableTripsScreenTestTags.LOCATION_FIELD)
          .assert(hasText("CE building"))
      scrollTo(AvailableTripsScreenTestTags.tripCard(coop.id))
      for (hidden in listOf(migros, farCoop)) {
        compose.onNodeWithTag(AvailableTripsScreenTestTags.tripCard(hidden.id)).assertDoesNotExist()
      }
    }
    assertFiltered()
    click(AvailableTripsScreenTestTags.tripCard(coop.id))
    addItems().assertIsEnabled()
    click(AppTestTags.BACK_BUTTON)
    assertFiltered()
  }

  @Test
  fun publishingFromCreateTripReturnsHomeShowingTheNewTrip() {
    show(FakeTripRepository("alice")) // Real clock, like the creation form.
    click(AppTestTags.COMMANDO_MODE)
    click(HomeTestTags.TRIP_ACTION)
    click(CreateTripScreenTestTags.locationOption("Coop Ecublens"))
    compose
        .onNodeWithTag(CreateTripScreenTestTags.locationOption("CE building"))
        .performScrollTo()
        .performClick()
    // Tomorrow is in the future, so the default 12:00 time is valid too.
    compose.onNodeWithTag(CreateTripScreenTestTags.dayOption(1)).performScrollTo().performClick()
    compose.onNodeWithTag(CreateTripScreenTestTags.TIME_FIELD).performScrollTo().performClick()
    confirmDialog()
    compose
        .onNodeWithTag(CreateTripScreenTestTags.CAPACITY_FIELD)
        .performScrollTo()
        .performTextInput("1")
    click(CreateTripScreenTestTags.PUBLISH_BUTTON)
    compose.onNodeWithText(string(R.string.create_trip_published)).assertExists()
    // Virtual time: Home is reached once the short confirmation snackbar has timed out.
    compose.mainClock.advanceTimeBy(5_000)
    compose.onNodeWithTag(HomeTestTags.CURRENT_TRIP).assertIsDisplayed()
    compose.onNodeWithText("Coop Ecublens").assertIsDisplayed()
    compose.onNodeWithTag(CreateTripScreenTestTags.STORE_FIELD).assertDoesNotExist()
    compose.onNodeWithTag(AppTestTags.COMMANDO_MODE).assertIsSelected()
  }
}
