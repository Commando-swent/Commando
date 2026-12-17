package com.commando.app.ui.profile

// AI assistance: OpenAI Codex. Profile scale, long-value and accessible-action regressions (#797).
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import com.commando.app.R
import com.commando.app.ui.navigation.AppMode
import com.commando.app.ui.navigation.AppScaffold
import com.commando.app.ui.navigation.CommandoScreens
import com.commando.app.ui.navigation.NavigationTestTags
import com.commando.app.ui.theme.CommandoTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Comparable visual fixtures plus checks of the actions affected by the Profile layout. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfileVisualAlignmentTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun page(fontScale: Float = 1f, content: @Composable () -> Unit) {
    compose.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
        CommandoTheme { Surface(content = content) }
      }
    }
  }

  private fun capture(name: String) {
    val target = File("build/reports/profile-alignment/$name.png")
    checkNotNull(target.parentFile).mkdirs()
    target.outputStream().use {
      check(
          compose
              .onRoot()
              .captureToImage()
              .asAndroidBitmap()
              .compress(Bitmap.CompressFormat.PNG, 100, it)
      )
    }
  }

  @Test
  fun profileKeepsMenuAndSignOutActions() {
    var help = 0
    var signOut = 0
    page {
      AppScaffold(CommandoScreens.Profile, AppMode.Requester, {}, {}, {}) { padding ->
        ProfileScreen(
            ProfileUiState.Content("Alex Morgan", "alex@epfl.ch"),
            {},
            { signOut++ },
            Modifier.padding(padding),
            onEdit = {},
            onPhotoClick = {},
            onOrderHistory = {},
            onHelp = { help++ },
            onLanguage = {},
            onNotifications = {},
            onNotificationPreferences = {},
            onUsualLocation = {},
            usualLocation = "Rolex Learning Center",
            onPayouts = {},
            onMyReviews = {},
            onEarnings = {},
        )
      }
    }
    capture("profile-en")
    compose.onNodeWithTag(ProfileTestTags.HELP).performScrollTo().performClick()
    compose.onNodeWithTag(NavigationTestTags.SIGN_OUT_BUTTON).assertIsDisplayed().performClick()
    compose.runOnIdle {
      assertEquals(1, help)
      assertEquals(1, signOut)
    }
  }

  @Test
  fun editKeepsSaveAndPhotoActions() {
    var saves = 0
    var photos = 0
    page {
      EditProfileScreen(
          ProfileEditUiState("Alex Morgan", "alex@epfl.ch"),
          {},
          {},
          { saves++ },
          {},
          "Alex Morgan",
          onPhotoClick = { photos++ },
      )
    }
    capture("edit-en")
    compose.onNodeWithTag(ProfileTestTags.ADD_PHOTO).performClick()
    compose.onNodeWithTag(ProfileEditTestTags.SAVE).performScrollTo().performClick()
    compose.runOnIdle {
      assertEquals(1, photos)
      assertEquals(1, saves)
    }
  }

  @Test
  fun sharedSettingsKeepsBackAndFaqActions() {
    var backs = 0
    page { ProfileHelpScreen({ backs++ }) }
    capture("help-en")
    compose.onNodeWithTag("${ProfileTestTags.FAQ_QUESTION}_0").performScrollTo().performClick()
    compose
        .onNodeWithText(compose.activity.getString(R.string.profile_faq_trips_answer))
        .performScrollTo()
        .assertIsDisplayed()
    compose.onNodeWithTag(ProfileTestTags.SETTINGS_BACK).assertIsDisplayed().performClick()
    compose.runOnIdle { assertEquals(1, backs) }
  }

  @Test
  @Config(qualifiers = "fr-rFR-w320dp-h640dp-mdpi")
  fun frenchLargeTextKeepsEditActionsReachable() {
    var saves = 0
    var backs = 0
    page(fontScale = 2f) {
      EditProfileScreen(
          ProfileEditUiState("Élodie van der Meer", "elodie+work@epfl.ch"),
          {},
          {},
          { saves++ },
          { backs++ },
          "Élodie van der Meer",
          onPhotoClick = {},
      )
    }
    capture("edit-large-fr")
    compose
        .onNodeWithTag(ProfileEditTestTags.SAVE)
        .performScrollTo()
        .assertIsDisplayed()
        .performClick()
    compose
        .onNodeWithTag(ProfileEditTestTags.BACK)
        .performScrollTo()
        .assertIsDisplayed()
        .performClick()
    compose.runOnIdle {
      assertEquals(1, saves)
      assertEquals(1, backs)
    }
  }

  @Test
  @Config(qualifiers = "fr-rFR-w320dp-h640dp-mdpi")
  fun longMenuValueKeepsTheRowActionAtLargeText() {
    val value = "Bâtiment des sciences et technologies de l'information, entrée principale"
    var opened = 0
    page(fontScale = 2f) {
      ProfileMenuRow(
          R.string.usual_location_title,
          { opened++ },
          Modifier.testTag(UsualDeliveryLocationTestTags.ROW),
          R.drawable.ic_trip_map_pin,
          value,
      )
    }
    val label =
        compose
            .onNodeWithText(
                compose.activity.getString(R.string.usual_location_title),
                useUnmergedTree = true,
            )
            .fetchSemanticsNode()
            .boundsInRoot
    val detail =
        compose.onNodeWithText(value, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    org.junit.Assert.assertTrue(
        "Value must not compete with its label horizontally",
        detail.top >= label.bottom,
    )
    compose.onNodeWithTag(UsualDeliveryLocationTestTags.ROW).assertIsDisplayed().performTouchInput {
      click()
    }
    compose.runOnIdle { assertEquals(1, opened) }
  }
}
