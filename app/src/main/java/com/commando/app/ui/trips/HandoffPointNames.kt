package com.commando.app.ui.trips

// AI assistance: Claude Code.
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.commando.app.R
import com.commando.app.model.Location

private const val METRO_STATION = "EPFL metro station"
private val BUILDING = Regex("([A-Z]+) building")

/**
 * [location]'s name in the app language. Trips store the English name of a handoff point, so it is
 * translated when shown; proper names (Rolex Learning Center…) and stores are shown as stored.
 */
@Composable
internal fun localizedPlaceName(location: Location): String = localizedPlaceName(location.name)

/** [name] in the app language when it is a known handoff point; any other text is kept as is. */
@Composable
internal fun localizedPlaceName(name: String): String =
    if (name == METRO_STATION) stringResource(R.string.handoff_point_metro)
    else
        BUILDING.matchEntire(name)?.let {
          stringResource(R.string.handoff_point_building, it.groupValues[1])
        } ?: name
