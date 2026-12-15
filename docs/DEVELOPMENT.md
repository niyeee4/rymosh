# Development

## Requirements

- JDK 21
- Android SDK 35, build-tools 35.0.0
- Android NDK 25.2.9519653
- CMake >= 3.22 and Ninja
- Rust stable with the `aarch64-linux-android` target

## Setup

1. `./scripts/fetch-deps.sh` (ncnn + RIFE 4.6 model)
2. `local.properties`: `sdk.dir=/path/to/Android/Sdk`
3. `export ANDROID_NDK_HOME=/path/to/ndk/25.2.9519653`
4. `export JAVA_HOME=/path/to/jdk-21`

## Build

- Native libraries (only when `native/` changed):
  `JOBS=4 ./scripts/build-native.sh`
- APK: `./gradlew :androidApp:assembleRelease`
  Output: `androidApp/build/outputs/apk/release/androidApp-release.apk`
- Or everything with checks: `./scripts/release.sh`

The signing keystore and `keystore.properties` are private and not in the repo.

## Not in the repo (gitignored)

- `third_party/ncnn` - ncnn source with the glslang submodule (pinned to the
  20250916 release by `scripts/fetch-deps.sh`; set `NCNN_TAG` to override).
- `androidApp/src/main/assets/models/` - RIFE 4.6 ncnn model files
  (`flownet.param`, `flownet.bin`) from
  https://github.com/nihui/rife-ncnn-vulkan, fetched by `scripts/fetch-deps.sh`.
- `androidApp/src/main/jniLibs/` - produced by `scripts/build-native.sh`.

Run `./scripts/fetch-deps.sh` once after cloning.

## Host tests (optional)

`native/hosttest` builds `pipeline.cpp` against a desktop FFmpeg 7 and ncnn.
Selected with environment variables:

- `RIFE_PREVIEW_TEST=1` - decode one preview frame to PPM.
- `RIFE_PREVIEW_SEQ_TEST=1 <input> x x 1 <out> <fps> <frames>` - sequential
  preview cadence, prints duplicate-frame count.
- `RIFE_PREVIEW_STRESS_TEST=1 <input> x x 1 <out> <durationMs> <iterations>` -
  random-seek stress, prints RSS (should stay flat).
- `RIFE_PROXY_TEST=1` - build a 540p proxy.

## Code map

- `androidApp/src/main/kotlin/com/rifevk/nie/TimelineViewModel.kt` - timeline
  state, preview decode, playback clock, audio, proxies, datamosh pipeline.
- `androidApp/src/main/kotlin/com/rifevk/nie/ui/TimelineScreen.kt` - preview
  panel, zoom bar, track header, timeline canvas and gestures.
- `androidApp/src/main/kotlin/com/rifevk/nie/MainViewModel.kt` and
  `ui/ConfigureScreen.kt` - RIFE job UI.
- `native/cpp/pipeline.cpp` - RIFE pipeline, preview sessions, proxy and
  probe implementation.
- `native/rife-core/src/lib.rs` - Rust JNI bridge.
- `androidApp/src/main/kotlin/com/rifevk/nie/core/DatamoshEngine.kt` -
  FFglitch (ffgac/ffedit) wrapper and glitch script.
- `shared/src/androidMain/kotlin/com/rifevk/nie/settings/SettingsRepository.kt` -
  persisted settings.

## Behaviour notes

- Timeline: stacked tracks, After Effects style; each imported media is one
  row. Header width is persisted. Tapping the clip body selects it; dragging
  the selected body moves it, the external grips trim it. Track rows scroll
  vertically, the ruler pans and pinch-zooms.
- Comp fps is a `Double` (fractional rates supported); changing it rescales
  layers so they keep their real duration.
- Preview quality: Full / Half / Third / Quarter. Full decodes the original
  source; the others use an automatic 540p proxy. The choice is persisted.
- Datamosh preview renders the whole timeline (or the Work area), then bakes
  a preview layer with glitched audio when hold/inject edits it.
- RIFE: streaming decode -> interpolate -> encode, 4x default, threads = half
  the CPU cores, CRF 5, x264 medium. TTA and UHD are disabled.

## Rules

- Keep `arm64-v8a` as the only ABI.
- RIFE 4.6 only.
- Bump `versionCode` for every build.
- Keep the signing identity stable or updates will not install.
- UI strings are English.
- Do not publish source, APKs or keys without the owner's permission.

## Version history

Older builds 666-688 covered the RIFE pipeline, logging, settings and the first
timeline versions.

- 689: smooth preview - sequential FFmpeg decode, frame pacing, request
  coalescing, automatic silent proxy.
- 690: audio - `pause()` state fix, audio focus.
- 691: audio-master playback clock; Full quality uses the original source.
- 692: native preview frame leak fix; bounded label cache; preview thread
  survives decode errors.
- 693: playback clock no longer rebases backwards; `SEEK_CLOSEST` audio seek.
- 694: zoom buttons, layer header column, multi-track layout.
- 695: zoom steps; preview clears when no video layer is under the playhead.
- 696: trimming only for selected layers; edge auto-scroll; fractional comp
  fps; comp setting button; audio resync after edits.
- 697: trimming armed only by an explicit tap; ruler labels in seconds.
- 698: unselected layers locked; press pop animation; external trim grips.
- 699: draggable header/timeline divider.
- 700: divider width persisted.

Later builds added the datamosh timeline modules (Swap, Multiply, Remove),
hold/inject, Work area, undo/redo, multi-track selection and scrolling,
per-track volume, the Rymosh rename and preview/audio quality fixes.
