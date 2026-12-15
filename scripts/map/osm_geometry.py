"""Shared geometry helpers for the campus map's OSM XML export."""

# AI assistance: OpenAI Codex.

WEST, NORTH = 6.559, 46.526
LONGITUDE_SPAN, LATITUDE_SPAN = .014, .010


def tags(element):
    return {tag.attrib["k"]: tag.attrib["v"] for tag in element.findall("tag")}


def inside(point):
    return all(0 <= coordinate <= 1 for coordinate in point)


def projected_nodes(root):
    """Map the documented campus bounds to the renderer's normalized coordinate space."""
    return {
        node.attrib["id"]: ((float(node.attrib["lon"]) - WEST) / LONGITUDE_SPAN,
                            (NORTH - float(node.attrib["lat"])) / LATITUDE_SPAN)
        for node in root.findall("node")
    }


def way_points(way, nodes):
    return [nodes.get(ref.attrib["ref"]) for ref in way.findall("nd")]


def coordinates(points):
    return " ".join(f"{x:.5f} {y:.5f}" for x, y in points)



def signed_area(points):
    return sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(points, points[1:] + points[:1])) / 2
