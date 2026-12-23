# Flutter TV prototype — task 193

The current HTTP configuration and the tv36x64 harness runs are documented in
[task 193b](#7-shared-http-fixture-and-harness--task-193b). Sections 1–6 record the earlier bundled-fixture experiment.

## 1. SDK — 2026-12-18

Installed the official Linux stable archive from the Flutter release index into `$HOME/sdk/flutter`.
`flutter --version` exited 0. Flutter 3.50.3 stable, framework `493b58a7f9`, engine `9512202666` (`c2f14115add05f48beb96e5b5fbd13086b6e8dd7`), Dart 3.14.3, DevTools 2.61.0. JDK 21.0.13.1.

Next step is the three fixture-backed screens and frame markers.

## 2. Flutter screens — 2026-12-18

Home, details and the transparent player overlay live in `lib/`. Home uses lazy keyed slivers and lists, a row/column D-pad policy, 48 MiB decoded image-cache budget, per-row and hero repaint boundaries, and frame-committed focus markers. The Russian details actions use the single local clip for both Смотреть and Трейлер; Избранное lives in memory for this session.

Temporary fixture prepared via `./prepare-assets.sh /tmp/plasma193-fixture/fixture/out` (exit 0). The untracked fixture was generated with Python/Pillow and ffmpeg in 23.709 s. The same helper defaults to the shared `../fixture/out` path.

`flutter pub get` exited 0. All hosted dependencies are SDK transitive and carry a LICENSE: characters 1.4.1, collection 1.19.1, listen 1.0.1, material_color_utilities 0.13.0, meta 1.19.0 and vector_math 2.4.4. Inter is taken from Plasma’s OFL-licensed fonts. The SDK Material library is pinned with Flutter and uses its bundled icon font.

`flutter analyze` exited 0 in 2.971 s, “No issues found”. The first run identified SDK deprecations. Switched to `scrollCacheExtent` and retained the bundled Material library via four local analyzer suppressions.

Next step is the native surface, method channel and Media3 lifecycle.

## 3. Android video host — 2026-12-18

FlutterActivity uses a transparent Flutter surface over a sibling Android SurfaceView. Media3 ExoPlayer 1.11.1 (Apache-2.0) owns playback into that sibling. A MethodChannel implements play, pause, relative seek in milliseconds, stop, position, duration and markers. Player readiness waits for the Media3 first-frame callback and a Flutter post-frame callback. Releasing the player clears the video surface and hides it.

The standalone Android build uses AGP 9.5.1, Gradle 9.9.1, SDK 36 and minSdk 28. Gradle installed NDK 28.2.13676358. The initial unflavored release build exited 0. Its timing and the flavored outputs are below.

Next step is the pair of renderer flavors and package comparisons.

## 4. APK flavors — 2026-12-18

From this directory, run `./prepare-assets.sh` after task 192 has generated the shared fixture. Then use `flutter build apk --release --flavor skia --target-platform android-arm,android-arm64` and repeat with `--flavor impeller`. Outputs are under `build/app/outputs/flutter-apk/`.

Initial build self-check: unflavored ABI-split release exited 0 (156.529 s). Skia release exited 0 (39.241 s, 193608886 bytes). Impeller release exited 0 (32.712 s, 193608882 bytes). Flutter warned about the Kotlin version bundled by AGP. Native Java compilation noted use of Android’s legacy immersive flags for API 28. Release uses R8 and the Android debug certificate.

The APKs target API 36 with minSdk 28. The activity component is `<applicationId>/app.plasmatv.proto.flutter.MainActivity`. The manifest flag is a renderer request. The installed SDK’s `flutter_main.cc` sets `kMinimumAndroidApiLevelForImpeller = 29`, so API 28 would use Skia OpenGL even if an ABI-compatible installation were available.

## 5. Smoke check and handoff — 2026-12-18

The temporary fixture was validated locally for 8 × 40 items, title cadence, 300–400-character overviews, 320 baseline JPEG posters at 342 × 513 and 40 JPEG backdrops at 1280 × 720. Poster sizes are 61,880–68,372 bytes. `ffprobe` reported H.264 High at 1920 × 1080, 24000/1001 fps, 8,044,972 bps, and AAC stereo at 48 kHz. Duration was 120.000 s. The build helper stages a fresh copy to avoid packing stale assets when switching to the canonical fixture.

`flutter analyze` exited 0 (3.218 s), “No issues found”. The temporary host project at `/tmp/plasma193-host` ran `flutter test --reporter expanded` with a mocked platform channel. Both widget tests passed, exit 0 (3.081 s). They covered initial `FOCUS` and `READY home`, navigation to the last poster and row, rail entry and exit, remembered columns, details and player markers, seeks in both directions, track panel, timed overlay dismissal, Back and the long overview on a short viewport. This pass also checked the changes that discard stale hero requests and let D-pad reach the overview when title wrapping consumes vertical space.

`adb devices -l` preceded launch. I started only `tv28` using `emulator -avd tv28 -port 5580 -no-window -no-audio -no-snapshot -gpu swiftshader_indirect` (Android Emulator 37.2.13.0). `adb -s emulator-5580 emu avd name` identified `tv28`; Android reported API 28, ABI `x86`, native bridge `0`.

| Final release build | Exit | Wall | APK bytes |
| --- | ---: | ---: | ---: |
| `flutter build apk --release --flavor skia --target-platform android-arm,android-arm64` | 0 | 13.201 s | 185,051,386 |
| `flutter build apk --release --flavor impeller --target-platform android-arm,android-arm64` | 0 | 11.911 s | 185,051,382 |

Android Build Tools 36.0.0 verified both APKs with `aapt dump badging`, `aapt dump xmltree … AndroidManifest.xml`, `aapt2 dump resources` and `apksigner verify --print-certs`. Both contain only `armeabi-v7a` and `arm64-v8a`, use Android Debug signing, have R8 mapping outputs and have no `INTERNET` permission. Manifest flags are false for Skia and true for Impeller. Comparing the SHA-256 of each APK ZIP entry showed differences confined to the manifest and resource table. The resource dumps matched after normalizing the application ID. The check and install attempts took 7.242 s overall and were run with `bash /tmp/plasma193-check-apks.sh` (exit 0 for the checks, with the individual install failures recorded below).

- `adb -s emulator-5580 install -r build/app/outputs/flutter-apk/app-skia-release.apk` → exit 1 in 1.025 s, `INSTALL_FAILED_NO_MATCHING_ABIS` (res=-113).
- `adb -s emulator-5580 install -r build/app/outputs/flutter-apk/app-impeller-release.apk` → exit 1 in 5.003 s, same Android error.
- `adb -s emulator-5580 emu kill` → exit 0. The worker did not access another emulator or a physical TV.

The failed installs blocked on-device markers, D-pad and Back, surface blending, playback, and the three requested screenshots. The measurement harness and canonical fixture were absent from main at the end of this check, so the smoke attempt was manual and there are no `measure.py --runs 2` results. Target-TV measurements, decoder behavior, HDR/DV/AFR and tunneling → A02, not verified.

Next step: stage task 192’s shared fixture, rebuild both variants, and arrange an ARM-compatible Android TV test target on API 29+ to verify both renderers. Confirm the runtime backend and visible video before taking screenshots and running the two-run harness. `tv28` in its current 32-bit x86 configuration cannot supply this check.

Final repository checks on 2026-12-18: `git diff --check` exited 0. `python3 tools/check-privacy.py` exited 0 in 4.369 s with `privacy: 0 hits`. Changes are confined to this prototype directory.

## 6. x86_64 emulator follow-up — 2026-12-18

The SDK repository lists API 34 Android TV and Google TV images for x86 and ARM64. Both requested `sdkmanager` installs, `system-images;android-34;android-tv;x86_64` and `system-images;android-34;google_atv;x86_64`, printed `Package … not found` despite returning exit 0 (1.759 s and 1.763 s). The first listed Android TV x86_64 image is `system-images;android-36;android-tv;x86_64`, revision 4.

Both flavors now include x86_64 alongside the two ARM ABIs. The build command is `flutter build apk --release --flavor <skia|impeller> --target-platform android-arm,android-arm64,android-x64`. `flutter analyze` exited 0 (2.301 s), “No issues found”.

Skia built with exit 0 in 39.222 s (201,151,854 bytes). Impeller built with exit 0 in 24.978 s (201,151,850 bytes). Build Tools 36.0.0 verified all three ABIs, Android Debug signing, and the two manifest flags. APK entry SHA-256 differences were confined to the manifest and resource table, with identical resource dumps after normalizing the application ID. Packaging verification exited 0 in 1.202 s.

The coordinator approved API 36. `sdkmanager 'system-images;android-36;android-tv;x86_64'` installed revision 4 (exit 0, 129.592 s). `avdmanager create avd --name tv36x64 --package 'system-images;android-36;android-tv;x86_64' --device tv_1080p` created the 1920 × 1080 TV profile at 320 dpi. `adb devices -l` showed no running devices before launch. The worker started it with `emulator -avd tv36x64 -port 5580 -no-window -no-audio -no-snapshot -gpu swiftshader` using Emulator 37.2.13.0. ADB identified the new AVD, reported API 36 and confirmed both apps installed with `primaryCpuAbi=x86_64`.

Each `adb -s emulator-5580 install -r build/app/outputs/flutter-apk/app-<flavor>-release.apk` printed `Success` (Skia exit 0 in 7.540 s, Impeller exit 0 in 6.469 s). Each app was launched with `adb -s emulator-5580 shell am start -W -n <package>/app.plasmatv.proto.flutter.MainActivity` and checked in `dumpsys activity activities` before D-pad input. Skia logged the engine’s explicit Impeller opt-out. Impeller logged `Using the Impeller rendering backend (OpenGLES)`.

For both builds, `adb -s emulator-5580 logcat -d -v brief --pid=<pid> UIPROTO:I flutter:I AndroidRuntime:E '*:S'` showed `FOCUS r0i0`, `READY home`, `READY details r0i0`, `READY player` and `BACK home r0i0`. Manual D-pad actions also opened and dismissed the rail, paused the player with OK, showed the two-track panel, and moved the visible playback time by ten seconds in both directions from the focused progress bar. The idle overlay disappeared after four seconds and returned on D-pad input. Back from the player restored the details actions with «Смотреть» focused. A second Back restored the original card.

Screenshots were captured with `adb -s emulator-5580 exec-out screencap -p` in [the dated results directory](../results/2026-12-18-tv36x64-flutter-smoke/). The six PNGs cover home, details and player for both variants. The test pattern changed between captures one second apart in both variants, with the Flutter controls visible over video. `dumpsys SurfaceFlinger --list` during Impeller playback showed two sibling SurfaceViews at relative z=1 and z=-2. On the initial home screen the viewport clips the bottom of the first poster row, including the bottom edge of its focus outline. The header, side and top focus ring, and full details overview were visible.

The same manual scroll sequence ran in each foreground app at roughly 120 ms per key (Skia exit 0 in 15.345 s, Impeller exit 0 in 15.088 s). It reached `FOCUS r7i20`, returned to `FOCUS r0i39`, and confirmed `READY details r0i39` and `BACK home r0i39`. A separate playback pass sent D-pad Down every two seconds for 30 seconds. Both captures still showed moving test video with the overlay active at 0:30 (Skia exit 0 in 30.341 s, Impeller exit 0 in 30.382 s). SurfaceFlinger showed the same pair of sibling layers and z-order in both variants.

`adb -s emulator-5580 emu kill` exited 0 after both passes. `adb devices -l` then showed no attached devices. This run used the temporary fixture and a software-rendered AVD, with audio output disabled at launch. No physical TVs, `tv28` or `tv34` were used during the follow-up.

All six PNGs decoded as 1920 × 1080. The staged `git diff --check` and `python3 tools/check-privacy.py` passed (privacy exit 0 in 8.102 s, `privacy: 0 hits`). Task 192’s shared fixture and harness were absent from main, so automated frame, memory and lifecycle measurements remain pending. Next step is to rebuild with the shared fixture and run the harness on the authorized measurement targets. Hardware checks remain → A02.

## 7. Shared HTTP fixture and harness — task 193b

The Flutter activity supplies the launch extra `baseUrl` through its existing method channel. Flutter
loads `data.json` and resolves artwork URLs against that base. Media3 streams `video.mp4` from the same
base on the native SurfaceView. The prototype manifest allows LAN cleartext and declares `INTERNET`.
`prepare-assets.sh` stages only Inter fonts and the OFL notice. The eleven SVGs in `icons/` use the
canonical fixture paths and ship with the app code. The old temporary fixture was removed.

Flutter's decoded image cache retains up to 96 entries and 48 MiB. `CachedNetworkImageProvider`
from cached_network_image **4.1.2** (MIT) supplies the disk cache through flutter_cache_manager
**3.6.0** (MIT), and Flutter `ResizeImage` requests dimensions in physical display pixels.
The loading home screen and pending artwork shimmer. Decoded artwork fades in over 150 ms.
The hero also keeps the 250 ms focus dwell and crossfade between images. `READY home` waits
for the initial focus and the post-frame callbacks after fade-in for all viewport-visible
row-0 posters. An image error leaves that poster uncounted. Rail and player icons render
through flutter_svg **2.6.0** (MIT).

### Reproduction

From `experiments/ui-proto/`, generate the synthetic fallback and start the shared server.
The server used its default 40–160 ms delay. The generator produced 8 × 40 entries, 320 JPEG
posters, 40 distinct JPEG backdrops, and the fixture video.

```sh
env -u PLASMA_LIVE_TMDB_KEY python3 fixture/gen.py
python3 fixture/serve.py --port 8765
```

From `experiments/ui-proto/flutter/`, stage fonts, resolve the locked dependencies, and build
both release APKs.

```sh
./prepare-assets.sh
flutter pub get
flutter analyze
for flavor in skia impeller; do
  flutter build apk --release --flavor "$flavor" --target-platform android-arm,android-arm64,android-x64
  adb -s emulator-5580 install -r "build/app/outputs/flutter-apk/app-$flavor-release.apk"
done
```

The worker started `tv36x64` after `adb devices -l` showed no connected devices.
Launch used `emulator -avd tv36x64 -port 5580 -no-window -no-audio -no-snapshot -gpu swiftshader`.
ADB reported API 36, x86_64, 1920 × 1080 at 320 dpi. Run the harness from `experiments/ui-proto/`.

```sh
for flavor in skia impeller; do
  package="app.plasmatv.proto.flutter.$flavor"
  python3 measure/measure.py --serial emulator-5580 --package "$package" \
    --activity "$package/app.plasmatv.proto.flutter.MainActivity" \
    --base-url http://10.0.2.2:8765/ --runs 2 --warm-runs 2 \
    --out "results/2026-12-18-tv36x64-flutter-$flavor"
done
```

Android 36 wraps the layer names in `RequestedLayerState{…}`. Passing the wrapper to
`SurfaceFlinger --latency` returns only the refresh interval. The harness now extracts the layer
name and keeps the raw layer listing. For Flutter, it prefers the SurfaceView BLAST buffer on
home and samples that same layer again with the player overlay visible. The Media3 video layer
is a separate surface. The original web layer-selection path still applies. The key marker
now precedes input injection for both runtimes. In the initial Flutter smoke, the focus marker
arrived 12 ms before the old post-injection key marker, which could pair it with the preceding key.

### Checks on 2026-12-18

| Check | Exit | Wall time | Output |
| --- | ---: | ---: | --- |
| `env -u PLASMA_LIVE_TMDB_KEY python3 fixture/gen.py` | 0 | 17.276 s | `режим synthetic`, 8 rows, 320 items |
| `flutter pub get` | 0 | 2.342 s | Dependencies resolved |
| `flutter analyze` | 0 | 3.111 s | No issues found |
| Skia release build above | 0 | 39.571 s | 49,604,226 bytes |
| Impeller release build above | 0 | 31.940 s | 49,604,222 bytes |
| Skia `adb install -r` | 0 | 3.818 s | Success |
| Impeller `adb install -r` | 0 | 1.420 s | Success |
| `aapt dump badging`, `aapt dump xmltree`, `apksigner verify --print-certs` and `unzip -Z1` for both APKs | 0 | 0.400 s | ARMv7, ARM64 and x86_64, debug signing, Skia false / Impeller true, 11 SVGs each, zero catalog, artwork or video entries |
| `python3 -m unittest discover -s measure` | 0 | 0.084 s | 15 tests. Android 36 layer test failed before the parser fix and passed after it. |
| `python3 docs/agents/check-links.py experiments/ui-proto/flutter/REPORT.md experiments/ui-proto/measure/README.md` | 0 | 0.045 s | Relative links resolved |
| `python3 tools/check-privacy.py` | 0 | 10.652 s | `privacy: 0 hits` with results staged |

The APK ZIP entries differed only in `AndroidManifest.xml` and `resources.arsc`.
The toolchain used Flutter 3.50.3, Dart 3.14.3, JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Android Build Tools
36.0.0, Media3 1.11.1, Emulator 37.2.13.0, Python 3.14.10, Pillow 13.0.0 and FFmpeg 9.1.
The builds warned about the Kotlin plugin version, Android immersive API deprecation and
the SDK's MaterialIcons font check. The prototype icons use SVG.

### Harness results

The Skia run exited 0 in 5m35.187s and the Impeller run exited 0 in 5m33.818s. The
summaries, raw captures and fixture request logs are in the two dated directories.
[Skia results](../results/2026-12-18-tv36x64-flutter-skia/summary.md) ·
[Impeller results](../results/2026-12-18-tv36x64-flutter-impeller/summary.md)

| Metric | Skia | Impeller |
| --- | ---: | ---: |
| Cold `am start -W` TotalTime / `READY home`, ms | 411 / 1611, 460 / 1575 | 469 / 1146, 447 / 1107 |
| Warm TotalTime / `READY home`, ms | 477 / 1586, 477 / 1571 | 495 / 1141, 456 / 1055 |
| Key → focus p50 / p95, ms, 93 pairs per flavor | 23 / 34 | 23 / 35 |
| Scroll presentation intervals p50 / p95 / p99, ms, 127 frames per flavor | 16.7 / 20.7 / 35.0 | 16.7 / 21.6 / 34.1 |
| Overlay presentation intervals p50 / p95 / p99, ms, 127 frames per flavor | 249.9 / 251.4 / 254.4 | 249.9 / 251.7 / 254.1 |
| `READY details` / `READY player` from first OK, ms | 214 / 1797 | 190 / 1560 |
| PSS after READY / after scroll / during playback, KiB | 82,188 / 90,464 / 147,761 | 80,062 / 84,110 / 140,457 |
| PSS after playback cycles 1 / 10 / 20, KiB | 144,021 / 145,762 / 148,099 | 138,165 / 137,636 / 138,070 |

Each run logged all five marker types. The harness captured four `READY home` markers,
118 `FOCUS`, 42 `READY details`, 21 `READY player` and 21 `BACK home` per flavor.
Each request log contains 235 successful fixture requests (4 catalog, 165 posters,
3 backdrops and 63 video) and zero requests for the APK bundle. Warm starts fetched
the catalog again and reused the initial artwork without HTTP requests for those images.
Trailing whitespace in the text captures was trimmed, and the continuous marker logs
start at each harness's first launch.

The post-run D-pad check and `adb exec-out screencap -p` finished in 13.389 s (exit 0).
The Skia runtime logged the Impeller opt-out and Impeller reported OpenGLES. The emulator
captures show the SVG rail, network artwork and the Flutter overlay above the test video.
The 82-character title `r7i6` wraps to five lines on the Skia details screen, with
«Смотреть» focused and the overview extending below the viewport. In the paused player a
manual D-pad seek moved from 0:01 to 0:11 and back to 0:01, including the video frame.
[Home](../results/2026-12-18-tv36x64-flutter-skia/screenshot-home.png) ·
[Longest title](../results/2026-12-18-tv36x64-flutter-skia/screenshot-details-longest.png) ·
[Player](../results/2026-12-18-tv36x64-flutter-impeller/screenshot-player.png)

The 1920 × 1080 captures were compared with the local HTML references rendered by
Chrome 159 using `--headless --window-size=1920,1080 --screenshot=…`. The prototype
keeps the experimental portrait cards. At 960 × 540 dp the bottom edge of the initial
focus ring is clipped, as in the bundled-fixture build. Mockup pixel tolerance remains open.

A cold Skia launch with the generated `r0i0.jpg` temporarily moved aside got HTTP 404
and logged only `FOCUS r0i0` during the check. Restoring the file and relaunching
produced `READY home` (exit 0 in 5.925 s for both phases). The initial input gate
stays active after a failed visible poster request.
[HTTP 404](../results/2026-12-18-tv36x64-flutter-skia/serve-missing-visible-poster.txt) ·
[Restored launch](../results/2026-12-18-tv36x64-flutter-skia/logcat-visible-poster-restored.txt)

`adb -s emulator-5580 emu kill` exited 0, the emulator disconnected, and the server
started for this task was stopped. Only `tv36x64` was used.

### Interpreting the emulator data

The SurfaceFlinger rows are the compositor's retained presentation timestamps. Their
percentiles describe the intervals between presented buffers, with p99 calculated from the sorted
adjacent deltas in the raw buffers at rank `ceil(0.99 × interval count)`. The player overlay
updates its clock every 250 ms, which explains the intervals during playback. Perfetto
Trace Processor 60.0 reported zero attributed rows using
`SELECT count(layer_name) FROM actual_frame_timeline_slice` on all four traces. The traces contain
display rows (903/1158 for Skia and 926/1161 for Impeller, scroll/player). App frame duration and
jank are unavailable from those traces. `gfxinfo` reports zero frames for the Flutter SurfaceView.

The HTTP runs used synthetic gradients and software rendering. They cover the launch, cache,
scroll, overlay and lifecycle paths on the authorized emulator. TMDB artwork, hardware playback,
and the comparison against Compose budgets remain outside this smoke run. Hardware and reading
distance checks → A02, not verified.

Changes cover the Flutter app and Android host, SVG assets and dependency lockfile,
the small harness compatibility fixes and parser test under `measure/`, and the two
dated result directories.

## 8. Visual effects follow-up — 2026-12-19

Acceptance checklist (coordinates in the HTML references are physical pixels at 1920×1080;
Flutter uses logical pixels at 320 dpi):

- ✓ Home full-bleed right-anchored backdrop, 1600×760 reference area behind the rail and rows: `lib/home.dart`, `_HomeScreenState.build`.
- ✓ The two image layers crossfade for 250 ms under stationary scrims: `AnimatedSwitcher` in `lib/home.dart`; focus dwell remains 250 ms.
- ✓ Home horizontal scrim: 0/760/1180/1600 px and alpha FF/EB/99/00; vertical scrim: transparent to 380 px and canvas at 760 px: `lib/home.dart`, `_HomeScreenState.build`.
- ✓ Rail scrim D9/8C/00 at 0/110/260 px and expanded full-screen dim: `lib/home.dart`, `_HomeScreenState.build`.
- ✓ Transparent scrolling rows overlap the backdrop; the first row title and focus outline fit the screenshot after reducing the hero spacer to 260 dp: `lib/home.dart`, `HeroPanel` and `PosterRow`.
- ✓ Poster caption over transparent-to-E6 bottom gradient: `lib/home.dart`, `PosterCard`.
- ✓ Focused poster scale 1.1 and black 60% shadow, offset 8 dp and blur 24 dp (16/48 px at 320 dpi): `lib/home.dart`, `PosterCard`.
- ✓ Details full-screen artwork, horizontal and bottom scrims, rail scrim, and focused-action shadow: `lib/main.dart`, `DetailsScreen`; `lib/shared.dart`, `TvPill`.
- ✓ Player top 260 px and bottom 340 px video overlays with mockup alpha stops, and focused action shadow: `lib/player.dart`, `PlayerScreen`; `lib/shared.dart`, `TvPill`.

Visual evidence: [home](../results/visual/flutter-home.png) / [home mockup](../results/visual/mockup-home.png),
[details](../results/visual/flutter-details.png) / [details mockup](../results/visual/mockup-details.png).
All four files are 1920×1080. The emulator uses synthetic noisy gradients and prototype portrait
cards, so its artwork and composition differ from the mockup's illustrated artwork and landscape
lead card; the synthetic fixture already paints titles into poster images, causing duplicate dim
captions beneath the UI captions. The comparison verifies the effect layers and screen placement,
not ±4 dp parity of all mockup content. Reading distance and physical decoding → A02, not verified.

Mockups: `/usr/bin/google-chrome-stable --headless --disable-gpu --no-sandbox --hide-scrollbars --window-size=1920,1080 --screenshot=<output> file://<absolute-path-to-html>` for `home.html` and `details-movie.html`; both exited 0. Emulator images: `adb -s emulator-5580 exec-out screencap -p`, after launching the Skia release with `--es baseUrl http://10.0.2.2:8765/` and pressing OK for details. Emulator 37.2.13, API 36, x86_64, 320 dpi, software rendering; synthetic HTTP fixture. No physical device was used.

Checks on 2026-12-19: `flutter analyze` exit 0, 3.1 s, no issues; final `flutter build apk --release --flavor skia --target-platform android-arm,android-arm64,android-x64` exit 0, 28.9 s, and the corresponding `--flavor impeller` exit 0, 27.3 s. Flutter 3.50.3 / Dart 3.14.3; Chrome 159.0.8154.107; Python 3.14.10. Builds warned about Kotlin plugin support and MaterialIcons assets; icons use SVG. The full repository command `./gradlew test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` exited 1 in 19.913 s: `:remote:server:test` failed `HttpTransportTest.connected devices follow open sockets and disconnect renews last access` (expected 90000, actual 50000); remaining tasks did not complete. This failure is outside the prototype changes.

Smoke on 2026-12-19: from `experiments/ui-proto`, `python3 measure/measure.py --serial emulator-5580 --package app.plasmatv.proto.flutter.skia --activity app.plasmatv.proto.flutter.skia/app.plasmatv.proto.flutter.MainActivity --base-url http://10.0.2.2:8765/ --runs 1 --warm-runs 1 --out results/visual/flutter-skia-smoke` exited 0 in 325.886 s. It recorded cold and warm `READY home`, focus pairs, `READY details`, `READY player` and completed all 20 return cycles; cold home 1476 ms, details 215 ms and player 2018 ms. [Raw smoke and summary](../results/visual/flutter-skia-smoke/summary.md) are emulator smoke evidence, not hardware performance measurements. `adb -s emulator-5580 emu kill` exited 0; `adb devices -l` then listed no devices. Fixture server stopped after the run. Impeller was built but was not run in this follow-up.

`python3 tools/check-privacy.py` on the staged files exited 0 in 8.108 s (`privacy: 0 hits`); `python3 docs/agents/check-links.py experiments/ui-proto/flutter/REPORT.md` and `git diff --check` exited 0. Changes are limited to Flutter source, this report and `results/visual/` evidence.
