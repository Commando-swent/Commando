package com.commando.app.ui.components

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.commando.app.R
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Shows the two stops. [end] may be unknown and [emphasizeStops] gives stops larger icons. */
@Composable
internal fun TripItinerary(
    store: String,
    handoff: String,
    start: ZonedDateTime,
    end: ZonedDateTime?,
    emphasizeStops: Boolean = false,
) {
  val locale = LocalConfiguration.current.locales[0]
  val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
  val colors = MaterialTheme.colorScheme
  Column(Modifier.padding(vertical = 4.dp)) {
    ItineraryStop(R.drawable.ic_catalogue_store, store, time.format(start), emphasizeStops)
    Box(
        Modifier.padding(start = if (emphasizeStops) 17.dp else 9.dp)
            .width(2.dp)
            .height(14.dp)
            .background(colors.outlineVariant)
    )
    ItineraryStop(R.drawable.ic_trip_map_pin, handoff, end?.format(time), emphasizeStops)
    if (end != null && start.toLocalDate() != end.toLocalDate()) {
      Text(
          end.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)),
          Modifier.align(Alignment.End),
          style = MaterialTheme.typography.bodySmall,
          color = colors.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun ItineraryStop(icon: Int, place: String, time: String?, emphasize: Boolean) {
  val colors = MaterialTheme.colorScheme
  Row(
      Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
      horizontalArrangement = Arrangement.spacedBy(10.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
        if (emphasize)
            Modifier.size(36.dp).background(colors.primaryContainer, MaterialTheme.shapes.medium)
        else Modifier,
        contentAlignment = Alignment.Center,
    ) {
      Icon(
          painterResource(icon),
          null,
          Modifier.size(20.dp),
          tint = colors.primary,
      )
    }
    Text(
        place,
        Modifier.weight(1f),
        style =
            if (emphasize) MaterialTheme.typography.titleMedium
            else MaterialTheme.typography.titleSmall,
    )
    if (time != null)
        Text(
            time,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
  }
}
