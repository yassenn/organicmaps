#!/usr/bin/env bash
# Runs maps_generator for the world files or for one region. All files of one release must get the same <yymmdd>.
# Usage: build.sh world  <yymmdd> <world.osm.pbf> <folder with the built tools> <work dir>
#        build.sh region <yymmdd> <region.osm.pbf> <folder with the built tools> <work dir> <region> <coasts dir>
# Result: <work dir>/result
set -euo pipefail
kind=$1 date=$2 pbf=$(realpath "$3") tools=$(realpath "$4") work=$(realpath -m "$5")
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../../.." && pwd)
mkdir -p "$work/srtm" "$work/isolines" "$work/tiles"
# maps_generator takes the version of the maps from the name of the build.
build=20${date:0:2}_${date:2:2}_${date:4:2}__00_00_00
mkdir -p "$work/out/$build"
md5sum "$pbf" > "$work/planet.md5"

if [ "$kind" = world ]; then
  names="World, WorldCoasts"
  extra="NEED_BUILD_WORLD_ROADS: true"
  node_storage=raw
else
  names=$6
  extra="NEED_BUILD_WORLD_ROADS: false
PLANET_COASTS_URL: file://$(realpath "$7")/
ISOLINES_PATH: $work/isolines"
  node_storage=map
  python3 "$here/fetch_heights.py" "$repo/data/borders" "$work/srtm" "$names"
  python3 - "$names" "$repo/data/conf/isolines/countries-to-generate.json" "$work/isolines.json" <<'EOF'
import json, sys
name, src, dst = sys.argv[1:]
d = json.load(open(src))
d["countryParams"] = [c for c in d["countryParams"] if c["key"] == name]
json.dump(d, open(dst, "w"))
if not d["countryParams"]:
    print("No contour lines are configured for", name)
EOF
  if grep -q '"key"' "$work/isolines.json"; then
    "$tools/topography_generator_tool" --profiles_path="$repo/data/conf/isolines/isolines-profiles.json" \
      --countries_to_generate_path="$work/isolines.json" --tiles_isolines_out_dir="$work/tiles/" \
      --countries_isolines_out_dir="$work/isolines/" --data_dir="$repo/data/" --srtm_path="$work/srtm/" \
      --threads="$(nproc)" --tiles_per_thread=6
  fi
fi

cat > "$work/maps.ini" <<EOF
[Developer]
OMIM_PATH: $repo
BUILD_PATH: $tools
[Main]
DEBUG: 0
MAIN_OUT_PATH: $work/out
[Generator tool]
USER_RESOURCE_PATH: $repo/data
NODE_STORAGE: $node_storage
THREADS_COUNT_FEATURES_STAGE: 0
[Osm tools]
OSM_TOOLS_PATH: /usr/bin
OSM_TOOLS_SRC_PATH: $repo/tools/osmctools
[Logging]
MAIN_LOG: $work/out/generation.log
[Stages]
NEED_PLANET_UPDATE: 0
[External]
PLANET_URL: file://$pbf
PLANET_MD5_URL: file://$work/planet.md5
SRTM_PATH: $work/srtm
$extra
[Common]
THREADS_COUNT: 0
[Stats]
STATS_TYPES_CONFIG: $repo/tools/python/maps_generator/var/etc/stats_types_config.txt
EOF
cd "$repo/tools/python"
python3 -m maps_generator --config="$work/maps.ini" --continue="$build" --countries="$names" --skip="MwmDiffs"

mkdir -p "$work/result"
cd "$work/out/$build"
if [ "$kind" = world ]; then
  mv "$date"/World.mwm "$date"/WorldCoasts.mwm "$work/result/"
  # maps_generator makes this file only together with a region.
  mkdir "$work/borders"
  ln -s "$repo/data/borders" "$work/borders/borders"
  "$tools/generator_tool" --data_path="$work/borders/" --user_resource_path="$repo/data" --generate_packed_borders
  mv "$work/borders/packed_polygons.bin" "$work/result/"
  mkdir "$work/result/coasts"
  for ext in geom rawgeom; do
    mv "intermediate_data/coasts/WorldCoasts.$ext" "$work/result/coasts/latest_coasts.$ext"
  done
else
  mv "$date/$names.mwm" "$work/result/"
fi
ls -l "$work/result"
