# Numbers of lanes

The maps have no numbers of lanes. `road_lanes.sctr` has those which are tagged in OpenStreetMap, for maps of any
version, also those of Organic Maps. Roads without the tags aren't in it, and the app says that it doesn't know.

1. `collect.sh 261221 ../own_maps/planet_stream.py <empty dir>`, with the date of a weekly planet file. The script
   `planet_stream.py` is on the branch work/own-map-files.
2. `build_lanes_pack.py --ways <dir>/ways.opl --nodes <dir>/nodes.opl --version 261221 --out road_lanes.sctr`, for
   some regions with their files from `data/borders` at the end.
3. Build the app with `-ProadLanes=<path of road_lanes.sctr>`. The file stays outside the repository.

C++: `GetRoadLanes(feature, place)` in `libs/map/road_lanes.hpp`.

The data is from OpenStreetMap, under the ODbL, like the maps.
