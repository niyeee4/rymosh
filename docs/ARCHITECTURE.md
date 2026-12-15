# Architecture

```
┌──────────────────────────── androidApp (Compose / Material You) ────────────────────────────┐
│ Home · Configure · Running · History · Settings                                             │
└───────────────────────────────────────────┬─────────────────────────────────────────────────┘
                                            │ MainViewModel
┌───────────────────────────────────────────▼─────────────────────────────────────────────────┐
│ shared (KMP)                                                                                 │
│   commonMain : RifeModel, InterpolationFactor, VideoInfo, JobConfig, JobProgress, JobRecord,  │
│                AppSettings, formatting helpers                                              │
│   androidMain: SettingsRepository (SharedPreferences), HistoryRepository (JSON file)         │
└───────────────────────────────────────────┬─────────────────────────────────────────────────┘
                                            │ JSON job config + callback
┌───────────────────────────────────────────▼─────────────────────────────────────────────────┐
│ native/rife-core (Rust, librife_core.so)                                                      │
│   JNI entry points · job registry · cancellation token · progress callback bridge              │
└───────────────────────────────────────────┬─────────────────────────────────────────────────┘
                                            │ C ABI (pipeline.h)
┌───────────────────────────────────────────▼─────────────────────────────────────────────────┐
│ native/cpp (librife_pipeline.so)                                                              │
│   pipeline.cpp : FFmpeg 7 demux/decode → PNG → RIFE passes → encode → mux audio                 │
│   rife/        : RIFE ncnn/Vulkan implementation from nihui/rife-ncnn-vulkan                   │
│   ncnn         : Tencent ncnn + glslang (static)                                               │
└───────────────────────────────────────────┬─────────────────────────────────────────────────┘
                                            │ arm64-v8a shared libraries
┌───────────────────────────────────────────▼─────────────────────────────────────────────────┐
│ FFmpeg 7.0 (user-provided Android arm64 build) + libc++_shared                                 │
└──────────────────────────────────────────────────────────────────────────────────────────────┘
```

## Job flow

1. Kotlin copies the SAF-picked video into the app cache, probes it through Rust/FFmpeg.
2. The selected RIFE model is extracted from APK assets to `filesDir/models/<model>` once.
3. `JobConfig` is serialized to JSON and handed to Rust.
4. Rust spawns a worker thread and calls the C++ pipeline with a cancel callback.
5. C++ runs the Termux-script workflow:
   - extract every frame to PNG (`frames/`)
   - `x2` passes (or one arbitrary-timestep pass on RIFE 4.x) in `tmp/`
   - encode the PNG sequence at `fps × factor`
   - mux the original audio
   - write `/storage/emulated/0/Movies/rifevulkan/<name>_x<factor>.<ext>`
6. Progress events travel C++ → Rust → JNI → Kotlin `StateFlow`.

## Why two native libraries

The RIFE inference is C++ (ncnn + Vulkan) and the orchestration is Rust as requested.
`librife_pipeline.so` keeps the C++/ncnn world self-contained, while `librife_core.so`
is the Rust JNI front end that owns job state and cancellation. FFmpeg stays a set of
shared libraries so the exact binary the user built is reused.

## Threading

- One native worker per job (jobs are serialized by the UI).
- RIFE uses the Vulkan device or ncnn CPU fallback (when no Vulkan device exists).
- FFmpeg decode/encode is single-threaded per stage; the encoder gets `threads`.
