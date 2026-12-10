package com.commando.app.ui.profile

// AI assistance: OpenAI Codex.
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.data.repository.common.RepositoryResult
import com.commando.app.data.repository.ratings.RatingError
import com.commando.app.data.repository.ratings.RatingResult
import com.commando.app.ui.orders.RATING_SCORE_RANGE
import com.commando.app.ui.theme.RatingAmber
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

/** Renders one account's received reviews. Navigation and retry are supplied by the destination. */
@Composable
internal fun MyReviewsScreen(
    state: RatingResult<ReceivedReviews>?,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
  val screen = modifier.testTag(ProfileTestTags.MY_REVIEWS_SCREEN)
  ProfileSettingsPage(R.string.profile_my_reviews, onBack, screen) {
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      val heading = Modifier.semantics { heading() }
      Text(stringResource(R.string.profile_reviews_received), heading)
      when (state) {
        null -> StatusCard(R.string.profile_reviews_loading, R.string.profile_reviews_loading_help)
        is RepositoryResult.Error ->
            StatusCard(
                R.string.profile_reviews_error,
                R.string.profile_reviews_error_help,
                onRetry.takeUnless { state.error == RatingError.NotAuthenticated },
            )
        is RepositoryResult.Success ->
            if (state.data.reviews.isEmpty()) {
              StatusCard(R.string.profile_reviews_empty, R.string.profile_reviews_empty_help)
            } else {
              ReviewSummary(state.data)
              Text(stringResource(R.string.profile_reviews_recent), heading)
              state.data.reviews.forEach { ReviewRow(it) }
            }
      }
    }
  }
}

@Composable
private fun StatusCard(@StringRes title: Int, @StringRes help: Int, onRetry: (() -> Unit)? = null) {
  val status =
      Modifier.testTag(ProfileTestTags.MY_REVIEWS_STATE).semantics {
        liveRegion = LiveRegionMode.Polite
      }
  ReviewCard(status) {
    val width = Modifier.fillMaxWidth()
    val titleStyle = MaterialTheme.typography.titleMedium
    Text(stringResource(title), width, style = titleStyle, textAlign = TextAlign.Center)
    Text(stringResource(help), width, textAlign = TextAlign.Center)
    if (onRetry != null) {
      val retry = width.heightIn(min = 56.dp).testTag(ProfileTestTags.MY_REVIEWS_RETRY)
      Button(onRetry, retry) { Text(stringResource(R.string.rating_retry)) }
    }
  }
}

@Composable
private fun ReviewSummary(state: ReceivedReviews) {
  val average = checkNotNull(state.average)
  val count = state.reviews.size
  val formatted = String.format(LocalConfiguration.current.locales[0], "%.1f", average)
  val countLabel = pluralStringResource(R.plurals.profile_reviews_count, count, count)
  val description = stringResource(R.string.trip_details_rating_description, formatted, countLabel)
  val largestBucket = state.distribution.values.max()
  ReviewCard {
    Row(verticalAlignment = Alignment.CenterVertically) {
      val summary = Modifier.weight(1f).clearAndSetSemantics { contentDescription = description }
      Column(summary, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(formatted, style = MaterialTheme.typography.headlineLarge)
        Stars(average.roundToInt())
        Text(countLabel, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
      }
      Spacer(Modifier.width(16.dp))
      Column(Modifier.weight(2f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        state.distribution.forEach { (score, reviews) ->
          val scoreLabel = stringResource(R.string.rating_star, score, RATING_SCORE_RANGE.last)
          val reviewsLabel = pluralStringResource(R.plurals.profile_reviews_count, reviews, reviews)
          val bar = Modifier.clearAndSetSemantics {
            contentDescription = "$scoreLabel, $reviewsLabel"
          }
          Row(bar, verticalAlignment = Alignment.CenterVertically) {
            Text(score.toString(), style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.width(8.dp))
            val fraction = reviews.toFloat() / largestBucket
            LinearProgressIndicator({ fraction }, Modifier.weight(1f))
          }
        }
      }
    }
  }
}

@Composable
private fun ReviewRow(review: ReceivedReview) {
  val rating = review.rating
  val date =
      DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
          .withLocale(LocalConfiguration.current.locales[0])
          .withZone(ZoneId.systemDefault())
          .format(rating.createdAt)
  ReviewCard {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Box(Modifier.clearAndSetSemantics {}) {
        val initials = profileInitials(review.requesterName)
        ProfileAvatar(initials, showPhotoAction = false, diameter = 34.dp)
      }
      Column(Modifier.weight(1f)) {
        val name = review.requesterName ?: stringResource(R.string.profile_reviews_requester)
        Text(name, style = MaterialTheme.typography.titleSmall)
        Text(review.store, style = MaterialTheme.typography.bodySmall)
      }
      Text(
          date,
          Modifier.weight(0.6f, fill = false),
          style = MaterialTheme.typography.bodySmall,
          textAlign = TextAlign.End,
      )
    }
    Stars(rating.score)
    rating.comment?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
  }
}

@Composable
private fun Stars(score: Int) {
  val description = stringResource(R.string.rating_star, score, RATING_SCORE_RANGE.last)
  val stars = RATING_SCORE_RANGE.joinToString("") { if (it <= score) "★" else "☆" }
  val label = Modifier.clearAndSetSemantics { contentDescription = description }
  Text(stars, label, color = RatingAmber)
}

@Composable
private fun ReviewCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
  val colors = MaterialTheme.colorScheme
  Card(
      modifier.fillMaxWidth(),
      shape = RoundedCornerShape(20.dp),
      colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
      border = BorderStroke(1.dp, colors.outlineVariant),
  ) {
    val spacing = Arrangement.spacedBy(8.dp)
    Column(Modifier.padding(16.dp), verticalArrangement = spacing, content = content)
  }
}
