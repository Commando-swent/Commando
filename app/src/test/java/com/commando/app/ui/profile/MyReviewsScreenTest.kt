package com.commando.app.ui.profile

// AI assistance: OpenAI Codex.
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.commando.app.R
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.ratings.RatingError
import com.commando.app.data.repository.ratings.RatingResult
import com.commando.app.model.Rating
import com.commando.app.ui.orders.OrderPaymentFixture
import com.commando.app.ui.theme.CommandoTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rUS-w412dp-h830dp-mdpi")
class MyReviewsScreenTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val state = mutableStateOf<RatingResult<ReceivedReviews>?>(null)
  private val order = OrderPaymentFixture.order
  private val rating =
      Rating(order.id, order.tripId, order.requesterId, "commando", 5, "Thanks!", order.createdAt)

  private fun show(onRetry: () -> Unit = {}) = compose.setContent {
    CommandoTheme { MyReviewsScreen(state.value, {}, onRetry) }
  }

  @Test
  fun announcesLoadingAndShowsRetryForReadFailure() {
    show { state.value = null }
    val loading = compose.activity.getString(R.string.profile_reviews_loading)
    compose
        .onNodeWithTag(ProfileTestTags.MY_REVIEWS_STATE)
        .assertIsDisplayed()
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    compose.onNodeWithText(loading).assertIsDisplayed()
    compose.runOnIdle { state.value = RepositoryResult.Error(RatingError.Unknown) }
    val error = compose.activity.getString(R.string.profile_reviews_error)
    compose.onNodeWithText(error).assertIsDisplayed()
    compose.onNodeWithTag(ProfileTestTags.MY_REVIEWS_RETRY).performClick()
    compose.onNodeWithText(loading).assertIsDisplayed()
  }

  @Test
  fun confirmedEmptyDoesNotOfferRetry() {
    state.value = RepositoryResult.Success(ReceivedReviews(emptyList()))
    show()
    val empty = compose.activity.getString(R.string.profile_reviews_empty)
    compose.onNodeWithText(empty).assertIsDisplayed()
    compose.onNodeWithTag(ProfileTestTags.MY_REVIEWS_RETRY).assertDoesNotExist()
  }

  @Test
  fun endedSessionDoesNotOfferRetry() {
    state.value = RepositoryResult.Error(RatingError.NotAuthenticated)
    show()
    compose.onNodeWithTag(ProfileTestTags.MY_REVIEWS_STATE).assertIsDisplayed()
    compose.onNodeWithTag(ProfileTestTags.MY_REVIEWS_RETRY).assertDoesNotExist()
  }

  @Test
  fun rendersMultipleReviewsWithAccessibleRatingLabels() {
    val first = ReceivedReview(rating, "Migros", "Alex")
    val second = ReceivedReview(rating.copy(orderId = "second", score = 2, comment = null), "Coop")
    state.value = RepositoryResult.Success(ReceivedReviews(listOf(first, second)))
    show()
    compose.onNodeWithContentDescription("3.5 out of 5 stars, 2 reviews").assertIsDisplayed()
    compose.onNodeWithContentDescription("5 out of 5 stars, 1 review").assertIsDisplayed()
    compose.onNodeWithText("Thanks!").performScrollTo().assertIsDisplayed()
    val requester = compose.activity.getString(R.string.profile_reviews_requester)
    compose.onNodeWithText(requester).performScrollTo().assertIsDisplayed()
    compose.onNodeWithContentDescription("2 out of 5 stars").assertIsDisplayed()
  }

  @Test
  @Config(qualifiers = "fr-rCH-w412dp-h830dp-mdpi")
  fun localizesAnonymousRequesterAndRatingInFrench() {
    state.value =
        RepositoryResult.Success(ReceivedReviews(listOf(ReceivedReview(rating, "Migros"))))
    show()
    compose.onNodeWithContentDescription("5,0 sur 5 étoiles, 1 avis").assertIsDisplayed()
    compose.onNodeWithText("Demandeur").performScrollTo().assertIsDisplayed()
  }
}
