# Anamorphic Research Notes

Condensed from cinematography sources (Wikipedia "Anamorphic format", lens
makers' guides, and DP explainers). Used to define the simulation model in
`PLAN.md` §3 and the shader in `render/Shaders.kt`.

## The core trick

An anamorphic lens = spherical lens + cylindrical elements that compress the
image **horizontally only**. A 2× lens records a scene twice as wide onto the
same sensor height (wide FOV horizontally, normal vertically — e.g. a 50mm
anamorphic sees the width of a 25mm spherical and the height of a 50mm, with
the 50mm's shallow depth of field). At projection the image is stretched back
horizontally ("de‑squeeze"). Final aspect = **native AR × squeeze factor**:

| Sensor area | 1.33× | 1.5× | 1.6× | 1.8× | 2.0× |
|---|---|---|---|---|---|
| 16:9 (1.78) | 2.37:1 | 2.67:1 | 2.84:1 | 3.20:1 | 3.56:1 |
| 4:3 (1.33) | 1.78:1 | 2.00:1 | 2.13:1 | 2.40:1 | 2.66:1 |
| 3:2 (1.50) | 2.00:1 | 2.25:1 | 2.40:1 | 2.70:1 | 3.00:1 |

CinemaScope ≈ 2.39:1 (from 4‑perf 35mm ≈1.2:1 × 2×). Hence 1.33× on 16:9 lands
almost exactly on scope with almost no crop; 2× needs 4:3/open‑gate or a crop.
The app exposes exactly this maths (`squeeze`, `targetAspect` crop/fit).

## Signature characteristics (what viewers call "the anamorphic look")

1. **Horizontal streak flares** — bright sources smear into a long horizontal
   line, classically blue (coating‑dependent: amber/white exist too). Weaker
   on rear‑element designs (Hawk), extreme on front‑element/Vintage glass.
   Made famous by *Close Encounters*, *Blade Runner*, *Star Trek* (2009).
2. **Oval bokeh** — out‑of‑focus highlights become **vertical ovals** because
   the (already horizontally squeezed) blur disc is stretched on de‑squeeze.
   Height:width ≈ squeeze factor.
3. **Anamorphic mumps** — squeeze is *non‑uniform*: it varies across the field
   and with focus distance, so close‑up faces swell. Fixed late‑1950s by
   counter‑rotating cylinders (Panavision); mild in modern lenses.
4. **Cylindrical perspective** — wide anamorphics (<40mm) bow straight lines
   near edges; Wey‑Anderson‑style barrel‑ish edges.
5. **Edge softness / astigmatism** — two focal surfaces (horizontal vs vertical
   power differ) ⇒ edges softer, single‑axis sharpness differs.
6. **Halation & washed highlights** — coatings + flare scatter lift blacks and
   bloom highlights; contrast feels lower than spherical at same exposure.
7. **Chromatic aberration & vignetting** — more glass, more fringing and
   corner fall‑off, often elliptical.
8. **Focus breathing (axis‑dependent)** — framing changes through focus pulls,
   differently per axis. v1 approximates inside the mumps term.

## Squeeze factors in the real world

1.33×, 1.5×, 1.6×, 1.8×, 2.0× are the commercial set (phones/cameras included).
There is no single "correct" value — that's why the app makes it a continuous
slider (1.00–2.20) with those presets one tap away.

## Android export research (quality without destruction)

- **Stream copy (remux)** — `MediaExtractor` → `MediaMuxer` copying samples =
  zero quality loss, no re‑encode, near‑instant; requires codec/container
  compatibility with the muxer (MP4: H.264/HEVC + AAC etc.). This is Mode L.
- **Hardware render pipeline** — `MediaCodec` decode to `SurfaceTexture` →
  OpenGL ES (our shader) → `MediaCodec` encoder Surface → `MediaMuxer`:
  GPU‑filtered, hardware‑encoded, synchronous pump (`Grafika`/transcoder
  pattern). Resolution/fps/bitrate controlled explicitly; audio copied when
  AAC, else transcoded to AAC. This is Mode R.
- **Bundled FFmpeg** would widen container support but adds tens of MB,
  LGPL/GPL obligations (x264/x265 are GPL) and cross‑compile risk in CI.
  Deferred to v2 as an optional module; v1 never pretends a codec succeeded
  when the device lacks it — errors are surfaced with a fallback suggestion.

## Sources

- Wikipedia — *Anamorphic format* (squeeze maths, mumps, flare/bokeh physics)
- FilmDaft — *Anamorphic Lenses: Squeeze Factors, Oval Bokeh and Flares*
- ARIOFILM / Cameratech explainers — desqueeze tables, front vs rear element
- Android `MediaCodec`/`MediaMuxer`/`MediaExtractor` docs + Grafika samples
- pzhangleo/android-transcoder — MediaCodec→GL→MediaCodec transcode pattern


## Effect model v1.4 (implementation notes, 2027-01-02)

Grounded in: 1D-convolution anamorphic streak pipelines (bright-pass →
horizontal-only convolution → tint → **additive** blend — cylindrical
elements scatter energy sideways, they never average the scene), plus the
classic references already cited above (blue coating tint, oval bokeh,
motivated streaks only above a luminance threshold).

Changes shipped in v1.4:
- Streak flare: bright-pass squared (hot sources dominate) × exponential
  kernel (e^-2.4t) × 25 horizontal taps, ADDED as tinted energy; centre
  contribution kept separate; soft line bloom hugs the streak.
- Oval bokeh: highlights spread into ovals (smoothstep bright-pass on the
  directional blur) instead of blending the whole frame toward a blur.
- Halation: warm tint × blurred bright-core (thresholded), plus a small
  hot-glow term.
- Lateral CA: edge-weighted, mostly horizontal (cylindrical signature).
- Final: ±1/255 hash dither kills 8-bit banding in skies/bokeh.

## v1.5 notes — crop model & denoise

- **Crop, not stretch.** Real anamorphic squeeze is an *optical* property of
  genuinely squeezed captures; applying it to normal spherical footage just
  stretches pixels (the user's "টেনে যায়া" complaint). The default squeeze is
  therefore 1.00× (import keeps the original aspect; slider/chips remain for
  deliberate simulation), stored under a fresh `params_v2` prefs key so stale
  v1 strings carrying the old squeezed defaults cannot resurrect the haze or
  the stretch. v1.5 additionally makes
  crop the primary reframing tool: a normalized rect (x,y,w,h) in displayed-
  source space, applied by `uCrop` inside the shader BEFORE metadata rotation
  (so crop survives the v1.4 rotation feature), with the overlay, the preview
  height, and all three exporters deriving output dimensions from the same
  rect. WYSIWYG is guaranteed because preview and export run the identical
  fragment path.
- **Denoise model.** RAW/high-ISO colour speckle (green/blue) is mostly
  *chroma* noise. The shader therefore does chroma-only 5-tap cross averaging
  (channel minus luma, averaged, re-added) guarded by an edge term
  `1 − clamp(|Δluma|·4, 0, .9)` so edges never smear, plus gentle 0.22-weight
  luma smoothing for luminance grain. The CPU fallback implements the same
  kernel (host-tested: an isolated green speckle is pulled to neighbours
  while a denoise=0 path stays bit-identical to before).
- **Veil.** The milky look traced to `liftBlacks` default 0.10 raising the
  entire tone curve floor, compounded by strong default flare/halation/bokeh.
  Defaults now: lift 0.05, flare 0.40, halation 0.28, bokeh 0.28 — the
  sliders remain full-range for deliberate looks.
- **RAW handling.** DNG decodes through BitmapFactory (platform support) with
  an ImageDecoder (API 28+) fallback; vendor RAWs (CR2/CR3/NEF/ARW/…) get a
  clear device-support error instead of a crash. A bundled LibRaw was
  rejected for this release: multi-MB NDK dependency, licence/perf risk, and
  CI fragility — revisit if DNG coverage proves insufficient.
