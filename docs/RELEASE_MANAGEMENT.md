# Release Management

## Apple App Store

### Upload metadata and screenshots to the App Store

Use [GitHub Actions](../.github/workflows/ios-release.yaml).

### Check metadata

Use [GitHub Actions](../.github/workflows/ios-check-metadata.yaml).

Local check:

```bash
./tools/python/check_store_metadata.py ios
```

### Downloading screenshots from the App Store

Get xcode/keys/appstore.json - App Store API Key.

Get screenshots/ - a repository with screenshots.

Download metadata:

```bash
cd xcode
./fastlane download_metadata
```

Download screenshots:

```bash
cd xcode
./fastlane download_screenshots
```

## Google Play

### Upload metadata and screenshots to Google Play

Use [GitHub Actions](../.github/workflows/android-release-metadata.yaml).

### Uploading a new version to Google Play

Use [GitHub Actions](../.github/workflows/android-release.yaml).

Promote version to "Production" manually in Google Play Console.

### Decoding logs and stack traces from Google Play builds

The Google Play build is optimized by R8 to meet the Play Console [optimization requirements](https://support.google.com/googleplay/android-developer/answer/17492799). Organic Maps class and method names stay readable, but source file names, line numbers and third-party names can be decoded only with the `mapping.txt` of the exact build. Other flavors (web, F-Droid, Huawei) are not optimized and need no mapping.

Crashes and ANRs in Google Play Console are decoded automatically, the mapping is bundled into the aab. To decode stack traces in logs attached by users:

1. Take the build id from the source file name in the stack trace: `r8-map-id-<id>`.
2. Download the `OrganicMaps-<version code>-google-release-mapping.txt` artifact (a zip with `mapping.txt`) of the release [GitHub Actions](../.github/workflows/android-release.yaml) run. Artifacts expire after the repository retention period (90 days at most). The `# pg_map_id:` header of the mapping must match the build id.
3. Run `retrace` from the Android SDK command-line tools:

   ```bash
   $ANDROID_HOME/cmdline-tools/latest/bin/retrace mapping.txt logcat.txt
   ```

`retrace` decodes only stack traces. The `file:line method()` prefix that the logger adds to messages has no class name, so in these builds only its method name is meaningful (it can be the enclosing method if R8 inlined the caller).

### Uploading a new version to Huawei AppGallery

Use [GitHub Actions](../.github/workflows/android-release.yaml).

### Checking metadata

Use [GitHub Actions](../.github/workflows/android-check-metadata.yaml).

Checking locally:

```bash
./tools/python/check_store_metadata.py android
```

### Downloading metadata and screenshots from Google Play

Get `android/google-play.json` - Google Play API Key.

Get `screenshots/` - a repository with screenshots.

Download metadata:

```bash
./tools/android/download_googleplay_metadata.sh
```
