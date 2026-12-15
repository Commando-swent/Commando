#!/usr/bin/env python3
"""Export the campus map's roads, paths, rail and land cover from an OSM XML extract."""

# AI assistance: OpenAI Codex.

import argparse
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
    export(ElementTree.parse(args.extract).getroot(), args.output_dir / "campus_paths.txt",
           args.output_dir / "campus_land_cover.txt")
