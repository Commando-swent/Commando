#!/usr/bin/env python3
"""Export OSM building footprints, including courtyard rings in multipolygons."""

import argparse
from pathlib import Path
from xml.etree import ElementTree

from osm_geometry import coordinates, inside, projected_nodes, signed_area, tags, way_points


def rings(parts):
    remaining = [list(part) for part in parts if len(part) >= 2]
    while remaining:
        outline = remaining.pop(0)
        while outline[-1] != outline[0]:
            for index, part in enumerate(remaining):
                if outline[-1] == part[0] or outline[-1] == part[-1]:
                    outline.extend(part[1:] if outline[-1] == part[0] else part[-2::-1])
                    remaining.pop(index)
                    break
            else:
                break
        if len(outline) >= 4 and outline[0] == outline[-1]:
            yield outline[:-1]


def contains(outline, point):
    x, y = point
    intersections = sum(
        x < a[0] + (b[0] - a[0]) * (y - a[1]) / (b[1] - a[1])
        for a, b in zip(outline, outline[1:] + outline[:1])
        if (a[1] > y) != (b[1] > y)
    )
    return intersections % 2 == 1


def export(root, output):
    nodes = projected_nodes(root)
    ways = {w.attrib["id"]: w for w in root.findall("way")}
    buildings = []
    relation_members = set()

    def points(way):
        return way_points(way, nodes)

    def add(outline, holes):
        if any(point is None or not inside(point) for point in outline):
            return False
        outline_area = signed_area(outline)
        surface_meters = abs(outline_area) * 1073 * 1112
        if surface_meters < 40:
            return False
        if outline_area < 0:
            outline = outline[::-1]
        courtyards = [hole for hole in holes
                      if all(point is not None and inside(point) for point in hole)
                      and contains(outline, hole[0])]
        buildings.append((max(point[1] for point in outline),
                          [outline, *courtyards]))
        return True

    def is_building(building_tags):
        return building_tags.get("building", "no") not in {"no", "construction", "ruins", "roof"}

    for relation in root.findall("relation"):
        building_tags = tags(relation)
        if not is_building(building_tags) or building_tags.get("type") != "multipolygon":
            continue
        members = [member for member in relation.findall("member")
                   if member.get("type") == "way" and member.attrib["ref"] in ways]
        outer = [member.attrib["ref"] for member in members if member.get("role") == "outer"]
        inner = [member.attrib["ref"] for member in members if member.get("role") == "inner"]
        holes = list(rings(points(ways[key]) for key in inner))
        rendered = [add(outline, holes) for outline in rings(points(ways[key]) for key in outer)]
        if any(rendered):
            relation_members.update(outer)

    for key, way in ways.items():
        building_tags = tags(way)
        if key not in relation_members and is_building(building_tags):
            for outline in rings([points(way)]):
                add(outline, [])

    with output.open("w", encoding="utf-8") as asset:
        for _, outlines in sorted(buildings):
            asset.write(" | ".join(coordinates(outline) for outline in outlines) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("extract", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    export(ElementTree.parse(args.extract).getroot(), args.output)
