# Campus map

The campus map draws bundled OpenStreetMap roads, paths, land cover and buildings offline.
Drag the map and pinch or double tap to zoom. The geographic projection keeps the ground and markers aligned.

[OpenStreetMap extract](https://api.openstreetmap.org/api/0.6/map?bbox=6.559,46.516,6.573,46.526) ·
[© OpenStreetMap contributors, ODbL](https://www.openstreetmap.org/copyright)

Pass a campus OSM XML extract to the Python exporters from the repository root:

```sh
python3 scripts/map/export_buildings.py campus.osm app/src/main/res/raw/campus_buildings.txt
python3 scripts/map/export_surface.py campus.osm app/src/main/res/raw
```

The bundled files use the extract with SHA-256
`aa46fd096ab4c53e5dcf9f67c8151aa661f2d1b813fd373534d5cf88a165bf7c`.
The OSM URL returns current data, so later extracts can produce different geometry.

AI assistance: OpenAI Codex.
