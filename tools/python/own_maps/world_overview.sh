#!/usr/bin/env bash
# Makes world.osm.pbf: only what World.mwm and WorldCoasts.mwm need, out of the planet file.
# The planet file is streamed twice in parts and never stored. Needs osmium-tool and about 20 GB of disk.
# Usage: world_overview.sh <yymmdd of the planet file> <empty output dir>
set -euo pipefail
date=$1
here=$(cd "$(dirname "$0")" && pwd)
cd "$2"
stream() { python3 "$here/planet_stream.py" --date "$date" --part "$1"; }

# osmium getid exits with 1 when some ids are not in the file (a broken reference in OpenStreetMap), 2 on errors.
wait_getid() { local r=0; wait "$1" || r=$?; [ $r -ne 1 ] || echo "Some of the $2 are missing" >&2; [ $r -le 1 ]; }

# Relations, and lists of the ways they need.
stream relations | osmium tags-filter -F pbf - -R \
  r/natural=water,glacier,desert r/landuse=reservoir,salt_pond r/place r/boundary=administrative r/aeroway=aerodrome \
  -o rel_all.osm.pbf
osmium tags-filter -R rel_all.osm.pbf r/natural=water,glacier,desert r/landuse=reservoir,salt_pond \
  r/place=island,islet,archipelago -o rel_nature.osm.pbf
# There are millions of small ponds: the ones worth showing from far away have a wikidata tag.
osmium tags-filter -R rel_nature.osm.pbf r/wikidata -o rel1.osm.pbf
osmium tags-filter -R rel_all.osm.pbf r/admin_level=2,3,4 r/aeroway=aerodrome \
  r/place=continent,ocean,sea,state,country,city,town,region -o rel2.osm.pbf
osmium merge rel1.osm.pbf rel2.osm.pbf -o rel.osm.pbf
osmium cat rel.osm.pbf -f opl | grep -oE '[M,]w[0-9]+@' | grep -oE 'w[0-9]+' | sort -u > rel_ways.txt

# Ways, and a list of their nodes.
mkfifo pipe
osmium getid -F pbf pipe -i rel_ways.txt -o ways_rel.osm.pbf & pid=$!
stream ways | tee pipe | osmium tags-filter -F pbf - -R \
  w/highway=motorway,trunk,primary,motorway_link,trunk_link,primary_link w/natural=coastline,water,glacier,desert \
  w/landuse=reservoir,salt_pond w/place w/aeroway=aerodrome w/admin_level=2,3,4 -o ways_tag.osm.pbf
wait_getid "$pid" ways
osmium tags-filter -R ways_tag.osm.pbf w/natural=water,glacier,desert w/landuse=reservoir,salt_pond w/place \
  -o ways_nature.osm.pbf
osmium tags-filter -R ways_nature.osm.pbf w/wikidata -o ways1.osm.pbf
osmium tags-filter -R ways_tag.osm.pbf w/highway w/natural=coastline w/aeroway w/admin_level -o ways2.osm.pbf
osmium merge ways1.osm.pbf ways2.osm.pbf ways_rel.osm.pbf -o ways.osm.pbf
osmium cat ways.osm.pbf -f opl | grep -o ' N.*' | tr -d ' N' | tr ',' '\n' | grep . | sort -u -S 4G -T . > nodes.txt

# Nodes.
osmium getid -F pbf pipe -i nodes.txt --default-type=node -o nodes1.osm.pbf & pid=$!
stream nodes | tee pipe | osmium tags-filter -F pbf - -R \
  n/place=continent,ocean,sea,state,country,city,town,region,island,archipelago n/capital n/aeroway=aerodrome \
  -o nodes2.osm.pbf
wait_getid "$pid" nodes
osmium merge nodes1.osm.pbf nodes2.osm.pbf ways.osm.pbf rel.osm.pbf -o merged.osm.pbf
# Small node ids let the generator keep the nodes in a small file.
osmium renumber -t node merged.osm.pbf -o world.osm.pbf
md5sum world.osm.pbf > world.osm.pbf.md5
rm -f pipe merged.osm.pbf nodes* ways* rel*
