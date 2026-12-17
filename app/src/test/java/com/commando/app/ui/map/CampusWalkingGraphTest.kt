package com.commando.app.ui.map

// AI assistance: OpenAI Codex.
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CampusWalkingGraphTest {
  @Test
  fun snapsToNodesWithoutDrawingConnectorsOffTheWalkway() {
    val graph =
        CampusWalkingGraph(
            sequenceOf(
                "a b 0.1 0.1 0.4 0.1",
                "b c 0.4 0.1 0.4 0.5",
            )
        )
    val route = graph.route(MapPosition(.101, .101), MapPosition(.401, .501))
    assertEquals(listOf(MapPosition(.1, .1), MapPosition(.4, .1), MapPosition(.4, .5)), route)
  }

  @Test
  fun separateOsmNodesAreNeverJoinedEvenWithIdenticalCoordinates() {
    val graph =
        CampusWalkingGraph(
            sequenceOf(
                "a b 0.1 0.1 0.2 0.1",
                "c d 0.2 0.1 0.4 0.5",
            )
        )
    assertTrue(graph.route(MapPosition(.1, .1), MapPosition(.4, .5)).isEmpty())
  }

  @Test
  fun takesTheShortRouteAndDoesNotExpandADistantDetour() {
    val graph =
        CampusWalkingGraph(
            sequenceOf(
                "a b 0.1 0.1 0.2 0.1",
                "b c 0.2 0.1 0.3 0.1",
                "a d 0.1 0.1 0.8 0.8",
                "d c 0.8 0.8 0.3 0.1",
            )
        )
    val start = MapPosition(.1, .1)
    assertEquals(
        listOf(start, MapPosition(.2, .1), MapPosition(.3, .1)),
        graph.route(start, MapPosition(.3, .1)),
    )
    assertTrue(graph.route(start, MapPosition(.9, .1)).isEmpty())
  }

  @Test
  fun supersededCandidateDoesNotReplaceTheShortestPath() {
    val graph =
        CampusWalkingGraph(
            sequenceOf(
                "a d 0.1 0.1 0.1 0.15",
                "d c 0.1 0.15 0.3 0.1",
                "a b 0.1 0.1 0.26 0.1",
                "b c 0.26 0.1 0.3 0.1",
                "c e 0.3 0.1 0.9 0.1",
            )
        )
    assertEquals(
        listOf(MapPosition(.1, .1), MapPosition(.26, .1), MapPosition(.3, .1), MapPosition(.9, .1)),
        graph.route(MapPosition(.1, .1), MapPosition(.9, .1)),
    )
  }

  @Test
  fun respectsOneWayEdgesEvenWhenBothEndpointsAreMapped() {
    val graph = CampusWalkingGraph(sequenceOf("a b 0.1 0.1 0.4 0.5"))
    assertTrue(graph.route(MapPosition(.4, .5), MapPosition(.1, .1)).isEmpty())
  }

  @Test
  fun choosesACloseEntranceOverAMoreDistantShortcut() {
    val graph =
        CampusWalkingGraph(
            sequenceOf(
                "a b 0.1 0.1 0.2 0.13",
                "b d 0.2 0.13 0.3 0.1",
                "c d 0.1 0.12 0.3 0.1",
            )
        )
    val start = MapPosition(.1, .1)
    val destination = MapPosition(.3, .1)
    assertEquals(listOf(start, MapPosition(.2, .13), destination), graph.route(start, destination))
  }

  @Test
  fun doesNotReturnASingleNodeForCoincidentEndpoints() {
    val graph = CampusWalkingGraph(sequenceOf("a b 0.1 0.1 0.4 0.5"))
    assertTrue(graph.route(MapPosition(.1, .1), MapPosition(.1, .1)).isEmpty())
  }

  @Test
  fun keepsTheBetterArrivalWhenTwoEntrancesAreReachable() {
    val graph =
        CampusWalkingGraph(
            sequenceOf(
                "a close 0.1 0.1 0.3 0.106",
                "a farther 0.1 0.1 0.3 0.118",
            )
        )
    assertEquals(
        listOf(MapPosition(.1, .1), MapPosition(.3, .106)),
        graph.route(MapPosition(.1, .1), MapPosition(.3, .1)),
    )
  }

  @Test
  fun doesNotInventAPathWhenNoMappedEndpointIsCloseEnough() {
    val graph = CampusWalkingGraph(sequenceOf("a b 0.1 0.1 0.4 0.5"))
    assertTrue(graph.route(MapPosition(.1, .15), MapPosition(.4, .5)).isEmpty())
    assertTrue(graph.route(MapPosition(.4, .5), MapPosition(.1, .1)).isEmpty())
  }
}
