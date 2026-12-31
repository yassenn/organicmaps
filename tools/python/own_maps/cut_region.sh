#!/usr/bin/env bash
# Cuts one region with a degree around it (ways are cut at the edge) out of a bigger file.
# Usage: cut_region.sh <area.osm.pbf> <region> <out.osm.pbf>
set -euo pipefail
poly=$(cd "$(dirname "$0")/../../.." && pwd)/data/borders/$2.poly
bbox=$(awk 'NF == 2 && $1 + 0 == $1 {
    if (!n++) { a = c = $1; b = d = $2 }
    if ($1 < a) a = $1; if ($1 > c) c = $1; if ($2 < b) b = $2; if ($2 > d) d = $2
  } END { if (!n) exit 1; printf "%.3f,%.3f,%.3f,%.3f", a - 1, b - 1, c + 1, d + 1 }' "$poly")
osmium extract -s simple -b "$bbox" "$1" -o "$3" --overwrite
