# Campus map

The 2D and 3D views draw roads, pedestrian paths, tram tracks, land cover and buildings
from the bundled OpenStreetMap vector geometry. The source bounding box runs from
46.516 to 46.526 latitude and 6.559 to 6.573 longitude. Both modes work offline
without a map service or API key.

The map opens in 2D at a zoom that allows one-finger dragging. The layers control opens 3D. Pinch or double-tap to
zoom at your fingers, or use the zoom buttons to zoom around the visible midpoint.
In 3D, twist two fingers to rotate or slide them vertically together to change the tilt.
Switching back to 2D resets the orientation.
The camera uses one geographic scale on both axes and crops the viewport to fit the screen.
The vector shapes and marker anchors share that projection. The 3D view extrudes
building footprints using mapped heights and estimated heights where needed.

The widest view shows the campus name. Nearby views prioritize individual landmarks and metro
stops. Building codes used at pickup points appear at the default zoom, followed by more block
codes, shops, streets and smaller landmarks. In perspective, building labels sit on the roof
above their anchor when it lies inside a footprint. Other places
can move their text just beside their geographic anchor to clear controls and live markers;
street names follow the visible part of the road. To regenerate the label resource from the
linked OSM XML extract, run
`python3 scripts/map/export_labels.py campus.osm app/src/main/res/raw/campus_labels.tsv`.
To regenerate footprints and courtyard rings, run
`python3 scripts/map/export_buildings.py campus.osm app/src/main/res/raw/campus_buildings.txt`.

The Map tab and the Trips shortcut open the same campus destination. Nearby shows commandos
with available trips near campus. A marker opens their trips, anchored at a shared live
position or a public handoff point. My orders shows active deliveries linked to the signed-in
requester. The order-details shortcut opens the map with that order selected.
Locate me shows the device's approximate position. Opening the map with existing permission loads
this position without moving the camera. The button requests permission when needed and recenters
on the device at the current zoom. The selected order can center on its commando separately.

Trip pins keep their original delivery coordinates and callbacks. The live map
animates between confirmed coordinates and shows whether the position is live or last known based on its
original capture time. Firebase and location sharing are required for new live fixes.

[OpenStreetMap extract](https://api.openstreetmap.org/api/0.6/map?bbox=6.559,46.516,6.573,46.526) ·
[© OpenStreetMap contributors, ODbL](https://www.openstreetmap.org/copyright) ·
[StudentConnect camera and map UX reference](https://github.com/StudentConnect-SwEnt/StudentConnect/blob/f325c6d965f36aa66c793eaca33a67bb60f32719/app/src/main/java/com/github/se/studentconnect/ui/screen/map/Map.kt)

Pass a campus OSM XML extract to the Python exporters from the repository root:

```sh
python3 scripts/map/export_buildings.py campus.osm app/src/main/res/raw/campus_buildings.txt
python3 scripts/map/export_surface.py campus.osm app/src/main/res/raw
```

The bundled files use the extract with SHA-256
`aa46fd096ab4c53e5dcf9f67c8151aa661f2d1b813fd373534d5cf88a165bf7c`.
The OSM URL returns current data, so later extracts can produce different geometry.

AI assistance: OpenAI Codex.
