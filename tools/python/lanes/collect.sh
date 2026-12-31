#!/usr/bin/env bash
# Reads the roads with lanes of the whole world, and their nodes, out of the OpenStreetMap planet file, which is
# streamed twice in parts and never stored. Needs osmium-tool, planet_stream.py of tools/python/own_maps, 10 GB of disk.
# Usage: collect.sh <yymmdd of the planet file> <planet_stream.py> <empty output dir>
# Then: build_lanes_pack.py --ways <dir>/ways.opl --nodes <dir>/nodes.opl --version <yymmdd> --out road_lanes.sctr
set -euo pipefail
date=$1
stream=$(realpath "$2")
cd "$3"
python3 "$stream" --date "$date" --part ways | osmium tags-filter -F pbf - -R \
  w/lanes w/lanes:forward w/lanes:backward w/lanes:both_ways -f osm.pbf -o all.osm.pbf
osmium tags-filter -R all.osm.pbf w/highway -f opl,add_metadata=false -o ways.opl
rm all.osm.pbf
LC_ALL=C grep -o ' Nn[n0-9,]*' ways.opl | tr -d ' N' | tr ',' '\n' | LC_ALL=C sort -u -S 5G -T . > ids.txt
python3 "$stream" --date "$date" --part nodes | osmium getid -F pbf - -i ids.txt --default-type=node \
  -f opl,add_metadata=false -o nodes.opl
rm ids.txt
