package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.commando.app.R
import java.util.PriorityQueue
import java.util.zip.GZIPInputStream
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The export preserves OSM node IDs so a crossing without a shared node never joins two ways. */
internal class CampusWalkingGraph(edges: Sequence<String>) {
  private val points = mutableMapOf<String, MapPosition>()
  private val links = mutableMapOf<String, MutableSet<String>>()

  init {
    edges.forEach { line ->
      val fields = line.split(' ')
      val from = fields[0]
      val to = fields[1]
      points[from] = MapPosition(fields[2].toDouble(), fields[3].toDouble())
      points[to] = MapPosition(fields[4].toDouble(), fields[5].toDouble())
      links.getOrPut(from, ::mutableSetOf).add(to)
    }
  }

  /**
   * Finds a connected mapped route between nearby entrances. Off-path distances rank candidates but
   * are never drawn, and no route is returned if either endpoint cannot reach the graph.
   */
  fun route(start: MapPosition, destination: MapPosition): List<MapPosition> {
    val starts = nearby(start)
    val destinations = nearby(destination)
    if (starts.isEmpty() || destinations.isEmpty()) return emptyList()
    val distances = starts.toMutableMap()
    val parents = mutableMapOf<String, String>()
    val pending = PriorityQueue(compareBy<Pair<String, Double>> { it.second })
    distances.forEach { (id, cost) -> pending.add(id to cost) }
    var bestCost = Double.POSITIVE_INFINITY
    var bestArrival: String? = null
    while (pending.isNotEmpty()) {
      val (current, cost) = pending.remove()
      if (cost != distances[current]) continue
      if (cost >= bestCost) break
      val arrivalCost = destinations[current]
      if (arrivalCost != null && current in parents && cost + arrivalCost < bestCost) {
        bestCost = cost + arrivalCost
        bestArrival = current
      }
      links[current].orEmpty().forEach { next ->
        val total = cost + separation(points.getValue(current), points.getValue(next))
        if (total < distances.getOrDefault(next, Double.POSITIVE_INFINITY)) {
          distances[next] = total
          parents[next] = current
          pending.add(next to total)
        }
      }
    }
    return generateSequence(bestArrival) { parents[it] }.toList().asReversed().map(points::getValue)
  }

  private fun nearby(point: MapPosition): Map<String, Double> = buildMap {
    points.forEach { (id, position) ->
      val distance = separation(point, position)
      if (distance <= MAX_ENDPOINT_OFFSET) put(id, distance * OFF_PATH_PENALTY)
    }
  }

  private fun separation(a: MapPosition, b: MapPosition) =
      hypot((a.x - b.x) * MAP_WIDTH_TO_HEIGHT, a.y - b.y)

  private companion object {
    // The map is 1.11 km high. Limit endpoint matching to roughly 28 meters.
    const val MAX_ENDPOINT_OFFSET = .025
    // Prefer entrances closer to the requested start and destination.
    const val OFF_PATH_PENALTY = 4
    // Correct distances for the map's projected width relative to its height.
    const val MAP_WIDTH_TO_HEIGHT = .963
  }
}

@Composable
internal fun CampusRouteOverlay(
    points: List<MapPosition>,
    viewport: CampusMapViewport,
    modifier: Modifier = Modifier,
) {
  if (points.size < 2) return
  val description = stringResource(R.string.map_walking_estimate)
  val colors = MaterialTheme.colorScheme
  Canvas(
      modifier.testTag("campus_remaining_route").semantics { contentDescription = description }
  ) {
    val projected = points.map { point ->
      viewport.project(point).let {
        Offset(size.width * it.x.toFloat(), size.height * it.y.toFloat())
      }
    }
    val path =
        Path().apply {
          moveTo(projected.first().x, projected.first().y)
          projected.drop(1).forEach { lineTo(it.x, it.y) }
        }
    drawPath(
        path,
        colors.background,
        style = Stroke(9.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
    drawPath(
        path,
        colors.primary,
        style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
  }
}

@Composable
internal fun rememberCampusRoute(
    start: MapPosition?,
    destination: MapPosition?,
): List<MapPosition> {
  val resources = LocalResources.current
  val graph by
      produceState<CampusWalkingGraph?>(null, resources) {
        value =
            withContext(Dispatchers.IO) {
              GZIPInputStream(resources.openRawResource(R.raw.campus_walking_edges))
                  .bufferedReader()
                  .useLines(::CampusWalkingGraph)
            }
      }
  val network = graph ?: return emptyList()
  if (start == null || destination == null) return emptyList()
  // Keep the current path during a new live fix, but clear it when the destination changes.
  return key(network, destination) {
    val path by
        produceState(emptyList<MapPosition>(), start) {
          value = withContext(Dispatchers.Default) { network.route(start, destination) }
        }
    path
  }
}
