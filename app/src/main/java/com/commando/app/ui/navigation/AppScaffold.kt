package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex. Shared bars from the Command'o Figma design.
// Incoming-orders and checklist back bars (#147, #193), connectivity banner (#393): Claude Code.
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.commando.app.R
import com.commando.app.ui.components.ConnectivityBanner

/** Detail destinations without their own back control; they get the shared back bar. */
private val BACK_BAR_SCREENS =
    setOf(CommandoScreens.IncomingOrders, CommandoScreens.ShoppingChecklist)

/** Shared layout for authenticated destinations; content owns neither bars nor navigation. */
@Composable
fun AppScaffold(
    currentScreen: CommandoScreens,
    mode: AppMode,
    onSwitchMode: (AppMode) -> Unit,
    onHome: () -> Unit,
    onProfile: () -> Unit,
    onTrips: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    onOrders: (() -> Unit)? = null,
    snackbarHost: @Composable () -> Unit = {},
    isOnline: Boolean = true,
    onMap: (() -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
  Scaffold(
      modifier = Modifier.testTag(AppTestTags.APP_SCAFFOLD),
      containerColor = MaterialTheme.colorScheme.background,
      snackbarHost = snackbarHost,
      topBar = {
        Column {
          AppTopBars(currentScreen, mode, onSwitchMode, onBack)
          val hasHeader =
              currentScreen.showModeSelector ||
                  (currentScreen in BACK_BAR_SCREENS && onBack != null)
          // One banner for every signed-in screen, under its header or the status bar (#393).
          ConnectivityBanner(isOnline, if (hasHeader) Modifier else Modifier.statusBarsPadding())
        }
      },
      bottomBar = {
        if (currentScreen.showBottomBar) {
          AppBottomBar(currentScreen, onHome, onProfile, onTrips, onOrders, onMap)
        }
      },
      content = content,
  )
}

@Composable
private fun AppTopBars(
    currentScreen: CommandoScreens,
    mode: AppMode,
    onSwitchMode: (AppMode) -> Unit,
    onBack: (() -> Unit)?,
) {
  if (currentScreen.showModeSelector) {
    AppTopBar(mode, onSwitchMode)
  } else if (currentScreen in BACK_BAR_SCREENS && onBack != null) {
    AppBackBar(onBack)
  }
}

@Composable
private fun AppBackBar(onBack: () -> Unit) {
  Row(
      Modifier.fillMaxWidth().statusBarsPadding().height(72.dp).padding(horizontal = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    IconButton(
        onClick = onBack,
        modifier = Modifier.size(48.dp).testTag(AppTestTags.BACK_BUTTON),
    ) {
      Box(
          Modifier.size(40.dp).background(Color.Black.copy(alpha = 0.33f), CircleShape),
          contentAlignment = Alignment.Center,
      ) {
        Icon(
            painter = painterResource(R.drawable.nav_back),
            contentDescription = stringResource(R.string.nav_back),
            tint = Color.White,
            modifier = Modifier.size(24.dp),
        )
      }
    }
  }
}

/** Give role and destination labels more width when Android requests a large font. */
@Composable
private fun BoxWithConstraintsScope.stackNavigation(): Boolean {
  val fontScale = LocalDensity.current.fontScale
  return fontScale >= 1.3f && maxWidth / fontScale < 240.dp
}

@Composable
private fun AppTopBar(mode: AppMode, onSwitchMode: (AppMode) -> Unit) {
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val stacked = stackNavigation()
    Row(
        Modifier.testTag(AppTestTags.TOP_BAR)
            .fillMaxWidth()
            .statusBarsPadding()
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      if (!stacked) AppImage(R.drawable.nav_logo, Modifier.size(30.dp))
      FlowRow(
          modifier =
              Modifier.weight(1f)
                  .clip(RoundedCornerShape(20.dp))
                  .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(20.dp))
                  .selectableGroup(),
          maxItemsInEachRow = if (stacked) 1 else 2,
      ) {
        AppMode.entries.forEach { option ->
          val selected = mode == option
          Row(
              Modifier.weight(1f)
                  .heightIn(min = 48.dp)
                  .background(
                      if (selected) MaterialTheme.colorScheme.secondaryContainer
                      else MaterialTheme.colorScheme.background,
                  )
                  .testTag(
                      if (option == AppMode.Requester) AppTestTags.REQUESTER_MODE
                      else AppTestTags.COMMANDO_MODE,
                  )
                  .selectable(selected, role = Role.RadioButton, onClick = { onSwitchMode(option) })
                  .padding(horizontal = 8.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
          ) {
            if (selected) AppImage(R.drawable.nav_selected, Modifier.size(16.dp))
            Text(
                stringResource(
                    if (option == AppMode.Requester) R.string.home_requester
                    else R.string.home_commando,
                ),
                fontSize = 13.sp,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelMedium,
                color =
                    if (selected) MaterialTheme.colorScheme.onSecondaryContainer
                    else MaterialTheme.colorScheme.onSurface,
            )
          }
        }
      }
    }
  }
}

private data class AppTab(
    val icon: Int,
    val label: Int,
    val tag: String,
    val selected: Boolean,
    val action: () -> Unit,
)

@Composable
private fun AppBottomBar(
    currentScreen: CommandoScreens,
    onHome: () -> Unit,
    onProfile: () -> Unit,
    onTrips: () -> Unit,
    onOrders: (() -> Unit)?,
    onMap: (() -> Unit)?,
) {
  val tabs = buildList {
    add(
        AppTab(
            R.drawable.nav_home,
            R.string.nav_home,
            AppTestTags.HOME_BUTTON,
            currentScreen == CommandoScreens.Home,
            onHome,
        )
    )
    add(
        AppTab(
            R.drawable.nav_trips,
            R.string.home_trips,
            AppTestTags.TRIPS_BUTTON,
            currentScreen == CommandoScreens.AvailableTrips ||
                (onMap == null && currentScreen == CommandoScreens.TripMap) ||
                currentScreen == CommandoScreens.MyTrips,
            onTrips,
        )
    )
    if (onMap != null) {
      add(
          AppTab(
              R.drawable.ic_campus_map,
              R.string.nav_map,
              AppTestTags.MAP_BUTTON,
              currentScreen == CommandoScreens.TripMap,
              onMap,
          )
      )
    }
    if (onOrders != null) {
      add(
          AppTab(
              R.drawable.nav_orders,
              R.string.nav_orders,
              AppTestTags.ORDERS_BUTTON,
              currentScreen == CommandoScreens.MyOrders,
              onOrders,
          )
      )
    }
    add(
        AppTab(
            R.drawable.nav_profile,
            R.string.nav_profile,
            AppTestTags.PROFILE_BUTTON,
            currentScreen == CommandoScreens.Profile,
            onProfile,
        )
    )
  }
  BoxWithConstraints(Modifier.fillMaxWidth().testTag(AppTestTags.BOTTOM_BAR)) {
    val tabsPerRow = if (tabs.size >= 4 && stackNavigation()) (tabs.size + 1) / 2 else tabs.size
    val rows = tabs.chunked(tabsPerRow)
    Column {
      rows.forEachIndexed { index, row ->
        NavigationBar(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            windowInsets =
                if (index == rows.lastIndex) NavigationBarDefaults.windowInsets
                else NavigationBarDefaults.windowInsets.only(WindowInsetsSides.Horizontal),
        ) {
          row.forEach { tab ->
            AppNavigationItem(
                tab.icon,
                tab.label,
                Modifier.testTag(tab.tag),
                tab.selected,
                tab.action,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun AppImage(resource: Int, modifier: Modifier) {
  Image(painterResource(resource), contentDescription = null, modifier = modifier)
}

@Composable
private fun RowScope.AppNavigationItem(
    icon: Int,
    label: Int,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
  NavigationBarItem(
      selected = selected,
      onClick = onClick,
      modifier = modifier,
      colors =
          NavigationBarItemDefaults.colors(
              selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
              selectedTextColor = MaterialTheme.colorScheme.onSurface,
              indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
              unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
              unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
          ),
      icon = {
        Box(Modifier.width(32.dp).height(24.dp), contentAlignment = Alignment.Center) {
          Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp))
        }
      },
      label = {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            lineHeight = 15.sp,
        )
      },
  )
}
