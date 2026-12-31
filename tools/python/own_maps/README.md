# Our own map files

Builds `.mwm` files from OpenStreetMap without any file or server of Organic Maps.
Build `generator_tool`, `world_roads_builder_tool` and `mwm_diff_tool` from the commit the app is built from.

The GitHub job `Maps` (`.github/workflows/maps.yaml`) does all of this and makes a draft release. By hand:

1. Regions: cut an area out of the weekly planet file (97 GB, about 20 minutes, not stored):

   ```sh
   set -o pipefail
   python3 planet_stream.py --date 261221 | osmium extract -s simple -b -20,20,5.6,45.1 -F pbf - -o area.osm.pbf
   ```

   Keep about a degree around the wanted regions: ways are cut at the edge.
2. World overview and coasts: `./world_overview.sh 261221 <empty dir>`. If one way of the coastline is broken in
   OpenStreetMap, the coast step names it ("Not merged coastline, way ..."); drop it with `osmium removeid`.
3. Heights: `python3 fetch_heights.py ../../../data/borders <dir> 'Morocco_*' 'Spain_*'`, then set `SRTM_PATH`.
   Contour lines: build `topography_generator_tool` and run it with the profiles in `data/conf/isolines`
   (`countries-to-generate.json` cut down to the wanted regions), then set `ISOLINES_PATH` to its country output.
4. `./build.sh world ...`, then `./cut_region.sh ...` and `./build.sh region ...` for each region. It also does step 3.
5. `python3 make_countries.py ...` makes the list for the app.

Publishing: check the maps of the draft, publish it, then put `data_version.json` with `[{"1": <yymmdd>}]` in the release
`maps`: the app looks there for a newer version. The app uses these maps when it is built with
`-PownMapsDir=<folder with countries.json, packed_polygons.bin and the two World files of the release>`.

Never set `SUBWAY_URL` to the Organic Maps server, and never feed one of their `.mwm` or `.bin` files into a build.
Sources to credit: OpenStreetMap (ODbL) and Terrain Tiles on AWS.
