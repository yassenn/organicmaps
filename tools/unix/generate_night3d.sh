#!/bin/bash
# Builds only the drawing rules of the "3D night driving look" (data/drules_*_night3d.*).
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
for item in night3d default vehicle outdoors
do
  mkdir "$TMP_DIR/styles/$item"
  find "$DATA_PATH/styles/$item" -mindepth 1 -maxdepth 1 ! -name light -print0 |
    xargs -0 -I{} rsync -a --exclude=symbols --exclude=symbols-ad {} "$TMP_DIR/styles/$item/"
done

for family in default vehicle outdoors
do
  echo "Building drawing rules for style $family/night3d"
  python3 "$KOTHIC/libkomwm.py" \
    -s "$TMP_DIR/styles/$family/night3d/style.mapcss" \
    -o "$TMP_DIR/$family" \
    -p "$TMP_DIR/styles/$family/include/" \
    -d "$TMP_DIR"
  python3 "$KOTHIC/merge_variants.py" "$DATA_PATH/drules_${family}_night3d" night3d "$TMP_DIR/$family.bin"
  # The app reads one set of types for all styles: ours must match it exactly.
  cmp "$TMP_DIR/classificator.txt" "$DATA_PATH/classificator.txt"
  cmp "$TMP_DIR/types.txt" "$DATA_PATH/types.txt"
done
