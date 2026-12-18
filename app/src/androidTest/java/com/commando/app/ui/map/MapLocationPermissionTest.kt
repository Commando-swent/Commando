package com.commando.app.ui.map

// AI assistance: OpenAI Codex. Claude Code for the CI focus recovery and diagnostics.
import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.commando.app.data.location.*
import com.commando.app.model.*
import com.commando.app.ui.theme.CommandoTheme
import java.time.Instant
import java.util.regex.Pattern
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Exercises Locate with the real OS permission state; acquisition always requires an explicit tap.
 */
@RunWith(AndroidJUnit4::class)
class MapLocationPermissionTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun permissionIsRequestedOnlyOnLocateAndPositionAppearsAfterGrant() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
    if (!hasLocationPermission()) {
      // A previous denied run must not make Android suppress the permission dialog forever.
      instrumentation.uiAutomation
          .executeShellCommand(
              "pm clear-permission-flags ${context.packageName} ${Manifest.permission.ACCESS_COARSE_LOCATION} user-set user-fixed"
          )
          .use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).use { it.readBytes() }
          }
    }
    val device = UiDevice.getInstance(instrumentation)
    device.wakeUp()
    device.executeShellCommand("wm dismiss-keyguard")
    focusTestActivity(device)
    var reads = 0
    val now = Instant.now()
    val point = TripLocations.handoffPoints.first { it.name == "CM building" }
    val trip =
        Trip(
            "actual-id",
            "owner",
            TripLocations.stores.first(),
            now.plusSeconds(3600),
            point,
            TripStatus.PUBLISHED,
            now,
            now,
        )
    val provider = DeviceLocationProvider {
      reads++
      DeviceLocationResult.Available(
          DeviceLocation(point.latitude, point.longitude, 150f, SystemClock.elapsedRealtime())
      )
    }
    compose.setContent {
      CommandoTheme {
        MapLocationHost(false, provider) { location, locate ->
          TripMapScreen(
              TripMapUiState.Content(listOf(trip)),
              {},
              {},
              {},
              {},
              {},
              locationState = location,
              onLocate = locate,
          )
        }
      }
    }
    compose.onNodeWithTag(MapLocationTestTags.POSITION).assertDoesNotExist()
    assertEquals(0, reads)
    val permissionWasGranted = hasLocationPermission()
    val locate = compose.onNodeWithTag(TripMapTestTags.LOCATE).assertIsDisplayed()
    locate.performSemanticsAction(SemanticsActions.OnClick) { it() }
    if (!permissionWasGranted) {
      val button =
          device.wait(
              Until.findObject(By.res(ALLOW_PERMISSION_BUTTON_ID)),
              DEVICE_WAIT_MILLIS,
          )
      if (button != null) button.click()
      else
          assertTrue(
              "Locate did not open the Android location permission dialog. ${focusReport(device)}",
              hasLocationPermission(),
          )
    }
    compose.waitUntil(DEVICE_WAIT_MILLIS) { reads == 1 }
    assertTrue("Android did not grant approximate location", hasLocationPermission())
    compose.onNodeWithTag(MapLocationTestTags.POSITION).assertIsDisplayed()
  }

  /**
   * RESUMED alone does not guarantee that Android can show a permission request for us, so bring
   * this test activity forward without recreating its Compose content. On slow CI emulators a
   * system dialog (for example "System UI isn't responding") can hold the focus: close it and retry
   * before attaching the Compose content.
   */
  private fun focusTestActivity(device: UiDevice) {
    if (activityHasFocus()) return
    val component = compose.runOnUiThread { compose.activity.componentName.flattenToShortString() }
    repeat(FOCUS_ATTEMPTS) {
      device.executeShellCommand("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")
      device.executeShellCommand("am start -W --activity-reorder-to-front -n $component")
      try {
        compose.waitUntil(FOCUS_WAIT_MILLIS) { activityHasFocus() }
        return
      } catch (_: ComposeTimeoutException) {
        // A system dialog may still hold focus. Retry before setting content.
      }
    }
    fail("Location permission test activity did not get focus. ${focusReport(device)}")
  }

  private fun activityHasFocus(): Boolean = compose.runOnUiThread {
    compose.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        compose.activity.hasWindowFocus()
  }

  /** The window that holds the focus, so a CI failure names the dialog that blocked the test. */
  private fun focusReport(device: UiDevice): String =
      device
          .executeShellCommand("dumpsys window")
          .lines()
          .filter { "mCurrentFocus" in it || "mFocusedApp" in it }
          .joinToString(" ") { it.trim() }

  private companion object {
    const val FOCUS_ATTEMPTS = 3
    const val FOCUS_WAIT_MILLIS = 5_000L
    const val DEVICE_WAIT_MILLIS = 15_000L
    val ALLOW_PERMISSION_BUTTON_ID: Pattern =
        Pattern.compile("[^:]+:id/permission_allow_(foreground_only_)?button")
  }
}
