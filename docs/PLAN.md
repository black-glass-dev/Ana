# Unanamorphic — Master Plan

> **App name (corrected spelling): `Unanamorphic`**
> The cinematography term is spelled **A‑N‑A‑M‑O‑R‑P‑H‑I‑C** ("anamorphic").
> The brand adds the prefix **"Un‑"** because the app *un‑squeezes* (de‑squeezes) squeezed
> footage back to widescreen and *simulates* the glass — "Un‑anamorphic".
> If you prefer the plain word, rename in one place: `app/build.gradle.kts` →
> `applicationId` / `namespace`, and `res/values/strings.xml` → `app_name`.
> Package: `com.unanamorphic.app`

## 1. Product definition

**Unanamorphic is a mobile anamorphic lens player + simulator + exporter.**
The user imports a video or photo that was shot through (or as if through) an
anamorphic lens — the squeezed, tall‑and‑thin image — and the app:

1. **Plays** it de‑squeezed to correct widescreen geometry, live on the GPU.
2. **Simulates** every characteristic of real anamorphic glass (Section 3)
   with per‑parameter controls, so any spherical footage can also be *given*
   the anamorphic look, tuned like a real lens.
3. **Exports** without silently destroying quality (Section 5 quality contract).

Everything is adjustable **inside the app**: every characteristic is a slider,
every preset is editable, custom presets can be saved/loaded/deleted on‑device.

## 2. Users & success criteria

Solo creator / filmmaker on a phone. Success = "import → tune → export →
the exported file plays correctly everywhere at the quality promised in the UI".

Non‑goals for v1: camera capture, timeline editing, cloud anything, accounts,
ads, analytics. No `INTERNET` permission — fully offline, privacy by design.

## 3. The anamorphic characteristics being simulated

From optics research (see `RESEARCH.md` for sources):

| # | Characteristic | What it is | Simulated by parameter(s) |
|---|----------------|------------|---------------------------|
| 1 | **Squeeze / de‑squeeze** | Cylindrical elements compress horizontally by 1.33×–2×; projection stretches back | `squeeze` 1.00–2.20, mode De‑squeeze/Squeeze, target aspect (2.39 scope etc.) |
| 2 | **Oval bokeh** | Out‑of‑focus highlights are vertical ovals, not circles | `bokehBlur`, `ovalBokeh` (anisotropic highlight blur) |
| 3 | **Horizontal streak flares** | Bright sources smear into a horizontal line (classic blue, also amber/white) | `flareIntensity`, `flareLength`, `flareThreshold`, `flareHue`, `flareSaturation` |
| 4 | **Halation / veiling glow** | Bloom around highlights, washed‑out contrast | `halation`, `liftBlacks` |
| 5 | **Anamorphic mumps** | Squeeze is non‑uniform across the frame / with focus distance; faces swell near centre | `mumps` (radial non‑uniform squeeze) |
| 6 | **Cylindrical perspective / edge distortion** | Straight lines bow near frame edges on wide anamorphics | `edgeDistortion` |
| 7 | **Edge softness & falloff** | Corners/edges noticeably softer than centre | `edgeSoftness` |
| 8 | **Astigmatism** | Horizontal and vertical planes focus differently | `astigmatism` (directional blur bias) |
| 9 | **Lateral chromatic aberration** | Colour fringing grows toward edges | `chromaticAberration` |
| 10 | **Vignetting** | Corners darker (often elliptical) | `vignette` |
| 11 | **Coating tint** | Anti‑reflection coatings tint shadows/flares blue/amber | `coatingTint`, `tintHue` |
| 12 | **Focus breathing** | Frame size changes with focus (different per axis) | included in mumps model (v1 approximation, documented) |
| 13 | **Grain** | (Lens‑character companion look; user‑controlled) | `grain`, animated for video |

Presets encode real glass families: Classic 2× Panavision‑style, Modern 1.5×,
Subtle 1.33× ("1.3× on 16:9 ≈ 2.37:1"), Flare‑heavy blockbuster, Vintage 1970s,
Clean commercial. See `model/Presets.kt` — data‑driven, editable in‑app.

## 4. Architecture (summary — details in ARCHITECTURE.md)

```
Import (SAF picker, byte‑copy to app cache — original untouched)
   │
   ├─ Preview player ── Media3 ExoPlayer ──▶ SurfaceTexture ──▶ OpenGL ES shader ──▶ screen
   │                    (video)         (shared LensGL program: de‑squeeze,
   │                                     mumps, bokeh sim, streak flares,
   │                                     halation, CA, vignette, grain…)
   └─ Image preview ── Bitmap ──▶ 2D texture ──▶ same shader ──▶ screen

Export
   ├─ Mode L — Lossless copy (remux): MediaExtractor ▶ MediaMuxer sample copy.
   │           Elementary streams bit‑identical. Instant. (mp4/mov→mp4)
   └─ Mode R — Rendered: MediaCodec decode ▶ SurfaceTexture ▶ same GL shader
               ▶ MediaCodec hardware encoder (H.264/HEVC) ▶ MediaMuxer,
               audio stream‑copied (AAC) or transcoded to AAC.
               Image: GL render ▶ readback ▶ PNG (lossless) / JPEG q100.
   Native C++/NDK core: geometry/bitrate maths shared with Kotlin + host tests,
   CPU fallback filter for images if GL is unavailable.
```

Why not bundle FFmpeg in v1? Platform MediaCodec is hardware‑accelerated on
every device, keeps the APK small, avoids LGPL/GPL + patent entanglement of
bundled x264/x265, and builds reliably in CI. FFmpeg is a documented v2 option
for exotic containers (see ROADMAP). Container *reading* breadth still depends
on the device's codecs — the app always says so honestly instead of crashing.

## 5. Quality contract (the strict rule, implemented honestly)

> User rule: **"কোয়ালিটি লস করা যাবে না" — quality must not be lost.**

Pixel‑changing effects (de‑squeeze resampling, flares) *cannot* be bit‑identical
after changing pixels. So the contract is explicit in the UI, never silent:

- **Mode L (Lossless copy):** pixels are *copied*, not re‑encoded. Bit‑exact
  streams, original resolution/fps/codec/audio. Used when the user picks
  "Original quality — lossless copy". If the container/codec can't be copied,
  the app says so and offers Mode R instead of degrading silently.
- **Mode R (Rendered):** original frame height & frame rate preserved;
  width follows the lens maths (native‑computed, verified by tests);
  bitrate default = **above** the source's (×1.5–×2 headroom presets:
  Visually Lossless / High / Original); audio copied untouched when possible.
  The UI always shows the exact output resolution, fps, codec and estimated
  bitrate *before* the user commits.
- Images: PNG export is pixel‑lossless; JPEG export uses quality 100.
- The imported original file is **never modified** (import = read‑only copy).

## 6. Delivery plan

| Phase | Deliverable | Status |
|-------|-------------|--------|
| P0 | Repo organisation, research, master plan, icon system, CI | this drop |
| P1 | Import (video/image) + GPU lens player + all parameters + presets + save/load | this drop |
| P2 | Lossless‑copy export + rendered video export + image export + MediaStore publish | this drop |
| P3 | Host C++ tests + Kotlin unit tests + CI green + debug/release APK artifacts | this drop |
| P4 | On‑device QA by owner using `TESTING-CHECKLIST.md` (device‑only checks listed there) | owner |
| P5 | Play Store: signing, AAB, listing, data‑safety — `PLAYSTORE.md` | after QA |
| P6 | v2 roadmap items (FFmpeg module, depth‑aware bokeh, camera monitor, background export service…) | ROADMAP.md |

## 7. Engineering rules (non‑negotiable)

1. No silent quality loss (Section 5). No crash‑on‑edge‑case: every pipeline
   ends in a readable error + a suggested fallback.
2. Preview and export use the **one** shader + **one** parameter model — what
   you see is literally what exports.
3. Native maths (output size, bitrate) is unit‑tested on the host in CI.
4. `minSdk 26`, ABIs `arm64-v8a` (99% of phones), `armeabi-v7a`, `x86_64`
   (emulators) in one test APK; Play AAB splits per‑device.
5. No INTERNET permission, no ads, no tracking SDKs.
6. CI builds the APK from a clean checkout — the artifact is the product.
