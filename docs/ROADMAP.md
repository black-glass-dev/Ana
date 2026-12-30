# Roadmap

## v1.0 (this drop) — player + simulator + exporter
- [x] GPU lens player (de-squeeze, mumps, distortion, oval-bokeh sim, streak
      flares, halation, CA, vignette, coating tint, grain)
- [x] 7 presets + user presets (save/load/delete on device)
- [x] Lossless-copy export + rendered video export (H.264/HEVC, audio copy/
      transcode) + PNG/JPEG-q100 photo export
- [x] C++17/NDK core with host tests · JVM unit tests · CI APK artifacts
- [ ] **Owner device QA** (docs/TESTING-CHECKLIST.md) ← current step

## v1.1 — polish from QA findings
- Rotation-direction fix if the checklist flags it; shader cost tuning for
  low-end GPUs (tap reduction / half-res flare pass)
- R8 minify + resource shrinking (after device QA proves no reflection break)
- Foreground-service background export with notification progress
- Remember recent files; "Open with Unanamorphic" intent filters (video/photo)

## v1.2 — depth & realism
- Depth-aware bokeh: use Android Depth API / portrait-mode disparity where
  the device provides it; ML depth fallback evaluated
- Glow/bloom pass (proper ping-pong blur) replacing single-pass halation
- HDR-aware path (10-bit decode → tonemap in shader) for HEVC HDR sources
- Camera monitor mode: live viewfinder with de-squeeze + guides for shooting
  through real anamorphic adapters (separate feature, needs camera QA)

## v2 — power features
- Optional FFmpeg module (exotic containers: AVI/FLV/odd MKVs) behind a
  dynamic feature / separate flavour — licensing reviewed first (LGPL build
  of ffmpeg itself; no GPL x264/x265 in the Play flavour)
- Batch export queue; side-by-side A/B compare (Bypass wipe)
- Per-clip trim (in/out) before export; batch photo folder processing
- LUT import (.cube) applied after the lens finish
- Desktop-companion preset sync via export/import JSON (still fully offline)

## Explicit non-goals
Accounts/cloud, ads, tracking, subscriptions in v1. If monetisation comes,
it will be a one-time "Pro" unlock for power features — never ads in a tool.
