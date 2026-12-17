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
  fun doesNotInventAPathWhenNoMappedEndpointIsCloseEnough() {
    val graph = CampusWalkingGraph(sequenceOf("a b 0.1 0.1 0.4 0.5"))
    assertTrue(graph.route(MapPosition(.1, .15), MapPosition(.4, .5)).isEmpty())
    assertTrue(graph.route(MapPosition(.4, .5), MapPosition(.1, .1)).isEmpty())
  }
}
