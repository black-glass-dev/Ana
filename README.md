# Unanamorphic

![Build APK](https://github.com/black-glass-dev/Ana/actions/workflows/build-apk.yml/badge.svg)

**An anamorphic lens player, simulator and exporter for Android — in your pocket.**

The cinematography term is spelled **A‑N‑A‑M‑O‑R‑P‑H‑I‑C**. The app is
**Un‑anamorphic**: it *un‑squeezes* (de‑squeezes) anamorphic footage back to
correct widescreen, simulates real anamorphic glass on any footage, and
exports without silently destroying quality.

> **বাংলায়:** এটা একটা অ্যানামরফিক লেন্স প্লেয়ার + সিমুলেটর + এক্সপোর্টার।
> ইমপোর্ট করা ভিডিও/ছবি লেন্সের ক্যারেক্টারিস্টিক (squeeze, oval bokeh,
> horizontal flare, mumps…) সহ রিয়েল-টাইমে প্লে হবে, সবকিছু অ্যাপের ভিতর
> স্লাইডার দিয়ে অ্যাডজাস্ট করা যাবে, আর এক্সপোর্ট হবে অরিজিনাল কোয়ালিটির
> প্রতিশ্রুতি মেনে — লসলেস কপি অথবা হাই-কোয়ালিটি রেন্ডার।

![App icon](docs/icon-1024.png "Unanamorphic icon")

## What it does

| | |
|---|---|
| **Player** | Plays squeezed anamorphic footage de-squeezed (1.33×–2.2× or any framing: Scope 2.39, Ultra 2.76, 1.85, custom) with monitor guides |
| **Simulator** | Every signature trait is a live slider: non-uniform squeeze (*mumps*), cylindrical edge distortion, oval bokeh, horizontal streak flares (blue/amber/white), halation, edge softness, astigmatism, chromatic aberration, vignette, coating tint, lifted blacks, contrast curve, animated grain |
| **Presets** | Classic 2× Panavision-style · Modern 1.5× · Subtle 1.33× · Blockbuster Flare · Vintage 1970s · Clean Commercial · Bypass — plus your own saved presets |
| **Export** | **Lossless copy** (bit-identical streams, zero quality loss) or **Rendered** (GPU shader → hardware H.264/HEVC at ≥ source bitrate, audio copied/transcoded). Photos: PNG lossless / JPEG q100. Output resolution & bitrate are shown *before* you commit |
| **Engine** | OpenGL ES 2.0 shader shared by preview + export, C++17/NDK core maths (host-tested), MediaCodec hardware encode/decode. Fully offline — no INTERNET permission, no ads, no accounts |

## Quality contract (the strict rule)

> **কোয়ালিটি লস করা যাবে না — quality must not be lost, silently or otherwise.**

- Imported originals are byte-copied read-only; never modified.
- *Lossless copy* mode copies elementary streams bit-for-bit.
- *Rendered* mode preserves source height & fps, encodes at or above the
  source bitrate (up to 2× + bits-per-pixel floors), copies AAC audio
  untouched, and tells you the exact output before exporting.
- Full details: [`docs/EXPORT-PIPELINE.md`](docs/EXPORT-PIPELINE.md)

## Get a test APK (GitHub Actions)

1. Open the repo's **Actions** tab → latest **Build APK** run (green ✔).
2. Scroll to **Artifacts** → download `Unanamorphic-APKs-<run number>`.
3. Unzip on your phone → install `Unanamorphic-debug-<run>.apk`
   (Android may ask to allow installs from your browser/files app once).
4. Test with the built-in **Test chart**, then your own videos/photos:
   [`docs/TESTING-CHECKLIST.md`](docs/TESTING-CHECKLIST.md)

Tags `v*` also publish a GitHub **Release** with the APKs attached.

## Build it yourself

Requirements: JDK 17, Android SDK 35, NDK 27.0.12077973, CMake 3.22.1
(Android Studio Ladybug+ downloads these on first sync).

```bash
./gradlew testDebugUnitTest        # JVM maths/preset tests
./gradlew assembleDebug            # testable APK
./gradlew bundleRelease            # Play Store AAB (signing: docs/PLAYSTORE.md)
g++ -std=c++17 -O2 -I app/src/main/cpp \
  app/src/main/cpp/core/params_core.cpp app/src/main/cpp/core/cpu_filter.cpp \
  native/tests/test_core.cpp -o /tmp/test_core && /tmp/test_core   # C++ host tests
```

## Project structure

```
app/src/main/java/com/unanamorphic/app/
  MainActivity.kt          UI assembly, import, transport, export sheet
  model/                   LensParams (single source of truth) + presets
  render/                  GLSL lens shader, LensGL, preview player
  export/                  Lossless remux · rendered video · still images
  native/                  JNI bridge to the C++ core (Kotlin fallback)
  util/ · ui/              probing/MediaStore publishing · widgets/guides
app/src/main/cpp/          C++17 core (geometry + CPU filter) + JNI
native/tests/              Host-side C++ tests (run in CI)
scripts/generate_icon.py   Deterministic launcher-icon generator
docs/                      Research, plan, architecture, QA, Play Store guide
.github/workflows/         CI: C++ tests → unit tests → APK artifacts
```

## Documentation

- [`docs/PLAN.md`](docs/PLAN.md) — master plan & decisions
- [`docs/RESEARCH.md`](docs/RESEARCH.md) — anamorphic cinematography research
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — system design
- [`docs/EXPORT-PIPELINE.md`](docs/EXPORT-PIPELINE.md) — quality guarantees
- [`docs/TESTING-CHECKLIST.md`](docs/TESTING-CHECKLIST.md) — device QA list
- [`docs/PLAYSTORE.md`](docs/PLAYSTORE.md) — signing & release guide
- [`docs/ROADMAP.md`](docs/ROADMAP.md) — v1.1 → v2

## Status

v1.6: the field-report round. The "milky veil" was FOUND and it was never the
tone curve — the Guides view's 90% safe-area rect was painted with a
FILL-style brush (33% white over 90% of the preview); it is an outline now.
Crop is now a true photo-editor workflow: while adjusting you see the FULL
frame with the box overlay, on Done the preview refits to the cropped region
pixel-exactly (portrait crops included — the player aspect clamp went from
1.1–2.9 to 0.55–3.2). RAW: LibRaw (vendored) decodes camera RAW for real —
16-bit, camera WB, AHD demosaic, metadata flip honoured — and a new STUDIO
export path processes everything in 32-bit float and writes TRUE 16-bit PNG.
Film grain was rebuilt (researched model: two smooth octaves clumped at
source-pixel scale, Gaussian amplitude, midtone-weighted, frame-animated for
video, static plate for photos — no more square blocks). New: Flip H/V
(including EXIF mirror orientations 2/4/5/7, which were ignored before),
pinch-zoom viewfinder with pan + double-tap reset, max-quality preview
decodes (4096px), 2-scale chroma denoise, and a highlight soft-clip knee
that kills additive blowout blotches.

v1.5: the stretch is gone — the default squeeze is now 1.00× so imported
media keeps its ORIGINAL aspect (the squeeze slider/chips remain for genuine
anamorphic simulation), and interactive CROP takes over reframing: crop
freely inside the frame photo-editor style (drag corners/edges, thirds grid,
aspect presets, WYSIWYG through the same GPU path in preview and export).
RAW/high-ISO noise
reduction (chroma-weighted bilateral denoise in the shader, CPU fallback too)
plus a softened default look that removes the milky white veil. RAW photo
import: DNG/others decode via BitmapFactory with an ImageDecoder fallback and
clear device-support errors.

v1.4: researched effect model (additive streak convolution, highlight-spread
oval bokeh, warm core-weighted halation, fine dither), full media ROTATION
(±90° for preview/guides/export), and hold-to-compare Before/After (hold the
button or the picture to see the original frame).

v1.3: guaranteed-visible preview (watchdog falls back to a direct
TextureView if a device's GL/OES chain never presents frames — the lens
effects stay honest about being disabled via the status chip), continuous
render while video plays, multi-attempt export ladder ending in a
universally-supported safe profile, pass-through copy clearly labelled
"NO lens". Experimental Blood-language maths cross-verification job added
(non-blocking CI; see docs/BLOOD-RESEARCH.md).

v1.2: full pipeline QA pass. Fixed the field-reported "black preview":
the EGL context is now treated as disposable — every `onSurfaceCreated`
rebuilds the texture/SurfaceTexture/shaders and re-binds the player
(the file picker destroys the surface, which previously killed the preview).
Playback upgraded to **Media3 ExoPlayer** (instant first frame + auto-play on
import, precise error reporting). Video export now **queries the device
encoder's real capabilities** and adapts size/fps/bitrate instead of failing.
Spring-physics UI, status chip (shader mode · frames · player state · errors),
crash reporter + in-app diagnostics sharing. Stack: Kotlin · minSdk 26 ·
compile/target SDK 35 · ABIs arm64-v8a / armeabi-v7a / x86_64.

## License

MIT — see [`LICENSE`](LICENSE). (Play Store listing/branding handled by the
owner; signing keys are never committed — see `docs/PLAYSTORE.md`.)
