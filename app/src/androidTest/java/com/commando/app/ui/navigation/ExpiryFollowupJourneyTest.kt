package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex (#754, #755).
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.commando.app.R
import com.commando.app.data.cache.FirestoreCachePurger
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.location.CommandoPositionRepositoryFirestore
import com.commando.app.data.repository.orders.OrderRepositoryFirestore
import com.commando.app.data.repository.profile.PublicProfileRepositoryFirestore
import com.commando.app.data.repository.ratings.RatingRepositoryFirestore
import com.commando.app.data.repository.trips.TripRepositoryFirestore
import com.commando.app.model.*
import com.commando.app.model.authentication.AuthRepositoryFirebase
import com.commando.app.ui.auth.AuthTestTags
import com.commando.app.ui.auth.WelcomeTestTags
import com.commando.app.ui.orders.MyOrdersTestTags
import com.commando.app.ui.profile.ProfileTestTags
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.MyTripsTestTags
import com.google.firebase.auth.UserProfileChangeRequest
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Android/Auth/Firestore journeys on the existing demo-only CI emulator profile. */
@RunWith(AndroidJUnit4::class)
class ExpiryFollowupJourneyTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val context
    get() = InstrumentationRegistry.getInstrumentation().targetContext

  private val host
    get() = InstrumentationRegistry.getArguments().getString("firebaseEmulatorHost")!!

  private fun database(client: OrderJourneyFirebaseClient) =
      FirebaseFirestore.getInstance(client.app)

  @Test
  fun backFromIncomingOrdersShowsCapacityReleasedByTrustedExpiry() = runBlocking {
    withClient { client ->
      val owner = client.auth.signInCampusUser()
      val trips = TripRepositoryFirestore(AuthRepositoryFirebase(client.auth), client.firestore)
      val trip =
          (trips.publishTrip(
                  "trip-${UUID.randomUUID()}",
                  NewTrip(
                      TripLocations.stores.first(),
                      Instant.now().plusSeconds(3600),
                      TripLocations.handoffPoints.first(),
                      capacity = 3,
                  ),
              ) as RepositoryResult.Success)
              .data
      val orderId = "expiry-${UUID.randomUUID()}"
      // Admin fixture represents an already accepted, definitively unpaid order. Never change
      // the clock or a deadline during the journey; expiry compares this fixed past deadline.
      firestoreFixture(
          host,
          "trips/${trip.id}?updateMask.fieldPaths=acceptedOrderCount&updateMask.fieldPaths=openOrderCount",
          fields(mapOf("acceptedOrderCount" to 2, "openOrderCount" to 2)),
      )
      firestoreFixture(
          host,
          "orders/$orderId",
          orderFields(trip.id, "requester-${UUID.randomUUID()}", Instant.now().minusSeconds(60)),
      )
      launch(client)
      click(AppTestTags.COMMANDO_MODE)
      click(AppTestTags.TRIPS_BUTTON)
      click(MyTripsTestTags.TRIP_CARD_PREFIX + trip.id)
      awaitPlaces(1)
      compose
          .onNodeWithText(context.getString(R.string.trip_details_view_orders))
          .performScrollTo()
          .performClick()
      awaitTag(AppTestTags.BACK_BUTTON)
      FirebaseFunctions.getInstance(client.app, "europe-west6")
          .apply { useEmulator(host, 5001) }
          .getHttpsCallable("expireUnpaidOrder")
          .call(mapOf("orderId" to orderId))
          .await()
      val persisted =
          database(client)
              .collection("trips")
              .document(trip.id)
              .get(com.google.firebase.firestore.Source.SERVER)
              .await()
      assertEquals(owner, persisted.getString("ownerId"))
      assertEquals(1L, persisted.getLong("acceptedOrderCount"))
      click(AppTestTags.BACK_BUTTON)
      awaitPlaces(2)
      compose.onNodeWithText(places(1)).assertDoesNotExist()
      evidence("capacity")
    }
  }

  @Test
  fun realUiAccountSwitchAfterCachePurgeCanRetryOnlyNewAccountsOrders() = runBlocking {
    withClient { client ->
      val run = UUID.randomUUID().toString()
      val password = "Test-password-$run"
      val alice = "alice-$run@epfl.ch"
      val bob = "bob-$run@epfl.ch"
      val aliceId = client.auth.signInCampusUser(alice, password)
      client.auth.currentUser!!
          .updateProfile(UserProfileChangeRequest.Builder().setDisplayName("Alice $run").build())
          .await()
      assertTrue(client.auth.currentUser!!.isEmailVerified)
      val bobId = client.auth.signInCampusUser(bob, password)
      client.auth.currentUser!!
          .updateProfile(UserProfileChangeRequest.Builder().setDisplayName("Bob $run").build())
          .await()
      assertTrue(client.auth.currentUser!!.isEmailVerified)
      client.auth.signOut()
      val aliceOrder = "alice-$run"
      val bobOrder = "bob-$run"
      listOf(aliceOrder to aliceId, bobOrder to bobId).forEach { (id, uid) ->
        firestoreFixture(
            host,
            "orders/$id",
            orderFields("trip-$run", uid),
        )
      }
      val preferences = context.getSharedPreferences("purge-$run", Context.MODE_PRIVATE)
      FirestoreCachePurger.startTracking(preferences, freshInstall = true)
      val purger = FirestoreCachePurger({ database(client) }, preferences)
      launch(client, purger)
      login(client, alice, password)
      click(AppTestTags.ORDERS_BUTTON)
      awaitTag(MyOrdersTestTags.ORDER_CARD_PREFIX + aliceOrder)
      click(AppTestTags.PROFILE_BUTTON)
      awaitTag(ProfileTestTags.FULL_NAME)
      compose.onNodeWithTag(ProfileTestTags.FULL_NAME).assertTextContains("Alice $run")
      click(NavigationTestTags.SIGN_OUT_BUTTON)
      awaitTag(WelcomeTestTags.SCREEN)
      // Wait for the real purge, not just the earlier auth-state change.
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) { !purger.purging.value }
      val fresh = database(client)
      assertNotSame("The known, confirmed account must actually purge", client.firestore, fresh)
      assertEquals(
          "A replacement Firestore client must keep its endpoint",
          client.firestore.firestoreSettings.host,
          fresh.firestoreSettings.host,
      )
      fresh.disableNetwork().await()
      login(client, bob, password)
      click(AppTestTags.ORDERS_BUTTON)
      awaitTag(MyOrdersTestTags.RETRY)
      compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + aliceOrder).assertDoesNotExist()
      fresh.enableNetwork().await()
      click(MyOrdersTestTags.RETRY)
      awaitTag(MyOrdersTestTags.ORDER_CARD_PREFIX + bobOrder)
      compose.onNodeWithTag(MyOrdersTestTags.ORDER_CARD_PREFIX + aliceOrder).assertDoesNotExist()
      assertEquals(bobId, client.auth.currentUser?.uid)
      evidence("account-retry")
      click(AppTestTags.PROFILE_BUTTON)
      awaitTag(ProfileTestTags.FULL_NAME)
      compose.onNodeWithTag(ProfileTestTags.FULL_NAME).assertTextContains("Bob $run")
      compose.onNodeWithText("Alice $run").assertDoesNotExist()
      preferences.edit().clear().commit()
    }
  }

  private suspend fun withClient(test: suspend (OrderJourneyFirebaseClient) -> Unit) {
    assumeTrue(
        "Requires the demo Firebase emulator profile",
        !InstrumentationRegistry.getArguments().getString("firebaseEmulatorHost").isNullOrBlank(),
    )
    val client = orderJourneyClient(host)
    try {
      test(client)
    } finally {
      compose.runOnIdle { compose.activity.setContent {} }
      client.auth.signOut()
      database(client).terminate().await()
      client.app.delete()
    }
  }

  private fun launch(client: OrderJourneyFirebaseClient, purger: FirestoreCachePurger? = null) {
    val auth = AuthRepositoryFirebase(client.auth)
    compose.runOnUiThread {
      compose.activity.setContent {
        CommandoTheme {
          CommandoApp(
              repository = auth,
              cachePurger = purger,
              tripRepositoryFactory = { TripRepositoryFirestore(auth, database(client), it) },
              orderRepositoryFactory = { OrderRepositoryFirestore(it, database(client)) },
              ratingRepositoryFactory = { RatingRepositoryFirestore(it, database(client)) },
              publicProfileRepositoryFactory = {
                PublicProfileRepositoryFirestore(it, database(client))
              },
              positionRepositoryFactory = {
                CommandoPositionRepositoryFirestore(it, database(client))
              },
          )
        }
      }
    }
    awaitTag(
        if (client.auth.currentUser == null) WelcomeTestTags.SCREEN else AppTestTags.HOME_BUTTON
    )
  }

  private fun login(client: OrderJourneyFirebaseClient, email: String, password: String) {
    click(WelcomeTestTags.LOGIN)
    awaitTag(AuthTestTags.EMAIL)
    compose.onNodeWithTag(AuthTestTags.EMAIL).performTextReplacement(email)
    compose.onNodeWithTag(AuthTestTags.PASSWORD).performTextReplacement(password)
    click(AuthTestTags.SUBMIT)
    awaitTag(NavigationTestTags.HOME_SCREEN)
    assertTrue(client.auth.currentUser!!.isEmailVerified)
  }

  private fun awaitTag(tag: String) =
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
      }

  private fun click(tag: String) {
    awaitTag(tag)
    compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
      runCatching {
        val node = compose.onNodeWithTag(tag)
        if (!node.isDisplayed()) node.performScrollTo()
        node.performClick()
      }
          .isSuccess
    }
  }

  private fun places(count: Int) =
      context.resources.getQuantityString(R.plurals.trips_places_left, count, count)

  private fun awaitPlaces(count: Int) =
      compose.waitUntil(ORDER_JOURNEY_WAIT_MILLIS) {
        compose.onAllNodesWithText(places(count)).fetchSemanticsNodes().isNotEmpty()
      }

  private fun evidence(journey: String) {
    val digest = MessageDigest.getInstance("SHA-256")
    File(context.packageCodePath).inputStream().use { stream ->
      val buffer = ByteArray(8192)
      while (true) {
        val count = stream.read(buffer)
        if (count < 0) break
        digest.update(buffer, 0, count)
      }
    }
    val prefix = File(context.getExternalFilesDir(null), "expiry-followup-$journey")
    File("$prefix.txt")
        .writeText(
            "APK SHA-256: ${digest.digest().joinToString("") { "%02x".format(it) }}\nDevice: ${Build.FINGERPRINT}\nJourney: $journey passed\n"
        )
    InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { bitmap ->
      File("$prefix.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
      bitmap.recycle()
    }
  }

  private fun orderFields(
      tripId: String,
      requesterId: String,
      deadline: Instant? = null,
  ): JSONObject {
    val values =
        mapOf(
            "tripId" to tripId,
            "requesterId" to requesterId,
            "items" to
                listOf(
                    mapOf(
                        "productId" to "milk",
                        "name" to "Milk",
                        "unitPriceCents" to 250,
                        "quantity" to 1,
                    )
                ),
            "commissionCents" to 100,
            "status" to if (deadline == null) "PENDING" else "ACCEPTED",
            "revision" to 0,
            "createdAt" to Instant.now().minusSeconds(600),
        )
    return fields(if (deadline == null) values else values + ("paymentDueAt" to deadline))
  }

  private fun fields(values: Map<String, Any>): JSONObject =
      JSONObject().apply { values.forEach { (key, value) -> put(key, field(value)) } }

  private fun field(value: Any): JSONObject =
      when (value) {
        is String -> JSONObject().put("stringValue", value)
        is Int -> JSONObject().put("integerValue", value.toString())
        is Instant -> JSONObject().put("timestampValue", value.toString())
        is Map<*, *> ->
            JSONObject()
                .put(
                    "mapValue",
                    JSONObject()
                        .put(
                            "fields",
                            JSONObject().apply {
                              value.forEach { (key, child) -> put(key as String, field(child!!)) }
                            },
                        ),
                )
        is List<*> ->
            JSONObject()
                .put(
                    "arrayValue",
                    JSONObject().put("values", org.json.JSONArray(value.map { field(it!!) })),
                )
        else -> error("Unsupported fixture field")
      }
}
