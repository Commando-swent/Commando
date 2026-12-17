package com.commando.app.ui.home

// AI assistance: OpenAI Codex. Content from the Command'o Figma Home states.
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.commando.app.R
import com.commando.app.model.CommandoPosition
import com.commando.app.ui.navigation.AppMode
import com.commando.app.ui.navigation.AppScaffold
import com.commando.app.ui.navigation.CommandoScreens
import com.commando.app.ui.navigation.NavigationTestTags
import com.commando.app.ui.orders.MyOrdersUiState
import com.commando.app.ui.theme.CommandoTheme

/** Trip actions become enabled when their destinations are connected by the navigation root. */
@Composable
fun HomeScreen(
    mode: AppMode,
    modifier: Modifier = Modifier,
    onFindTrip: (() -> Unit)? = null,
    onPublishTrip: (() -> Unit)? = null,
    tripState: HomeTripUiState = HomeTripUiState.Empty,
    onRetry: () -> Unit = {},
    onManageTrip: ((String) -> Unit)? = null,
    sharingControl: @Composable () -> Unit = {},
    requesterOrders: MyOrdersUiState? = null,
    onViewOrder: (String) -> Unit = {},
    onRetryOrders: () -> Unit = {},
    onTrackOrder: ((String) -> Unit)? = null,
    orderPosition: CommandoPosition? = null,
    onViewAllOrders: (() -> Unit)? = null,
) {
  if (mode == AppMode.Commando && tripState != HomeTripUiState.Empty) {
    HomeCurrentTrip(tripState, onRetry, onManageTrip, onPublishTrip, modifier, sharingControl)
    return
  }
  val requester = mode == AppMode.Requester
  val orderContent = requesterOrders as? MyOrdersUiState.Content
  val currentOrder = if (requester) orderContent?.activeOrders?.firstOrNull() else null
  if (currentOrder != null && orderContent != null) {
    HomeRequesterOrders(
        order = currentOrder,
        activeOrderCount = orderContent.activeOrders.size,
        onViewAllOrders = onViewAllOrders,
        confirmedAt = orderContent.confirmedAt,
        onViewOrder = onViewOrder,
        onFindTrip = onFindTrip,
        onTrackOrder = onTrackOrder,
        orderPosition = orderPosition,
        modifier = modifier,
    )
    return
  }
  Column(
      modifier
          .fillMaxSize()
          .testTag(NavigationTestTags.HOME_SCREEN)
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 28.dp, vertical = 24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
  ) {
    // The illustration shrinks into the free height (the scroll keeps the viewport as minimum
    // height) so the trip action stays above the bottom bar on shorter phones.
    HomeImage(
        if (requester) R.drawable.home_groceries else R.drawable.home_scooter,
        Modifier.weight(1f, fill = false)
            .heightIn(max = if (requester) 200.dp else 184.dp)
            .aspectRatio(
                if (requester) 1f else 220f / 184f,
                matchHeightConstraintsFirst = true,
            ),
    )
    Text(
        stringResource(
            if (requester) R.string.home_requester_title else R.string.home_commando_title
        ),
        modifier = Modifier.testTag(HomeTestTags.EMPTY_STATE_TITLE),
        style = MaterialTheme.typography.headlineMedium,
        textAlign = TextAlign.Center,
    )
    Text(
        stringResource(
            if (requester) R.string.home_requester_description
            else R.string.home_commando_description
        ),
        modifier = Modifier.widthIn(max = 300.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    if (!requester) sharingControl()
    val action = if (requester) onFindTrip else onPublishTrip
    Button(
        onClick = { action?.invoke() },
        enabled = action != null,
        modifier =
            Modifier.padding(top = 8.dp)
                .width(220.dp)
                .height(56.dp)
                .testTag(HomeTestTags.TRIP_ACTION),
    ) {
      if (!requester) HomeImage(R.drawable.home_add, Modifier.size(20.dp))
      Spacer(Modifier.width(if (requester) 0.dp else 8.dp))
      Text(stringResource(if (requester) R.string.home_find_trip else R.string.home_publish_trip))
      if (requester) {
        Spacer(Modifier.width(8.dp))
        HomeImage(R.drawable.home_arrow, Modifier.size(20.dp))
      }
    }
    if (requester) {
      when (requesterOrders) {
        MyOrdersUiState.Loading -> HomeOrderNotice(R.string.my_orders_loading)
        is MyOrdersUiState.Error -> {
          HomeOrderNotice(R.string.my_orders_error)
          TextButton(onClick = onRetryOrders) { Text(stringResource(R.string.trips_retry)) }
        }
        MyOrdersUiState.OfflineUnavailable -> HomeOrderNotice(R.string.offline_no_copy)
        else -> Unit
      }
    }
  }
}

@Composable
private fun HomeOrderNotice(@StringRes message: Int) {
  Text(
      stringResource(message),
      textAlign = TextAlign.Center,
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
}

@Composable
private fun HomeImage(resource: Int, modifier: Modifier) {
  Image(painterResource(resource), contentDescription = null, modifier = modifier)
}

@Preview(name = "Requester", widthDp = 412, heightDp = 915)
@Composable
private fun RequesterHomePreview() {
  HomePreview(AppMode.Requester)
}

@Preview(name = "Commando", widthDp = 412, heightDp = 915)
@Composable
private fun CommandoHomePreview() {
  HomePreview(AppMode.Commando)
}

@Composable
private fun HomePreview(mode: AppMode) {
  CommandoTheme {
    AppScaffold(
        CommandoScreens.Home,
        mode,
        onSwitchMode = {},
        onHome = {},
        onProfile = {},
    ) { padding ->
      HomeScreen(mode, Modifier.padding(padding), onFindTrip = {}, onPublishTrip = {})
    }
  }
}
