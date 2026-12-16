#!/usr/bin/env python3
"""Export label anchors from the OpenStreetMap XML extract used by the campus map."""

import argparse
import math
from collections import defaultdict
from pathlib import Path
from xml.etree import ElementTree

MAJOR_ROADS = {"motorway", "trunk", "primary", "secondary", "tertiary"}
LOCAL_ROADS = {"residential", "unclassified", "living_street", "service", "pedestrian"}
LANDMARKS = {
    "SwissTech Convention Center": "SwissTech",
    "Rolex Learning Center": "Rolex Learning Center",
    "Université de Lausanne": "UNIL",
    "Esplanade": "Esplanade",
}
FOOD = {"cafe", "restaurant", "food_court", "fast_food", "bar", "ice_cream"}


def tags(element):
    return {tag.attrib["k"]: tag.attrib["v"] for tag in element.findall("tag")}


def inside(point):
    return all(0 <= coordinate <= 1 for coordinate in point)


def center(points):
    return tuple((min(axis) + max(axis)) / 2 for axis in zip(*points))


def road_segments(points):
    """Keep pieces with an in-bounds midpoint and enough length to place a street label."""
    for start, end in zip(points, points[1:]):
        if start is None or end is None:
            continue
        midpoint = center((start, end))
        if inside(midpoint) and math.dist(start, end) > 0.012:
            yield midpoint, start, end


def point_label(element_tags):
    name = element_tags.get("name")
    amenity = element_tags.get("amenity")
    railway = element_tags.get("railway")
    tourism = element_tags.get("tourism")
    if railway in {"station", "halt"} and name:
        return "TRANSIT", f"M1 · {name}"
    if name and name.casefold() == "école polytechnique fédérale de lausanne":
        return "AREA", "EPFL"
    if name in LANDMARKS and (name == "Esplanade" or "building" in element_tags or amenity == "university"):
        return "LANDMARK", LANDMARKS[name]
    if name and (amenity == "university" or element_tags.get("place") in {"neighbourhood", "suburb"}):
        return "AREA", name
    if name and (element_tags.get("leisure") in {"park", "garden"} or element_tags.get("natural") in {"water", "wetland"}):
        return "PARK", name
    if name and (amenity in FOOD or element_tags.get("shop") in {"supermarket", "convenience", "bakery"} or tourism in {"museum", "hotel"}):
        return "POI", name
    if "building" in element_tags and element_tags["building"] not in {"no", "roof", "construction"}:
        return "BUILDING", name or element_tags.get("short_name") or element_tags.get("ref")
    if name and (element_tags.get("place") == "square" or tourism in {"artwork", "viewpoint"}):
        return "DETAIL", name
    return None, None


def export(root, output):
    nodes = {
        n.attrib["id"]: ((float(n.attrib["lon"]) - 6.559) / .014,
                         (46.526 - float(n.attrib["lat"])) / .010)
        for n in root.findall("node")
    }
    ways = {
        w.attrib["id"]: [nodes.get(n.attrib["ref"]) for n in w.findall("nd")]
        for w in root.findall("way")
    }
    labels = set()
    roads = defaultdict(list)
    for element in root:
        element_tags = tags(element)
        name = element_tags.get("name", "").strip()
        highway = element_tags.get("highway")
        if element.tag == "node":
            points = [nodes[element.attrib["id"]]]
        elif element.tag == "way":
            points = ways[element.attrib["id"]]
            if name and highway in MAJOR_ROADS | LOCAL_ROADS and element_tags.get("area") != "yes":
                kind = "MAJOR_ROAD" if highway in MAJOR_ROADS else "LOCAL_ROAD"
                roads[kind, name].extend(road_segments(points))
                continue
        elif element.tag == "relation":
            points = [point for member in element.findall("member")
                      if member.get("type") == "way" and member.get("role") == "outer"
                      for point in ways.get(member.attrib["ref"], ())]
        else:
            continue
        kind, name = point_label(element_tags)
        points = [point for point in points if point is not None]
        if name and points and inside(anchor := center(points)):
            labels.add((kind, name, anchor, anchor, anchor))

    for (kind, name), candidates in roads.items():
        accepted = []
        for anchor, start, end in sorted(candidates, key=lambda segment: -math.dist(*segment[1:])):
            if all(math.dist(anchor, known) > .075 for known in accepted):
                accepted.append(anchor)
                labels.add((kind, name, anchor, start, end))

    with output.open("w", encoding="utf-8") as asset:
        for kind, name, anchor, start, end in sorted(labels):
            coordinates = "\t".join(f"{v:.5f}" for point in (anchor, start, end) for v in point)
            name = " ".join(name.split())
            asset.write(f"{kind}\t{coordinates}\t{name}\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("extract", type=Path)
    parser.add_argument("output", type=Path)
    arguments = parser.parse_args()
    export(ElementTree.parse(arguments.extract).getroot(), arguments.output)
