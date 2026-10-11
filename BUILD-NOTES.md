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
