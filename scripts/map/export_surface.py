#!/usr/bin/env python3
"""Export the campus map's roads, paths, rail and land cover from an OSM XML extract."""

# AI assistance: OpenAI Codex.

import argparse
import gzip
import io
from math import dist
from pathlib import Path
from xml.etree import ElementTree

from osm_geometry import coordinates, inside, projected_nodes, signed_area, tags, way_points

HIGHWAYS = {
    **dict.fromkeys(("primary", "secondary", "tertiary"), "major"),
    **dict.fromkeys(("service", "residential", "unclassified", "pedestrian", "living_street"), "street"),
    **dict.fromkeys(("footway", "path", "steps", "cycleway", "track"), "walk"),
}
PATH_ORDER = ("major", "street", "walk", "rail")
MIN_PATH_LENGTH = .007
MIN_LAND_AREA = .00009


def route_type(attributes):
    if attributes.get("railway") == "light_rail":
        return "rail"
    if attributes.get("area") == "yes" or attributes.get("tunnel", "no") != "no":
        return None
    return HIGHWAYS.get(attributes.get("highway"))


# Keep routing topology separate from render paths, which may be shortened and clipped.
# Mixed-traffic service roads and tracks need explicit foot access in this export.
# This can leave gaps where OSM does not record pedestrian access.
WALKABLE_HIGHWAYS = {"footway", "pedestrian", "path", "steps", "living_street", "residential"}
PUBLIC_FOOT = {"yes", "designated", "permissive"}
WALKABLE_BARRIERS = {"kerb", "bollard", "cycle_barrier", "block"}


def permits_walking(attributes):
    if (any(key in attributes for key in ("foot:conditional", "access:conditional"))
            or attributes.get("area") == "yes" or attributes.get("indoor") == "yes"
            or attributes.get("highway") in {"proposed", "construction", "motorway", "motorway_link"}):
        return False
    access = attributes.get("foot", attributes.get("access"))
    if access is not None and access not in PUBLIC_FOOT:
        return False
    return (attributes.get("highway") in WALKABLE_HIGHWAYS
            or attributes.get("highway") is not None and attributes.get("foot") in PUBLIC_FOOT)


def export_walking_graph(root, asset):
    nodes = projected_nodes(root)
    blocked = set()
    for node in root.findall("node"):
        attributes = tags(node)
        access = attributes.get("foot", attributes.get("access"))
        barrier = attributes.get("barrier")
        if ((access is not None and access not in PUBLIC_FOOT)
                or any(key in attributes for key in ("foot:conditional", "access:conditional"))
                or (barrier is not None and barrier not in WALKABLE_BARRIERS
                    and attributes.get("foot") not in PUBLIC_FOOT)):
            blocked.add(node.attrib["id"])

    with asset.open("wb") as raw, gzip.GzipFile(filename="", fileobj=raw, mode="wb", mtime=0) as packed, io.TextIOWrapper(packed, encoding="utf-8", newline="\n") as out:
        for way in root.findall("way"):
            attributes = tags(way)
            if not permits_walking(attributes):
                continue
            refs = [node.attrib["ref"] for node in way.findall("nd")]
            direction = attributes.get("oneway:foot")
            for start, end in zip(refs, refs[1:]):
                if (start in blocked or end in blocked or start not in nodes or end not in nodes
                        or not inside(nodes[start]) or not inside(nodes[end])):
                    continue
                if direction != "-1":
                    out.write(f"{start} {end} {coordinates((nodes[start], nodes[end]))}\n")
                if direction not in {"yes", "1", "true"}:
                    out.write(f"{end} {start} {coordinates((nodes[end], nodes[start]))}\n")


def land_type(attributes):
    if attributes.get("natural") == "water":
        return "W"
    if attributes.get("landuse") == "forest":
        return "F"
    if attributes.get("landuse") == "grass" or attributes.get("leisure") in {"pitch", "garden", "park"}:
        return "G"
    return None


def clip_segment(start, end):
    """Intersect a segment with the normalized bounds without bending it at the frame."""
    dx, dy = (end[i] - start[i] for i in range(2))
    low, high = 0.0, 1.0
    for direction, offset in ((-dx, start[0]), (dx, 1-start[0]), (-dy, start[1]), (dy, 1-start[1])):
        if direction == 0:
            if offset < 0:
                return None
        elif direction < 0:
            low = max(low, offset / direction)
        else:
            high = min(high, offset / direction)
        if low >= high:
            return None
    return (start if low == 0 else (start[0] + low*dx, start[1] + low*dy),
            end if high == 1 else (start[0] + high*dx, start[1] + high*dy))


def path_segments(points):
    segment = []
    for start, end in zip(points, points[1:]):
        clipped = clip_segment(start, end) if start is not None and end is not None else None
        if clipped and segment and segment[-1] == clipped[0]:
            segment.append(clipped[1])
            continue
        if segment:
            yield segment
        segment = list(clipped) if clipped else []
    if segment:
        yield segment


def export(root, paths_asset, land_asset):
    nodes = projected_nodes(root)
    paths = {kind: [] for kind in PATH_ORDER}
    land = {kind: [] for kind in ("G", "F", "W")}
    for way in root.findall("way"):
        attributes = tags(way)
        points = way_points(way, nodes)
        route = route_type(attributes)
        if route:
            paths[route].extend(
                coordinates(part) for part in path_segments(points)
                if sum(dist(a, b) for a, b in zip(part, part[1:])) >= MIN_PATH_LENGTH
            )
        cover = land_type(attributes)
        if (cover and len(points) >= 4 and points[0] == points[-1]
                and all(point is not None and inside(point) for point in points)
                and abs(signed_area(points[:-1])) >= MIN_LAND_AREA):
            land[cover].append(coordinates(points[:-1]))
    paths_asset.write_text(
        "".join(f"{kind} {line}\n" for kind, lines in paths.items() for line in lines),
        encoding="utf-8",
    )
    land_asset.write_text(
        "".join(f"{kind} {line}\n" for kind, lines in land.items() for line in lines),
        encoding="utf-8",
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("extract", type=Path)
    parser.add_argument("output_dir", type=Path)
    args = parser.parse_args()
    root = ElementTree.parse(args.extract).getroot()
    export(root, args.output_dir / "campus_paths.txt", args.output_dir / "campus_land_cover.txt")
    export_walking_graph(root, args.output_dir / "campus_walking_edges.gz")
