package com.commando.app.ui.components

// AI assistance: Claude Code.
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp

/** Window height below which screens drawn on the 915 dp Figma canvas tighten their spacing. */
private val COMPACT_HEIGHT = 880.dp

/** True when the window is shorter than the Figma canvas, as on most phones (Pixel 7: 851 dp). */
@Composable
internal fun isCompactHeight(): Boolean =
    with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } <
        COMPACT_HEIGHT
