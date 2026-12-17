package com.commando.app.ui.profile

// AI assistance: OpenAI Codex. Shared Profile visual hierarchy and responsive menu values (#797).
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.commando.app.R

// Match the content gutters used by the shopping checklist and the current detail screens.
internal val PROFILE_PAGE_PADDING = 20.dp
internal val PROFILE_AVATAR_DIAMETER = 104.dp
internal val PROFILE_CARD_SHAPE = RoundedCornerShape(24.dp)

/** Groups related Profile actions; [modifier] controls the root of the heading and card. */
@Composable
internal fun ProfileMenuSection(
    @StringRes title: Int,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
  Column(modifier.fillMaxWidth()) {
    Text(
        stringResource(title),
        Modifier.fillMaxWidth().padding(start = 4.dp, top = 24.dp, bottom = 12.dp).semantics {
          heading()
        },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelLarge,
    )
    Surface(
        shape = PROFILE_CARD_SHAPE,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
      Column(Modifier.fillMaxWidth(), content = content)
    }
  }
}

/** A named action with an optional icon and value; its caller owns navigation. */
@Composable
internal fun ProfileMenuRow(
    @StringRes title: Int,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    value: String? = null,
    iconTint: Color? = null,
) {
  Row(
      modifier
          .fillMaxWidth()
          .clickable(enabled = onClick != null, role = Role.Button, onClick = onClick ?: {})
          .heightIn(min = 72.dp)
          .padding(16.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    icon?.let { ProfileMenuIcon(it, tint = iconTint) }
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
      value?.let {
        Text(
            it,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
      }
    }
    Text("›", Modifier.clearAndSetSemantics {}, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** Keeps the glyph at its native size; [tint] optionally overrides its original colors. */
@Composable
internal fun ProfileMenuIcon(
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    tint: Color? = null,
) {
  Surface(
      modifier = modifier,
      shape = RoundedCornerShape(12.dp),
      color = MaterialTheme.colorScheme.surfaceContainerHigh,
  ) {
    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
      Image(
          painterResource(icon),
          contentDescription = null,
          modifier = Modifier.size(20.dp),
          colorFilter = tint?.let { ColorFilter.tint(it) },
      )
    }
  }
}

/** Scrollable settings content; the app root supplies the destination and Back action. */
@Composable
internal fun ProfileSettingsPage(
    @StringRes title: Int,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
  Column(modifier.fillMaxSize().padding(horizontal = PROFILE_PAGE_PADDING, vertical = 12.dp)) {
    ProfilePageHeader(title, onBack)
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
      content()
      Spacer(Modifier.height(24.dp))
    }
  }
}

/**
 * Shared page heading. [onBack] retains the caller's navigation action; [backEnabled] preserves
 * saving guards. [backTag] and [titleModifier] keep existing navigation selectors intact.
 * [modifier] controls the header's root layout.
 */
@Composable
internal fun ProfilePageHeader(
    @StringRes title: Int,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    backEnabled: Boolean = true,
    backTag: String = ProfileTestTags.SETTINGS_BACK,
    titleModifier: Modifier = Modifier,
) {
  Row(
      modifier.fillMaxWidth().padding(vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    IconButton(onClick = onBack, enabled = backEnabled, modifier = Modifier.testTag(backTag)) {
      Icon(
          painterResource(R.drawable.ic_trip_arrow_left),
          contentDescription = stringResource(R.string.nav_back),
      )
    }
    Text(
        stringResource(title),
        titleModifier.weight(1f).semantics { heading() },
        style = MaterialTheme.typography.headlineMedium,
    )
  }
}
