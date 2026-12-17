package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.commando.app.data.location.AndroidDeviceLocationProvider
import com.commando.app.data.location.DeviceLocationProvider
import com.commando.app.data.location.DeviceLocationResult

/**
 * Slot-only permission/lifecycle bridge; it owns no layout root or visual modifier. Acquisition
 * state stays in the ViewModel; the host releases it on background or session end.
 */
@Composable
internal fun MapLocationHost(
    sessionEnded: Boolean,
    provider: DeviceLocationProvider? = null,
    showOnOpen: Boolean = false,
    followInForeground: Boolean = false,
    content: @Composable (MapLocationUiState, () -> Unit) -> Unit,
) {
  val context = LocalContext.current
  val activity = LocalActivity.current
  val source = provider ?: remember(context) { AndroidDeviceLocationProvider(context) }
  val model: MapLocationViewModel = viewModel { MapLocationViewModel(source) }
  val state by model.uiState.collectAsState()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val ended by rememberUpdatedState(sessionEnded)
  val loadOnResume by rememberUpdatedState(showOnOpen)
  fun hasPermission() =
      ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
          PackageManager.PERMISSION_GRANTED
  var attached by remember { mutableStateOf(true) }
  var permissionPending by rememberSaveable { mutableStateOf(false) }
  val canRequest = {
    attached && !ended && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
  }
  val permission =
      rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (permissionPending && canRequest()) model.request(it)
        permissionPending = false
      }
  DisposableEffect(model, lifecycle, activity) {
    attached = true
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        model.refreshLocationValidity()
        if (
            loadOnResume &&
                !ended &&
                !permissionPending &&
                hasPermission() &&
                model.uiState.value == MapLocationUiState.Idle
        ) {
          model.request(true, recenter = false)
        }
      }
      if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) {
        permissionPending = false
        model.stop()
      }
    }
    lifecycle.addObserver(observer)
    onDispose {
      attached = false
      lifecycle.removeObserver(observer)
      if (activity?.isChangingConfigurations != true) {
        permissionPending = false
        model.stop()
      }
    }
  }
  LaunchedEffect(sessionEnded) {
    if (sessionEnded) {
      permissionPending = false
      model.stop()
    }
  }
  val canFollow = followInForeground && !sessionEnded && hasPermission()
  LaunchedEffect(canFollow, lifecycle, model, source) {
    if (canFollow)
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
          source.locationUpdates().collect { fix ->
            if (fix is DeviceLocationResult.Available && !ended) model.acceptForegroundFix(fix)
          }
        }
  }
  content(if (sessionEnded) MapLocationUiState.Idle else state) {
    if (canRequest() && state != MapLocationUiState.Loading) {
      if (hasPermission()) model.request(true)
      else if (!permissionPending) {
        permissionPending = true
        permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
      }
    }
  }
}
