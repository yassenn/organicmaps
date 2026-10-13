#!/usr/bin/env bash
# SCA-94 on-device D2 verification: install the debug build, drive geo: viewports,
# capture screenshots, dump the ScarHazardDbg native/Android log lines, and PIL-scan
# the captures for the severity plate colours.
#
# Prereqs:
#   * device authorized (`adb devices` -> "device")
#   * a region map covering the target (e.g. Spain_Community of Madrid.mwm) already in
#     /sdcard/Android/data/app.scarpirates.hazardmaps.debug/files/<version>/
#     (see BUILD-NOTES.md: download from https://cdn.organicmaps.app/maps/<ver>/<file>.mwm
#      and copy in via `run-as`, because Android/data is not shell-writable)
#   * debug snapshot with all six types: python3 android/libs/hazards/qa/make_debug_snapshot.py
#
# Usage:  bash android/libs/hazards/qa/sca94_verify_d2.sh [outdir]
set -u

PKG=app.scarpirates.hazardmaps.debug
APK=${APK:-$(ls android/app/build/outputs/apk/fdroid/debug/*-fdroid-debug.apk 2>/dev/null | head -1)}
OUT=${1:-/tmp/sca94-d2}
mkdir -p "$OUT"

echo "== install =="
adb install -r "$APK" || adb install -r --bypass-low-target-sdk-block "$APK"

echo "== fixed-camera + all types ON =="
# The bundled debug snapshot carries every type; make sure no toggle is off.
adb shell "run-as $PKG sh -c 'rm -f shared_prefs/hazards_settings.xml'" 2>/dev/null || true

shoot() { # $1=lat $2=lon $3=zoom $4=name
  adb shell am force-stop "$PKG"
  adb logcat -c
  adb shell am start -a android.intent.action.VIEW -d "geo:$1,$2?z=$3" -p "$PKG" >/dev/null
  sleep 6
  adb exec-out screencap -p > "$OUT/$4.png"
  adb logcat -d | grep -E "ScarHazardDbg|ScarHazard" > "$OUT/$4.log" || true
  echo "  $4: $(ls -la "$OUT/$4.png" | awk '{print $5}') bytes, log $(wc -l < "$OUT/$4.log") lines"
}

echo "== viewports =="
shoot 40.4168 -3.7038 7  madrid_z7
shoot 40.4168 -3.7038 11 madrid_z11
shoot 40.4168 -3.7038 13 madrid_z13
shoot 40.4168 -3.7038 16 madrid_z16
shoot 41.3874  2.1686 13 bcn_z13

echo "== colour scan =="
python3 - "$OUT" <<'PY'
import glob, os, sys
from PIL import Image
out = sys.argv[1]
# Plate colours are theme-dependent; the app follows the system theme.
# Day values from data/styles/outdoors/light/style.mapcss, night from the dark style.
targets = {
    "ScarHazardCaution day":  (0x77, 0x67, 0x1E),
    "ScarHazardCaution night":(0xFF, 0xDD, 0x66),
    "ScarHazardCamera day":   (0x2E, 0x7D, 0x32),
    "ScarHazardCamera night": (0x81, 0xC7, 0x84),
    "ScarHazardCritical day": (0xC6, 0x28, 0x28),
    "ScarHazardCritical night":(0xFF, 0x6B, 0x6B),
}
for png in sorted(glob.glob(os.path.join(out, "*.png"))):
    im = Image.open(png).convert("RGB")
    px = list(im.getdata())
    hits = {k: 0 for k in targets}
    for r, g, b in px:
        for k, (tr, tg, tb) in targets.items():
            if abs(r-tr) <= 12 and abs(g-tg) <= 12 and abs(b-tb) <= 12:
                hits[k] += 1
    print(os.path.basename(png), {k: v for k, v in hits.items() if v} or "NO PLATE PIXELS")
PY
