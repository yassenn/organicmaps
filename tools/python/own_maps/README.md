# Our own map files

Builds `.mwm` files from OpenStreetMap without any file or server of Organic Maps.
Build `generator_tool`, `world_roads_builder_tool` and `mwm_diff_tool` from the commit the app is built from.

1. Regions: cut an area out of the weekly planet file (97 GB, about 20 minutes, not stored):

   ```sh
   set -o pipefail
   python3 planet_stream.py --date 261221 | osmium extract -s simple -b -19,20.5,5,44.3 -F pbf - -o area.osm.pbf
   ```

   Keep about a degree around the wanted regions: ways are cut at the edge.
2. World overview and coasts: `./world_overview.sh 261221 <empty dir>`. If one way of the coastline is broken in
   OpenStreetMap, the coast step names it ("Not merged coastline, way ..."); drop it with `osmium removeid`.
3. Heights: `python3 fetch_heights.py ../../../data/borders <dir> 'Morocco_*' 'Spain_*'`, then set `SRTM_PATH`.
   Contour lines: build `topography_generator_tool` and run it with the profiles in `data/conf/isolines`
   (`countries-to-generate.json` cut down to the wanted regions), then set `ISOLINES_PATH` to its country output.
4. Run `maps_generator` (see its README) for `World, WorldCoasts` with `NODE_STORAGE: raw`, then for the regions with
   `PLANET_COASTS_URL` set to a folder with that build's `latest_coasts.geom` and `latest_coasts.rawgeom`.

Never set `SUBWAY_URL` to the Organic Maps server, and never feed one of their `.mwm` or `.bin` files into a build.
Sources to credit: OpenStreetMap (ODbL) and Terrain Tiles on AWS.
