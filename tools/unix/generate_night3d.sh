#!/bin/bash
# Builds only the drawing rules of the "3D driving look" (data/drules_*_night3d.* and data/drules_*_day3d.*).
# Runs in a scratch copy, so none of the files made by generate_drules.sh is touched.
set -e -u

export PYTHONDONTWRITEBYTECODE=1

OMIM_PATH="$(cd "$(dirname "$0")/../.." && pwd)"
DATA_PATH="$OMIM_PATH/data"
KOTHIC="$OMIM_PATH/tools/kothic/src"

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

mkdir "$TMP_DIR/styles"
cp "$DATA_PATH"/mapcss-*.* "$TMP_DIR/"
for item in night3d day3d default vehicle outdoors
do
  mkdir "$TMP_DIR/styles/$item"
  find "$DATA_PATH/styles/$item" -mindepth 1 -maxdepth 1 -print0 |
    xargs -0 -I{} rsync -a --exclude=symbols --exclude=symbols-ad {} "$TMP_DIR/styles/$item/"
done

for family in default vehicle outdoors
do
  # Day is the light style as it is, with other buildings on top.
  cp "$TMP_DIR/styles/$family/light/style.mapcss" "$TMP_DIR/styles/$family/light/day3d.mapcss"
  echo '@import("../../day3d/buildings.mapcss");' >> "$TMP_DIR/styles/$family/light/day3d.mapcss"
done

for family in default vehicle outdoors
do
  for look in night3d day3d
  do
    style="$TMP_DIR/styles/$family/night3d/style.mapcss"
    [ "$look" = night3d ] || style="$TMP_DIR/styles/$family/light/day3d.mapcss"
    echo "Building drawing rules for style $family/$look"
    python3 "$KOTHIC/libkomwm.py" \
      -s "$style" \
      -o "$TMP_DIR/$family-$look" \
      -p "$TMP_DIR/styles/$family/include/" \
      -d "$TMP_DIR"
    python3 "$KOTHIC/merge_variants.py" "$DATA_PATH/drules_${family}_$look" "$look" "$TMP_DIR/$family-$look.bin"
    # The app reads one set of types for all styles: ours must match it exactly.
    cmp "$TMP_DIR/classificator.txt" "$DATA_PATH/classificator.txt"
    cmp "$TMP_DIR/types.txt" "$DATA_PATH/types.txt"
  done
done
