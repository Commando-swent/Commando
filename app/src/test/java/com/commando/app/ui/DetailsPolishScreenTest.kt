package com.commando.app.ui

// AI assistance: OpenAI Codex.
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.model.*
import com.commando.app.ui.components.DETAILS_HANDOFF_MAP_TAG
import com.commando.app.ui.components.DetailsHandoffMap
import com.commando.app.ui.orders.*
import com.commando.app.ui.theme.CommandoTheme
import com.commando.app.ui.trips.*
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h915dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DetailsPolishScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val time = Instant.parse("2026-12-16T16:30:00Z")
  private val trip =
      Trip(
          "trip",
          "owner",
          Location("Migros EPFL", 46.52, 6.57),
          time,
          Location("Rolex Learning Center", 46.52, 6.57),
          TripStatus.PUBLISHED,
          time,
          time,
          capacity = 3,
          acceptedOrderCount = 1,
          returnAt = time.plusSeconds(3600),
      )
  private val order =
      Order(
          "order",
          trip.id,
          "requester",
          listOf(
              OrderItem("milk", "Oat milk", 220, 2),
              OrderItem("bread", "Wholegrain bread", 180, 1),
          ),
          350,
          OrderStatus.PENDING,
          time,
      )

  @Test fun creatorEnglish() = renderCreator("creator-en", false)

  @Test
  @Config(qualifiers = "fr-rFR-w412dp-h915dp-mdpi")
  fun creatorEmptyFrench() = renderCreator("creator-empty-fr", false)

  @Test
  @Config(qualifiers = "fr-rFR-w412dp-h915dp-mdpi")
  fun creatorFrench() = renderCreator("creator-fr", true)

  @Test
  @Config(qualifiers = "fr-rFR-w320dp-h740dp-mdpi")
  fun creatorLargeText() = renderCreator("creator-large-fr", true, 2f)

  private fun renderCreator(name: String, rated: Boolean, fontScale: Float = 1f) {
    val creator = if (rated) "Camille Martin" else "Commando"
    page(fontScale) {
      TripDetailsScreen(
          TripDetailsUiState.Content(trip),
          {},
          {},
          {},
          ratingState =
              if (rated) TripRatingUiState.Content(RatingSummary("owner", 8, 4.5))
              else TripRatingUiState.Empty,
          commandoName = creator,
          reliabilityState =
              RepositoryResult.Success(ReliabilitySummary("owner", if (rated) 9 else 0, 0)),
      )
    }
    if (fontScale == 1f) {
      val section = compose.onNodeWithTag(TripRatingTestTags.SECTION).getUnclippedBoundsInRoot()
      val limit = if (rated) 120.dp else 80.dp
      assertTrue("Creator content exceeds $limit", section.bottom - section.top <= limit)
    }
    compose.onNodeWithText(creator).performScrollTo().assertIsDisplayed()
    compose.onNodeWithTag(TripRatingTestTags.SUMMARY).performScrollTo().assertIsDisplayed()
    if (rated) {
      compose.onNodeWithTag(TripReliabilityTestTags.SECTION).performScrollTo().assertIsDisplayed()
      val nameStart = compose.onNodeWithText(creator).getUnclippedBoundsInRoot().left
      val reliability = compose.activity.getString(R.string.trip_details_reliability_title)
      val count =
          compose.activity.resources.getQuantityString(
              R.plurals.trip_details_reliability_count,
              9,
              "9",
          )
      for (line in listOf(reliability, count)) {
        val bounds = compose.onNodeWithText(line, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(nameStart, bounds.left)
      }
    } else {
      compose
          .onNodeWithText(compose.activity.getString(R.string.trip_details_no_feedback))
          .assertIsDisplayed()
      compose.onNodeWithTag(TripReliabilityTestTags.SECTION).assertDoesNotExist()
    }
    compose
        .onNodeWithText(compose.activity.getString(R.string.trip_details_add_items))
        .performScrollTo()
        .assertIsEnabled()
    capture(name)
  }

  @Test fun tripEnglish() = renderTrip("trip-en")

  @Test @Config(qualifiers = "fr-rFR-w412dp-h915dp-mdpi") fun tripFrench() = renderTrip("trip-fr")

  @Test fun orderEnglish() = renderOrder("order-en")

  @Test
  @Config(qualifiers = "fr-rFR-w412dp-h915dp-mdpi")
  fun orderFrench() = renderOrder("order-fr")

  @Test
  @Config(qualifiers = "fr-rFR-w320dp-h740dp-mdpi")
  fun tripLargeText() = renderTrip("trip-large-fr", 2f)

  @Test
  @Config(qualifiers = "fr-rFR-w320dp-h740dp-mdpi")
  fun orderLargeText() = renderOrder("order-large-fr", 2f)

  @Test fun negotiatedOrderEnglish() = renderNegotiatedOrder("order-negotiation-en")

  @Test
  @Config(qualifiers = "fr-rFR-w412dp-h915dp-mdpi")
  fun negotiatedOrderFrench() = renderNegotiatedOrder("order-negotiation-fr")

  @Test
  fun offCampusHandoffKeepsTheNameWithoutInventingACampusMarker() {
    page(1f) {
      DetailsHandoffMap(Location("Lausanne station", 46.516, 6.629), "Handoff", "Lausanne station")
    }
    compose.onNodeWithTag(DETAILS_HANDOFF_MAP_TAG).assertDoesNotExist()
    compose.onNodeWithText("Lausanne station", useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun negotiationDoesNotRevealTheTripHandoffMap() {
    page(1f) {
      OrderDetailsScreen(
          OrderDetailsUiState.Content(order, trip, order.requesterId),
          {},
          {},
          negotiation = { androidx.compose.material3.Text("Negotiation") },
      )
    }
    compose.onNodeWithTag(DETAILS_HANDOFF_MAP_TAG).assertDoesNotExist()
    compose.onNodeWithText(trip.handoffLocation.name).assertDoesNotExist()
  }

  private fun renderTrip(name: String, fontScale: Float = 1f) {
    var selected: String? = null
    page(fontScale) {
      TripDetailsScreen(TripDetailsUiState.Content(trip), {}, {}, { selected = it })
    }
    capture(name)
    compose
        .onNodeWithText(compose.activity.getString(R.string.trip_details_add_items))
        .performScrollTo()
        .assertIsDisplayed()
        .assertIsEnabled()
        .performClick()
    compose.runOnIdle { assertEquals(trip.id, selected) }
    capture("$name-action")
  }

  private fun renderOrder(name: String, fontScale: Float = 1f) {
    var cancelled = false
    page(fontScale) {
      OrderDetailsScreen(
          OrderDetailsUiState.Content(order, trip, order.requesterId),
          {},
          {},
          onCancel = { cancelled = true },
      )
    }
    capture(name)
    compose
        .onNodeWithTag(OrderDetailsTestTags.CANCEL)
        .performScrollTo()
        .assertIsDisplayed()
        .performClick()
    compose.onNodeWithTag(OrderDetailsTestTags.KEEP_ORDER).assertIsDisplayed().performClick()
    compose.runOnIdle { assertEquals(false, cancelled) }
  }

  /**
   * The normal route: the negotiation integration replaces the standalone commission panel and the
   * public handoff map with the Commando's open counteroffer.
   */
  private fun renderNegotiatedOrder(name: String) {
    val terms = OrderTerms(450, "Esplanade", time.plusSeconds(1800))
    val negotiation =
        OrderNegotiation(order, trip, OrderOffer(1, trip.ownerId, terms), OfferStatus.OPEN)
    page(1f) {
      OrderDetailsScreen(
          OrderDetailsUiState.Content(order, trip, order.requesterId),
          {},
          {},
          negotiation = {
            OrderNegotiationPanel(
                OrderNegotiationState.Content(negotiation, order.requesterId),
                {},
                {},
                {},
                clock = Clock.fixed(time.minusSeconds(3600), ZoneOffset.UTC),
            )
          },
      )
    }
    capture(name)
    compose.onNodeWithTag(DETAILS_HANDOFF_MAP_TAG).assertDoesNotExist()
    compose.onNodeWithText("CHF 4.50").assertExists()
    compose.onNodeWithText("Esplanade").assertExists()
    compose.onNodeWithTag(NegotiationTestTags.ACCEPT).performScrollTo().assertIsDisplayed()
    capture("$name-terms")
  }

  private fun page(fontScale: Float, content: @androidx.compose.runtime.Composable () -> Unit) {
    compose.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
        CommandoTheme { Surface(Modifier.fillMaxSize(), content = content) }
      }
    }
  }

  private fun capture(name: String) {
    val target = File("build/reports/details-polish/$name.png")
    checkNotNull(target.parentFile).mkdirs()
    target.outputStream().use {
      compose
          .onRoot()
          .captureToImage()
          .asAndroidBitmap()
          .compress(Bitmap.CompressFormat.PNG, 100, it)
    }
  }
}
