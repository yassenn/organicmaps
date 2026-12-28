#!/usr/bin/env bash
# Downloads all feeds again and makes the timetable files of all regions:
# refresh.sh <work folder outside the repository>
# A region that fails keeps its last good file. The reports are next to the files.
set -euo pipefail
work="${1:?usage: refresh.sh <work folder>}"
tool="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$work/out"
failed=0
for list in "$tool"/feeds/*.json; do
  region="$(basename "$list" .json)"
  if python3 -I "$tool/build_timetable.py" "$list" --work "$work" --out "$work/out/$region.new" --refresh; then
    mv "$work/out/$region.new" "$work/out/$region.sctt"
    mv "$work/out/$region.new.report.json" "$work/out/$region.report.json"
  else
    echo "$region failed, the old file stays" >&2
    failed=1
  fi
done
exit $failed
