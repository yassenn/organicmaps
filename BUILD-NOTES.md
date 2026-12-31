# Build Notes — Scar Hazard Maps (Organic Maps fork)

Forked from upstream `organicmaps/organicmaps` @ `b2be79022f803fd1dfcc88a239cf526fb153d604`
(2026-10-10). `upstream` remote is kept for rebasing. Verified on Ubuntu Linux, 16 cores.

## Prerequisites (exact versions this build used)

- JDK 17 (`openjdk-17`); Gradle runs fine on it, AGP 9.2.1 accepts it.
- Android SDK with:
  - platforms: android-36 (+ android-34)
  - build-tools: 36.1.0 (any recent works)
  - NDK: **29.0.14206865** (pinned by `propNdkVersion` in `android/gradle.properties`)
  - CMake: **3.22.1** from the SDK (`~/Android/Sdk/cmake/3.22.1`) — used by the Gradle
    native build; the host cmake 3.28 is NOT used for the APK.
- Python 3.10+ (version script).
- `git` with enough disk: the full clone + submodules is ~2 GB; allow 10+ GB free for build outputs.

## Submodules (trap: must be checked out before building)

The repo has 23 submodules. If `3party/freetype/freetype/CMakeLists.txt` (and similar
files) are missing, CMake configure fails with "does not contain a CMakeLists.txt".

```bash
git submodule update --init --force   # add --force if dirs exist but look empty
```

Do this BEFORE the first Gradle run. A `--depth 1`-style partial checkout of submodules can
leave only `.git` pointer files; `--force` re-writes the working trees.

## One-time SDK setup

```bash
./tools/android/set_up_android.py --sdk $HOME/Android/Sdk   # writes android/local.properties
```

## Build (copy-paste)

```bash
cd android
./gradlew :app:assembleFdroidDebug -Parm64 --console=plain
```

- `-Parm64` → build only `arm64-v8a` native code. Without it, Gradle builds
  armeabi-v7a + arm64 + x86 + x86_64 (4x the native work).
- Flavor: `fdroid` (no bundled maps, no Google services, no Firebase → no missing
  `google-services.json` problems). Use `assembleGoogleDebug` only if you have the
  Google packaging keys; `fdroid` is the right flavor for local dev.
- APK output: `android/app/build/outputs/apk/fdroid/debug/ScarHazardMaps-<versionCode>-fdroid-debug.apk`

## Timings measured

- First successful (warm Gradle cache from a failed attempt): **2m 41s** wall, machine
  with 16 cores / 31 GB RAM, NDK native compile for arm64 only, unity build enabled.
- Expect 20–45 min for a truly cold build (Gradle distribution download + no caches).
- Incremental (no source change): seconds; Kotlin/Java-only change: ~30–60 s.

## Traps hit so far

1. **Empty-looking submodules** (see above) → CXX1429 error on freetype; fix with
   `git submodule update --init --force`.
2. **NDK 29 + CMake from SDK required**; system CMake is not picked up by AGP.
3. **`ninja` needed on PATH** for the native build (host `ninja` 1.12 is fine; AGP
   uses the SDK CMake's bundled ninja).
4. **Version stamping comes from git**: `tools/unix/version.sh` reads the repo, so the
   git tree must be intact (not a plain file copy without `.git`).
5. **Android Auto apps (androidx.car.app 1.8.0-alpha02) need `minSdk 29`** in the car
   module manifests — already handled by the fork's manifests; only relevant if you
   build the `:libs:car`/`:sdk:car` modules standalone.
6. Do not run with a stale daemon from a different JDK; Gradle daemon JVM = system Java 17 here.

## Fork identity

- App id: `app.scarpirates.hazardmaps` (+ `.debug` for debug builds) — set in
  `android/build.gradle` (`rootProject.ext.appId`), inherited by `:app` and `:wear`.
- Launcher name: `Scar Hazard Maps` — `android/libs/branding/src/debug/res/values/donottranslate.xml`.
- Upstream co-install: differs from `app.organicmaps`, so both apps can sit on one device.
- The manifest `activity-alias` named `app.organicmaps.DownloadResourcesActivity` (launcher
  entry) intentionally keeps its legacy alias name; it targets our own `SplashActivity`
  class inside this APK, so nothing from the real Organic Maps app is referenced.

## On-device install (untested)

No device is attached to this machine, so on-device install is untested. The APK is
debug-signed with the in-repo `android/app/debug.keystore` (upstream's checked-in
debug key), installs as a normal sideload, and will not replace real Organic Maps.

## Hazard layer (SCA-4, app.scarpirates.hazards)

All hazard code lives in `android/libs/hazards/` (package `app.scarpirates.hazards`)
plus thin touch points elsewhere; nothing upstream imports hazard code. Contract:
`../hazard-service/API.md` v2 (Spain only for v1).

- Core module `:libs:hazards`: data model (API v2 wire types), SQLite store
  (`SQLiteOpenHelper`; the fork has no Room — a JVM fake keeps logic testable),
  streaming gzip JSON-Lines snapshot loader, opt-in LAN sync (full sync tiles
  Spain into ≤2° tiles per the region endpoint cap; delta via stored
  `server_time` as `since=`; idempotent `client_id` batch upload), report
  queue, settings, shared alert engine + service, WorkManager sync worker.
- Map marks: `UserMark::Type::HAZARD` (session-scoped, non-persisted) in
  `libs/map/user_mark.hpp` + `HazardMark` (`libs/map/hazard_mark.*`) using six
  pre-built drape symbols — no atlas regeneration. JNI bridge:
  `android/sdk/.../hazards/HazardMarksJni.cpp` (`nativeSetHazardMarks`,
  `nativeGetHazardTypeOrdinal`).
- Android Auto: `libs/car/.../HazardsScreen` (ListTemplate) + FreeDriveScreen
  NavigationTemplate message row; templates only (no custom drawing).
- Alerts: one `HazardAlertEngine` per process owned by `HazardAlertService`
  (started in `MwmApplication`); speech via the existing `TtsPlayer`.

### Per-map-region radar bundles

When a map region finishes downloading or updating, `RegionBundleWatcher` (MapManager
storage callback, attached once the core is up) enqueues `RegionBundleWorker`, which
fetches `GET /bundles/{region_id}` from the hazard backend (the LAN base URL in hazard
settings) with the cached ETag, keeps the file in `files/hazard_bundles/` and applies the
rows to the hazard store. `region_rows` (HazardStore schema v2) records which rows a
region's bundle brought, so deleting the map removes exactly those. No backend, no
network or a bad answer: the cached bundle or the bundled snapshot stays in use. French
regions only ever get `danger_zone` rows (shown as generic hazards); camera rows there
are dropped client-side too. Logic + tests: `RegionBundles.kt`, `RegionBundlesTest.kt`.

### Hazard-layer build/verify commands

```bash
cd android
./gradlew :libs:hazards:testDebugUnitTest -Parm64 --console=plain   # 38 JVM tests
./gradlew :libs:car:compileDebugJavaWithJavac -Parm64 --console=plain
./gradlew :app:assembleFdroidDebug -Parm64 --console=plain          # full APK
```

APK (2026-10-12): `app/build/outputs/apk/fdroid/debug/ScarHazardMaps-26101205-fdroid-debug.apk`
(115 MB, arm64; debug-signed, sideload-only).

### Traps found while building the hazard layer

1. Kotlin `object` members called from Java need `@JvmStatic`; Kotlin extension
   properties called from Java resolve as `HazardTypeKt.wireName(type)`.
2. `car.app` 1.8.0-alpha02: `ItemList.Builder` method is `addItem` (not `add`);
   spans use plain `android.text.SpannableString` (not a car-lib type).
3. `:libs:hazards` pulls `:sdk` as `api` (JNI bridge access), so the module
   cannot compile before the native layer; run `:sdk:externalNativeBuildDebug`
   first on a cold tree.
4. Unit-test time fixtures: use real epoch values (e.g. 2026-10-11T12:00Z),
   not tiny millis — expiry is lexicographic on the UTC string.


### Offline-first hardening (SCA-24, 2026-10-12)

- Commit `449d6b7233` hardens every no-backend failure path; verified: 40/40 `:libs:hazards` unit tests green, `:libs:car` compiles, APK built.

APK (with fixes): `android/app/build/outputs/apk/fdroid/debug/ScarHazardMaps-26101206-fdroid-debug.apk`

### Settings -> Hazards crash fix (SCA-26, 2026-10-12)

- Crash: `Can't get preference by key: fixed_camera` — `HazardSettingsFragment`
  looked up per-type switches by bare wire name while `prefs_hazards.xml` uses
  `hazards_<wire name>` keys.
- Contract now owned by top-level `HazardSettingsKt.prefKey(type)` (Kotlin file
  `HazardSettings.kt`); store + XML + fragment share it.
  Test: `HazardSettingsKeysTest` pins the keys against the XML.
- Upstream trap reinforced: Kotlin top-level functions are `<File>Kt` from Java
  — and the app module needs the explicit `import app.scarpirates.hazards.HazardSettingsKt;`
  (javac does not resolve it from a same-package-less import of the class alone).
- APK (with fix): `android/app/build/outputs/apk/fdroid/debug/ScarHazardMaps-26101209-fdroid-debug.apk`
  (versionCode 26101209, versionName `2026.10.12-9-FDroid-debug`).
  Commit `0ca032cfd5`.

### Colour scheme "Quiet paper" (SCA-49, 2026-10-12)

Implements the board-approved SCA-47 Rev B proposal (grey lightness street ramp,
de-warmed landcover, zero-orange severity palette, new reserved UI tokens).

- Style source of truth: `data/styles/{default,vehicle,outdoors}/{light,dark}/`
  `colors.mapcss` + the `colors {}` block of `style.mapcss`. Map colour constants
  (e.g. `TrafficG*`, and the new `ScarHazard*`) live in that block and are packed
  into the per-family `drules_*.bin`; runtime lookup is `df::GetColorConstant(name)`.
- **Trap:** after editing any mapcss you MUST regenerate the drawing rules or the
  app renders the old palette (Android assets are symlinks into `data/`):
  `bash tools/unix/generate_drules.sh` (~40 s). It also rewrites `data/colors.txt`,
  `drules_*.bin/.txt`, `drules_design.bin`, `drules_merged.*`; commit them together
  with the mapcss. `classificator.txt`/`patterns.txt` must stay byte-identical.
- Hazard-mark severity ring: `libs/map/hazard_mark.*` draws a `ColoredSymbolViewParams`
  circle behind the glyph, coloured by `ScarHazard{Critical,Warning,Caution,Info,Neutral}`.
- UI tokens: `android/app/src/main/res/values[-night]/scar_colors_hazards.xml`
  (severity + `scar_donation_action` + `scar_status_text`); `on_accent` in
  `colors.xml`. `base_accent` in `libs/branding` must stay defined — `nonTransitiveRClass`
  makes `branding.R.color.base_accent` a compile dependency of `NavigationService`.
- Verify:
  `cd android && ./gradlew :libs:hazards:testDebugUnitTest -Parm64 --console=plain`
  `./gradlew :app:assembleFdroidDebug -Parm64 --console=plain` (native rebuild ~1.5 min warm).
- APK (SCA-49): `android/app/build/outputs/apk/fdroid/debug/ScarHazardMaps-26101214-fdroid-debug.apk`
  (versionCode 26101214, versionName `2026.10.12-14-FDroid-debug`).
  Commits `9a3225b33d` (styles), `0f9bd99302` (android), `7170b9b308` (map).


### SCA-54 Rev 10 marker system — wave 1 (colour + greenery), 2026-10-13

- Marker plate: `HazardMark::SeverityColor(Type::MobileCamera)` now returns the
  **dedicated `ScarHazardCamera`** colour (day `#2E7D32` / night `#81C784`)
  instead of the shared Warning plate; the other five types keep their SCA-47
  severity tokens. `hazard_mark.cpp` also carries the 35 dp plate (17.5 dp
  radius), the z13/z15 scale ladder and minZoom 7 with the type glyph from z11.
- Greenery mute (§2B): `@green0..6`/`@forest` (+`@flowers`/`@hedge`/`@park_label`)
  desaturated — default light ×0.55, dark ×0.6, vehicle light/dark carried;
  outdoors inherits default via `@import`.
- Same drules trap as SCA-49: after editing mapcss run
  `bash tools/unix/generate_drules.sh` (~40 s) or the app renders the old palette.
  `classificator.txt`/`patterns.txt` must stay byte-identical (they do).
- Verify: `cd android && ./gradlew :app:assembleFdroidDebug -Parm64 --console=plain`
  → BUILD SUCCESSFUL (1m 4s, native incremental).
- APK (SCA-54 wave 1): `android/app/build/outputs/apk/fdroid/debug/ScarHazardMaps-26101214-fdroid-debug.apk`
- Commits: `ba294cddc4` [styles], `fa2269dba8` [styles] Regenerated,
  `2792e0471b` [map], `dcf49bd367` [android].
- **Remaining (child issues of SCA-54/SCA-83):**
  1. six Material Symbols glyph SVGs + atlas regen — needs `optipng` (not
     installed, no passwordless sudo) and `skin_generator_tool`
     (`tools/unix/generate_symbols.sh` builds it via CMake Release).
  2. hazard legend bottom sheet (`hazard_legend_*` strings + rows from
     `HazardType.entries`, mobile row on `scar_marker_camera`).
  3. Rev 3 "quiet cockpit" screens — labelled 4-control dock, utility rail +
     Report-hazard FAB, hazard status capsule with ⓘ, M3 menu sheet, report
     type-chooser, `scar_dimens.xml` marker tokens.

### SCA-54 Rev 10 marker system — wave 3: hazard legend sheet (SCA-86), 2026-10-13

- New `HazardLegendBottomSheetFragment` ("What the map shows") in
  `android/app/src/main/java/app/organicmaps/hazards/`. M3 bottom sheet reusing
  the menu-sheet chrome (handle + title + RecyclerView) with an added subtitle
  and footer. Rows generated from `HazardType.entries`: 28 dp glyph-on-plate +
  type name + one-line meaning + the spoken phrase in quotes; 56 dp min row
  height.
- Six plate vectors `res/drawable/scar_hazard_*.xml` (Material Symbols glyphs,
  Apache-2.0) + a `scar_hazard_glyph` token (white day / `#1B1B1B` night) in
  `values[-night]/scar_colors_hazards.xml`. Mobile-camera row plate =
  `scar_marker_camera` (green); the other five reuse `scar_severity_*`.
- Entry point: Settings › Hazards → "What the icons mean" (`prefs_hazards.xml`,
  wired in `HazardSettingsFragment`). The capsule ⓘ entry lands with the
  quiet-cockpit wave.
- Verify: `cd android && ./gradlew :app:assembleFdroidDebug -Parm64 --console=plain`
  → BUILD SUCCESSFUL (24s). Plate render QA: `~/scar-qa`-style HTML render.
- APK: `android/app/build/outputs/apk/fdroid/debug/ScarHazardMaps-26101301-fdroid-debug.apk`
  (versionCode 26101301).
- Commit: `251f21d7fa` [android] hazard legend bottom sheet.
- **Shared-workspace note:** the `hazard_legend_*` / `pref_hazards_legend_*`
  strings and the six `scar_hazard_*.xml` drawables were swept into the
  concurrent quiet-cockpit commit `b118a251ad` by another run's `git add -A`;
  both are on `master`. Commit `251f21d7fa` carries the remaining legend files.
- On-device check not run: no device attached to this machine (`adb devices`
  empty). Reachability from Settings › Hazards is wired and compiles in.


### SCA-54 Rev 3 "quiet cockpit" map home (SCA-87, 2026-10-13)

The screens half of SCA-83: dock, utility rail + green Report-hazard FAB, hazard
status capsule, M3 menu sheet, report type-chooser, SDS v1 tokens.

- **SDS v1 tokens** (new): `android/app/src/main/res/values{,-night}/scar_tokens.xml`
  (colour aliases of the SCA-47 palette — no new hue), `…/scar_dimens.xml` (spacing/
  shape/row/dock tokens + the `scar_marker_*` set that mirrors the marker spec §3),
  `…/scar_integers.xml` (motion ms: `scar_motion_fast/std/screen`).
- **Dock** (`res/layout/map_buttons_bottom.xml`): one `bg_scar_dock` pill holding exactly
  four labelled controls (Directions · Search · Saved · Menu). The four control ids
  (`help_button`, `btn_search`, `btn_bookmarks`, `menu_button`) are unchanged so
  `MapButtonsController` handlers keep working; new style `MwmWidget.MapButton.Dock`.
- **Rail** (`res/layout/map_buttons_layout_regular.xml`): the layers FAB include is gone
  (moved into the menu), the green `report_hazard_fab` (`MwmWidget.ScarReportFab`,
  `@color/scar_accent`) sits at the rail top, zoom + my-position below.
- **Capsule** (`res/layout/map_buttons_hazard_capsule.xml`): idle "All clear" + neutral
  dot; bound in `MapButtonsController` from `HazardAlertService` (severity colour per type,
  tap → Hazards settings, ⓘ → the SCA-86 legend sheet).
- **Menu sheet** (`bottom_sheet_menu_item.xml` + `MenuAdapter`/`MenuBottomSheetItem`):
  64 dp rows (`scar_menu_row_height`), 40 dp icon container, optional subtitle line;
  "Add Place to OpenStreetMap" → "Suggest an edit"; new **Map layers** row
  (`MwmActivity.getMenuBottomSheetItems`).
- **Report flow** (`MwmActivity`): green FAB → `HAZARD_REPORT_ID` sheet, one row per
  `HazardType` using the six `scar_hazard_*` vector glyphs + `pref_hazards_*` labels;
  a tap queues a `HazardReporter` report at the last known fix and toasts
  "Report queued · sent on next sync".
- **Debug overlay default-off**: `Map.setShowDebugInfo()` gates the scale/FPS widget;
  `MwmApplication` reads the `show_debug_overlay` pref (default false).
- New vector drawables: `scar_hazard_{fixed_camera,mobile_camera,police,accident,hazard,traffic_jam}.xml`
  (Material Symbols, Apache-2.0 — same six paths the SCA-85 atlases use), `ic_scar_report`,
  `ic_scar_info`, and the four `bg_scar_*` shapes.
- Verify: `cd android && ./gradlew :app:assembleFdroidDebug -Parm64 --console=plain`
  → **BUILD SUCCESSFUL**. APK `ScarHazardMaps-26101219-fdroid-debug.apk`.
- On-device screenshots (day idle / hazard-active / night) are the SCA-53/SCA-84 QA step;
  no device is attached to this box.

### SCA-54 wave 5 — live hazard mark layer (viewport hook + per-type filter), 2026-10-13

- `HazardLayerController.renderViewport(...)` now has a production caller. New
  `HazardMapLayer` (`app.scarpirates.hazards`) drives it from the **existing**
  `Framework::SetViewportListener` source via a new SDK JNI pair
  (`nativeSetViewportChangedListener` / `nativeGetVisibleViewport`) — no second
  camera listener. Viewport changes are debounced ~500 ms; a startup render of
  `HazardRegions.SPAIN` runs on engine-ready so pins show before the user pans.
- Repaint triggers: app resume (`MwmActivity.onResume`), hazard-sync completion
  (`HazardSyncWorker`), and any hazard-type toggle (`HazardSettingsFragment`),
  all via `HazardMapLayer.requestRefresh()`.
- Per-type filter: `HazardLayerController.pushToNative` drops types with
  `HazardSettings.isTypeEnabled(type)` before `nativeSetHazardMarks(...)`.
- Hook site: `MwmActivity` — start in `onRenderingCreated`, stop in `onSafeDestroy`.
- Verify: `cd android && ./gradlew :libs:hazards:testDebugUnitTest -Parm64 --console=plain`
  → BUILD SUCCESSFUL; `./gradlew :app:assembleFdroidDebug -Parm64 --console=plain`
  → BUILD SUCCESSFUL (APK `ScarHazardMaps-26101301-fdroid-debug.apk`, 115 MB arm64).
  Both new JNI symbols confirmed present in the packaged `liborganicmaps.so`.
- Device-visible glyph validation rides with SCA-84; atlas names are still the
  wave-2 stand-ins (SCA-85).

## Symbol-atlas regeneration (SCA-54 wave 2 / SCA-85) — the Qt6 + optipng trap

`tools/unix/generate_symbols.sh` needs two things the host box lacks, and it is
NOT part of the Gradle Android build (so the usual `assembleFdroidDebug` never
exercises it):

1. **`skin_generator_tool`** — a CMake Release host binary that links
   `Qt6::Xml / Qt6::Svg / Qt6::Widgets`. Root `CMakeLists.txt` `find_package(Qt6)`
   requires the Qt6 **dev** packages, which are not installed and cannot be
   `apt install`ed here (no passwordless sudo). Also needs the X dev headers
   (`libxrandr-dev libxinerama-dev libxcursor-dev libxi-dev libx11-dev libxext-dev`)
   because the configure pulls in `3party/glfw`; and Qt6 **Positioning** must be
   present (`qt6-positioning-dev`) even though the CMake call lists it as optional
   (Qt 6.4 treats `OPTIONAL_COMPONENTS` as required).
2. **`optipng`** — missing; the script hard-aborts without it.

Both are solved without sudo:

- **Docker** (user is in the `docker` group) carries Qt6 + optipng. Image recipe
  and a pinned copy live at `~/.local/omim-skinbuild/Dockerfile` →
  `docker build -t omim-skinbuild:latest ~/.local/omim-skinbuild`. Packages:
  `build-essential cmake ninja-build git python3 optipng qt6-base-dev qt6-svg-dev
  libqt6svg6-dev qt6-positioning-dev libgl1-mesa-dev libxrandr-dev libxinerama-dev
  libxcursor-dev libxi-dev libx11-dev libxext-dev`.
- Run it against the repo (host uid so outputs stay host-owned; the skin generator
  needs a Qt platform plugin — use the offscreen one):

```bash
REPO=$PWD   # .../_default/organicmaps
docker run --rm -v "$REPO":/src -w /src -u "$(id -u):$(id -g)" \
  -e HOME=/tmp -e QT_QPA_PLATFORM=offscreen omim-skinbuild:latest \
  bash -lc 'bash tools/unix/generate_symbols.sh'
```

  `QT_QPA_PLATFORM=offscreen` is mandatory; without it `skin_generator_tool`
  aborts with "could not connect to display" / "Could not load the Qt platform
  plugin xcb".
- **`optipng` on the host PATH** (for other callers): extracted, not installed —
  `apt-get download optipng && dpkg-deb -x optipng_*.deb ~/.local/optipng &&
  ln -sf ~/.local/optipng/usr/bin/optipng ~/.local/bin/optipng`. `~/.local/bin`
  is already on PATH.
- `tools/unix/generate_drules.sh` is pure Python (kothic) and needs NO Qt/optipng —
  run it on the host with `python3`.

Outputs land in `data/symbols/<density>/<light|dark>/symbols.{png,xml}` (commit
separately as `[styles] Regenerated`). Hazard glyphs are named
`scar-hazard-{fixed_camera,mobile_camera,police,accident,hazard,traffic_jam}`;
the atlas symbol id is the SVG filename without extension.


### Region map (.mwm) + on-device verification recipe (SCA-94 D2, 2026-10-13)

The app ships only `World.mwm` + `WorldCoasts.mwm`. Without a region map the map canvas is empty,
so any on-device pixel check is meaningless.

`/sdcard/Android/data/<pkg>/files/` is not shell-writable and the in-app downloader needs taps, so
push the region file into the app's private dir with `run-as`:

```bash
PKG=app.scarpirates.hazardmaps.debug
VER=260714   # must match the existing files/<ver>/ dir (the app's dataVersion)
URL="https://cdn.organicmaps.app/maps/$VER/Spain_Community%20of%20Madrid.mwm"
curl -L -o /tmp/spainmadrid.mwm "$URL"          # 97,581,578 B, sha256 e6a69773...8877a
adb push /tmp/spainmadrid.mwm /sdcard/Download/spainmadrid.mwm
adb shell run-as $PKG cp /sdcard/Download/spainmadrid.mwm files/$VER/
adb shell run-as $PKG ls files/$VER/            # World.mwm WorldCoasts.mwm "Spain_Community of Madrid.mwm"
```

Drive a fixed viewport without touching the screen (no blind taps) and capture:

```bash
adb shell am start -a android.intent.action.VIEW -d "geo:40.4168,-3.7038?z=13" -p $PKG
adb exec-out screencap -p > cap.png
```

Plate colours are theme-dependent: day `ScarHazardCaution = #77671E` (olive), night `#FFDD66`.
Toggle with `adb shell cmd uimode night no|yes` and restore afterwards. Pixel-check a capture by
counting pixels within delta 25 of the expected plate colour (expect >=10k px at z7/z13).
Live overlay handles must be VISIBLE for any of it to draw - see the SCA-94 D2 note below.

### SCA-94 D2: UserMarkLayer overlays were never made visible (2026-10-13)

Symptom: hazard marks reached the render tree (correct ids/latlons/params, group present and
non-empty) but **zero plate pixels** at every zoom.

Root cause: `FrontendRenderer::BuildOverlayTree` collects overlays only for
`{OverlayLayer, RoutingBottomMarkLayer, RoutingMarkLayer}`. `DepthLayer::UserMarkLayer` is never
collected, and nothing else makes its handles visible, so `OverlayHandle::m_isVisible` keeps its
constructor default `false` (`drape/overlay_handle.hpp`). `RenderBucket::Render` then rebuilds the
index buffer from zero visible handles and discards the whole batch.

Fix: `FrontendRenderer::RenderUserMarksLayer` now calls `group->SetOverlayVisibility(true)` for
`DepthLayer::UserMarkLayer`, mirroring `SearchInNonDisplaceableUserMarksLayer`'s treatment of
non-search user marks. This is a generic user-mark rendering bug (bookmarks are affected too), so
the fix lives in core drape rather than the hazard layer.

### SCA-149 wave 1: Waze/Google inbound interop surface (2026-10-13)

New thin module `android/libs/interop` (`app.scarpirates.interop`) normalizes the Waze/Google
deep-link surface (SCA-138 §4.3) into our own `om://` API URL grammar before
`Framework.nativeParseAndSetApiUrl()` runs. No core parser changes.

- `WazeInterop.normalize(String): String?` is pure (String in / out, no `android.net.Uri`) so it is
  JVM-unit-testable and callable from Java as `WazeInterop.normalize(...)` (`@JvmStatic`).
- Route links must emit params in the native parser's fixed order and all five keys:
  `om://route?sll=0,0&saddr=&dll=<lat>,<lon>&daddr=<name>&type=vehicle` (see `libs/map/mwm_url.cpp`).
- Call site: `app/organicmaps/intent/Factory.java` `UrlProcessor` (one delegation edit).
- Manifest: `waze`/`google.maps`/`google.navigation` schemes + `waze.com`/`www.waze.com`/
  `beta.waze.com` https hosts added to `SplashActivity`. These hosts are **BROWSABLE only** — we do
  NOT claim `autoVerify` ownership of `waze.com` (we do not control it).
- Car parity (SCA-138 §4.4): `AndroidAutoService` filter gains `FEATURE_CLUSTER`, `APP_MAPS`,
  gearhead `CATEGORY_NAVIGATION`; `minCarApiLevel` 7 → 5; `android.car.permission.CAR_INFO` added in
  `sdk/car`. Lowering minCarApiLevel is a **car-QA item** — revert to 7 if an unsupported-template
  call is reached below level 7.

Verify:

```bash
cd android && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./gradlew \
  :libs:interop:testDebugUnitTest :app:assembleFdroidDebug -Parm64 --console=plain
```

### SCA-149 follow-up: route origin must be the current position (2026-10-13)

A destination-only Waze/Google navigation link carries no origin, so `WazeInterop` emits the
placeholder `sll=0,0`. Passing that to `RoutingController.prepare()` makes the native router fail with
"Unable to create route" (open-ocean start; QA on SCA-151, matrix rows 3/4/6). `Factory.UrlProcessor`
now calls `WazeInterop.isPlaceholderOrigin(lat, lon)` and substitutes the current position
(`MapObject.MY_POSITION`), falling back to a my-position-flagged point when no fix is available.
When touching route deep links, keep this substitution — do not route from `(0,0)`.

### SCA-149 wave 2: clean-room SDK automation surface (AIDL) (2026-10-13)

Third-party automation surface under our own namespace `app.scarpirates.interop` — the capability
Waze exposes via `com.waze.sdk.*` (SCA-138 §4.2), reimplemented clean-room. No `com.waze.*`
identifier is declared or bound. Contract/spec/mapping: `android/libs/interop/INTEROP-SDK.md`.

- AIDL: `android/libs/interop/src/main/aidl/app/scarpirates/interop/ISdkService.aidl`
  (`getApiVersion`, `openRoute`, `openRouteFromCurrentLocation`, `search`, `showPoint`).
- Implementation: `SdkService` (exported `Service`) → `SdkRequestHandler` (pure, JVM-testable) →
  `SdkUrlBuilder` builds `om://route|search|map` URLs → opened via the app's existing deep-link
  path. No network I/O; offline behaviour unchanged.
- Manifest (`android/libs/interop/src/main/AndroidManifest.xml`): service `exported="true"`, guarded
  by the app-declared permission `app.scarpirates.interop.permission.BIND_SDK_SERVICE`; bind action
  `app.scarpirates.interop.action.BIND_SDK`. Declaring a `<permission>` does not add a
  `<uses-permission>`, so the APK permission-checker is unaffected.
- AIDL is enabled for the module via `android { buildFeatures { aidl = true } }`.

Verify:

```bash
cd android && ./gradlew :libs:interop:testDebugUnitTest --console=plain
cd android && ./gradlew :app:assembleFdroidDebug -Parm64 --console=plain   # runs the APK permission check
```

### SCA-149 wave 3a: local parking spot (2026-10-13)

New thin module `android/libs/parking` (`app.scarpirates.parking`) — the offline half of Waze's
`ParkingUpdateLocationActivity` parity (plan §5): remember/read/clear a single parking point.

- `ParkingSpot` (data), `ParkingSpotStore` (interface), `SharedPrefsParkingSpotStore` (local
  SharedPreferences only — no network, no upload).
- `ParkingSpotManager` — `remember/current/clear`, coordinate validation, and staleness
  (`DEFAULT_STALE_AFTER_MILLIS` = 12h) over an injectable clock; pure logic, JVM-unit-testable.
- The map-home UI affordance (save/clear) is **not** wired yet — tracked as a follow-up child.

Verify:

```bash
cd android && ./gradlew :libs:parking:testDebugUnitTest --console=plain
```

### SCA-149 wave 3c-a: Home/Work saved places (2026-10-13)

New thin module `android/libs/places` (`app.scarpirates.places`) — the offline half of Waze's
`AddHomeWorkActivity` parity (plan §5): save/read/clear Home and Work destinations.

- `PlaceKind` (HOME/WORK), `SavedPlace`, `SavedPlaceStore` (interface),
  `SharedPrefsSavedPlaceStore` (local SharedPreferences only — one JSON entry per kind).
- `SavedPlaceManager` — `set/get/has/clear` with coordinate validation over an injectable clock;
  pure logic, JVM-unit-testable. Home and Work are stored independently.
- The "navigate home/work" UI affordance is **not** wired yet — tracked as a follow-up child.

Verify:

```bash
cd android && ./gradlew :libs:places:testDebugUnitTest --console=plain
```

### SCA-149 wave 3b: parking save/clear UI on map home (2026-10-13)

Gives the wave-3a offline store (`app.scarpirates.parking`) its UI entry point and a
map marker, mirroring the hazard layer's thin-layer pattern.

- **Native marker** (`libs/map`): new `UserMark::Type::PARKING` (enum in `user_mark.hpp`,
  `DebugPrint` case in `user_mark.cpp`) + `ParkingMark` (`parking_mark.{hpp,cpp}`) using the
  pre-built `bookmark-parking-m` atlas symbol (no atlas regen). Registered in
  `libs/map/CMakeLists.txt`. Session-scoped: the group is cleared/refilled on every push,
  so nothing leaks into the user's bookmarks.
- **JNI** (`android/sdk/.../parking/ParkingMarksJni.{hpp,cpp}`): `SetParkingMark(env,
  latlon[2], hasSpot)` clears/refills the PARKING group. Wired in `Framework.cpp`
  (`nativeSetParkingMark`) and declared in `Framework.java`; registered in
  `sdk/src/main/cpp/CMakeLists.txt`.
- **Android glue** (`libs/parking`): new `ParkingMapLayer` (thin `Framework.nativeSetParkingMark`
  wrapper) + `api project(':sdk')` dep. `ParkingSpotManager` ctor and `remember(...)` gained
  `@JvmOverloads` so Java callers can use the default clock / note (Java cannot use Kotlin
  default args otherwise — compile error caught on the first build).
- **UI** (`app`): blue parking FAB `@layout/map_buttons_parking` (`MwmWidget.ScarParkingFab`,
  `ic_scar_parking`) added to the utility rail in all four `map_buttons_layout_regular`
  buckets; `MapButtonsController.setupParkingFab()` → `MwmActivity.showParkingSheet()`.
  `MwmActivity` PARKING bottom sheet: no spot → "Save parking spot" (current fix, offline);
  spot → "Go to parking spot" / "Clear parking spot". `renderParkingSpot()` re-pushes the
  stored spot onto the map in `onRenderingCreated` (survives restart). New `scar_parking*`
  strings. No new permissions.
- Verify:
  `cd android && ./gradlew :libs:parking:testDebugUnitTest --console=plain`
  → BUILD SUCCESSFUL (8 tests); `./gradlew :app:assembleFdroidDebug -Parm64 --console=plain`
  → BUILD SUCCESSFUL (native incremental ~35 s; `checkFdroidDebugApkPermissions` passed).
- APK: `android/app/build/outputs/apk/fdroid/debug/ScarHazardMaps-26101317-fdroid-debug.apk`.
  `Java_app_organicmaps_sdk_Framework_nativeSetParkingMark` confirmed in the packaged
  `liborganicmaps.so` (arm64-v8a).
- **Device QA pending** (Rafiki): no device attached here. Save → marker visible; kill+relaunch
  → marker persists (re-rendered from SharedPreferences); Clear → marker gone.

### SCA-149 wave 3c-b: Home/Work save + navigate UI (2026-10-13)

Gives the wave-3c-a offline store (`app.scarpirates.places`) its UI entry point: set/clear Home and
Work and one-tap navigate, mirroring the wave-3b parking pattern. Thin `app.scarpirates.*` layer,
minimal core edits (no native/JNI change — navigation reuses the existing route path).

- **Android glue** (`libs/places`): `SavedPlaceManager` ctor and `set(...)` gained `@JvmOverloads`
  so Java callers can use the default clock / label (Java cannot use Kotlin default args).
- **UI** (`app`): new saved-places FAB `@layout/map_buttons_places` (`MwmWidget.ScarPlacesFab`,
  `ic_scar_places` = Material Symbols "home") added to the utility rail in all four
  `map_buttons_layout_regular` buckets, below the parking FAB; `MapButtonsController.setupPlacesFab()`
  → `MwmActivity.showSavedPlacesSheet()`.
- **`MwmActivity`** SAVED_PLACES bottom sheet, one Home block + one Work block:
  unset → "Set home/work" (current fix, offline; refuses to invent a position) plus, when a map point
  is selected, "Set home/work from map point"; set → "Navigate home/work" / "Clear home/work".
  Navigation calls `startLocationToPoint(...)` so the route origin is the **current position** — the
  same origin the `om://route` placeholder path resolves — never `(0,0)` (SCA-151 failure mode).
  Rows dismiss the sheet on tap (existing `MenuAdapter` behaviour). Persistence is the store's
  SharedPreferences; no map marker is needed for a destination. New `scar_*` places strings.
- No new permissions; offline only; `checkFdroidDebugApkPermissions` passed.
- Verify (build log, 2026-10-13):
  `cd android && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./gradlew \
   :libs:places:testDebugUnitTest :app:assembleFdroidDebug -Parm64 --console=plain`
  → BUILD SUCCESSFUL in 1m 31s; `:libs:places:testDebugUnitTest` 6 tests, 0 failures.
- APK: `android/app/build/outputs/apk/fdroid/debug/ScarHazardMaps-26101320-fdroid-debug.apk`.
- **Device QA pending** (hand off to Rafiki): set Home → navigate (route starts from the current
  position, not (0,0)) → clear; Home/Work persist across an app restart.

### SCA-149 wave 5 / SCA-166: voice parity — custom voice picker + prompt recording (2026-10-13)

The offline half of Waze's `CustomVoicesFallbackVoicePickerActivity` /
`CustomPromptsRecordingActivity` parity (plan §5/§7), over Organic Maps' **existing** TTS. New thin
module `android/libs/voice` (package `app.scarpirates.voice`); no second TTS engine, offline only.

- **Voice profile / picker** — `VoiceProfile` (voice id + language + rate/pitch/volume +
  custom-prompts flag) persisted locally in `SharedPrefsVoiceProfileStore`; `VoiceProfileManager`
  clamps every numeric field on read and write and falls back to the engine default when a saved
  voice is no longer on the device. `VoiceCatalog` distils the platform TTS voice list into the
  languages Organic Maps actually speaks and that are **downloaded** (so every picker option works
  with no network) — pure logic, unit-tested.
- **Custom prompts** — `CustomPromptKey` (the six hazard alert kinds), `CustomPrompt` +
  `CustomPromptStore`/`SharedPrefsCustomPromptStore` (metadata only), and
  `CustomPromptRecordingManager` (writes a `.tmp` clip, commits it atomically on stop, discards
  clips < 300 ms or > 30 s, deletes file+metadata together). Real capture is
  `MediaRecorderPromptRecorder` (AAC/MPEG-4, mic released immediately on stop); tests inject a fake
  recorder, so the manager is JVM-testable against a temp dir.
- **Used by the existing voice-guidance path** — `VoicePromptResolver` decides, per alert, between
  the user's recording and the standard phrase; `VoicePromptPlayer` plays the clip via `MediaPlayer`
  and degrades to a `SpeechSink` (TTS) on any failure. Thin touch point:
  `HazardAlertService.speakAlert()` — when custom prompts are off (default) or no clip exists the
  behaviour is byte-for-byte the old `TtsPlayer.INSTANCE.speak(speech(alert))` path.
- **New permission: `android.permission.RECORD_AUDIO`** (the only one). Needed for the optional
  "record custom prompts" half; requested at runtime only when the user starts recording, audio is
  written to app-private storage (`filesDir/voice-prompts`) and never leaves the device. Declared in
  `android/libs/voice/src/main/AndroidManifest.xml` and allowlisted in `app/build.gradle`
  `allowedPermissions` (remove both together if the recording half is dropped).
- Wiring: `settings.gradle` (`include ':libs:voice'`), `app/build.gradle`
  (`implementation project(':libs:voice')`), `libs/hazards/build.gradle`
  (`implementation project(':libs:voice')`).
- Verify (build log, 2026-10-13):
  `cd android && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./gradlew \
   :libs:voice:testDebugUnitTest :libs:hazards:testDebugUnitTest :app:assembleFdroidDebug -Parm64 --console=plain`
  → BUILD SUCCESSFUL; `:libs:voice` 24 tests (0 failures: 8 profile, 5 catalog, 7 recording,
  4 resolver); `:libs:hazards` 42 tests (0 failures, unchanged); `checkFdroidDebugApkPermissions`
  passed with `RECORD_AUDIO` present in the merged manifest.
- APK: `android/app/build/outputs/apk/fdroid/debug/ScarHazardMaps-26101321-fdroid-debug.apk`.
- **Not in this wave (UI affordance)** — the settings screen to browse and pick a voice and to
  record/delete prompts is a follow-up child (`VoiceInstructionsSettingsFragment` + new
  `prefs_*`). The offline logic it will drive is complete and tested here.
- **Device QA pending** (Rafiki): custom-prompts off → unchanged TTS alerts; record a prompt for one
  hazard kind, enable custom prompts → that alert plays the recording; delete → TTS again; mic only
  prompts on the record tap.

## SCA-149 wave 4 — nearby fuel stations + SOS providers (open-data client)

- Thin layer: `android/libs/nearby` (`app.scarpirates.nearby`) — store
  (`nearby.db`, `places` table), snapshot loader, query rules, `NearbyMapLayer`
  (viewport-driven, mirrors `HazardMapLayer`), settings, bootstrap.
- Native overlay: `libs/map/nearby_mark.{hpp,cpp}` + `UserMark::Type::NEARBY`;
  JNI `Framework.nativeSetNearbyMarks(...)` in
  `android/sdk/src/main/cpp/app/organicmaps/sdk/nearby/NearbyMarksJni.cpp`.
- UI: `NearbyFuelActivity`/`NearbyFuelFragment` (distance/price sort) and
  `SosProvidersActivity`/`SosProvidersFragment`; one map FAB (`nearby_fab`)
  opens a two-item chooser. No new permissions.
- Offline seed: `android/libs/nearby/qa/make_snapshot.py` writes the bundled
  `android/app/src/main/assets/nearby/spain.places` (contract v1, gzip JSONL).
  Replace it with the backend export (`hazard-service/export_places.py`,
  `GET /places/region`) once Shenzi imports the real open-data set.
- Verify (build log, 2026-10-13):
  `cd android && ./gradlew :libs:nearby:testDebugUnitTest :app:assembleFdroidDebug -Parm64 --console=plain`
  → BUILD SUCCESSFUL; `:libs:nearby` 18 tests (0 failures);
  `checkFdroidDebugApkPermissions` passed (no new permissions).
- APK: `android/app/build/outputs/apk/fdroid/debug/ScarHazardMaps-26101322-fdroid-debug.apk`.
- **Device QA pending** (Rafiki): fuel/SOS pins show offline; FAB chooser opens
  both lists; distance/price sort; "No price" rows; no network needed.

## SCA-171 — DownloadResourcesActivity startup ANR: environment-only (debug multi-dex under ARM translation)

- Repro on x86_64 emulator (API 36) with the **arm64** debug APK:
  `am start -W -n app.scarpirates.hazardmaps.debug/app.organicmaps.DownloadResourcesActivity`
  → `data_app_anr` with subject `Input dispatching timed out ... Waited 5000ms
  for FocusEvent(hasFocus=true)`. The `app.organicmaps.DownloadResourcesActivity`
  launcher entry is an `activity-alias` → our `SplashActivity`.
- Root cause from the ANR dump (`dumpsys dropbox --print data_app_anr`): the
  **main** thread is inside translated ARM **native** code constructing the C++
  core — `OrganicMaps.nativeInitFramework ← OrganicMaps.init(:136) ←
  MwmApplication.initOrganicMaps(:171) ← SplashActivity.init(:139)`. The native
  frame reads `/memfd:exec` = the ARM→x86 translation layer. `SplashActivity.java`,
  `OrganicMaps.java` and (minus the hazard/nearby bootstrap) `MwmApplication.java`
  are byte-identical to `upstream/master` — no fork code involved.
- Decisive A/B, same emulator, permissions pre-granted, 3 cold launches each:

  | build type | ABI | dex | ANR | TotalTime |
  |---|---|---|---|---|
  | `fdroidDebug` | arm64 (translated) | 20 | 3/3 | 2.5–6.2 s |
  | `fdroidDebug` | x86_64 (native) | 20 | 0/3 | ~1.0 s |
  | `fdroidProfileable` (R8) | arm64 (translated) | 2 | 0/3 | 0.7–1.0 s |

- Conclusion: **environment-only**. The 20-dex *debug* APK's class-init under ARM
  translation exceeds the 5 s input-dispatch timeout; the R8 release-like build
  (2 dex) starts <1 s even translated, and a native build is fast regardless.
  No code change made. Retail arm64 hardware was not available here (all AVDs are
  x86_64), so the release build was proven clean on the emulator instead.
- Build commands used:
  - `cd android && ./gradlew :app:assembleFdroidDebug -Px86_64` → native x86_64 debug APK
  - `cd android && ./gradlew :app:assembleFdroidProfileable -Parm64 -PradarSet=own` → R8 build.
    Build type `profileable` = `initWith release` (minify+shrink), **debug-signed**
    (`signingConfigs.debug`), installs as `app.scarpirates.hazardmaps.profileable`,
    needs no `secure.properties` — the right target for release-like perf tests.

### SCA-216 (SCA-180 Rev 3 remainder): R5 Where-to cells, R10 icon swap, R2 chip palette

- R10 — utility-chrome glyphs regenerated from the vendored Material Symbols family
  (Apache-2.0; Iconify path data, 24 viewport). **No egress was used**: the path data came from
  the already-fetched local Iconify cache (`/tmp/ms.json`, `/tmp/sca54/ms.json`); RULE-EGRESS-001's
  allowlist is empty, so nothing was fetched. Swapped: `ic_check`, `ic_close`, `ic_close_rounded`,
  `ic_not_follow`+`ic_follow` (my-position states), `ic_search_my_position`, `ic_scar_parking`,
  `ic_scar_places`, `ic_category_parking`.
- R2 — report-sheet rows carry a coloured chip: glyph tinted with `scar_report_*`, chip fill with
  the (redefined) low-alpha `scar_report_chip_*`. New plate-free type glyphs `ic_scar_type_*`
  (the `scar_hazard_*` glyph-on-plate drawables stay for the map/legend — using them in a menu row
  renders an identical grey disc, which was the design defect Kiara flagged). "Send report" is a
  filled Blue500 pill (`bg_scar_primary_action` + `MenuBottomSheetItem.primary`).
- R5 — `scar_search_quick_cells` (Home / Work / Add a stop) above the search CATEGORIES list;
  `SearchCategoriesFragment` → `MwmActivity.onSearchQuickCell{Home,Work,AddStop}`. The search field
  hint is now "Where to?" (`scar_where_to`).
- R8 residual — the clickable hazard capsule carries a content description (default + live status).
- Verify: `cd android && ./gradlew :app:assembleFdroidDebug :app:testFdroidDebugUnitTest -Parm64`
  → BUILD SUCCESSFUL (checkFdroidDebugApkPermissions passes).
  APK: `android/app/build/outputs/apk/fdroid/debug/ScarHazardMaps-26101406-fdroid-debug.apk`.
- On-device QA on `emulator-5554` (blue-light filter OFF), targets from `uiautomator` bounds (no
  blind taps): map home shows the sole saturated disc; report L1 shows four *distinct* category
  glyphs (blue camera / blue police shield / orange crash / red jam) on tinted chips; confirm step
  shows the Blue500 "Send report" pill + secondary "Cancel"; search CATEGORIES shows Home (house) /
  Work (briefcase) / Add a stop (pin+) cells; capsule content-desc = "Mobile speed cameras · 561 m".
- Commits (local, board decision): `744ce9b48b` (R10), `65cae91a16` (R2 chips), `d7ed36d7f8`
  (R5 + wiring + a11y).

### SCA-217: R5 "Where to?" hint was clobbered at runtime

- The XML hint (`@string/scar_where_to`) was correct, but `SearchFragment.updatePickerRows()`
  ended with `mToolbarController.setHint(pickType == null ? R.string.search : …)`. That method
  runs from `updateFrames()` on first show and on every keystroke, and `setHint()` applies
  unconditionally to the live `EditText`, so the null-pick branch overwrote the XML hint with
  "Search". One-line fix: pass `R.string.scar_where_to` in the null branch; the
  `RoutePointLabels.pickTitle(...)` branch is untouched.
- Verify: `cd android && ./gradlew :app:assembleFdroidDebug :app:testFdroidDebugUnitTest -Parm64`
  → BUILD SUCCESSFUL (checkFdroidDebugApkPermissions passes).
  APK: `android/app/build/outputs/apk/fdroid/debug/ScarHazardMaps-26101408-fdroid-debug.apk`
  (versionCode 26101408, versionName `2026.10.14-8-FDroid-debug`).
- On-device QA on `emulator-5554` (blue-light filter OFF): opened Search via the dock
  `btn_search` bounds; `uiautomator` shows the `query` EditText with `text="Where to?"` and
  `hint="Where to?"` (screenshot evidence on SCA-217). Quick cells Home / Work / Add a stop present.
- Commit: `d736087bec` [android] SCA-217 (local; fork has no push remote, only `upstream`).

### SCA-228: Waze-parity deviations from on-device QA (SCA-225)

Five deviations fixed; all are Android-side (layout / resources / wiring), no native change.

1. **Report FAB was top-right, not bottom-right** (spec check 1) and **pinned to y=0 under the
   status bar** (40 dp) in place-card / routing modes (check 2). Root cause: the FAB was the
   *first* entry of the bottom-anchored-later rail, and `MapButtonsController.move()` lifts the
   whole right rail (`mInnerRightButtonsFrame`) up behind the place card / route sheet. Fixed by
   re-anchoring the rail to the bottom and making the report FAB its bottom-most entry (nearby /
   places / parking / my-position / zoom stack above it). Applied to all four buckets:
   `res/layout/`, `res/layout-land/`, `res/layout-h400dp/`, `res/layout-h400dp-land/`.
   (`layout-h400dp*`/`layout-land` have no Nearby FAB, so their chain is report→places→…→zoom.)
2. **Search empty state had no Home / Work / Add-a-stop quick cells** (check 4). The cells were
   inside the CATEGORIES tab (`fragment_search_categories.xml`), and the empty state opens on the
   HISTORY tab. Moved the `<include layout="@layout/scar_search_quick_cells"/>` into
   `fragment_search.xml`, inside `@id/tab_frame` above the `TabLayout` (so it shows on either tab,
   and hides with `mTabFrame` when a query is active). Wiring moved from `SearchCategoriesFragment`
   to a new `SearchFragment.setupQuickCells()`.
3. **Colour contrast** (check 4). Distance label: Blue500 `#0099FF` text on `#F2F5F8` = 2.74:1 →
   new token `@color/scar_text_accent` `#FF0059B3` (6.2:1). Active route-alternative chip:
   blue-on-purple-tint 3.44:1 → solid Purple500 `#963EFF` pill (`route_alternative_chip_bg_active`)
   with white text `@color/on_accent` (4.74:1), per the selected-route-label spec.
4. **A11y labels** (check 8): `search_icon` (search-field magnifier) got
   `contentDescription="@string/search"` (was `importantForAccessibility="no"`);
   `driving_options_btn_img` got `contentDescription="@string/driving_options_title"`.

- Verify: `cd android && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./gradlew :app:assembleFdroidDebug -Parm64`
  → **BUILD SUCCESSFUL** (~10–28 s incremental; `checkFdroidDebugApkPermissions` passes).
  APK: `android/app/build/outputs/apk/fdroid/debug/ScarHazardMaps-26101413-fdroid-debug.apk`
  (versionCode `26101413`, versionName `2026.10.14-13-FDroid-debug`). Note `versionCode` is derived
  from the last commit's date + commit count that day (`tools/unix/version.sh`), so it moves
  automatically — no manual bump.
- Artifact check (proves the *shipped* APK carries the fix, not just the source):
  `aapt2 dump xmltree --file res/layout/map_buttons_layout_regular.xml <apk>` shows
  `report_hazard_fab` with `layout_constraintBottom_toBottomOf=parent` and the other rail entries
  chained via `layout_constraintBottom_toTopOf` (no `constraintTop`); `res/layout/fragment_search.xml`
  shows the `<include>` as the first child of `@id/tab_frame`, before the `TabLayout`.
- On-device re-verification (FAB at bottom-right + ≥48 dp in place/routing, quick cells visible in
  the empty state, sampled contrast, `uiautomator` labels) belongs to QA on `RZCY12KM30W` (SCA-225 /
  SCA-224) — this heartbeat had no device.
- Commits (local; fork has no push remote, only `upstream`): `4d626a5ddc` (rail), `bb2fde31ec`
  (quick cells), `8d838acfbf` (contrast), `88e9c95080` (a11y).

### SCA-227: Android Auto on-device QA harness (Desktop Head Unit)

AA support is compiled in and shipped — nothing to toggle in Gradle. Verified on the shipped APK:
`aapt2 dump xmltree` shows `com.google.android.gms.car.application` + `androidx.car.app.minCarApiLevel`
meta-data, `CarAppService` with `category.NAVIGATION`, and a packaged `res/xml/automotive_app_desc.xml`
= `<automotiveApp><uses name="template"/></automotiveApp>` (correct for Car App Library, NOT `media`).

#### Follow-up: why a sideloaded build *vanishes* from a production car launcher

- gearhead's `CAR.VALIDATOR` approves an Android Auto car app only when the package is **installed by
  Google Play**. A sideloaded car app logs `isPackageInstalledByPlayCheck service not connected` →
  `Package DENIED; failed all other checks`, and is then **dropped from the car launcher a moment after
  connect** — hence "it appeared for a second, then disappeared"
  (`GH.LauncherApps: Creating launcher apps with filters: [IGNORE_CACHE]` re-validates at connect).
- Our declarations are fine: the app is never in the `Uses for TEMPLATE not defined` denials; it sits in
  the *same* denial bucket as stock `app.organicmaps` (both sideloaded, both denied). The AA
  **Developer settings → Unknown sources** toggle did not change the verdict on this AA build.
- **Disproved workaround:** spoofing the install source (`adb install -r -i com.android.vending <apk>`,
  which does set `installerPackageName=com.android.vending`) does **not** help — the package is still
  `Package DENIED; failed all other checks`. The Play check is a real GMS verification
  (`isPackageInstalledByPlayCheck`), not an install-source lookup, and the AA **Unknown sources**
  developer toggle does not change it either.
- Only path for a production head unit: publish to Google Play (**internal app sharing** or an internal
  testing track is enough) with the **Android Auto form factor** enabled, and install from Play.
  The DHU (developer head unit) remains the only place a sideloaded car app will render.

- A **sideloaded** build appears in the AA launcher only when the AA app's Developer settings →
  **Unknown sources** is ON. Exact labels pulled from the shipped gearhead APK (17.8.663874):
  "You're %N step(s) away from developer mode.", "Developer mode enabled…", "Developer settings",
  "Unknown sources", "Start head unit server".
- DHU on this box (all no-sudo, like the optipng trick):
  1. `$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "extras;google;auto"`
     → `$ANDROID_HOME/extras/google/auto/desktop-head-unit`.
  2. DHU needs `libc++.so.1`, `libc++abi.so.1`, `libunwind.so.1`. Extract from debs into
     `~/.local/dhu-libs`: `apt-get download libc++1-18 libc++abi1-18 libunwind8`, `dpkg-deb -x`,
     copy `root/usr/lib/llvm-18/lib/libc++.so.1.0` + `libc++abi.so.1.0` + `libunwind.so.8.0.1` flat
     with `.so.1` symlinks.
  3. **TRAP — DHU exits instantly (exit 0) right after "connected." when its stdin is at EOF.**
     strace shows `read(0,"",1)=0` → `exit_group(0)`. Keep stdin open: `sleep 100000 | desktop-head-unit …`.
  4. **Use the USB accessory transport** (`--usb=<serial>`), not the adb-forward/TCP-5277 path.
     Over TCP the phone accepted the socket but never started the session ("Waiting for phone…");
     over USB it completed the handshake ("Phone reported protocol version 1.7", TLSv1.2, "Verify
     returned: ok") and rendered the car screen. USB mode drops adb (AOA accessory mode);
     `adb kill-server && adb start-server` restores it.
  5. Screenshot the DHU window (no ImageMagick): `ffmpeg -f x11grab -window_id <id> -i :0 -frames:v 1 f.png`;
     drive it with `xdotool` (extracted to `~/.local/bin`). `DISPLAY=:0` on this box.
- Status: DHU connects and renders "Connected to Yassine's S25"; the session then waits on the phone
  ("When safe, check your phone to start Android Auto"). Still to capture: the app in the AA launcher grid.

## Route-planning C++ (libs/routing) — build and unit tests

Android build of the routing core (fastest proof that a C++ route change compiles, no extra deps):

```bash
cd android && ./gradlew :app:assembleFdroidDebug -Parm64 --console=plain
```

Desktop C++ unit tests use CMake + ctest and need **Qt6 >= 6.4 including Widgets**, even with
`-DSKIP_QT_GUI=ON`: `CMakeLists.txt:167` calls `find_package(Qt6 ... Widgets)` whenever
`BUILD_TESTING=ON`. Qt6 is NOT installed on this box — without it configure dies with
`Could not find a package configuration file provided by "Qt6"`. Fix (needs sudo; mirrors CI's
dependency list in `.github/workflows/build-cmake.yaml`):

```bash
sudo apt-get install -y qt6-base-dev qt6-positioning-dev libqt6svg6-dev \
                        libgl1-mesa-dev libglvnd-dev ninja-build build-essential clang-19 cmake
```

Then:

```bash
cd organicmaps
cmake --preset debug -B build-kion -DBUILD_TESTING=ON     # own build dir per agent, see AGENTS.md
cmake --build build-kion --target routing_tests -j"$(nproc)"
ctest --test-dir build-kion -R '^routing_tests$' --output-on-failure
# or: ./build-kion/routing_tests --filter='DistanceBiased|RouteOptimization'
```

- Test binaries land in the **build root** (`CMAKE_RUNTIME_OUTPUT_DIRECTORY` =
  `${CMAKE_CURRENT_BINARY_DIR}`), not under `libs/routing/...`.
- `build/` in the repo root is stale: its `CMakeCache.txt` points at `CMAKE_HOME_DIRECTORY=/src`
  (configured in another container). Always use a fresh `-B build-<name>`.
- Relevant suites: `edge_estimator_tests.cpp` (DistanceBiased strategy + heuristic admissibility),
  `routing_options_tests.cpp` (avoid mask + `RouteOptimizationEnabled` persistence),
  `route_weight_tests.cpp`, `astar_algorithm_test.cpp`, `route_tests.cpp`,
  `routing_session_test.cpp` (needs map data).
- **Drive styles + random drive (SCA-306):** `libs/routing/drive_style/` (drive_style,
  scenic_classifier, round_trip_planner) is a self-contained package holding the Fun/Relaxing weight
  bias and the round-trip loop planner. The only core edits are additive trait hooks in
  `geometry.hpp` (scenic mask from OSM types, curviness/climb from geometry) and `edge_estimator.hpp`
  (`SetDriveStyle`), plus the Car extra-route block in `index_router.cpp`. Fun/Relaxing show up as
  ordinary route alternatives because `Framework.nativeGetRouteAlternatives` already surfaces every
  `RoutesResult.m_routes` entry. Run just these:
  ```bash
  cmake --build build-banzai --target routing_tests -j"$(nproc)"
  ./build-banzai/routing_tests --filter='DriveStyle|RoundTrip'
  ```

### SCA-309: Android UI — drive-style surfacing + round-trip "Random Drive" screen

Wires the engine half (SCA-306, `libs/routing/drive_style/`) into the Android app.

- **JNI wrapper** for `routing::drivestyle::BuildRoundTrip`:
  `android/sdk/src/main/cpp/app/organicmaps/sdk/routing/DriveStyleJni.{hpp,cpp}` (added to
  `sdk/src/main/cpp/CMakeLists.txt`), registered by symbol name as
  `Java_app_organicmaps_sdk_Framework_nativeBuildRoundTrip` and declared in `Framework.java`.
  Signature: `double[] nativeBuildRoundTrip(startLat, startLon, style, targetDistanceM, viaCount, seed)`
  with a flattened result `[approxLoopLengthM, lat0, lon0, lat1, lon1, ...]`; an invalid request
  yields `[0.0]`.
- **Thin module `android/libs/drive`** (package `app.scarpirates.drive`, an `api project(':sdk')`
  module like `libs/parking`): `DriveStyle` (native ordinals 1 = Fun, 2 = Relaxing), `LatLon`,
  `RoundTripPlan.fromNative(...)` (pure parser), and `RandomDrive` (duration → target distance at a
  nominal 60 km/h, then the planner call). Pure logic is JVM-tested.
- **Screen** = two-step bottom sheet in `MwmActivity` (the existing `MenuBottomSheet` pattern, like the
  hazard-report flow): a **"Random drive"** row in the main menu → style chooser (Fun / Relaxing) →
  duration chooser (15/30/45/60 min) → `startRandomDrive(...)`. It builds the loop through the
  **ordinary router**: `RoutingController.prepare(start, finish, Router.Vehicle)` then `addStop(via)`
  for each planner via-point, so routing prefs (tolls/highways/eco/vehicle) and offline behaviour are
  preserved by the engine; `prepare()` does not itself build, so the first build already has the loop
  closed (start == finish coordinates — no zero-length build).
- **Drive-style surfacing needs no app change**: Fun/Relaxing already arrive as ordinary route
  alternatives (`nativeGetRouteAlternatives` reads every `RoutesResult.m_routes` entry).
- Verify:
  ```bash
  cd android && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./gradlew \
    :libs:drive:testDebugUnitTest -Parm64 --console=plain          # 6 JVM tests green
  cd android && ./gradlew :app:assembleFdroidDebug -Parm64 --console=plain   # BUILD SUCCESSFUL
  ```
  Confirmed `Java_app_organicmaps_sdk_Framework_nativeBuildRoundTrip` is a defined symbol in the
  packaged `lib/arm64-v8a/liborganicmaps.so` (`nm -D`).
- APK (SCA-309): `android/app/build/outputs/apk/fdroid/debug/ScarHazardMaps-26110402-fdroid-debug.apk`
  (119 MB, arm64; debug-signed, sideload-only). **No device attached to this box** (`adb devices`
  empty) — on-device verification of the loop + the alternative-surfacing rides with SCA-310 (QA).

/usr/bin/bash: line 7: /tmp/paperclip-run-sca-309-439ee3c8-392-4bh1Cp/hermes-cwd-d64765a06350.txt: No such file or directory

## Radar follow-ups and faster route calculation (2026-12-21, versionCode 26122115)

Version: `tools/unix/version.sh` derives it from git, so this commit makes it
**versionCode 26122115, versionName `2026.12.21-15`** (`-FDroid-debug` / `-FDroid-profileable`
suffixes per variant). APK: `ScarHazardMaps-26122115-fdroid-debug.apk` (x86_64).

- **Danger zones** (France) and **surveillance cameras** (traffic CCTV, ALPR) are their own
  `HazardType`s (`DANGER_ZONE`, `SURVEILLANCE_CAMERA`; native `HazardMark::Type` 11 and 12, Java
  ordinals in `HazardLayerController.ordinalFor`). Glyphs `scar-hazard-danger_zone` /
  `scar-hazard-surveillance` were packed into the atlases with `tools/python/scar_hazard_glyphs.py`
  (no Qt here for `skin_generator_tool`); SVG sources sit beside the other scar glyphs.
  Surveillance alerts are opt-in: `HazardSettings.isAlertEnabled`, key `hazards_surveillance_alerts`.
- **Public bundle server**: `hazards_public_url` (Settings > Hazards). Region bundles are fetched
  from it first, then the LAN URL (`FallbackRegionBundleApi`); neither set = local data only.
- **Route calculation**: one car request runs five searches (active, alternative, fuel, fun,
  relaxing). They now share one world graph and the checkpoint snapping (`IndexRouter::RequestCache`),
  which used to be rebuilt per search. Profileable x86_64 build on the shared emulator, warm app,
  Community of Madrid map, two runs each (seconds, request start to "Route found"):

  | route | before | after |
  |---|---|---|
  | short, Sol -> Bernabeu, 5.6 km | 6.4 / 6.5 | 1.9 / 2.5 |
  | medium, Sol -> Alcala de Henares, 34 km | 16.1 / 9.7 | 10.1 / 7.6 |
  | long, Somosierra -> Aranjuez, 160 km | 25.9 / 24.7 | 32.1 / 21.3 |

  The emulator renders in software, so single runs swing by several seconds; compare runs, not
  absolutes. Where the time went before: graph loads 0.3-2.5 s per search, start/finish snapping up
  to 1.5 s per search, the A* searches themselves 0.05-0.3 s (short) to 3-6.5 s each (long). The
  added turn penalty is about 1% of routing-thread CPU (simpleperf). Debug native code is about 3x
  slower than these release numbers.
- Around a route: closure snapping is cached per position (it ran on the UI thread every minute),
  the closure feed queries closures only, location fixes read the route's point count instead of
  copying the polyline, and the on-route radar filter uses a segment grid (350 km route, 4000
  hazards: 2 s -> 16 ms, same hazards kept; `HazardRouteIndexTest`).
- R8: the `Framework$ViewportChangedListener` keep rule (`app/proguard-rules.pro`) makes the
  optimized build usable; the profileable build above ran through all routes without a crash.

## Morocco trip: offline trip pack, Catalan sections, Moroccan radar sections (2026-12-22, versionCode 26122203)

**versionCode 26122203, versionName `2026.12.22-3`** (from git, one commit on top of the merge of
`feat/places-and-road-colours-20261221`). APK: `ScarHazardMaps-26122203-fdroid-debug.apk` (x86_64).

- **Trip pack** `app/src/radarsOwn/assets/hazards/trip-es-ma.hazards` (gzip JSON Lines, region-bundle
  format, ~200 KB, 8,051 rows), built by the backend's `trip_pack.py` from `hazards.db`: mainland
  Spain (+ Portugal, Andorra OSM rows inside the box) and northern Morocco, no French row.
  `TripPack.applyAsync` applies it once per pack build (`server_time`) as region bundle
  `trip-es-ma`, on its own thread; later region bundles / live feeds update the same ids.
  Rebuild: `python3 trip_pack.py --db hazards.db --osm-sections <overpass json> --out <asset>`.
- Contents: DGT radars (714, 45 tramo lines), DGT INVIVE watched sections (1,267, shown as
  mobile-control zones), Catalan SCT radars (226, 27 average-speed sections with entry->exit lines),
  OpenStreetMap cameras/ALPR/CCTV, and Morocco: 79 OSM cameras + 16 `danger_zone` rows for the 8
  motorway sections that carry a fixed radar per Bulletin officiel n° 7052 (arrêté 3885.21).
- OSM relation lines: only `average_speed` / `section_control` relations give a line now (app
  `OverpassSource` and backend `import_osm`); maxspeed relations used to show as red sections.
- Overpass: third mirror `maps.mail.ru` (both others were down on 2026-12-22).
- Merge notes: route filter keeps the native batch, the segment index is the no-native fallback;
  icons via `HazardIcons`; atlases = theirs + 2 glyphs re-packed with `scar_hazard_glyphs.py`.
- Tests: `TripPackTest` reads the shipped asset offline (route sections A-7 Lorca / San Roque,
  27 SCT lines, INVIVE, 16 Moroccan rows); `:libs:hazards:testDebugUnitTest` 126 tests pass.

## False OSM section lines fixed (2026-12-22, versionCode 26122207)

- A route on Av. Riera Blanca (Barcelona) painted red sections that do not exist. The lines came
  from the trip pack: OSM average_speed relation 18345478 is a camera network (3 'from', 1 'to',
  4 devices), and its first 'from' was paired with its first 'to'. Now an OSM relation gives a
  line only with exactly one 'from' and one 'to' (`OverpassSource`, backend `import_osm`,
  `trip_pack.py`): 500 OSM section lines remain in the pack (A-7 San Roque included).
- The store upsert already replaces the whole payload, so an incoming row decides the line.
- Store schema v3 (`HazardStore.DB_VERSION`): one-time `clearOsmLines` drops the line of every
  `osm-*` row (rows and reports stay); the rebuilt trip pack (new `server_time`) then puts the
  real sections back. Tests: `StaleLinesTest` (migration, overwrite, San Roque kept), `TripPackTest`.

## DGT INVIVE watched zones as zones (2026-12-22, versionCode 26122214)

- `WatchedZone` (libs/hazards): an INVIVE row is `MOBILE_CAMERA` with a `line` (zone end to end,
  a straight chord from DGT), `road` (e.g. "N-340"), lat/lon = midpoint. A band-drawing layer has
  what it needs in `WatchedZone.isZone / ends / lengthM` and `road`; nothing paints it yet.
- Alerts (`HazardAlertEngine.zoneAlert`): one warning on approach to whichever end lies ahead
  (mobile-camera lead distance), never at the midpoint or exit; re-arms only once clear of the
  whole zone. Spoken: "Watched zone for mobile radar, helicopter or drone, N kilometers, starting
  M meters ahead". `HazardFix.road` (route following info's current street) gates it: a zone on
  another referenced road (N-340 zone, driving the AP-7) stays quiet; unknown road -> warns.
- Route filter: both zone ends go into the same native/Kotlin batch as extra points; a zone is
  on the route when both ends lie within 150 m of it. No native (Rust) change needed. The route
  polyline carries no road references, so an N-340 zone whose ends touch the AP-7 route still
  shows on the map; only the alert is gated by road.
- Tests: `WatchedZoneTest` (entry from both ends, no midpoint/exit repeat, re-arm on next pass,
  parallel road, bendy road kept, one-end side road dropped, index vs plain scan, real zone 355).

## Lufop Morocco cameras in the trip pack (2026-12-22, versionCode 26122222)

- 100 Morocco fixed cameras read from Lufop's public pages (`hazard-service/data/lufop_ma_fixed_2026-12-22.csv`,
  ODbL 1.0, attribution "Data: Lufop.net and OpenStreetMap contributors, ODbL 1.0"). The Lufop API
  key is not used and is not in the repo or the APK (its free plan only serves FR/BE/CH).
- Checked: all inside Morocco and within 42 m of a road (OSRM nearest). `trip_pack.lufop_rows`
  drops points within 60 m of a camera already in the pack (37, OSM) and the older of two Lufop
  points within 60 m (3); 60 added as `fixed_camera`, source `lufop`, no line/heading/speed,
  `road` = "<road>, <commune>", created_at = Lufop update date. New pack `server_time`, so
  phones re-apply it. Settings > Hazards lists the radar data sources and licences.
- On the Tanger Med -> Rabat route: A5 km 82 (Dghaliyène), A5 km 191 (two, Khennache Al Bahria),
  Salé Av. Hassan II km 280 new; RN6 Salé km 274/277 were already in the pack (OSM).
- Tests: backend `test_trip_pack.py`; app `TripPackTest` (60 Lufop rows, none with a line).

## Trip pack: all of Spain and Morocco only (2026-12-22, versionCode 26122223)

- The bundled pack now holds exactly Spain (mainland, Balearic and Canary Islands, Ceuta, Melilla)
  and the whole of Morocco (incl. Western Sahara); every other country stays on the backend.
  Rows are kept when inside the Spain/Morocco map-region borders, with 500 m tolerance for the
  simplified coast and borders (`trip_pack.in_es_ma`); Portugal, Andorra, Gibraltar, France and
  Algeria rows that the old boxes caught are gone.
- Added from the OpenStreetMap world extract of 2026-12-22 (`hazard-service/import_world_osm.py`):
  all 181 Moroccan cameras (was 79, northern box only) and 77 Spanish cameras the backend lacked;
  red-light-only cameras are `red_light_camera` (130 in Spain), which do not warn as speed cameras.
- Lufop: 37 of the 100 remain; with all of Morocco loaded, 60 are the same spot as an
  OpenStreetMap camera (within 60 m) and 3 are twins.
- Pack 7,879 rows, 196 KB (was 8,111 rows, 202 KB). Tests: `TripPackTest` (Spain incl. islands,
  no neighbour rows, all of Morocco, Lufop dedupe), backend `test_trip_pack_asset.py` (every row
  in Spain or Morocco within 500 m, no French position).

## Two radar sets (2026-12-31)

- `-PradarSet=own` (app/src/radarsOwn): every source, for the owner's phone only. `-PradarSet=sellable`
  (app/src/radarsSellable): only sources that may be sold and passed on under the ODbL. Release, beta and profileable
  builds stop without the property; debug builds take `own`.
- The sellable set is made by `hazard-service/sellable.py` (which source is in it and why: `sellable.py sources`).
  7,153 rows instead of 7,236: no Catalan (226), Lufop (37) or Mapillary (3) rows; instead 150 OpenStreetMap cameras
  the Catalan rows had replaced, and 33 streets of the Moroccan decree's annex 1 (`ma-bo7052-street-<row>`).
- Those streets warn only a driver on the street and going along it when there is no route (`WatchedZone.isTownStreet`),
  and a published camera on the street does not silence them: the list allows checks on the whole street.
- "Get open radar data directly" (off by default) still lets a phone fetch the Catalan list from its publisher, in both
  sets: its licence allows reuse, also commercial, and nothing is passed on. The phone no longer uploads that list.
