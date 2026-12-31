#!/usr/bin/env bash
# Makes world.osm.pbf: only what World.mwm and WorldCoasts.mwm need, out of the planet file.
# The planet file is streamed in parts, the nodes twice, and never stored.
# Needs osmium-tool, python3-numpy and about 30 GB of disk.
# Usage: world_overview.sh <yymmdd of the planet file> <empty output dir> [w<id> of a broken way to drop]...
set -euo pipefail
date=$1
here=$(cd "$(dirname "$0")" && pwd)
cd "$2"
shift 2
stream() { python3 "$here/planet_stream.py" --date "$date" --part "$1"; }

opl() { osmium cat "$@" -f opl; }

# Relations: areas and city outlines, the small ones are dropped later.
stream relations | osmium tags-filter -F pbf - -R \
  r/natural=water,lake,glacier,desert r/desert r/landuse=reservoir,salt_pond r/waterway=riverbank r/leisure=nature_reserve \
  r/boundary=administrative,national_park,protected_area,aboriginal_lands r/route=ferry r/place \
  r/aeroway=aerodrome -o rel_all.osm.pbf
osmium tags-filter -R rel_all.osm.pbf r/admin_level=2,3,4 r/aeroway=aerodrome r/route=ferry \
  r/place=continent,ocean,sea,state,country,city,town,region -o rel_keep.osm.pbf
opl rel_all.osm.pbf | grep -oE '[M,]w[0-9]+@' | grep -oE 'w[0-9]+' | sort -u -T . > rel_ways.txt

# Ways.
mkfifo pipe
osmium getid -F pbf pipe -i rel_ways.txt -o ways_rel.osm.pbf & pid=$!
stream ways | tee pipe | osmium tags-filter -F pbf - -R \
  w/highway=motorway,trunk,primary,motorway_link,trunk_link,primary_link w/route=ferry w/aeroway=aerodrome \
  w/natural=coastline,water,lake,glacier,desert w/desert w/landuse=reservoir,salt_pond w/waterway=riverbank \
  w/leisure=nature_reserve w/boundary=national_park,protected_area,aboriginal_lands w/place w/admin_level=2,3,4 \
  -o ways_tag.osm.pbf
wait "$pid"
osmium tags-filter -R ways_tag.osm.pbf w/highway w/route=ferry w/aeroway w/natural=coastline w/admin_level \
  w/place=continent,ocean,sea,state,country,city,town,region -o ways_keep.osm.pbf
osmium merge ways_tag.osm.pbf ways_rel.osm.pbf -o ways_all.osm.pbf
rm ways_tag.osm.pbf ways_rel.osm.pbf

# Places, and a few nodes of each area to see its size.
python3 "$here/pick_world_areas.py" samples <(opl rel_all.osm.pbf) <(opl ways_all.osm.pbf) nodes_sample.txt
osmium getid -F pbf pipe -i nodes_sample.txt --default-type=node -o nodes_sample.osm.pbf & pid=$!
stream nodes | tee pipe | osmium tags-filter -F pbf - -R \
  n/place=continent,ocean,sea,state,country,city,town,region,island,archipelago n/capital n/aeroway=aerodrome \
  -o nodes_place.osm.pbf
wait "$pid"
python3 "$here/pick_world_areas.py" pick <(opl rel_all.osm.pbf) <(opl ways_all.osm.pbf) \
  <(opl nodes_sample.osm.pbf) <(opl nodes_place.osm.pbf) rel_picked.txt ways_picked.txt

# All chosen relations, their ways and nodes.
osmium getid rel_all.osm.pbf -i rel_picked.txt -o rel_picked.osm.pbf
osmium merge rel_keep.osm.pbf rel_picked.osm.pbf -o rel.osm.pbf
opl rel.osm.pbf | grep -oE '[M,]w[0-9]+@' | grep -oE 'w[0-9]+' | sort -u -T . - ways_picked.txt > ways_picked2.txt
osmium getid ways_all.osm.pbf -i ways_picked2.txt -o ways_picked.osm.pbf
osmium merge ways_keep.osm.pbf ways_picked.osm.pbf -o ways.osm.pbf
rm ways_all.osm.pbf ways_keep.osm.pbf ways_picked.osm.pbf nodes_sample*
opl ways.osm.pbf | grep -o ' N.*' | tr -d ' N' | tr ',' '\n' | grep . | sort -u -S 4G -T . > nodes.txt
stream nodes | osmium getid -F pbf - -i nodes.txt --default-type=node -o nodes.osm.pbf
rm nodes.txt
osmium merge nodes.osm.pbf nodes_place.osm.pbf ways.osm.pbf rel.osm.pbf -o merged.osm.pbf
rm nodes.osm.pbf
if [ $# -gt 0 ]; then
  osmium removeid merged.osm.pbf "$@" -o fixed.osm.pbf
  mv fixed.osm.pbf merged.osm.pbf
fi
# Small node ids let the generator keep the nodes in a small file.
osmium renumber -t node merged.osm.pbf -o world.osm.pbf
md5sum world.osm.pbf > world.osm.pbf.md5
rm -f pipe merged.osm.pbf nodes* ways* rel*
