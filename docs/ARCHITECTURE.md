# Architecture

## Modules

| Path | Responsibility |
|------|----------------|
| `app/src/main/java/com/unanamorphic/app/MainActivity.kt` | Screen assembly, import flow, transport controls, export sheet, persistence wiring |
| `model/LensParams.kt` | The one parameter model (+ specs, JSON, clamp) shared by preview/export/tests |
| `model/Presets.kt` | Built‑in lens presets (data‑driven list) |
| `native/NativeBridge.kt` | JNI facade with pure‑Kotlin fallback if the .so is missing |
| `cpp/core/` | Platform‑independent C++17 core: geometry/bitrate maths, CPU image filter (host‑testable, no Android headers) |
| `cpp/jni_bridge.cpp` | Thin JNI exports over `cpp/core` |
| `render/Shaders.kt` | GLSL ES 2.0 sources (2D + external‑OES variants from one body) |
| `render/LensGL.kt` | Program/quad/FBO helpers; one draw routine for screen, encoder surface, image FBO |
| `render/PreviewController.kt` | `GLSurfaceView` renderer + Media3 ExoPlayer→`SurfaceTexture` video, bitmap‑texture image mode, continuous rendering while video plays. **Rebuilds every GL object on every `onSurfaceCreated`** (the EGL context dies whenever the surface goes away, e.g. the file picker). **Watchdog fallback**: if playing video draws no GL frames for 3 s, playback is re-bound to a plain `TextureView` (`directView`) so footage is always visible; the status chip reports `DIRECT VIEW (no lens)` |
| `export/VideoExporter.kt` | Mode L remux + Mode R decode→GL→encode→mux pump, audio copy/transcode, progress + cancel |
| `export/ImageExporter.kt` | Full‑res decode → GL FBO → PNG/JPEG (CPU fallback path declared) |
| `util/MediaProbe.kt` | Track/format/rotation/bitrate probing (`MediaExtractor`/`Retriever`) |
| `util/FilePublish.kt` | MediaStore (API 29+) / app‑files (26–28) publishing of finished exports |
| `util/FormatUtils.kt` | Time/size formatting |
| `ui/Widgets.kt` | Programmatic Material‑style widgets: slider rows, chips, glass panels, buttons |

## Data flow

```
LensParams (single source of truth)
  ├─▶ PreviewController ──▶ LensGL.draw(screen, OES/2D texture, params, time)
  ├─▶ VideoExporter.rendered ──▶ LensGL.draw(encoderSurface, OES, params) per frame
  ├─▶ VideoExporter.remux ──▶ (params geometry only reported; streams copied)
  └─▶ ImageExporter ──▶ LensGL.draw(fbo, 2D, params) ──▶ readback ──▶ PNG/JPEG
Native core ──▶ computeOutputSize() backs all exporters (Kotlin mirror for tests/fallback)
```

## Key decisions & invariants

- **One shader, one param set.** Preview *is* the export filter. No divergence.
- **GLSL ES 2.0** (`GL_OES_texture_external` for camera/decoder surfaces) for
  maximum device coverage; no ES 3.0 requirement. Two sampler variants are
  generated from a single body string to prevent drift.
- **Rotation handled in‑shader** (`uRotation`): the decoder surface is not rotated
  into a plain Surface reliably; the sampler warp normalises it. Export uses
  the same warp, so exported pixels are already upright (muxer orientation
  hint cleared to avoid double rotation — see exporter).
- **Timestamps:** rendered export re‑bases the first PTS to 0 and stamps each
  GL frame with its source PTS — A/V sync preserved; audio copied/transcoded
  on its own PTS re‑based the same way, interleaved by next‑PTS in one pump.
- **Even dimensions:** codecs require even width/height — `computeOutputSize`
  (C++ core + Kotlin mirror, host‑tested) guarantees ≥16, even, ≤ encoder caps.
- **Failure posture:** probe first, configure second, always clean partial
  files; audio failure degrades to video‑only export with a warning rather
  than failing the whole job; GL absence degrades images to the CPU filter.
- **Threading:** preview GL on the `GLSurfaceView` thread; export on a single
  background executor with progress callbacks to the UI thread; params are an
  immutable snapshot passed per job (no mid‑export mutation).

## Build

Gradle 8.9 · AGP 8.5.2 · Kotlin 2.0.20 · JDK 17 · compile/target SDK 35 ·
min SDK 26 · NDK 27.0.12077973 + CMake 3.22.1 · ABIs arm64‑v8a/armeabi‑v7a/x86_64.
CI (`.github/workflows/build-apk.yml`): host C++ tests → JVM unit tests →
`assembleDebug` + `assembleRelease` → artifacts (+ Release on `v*` tags).
