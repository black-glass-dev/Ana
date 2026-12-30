# Export Pipeline & Quality Guarantees

The owner's rule: **"কোয়ালিটি লস করা যাবে না" — quality must not be lost.**
This document is the contract the app implements, word for word. The UI says
the same thing in plain language before every export.

## The honest physics

Effects that change pixels (de-squeeze resampling, flares, grain…) cannot
produce a bit-identical file — anyone claiming otherwise is re-encoding
silently. So Unanamorphic offers two explicit modes and never mixes them up:

### Mode L — Lossless copy (video)
`MediaExtractor → MediaMuxer`, samples copied byte-for-byte.
- Elementary streams **bit-identical**: same codec, resolution, fps, bitrate,
  audio. Zero generational loss, near-instant.
- Lens effects are **not** baked (geometry/pixels unchanged) — the label in
  the export sheet says exactly this.
- Requires muxer-compatible codecs (MP4: H.264/HEVC/MPEG-4 video; AAC/AC3/MP3/
  AMR audio). Anything else is refused with a clear message → use Mode R.

### Mode R — Rendered (video & photo)
Decode (MediaCodec) → SurfaceTexture → the shared LensGL shader → encode.
- **Resolution:** source height preserved; width follows the lens maths
  (native C++ `computeOutputSize`, host-tested), capped only by encoder limits
  with automatic H.264↔HEVC fallback.
- **Frame rate:** source fps preserved.
- **Bitrate:** never below source. Tiers: *Visually lossless* = max(source×2,
  0.32 bits/pixel/frame floor) · *High* = max(source×1.5, 0.22 bpp) ·
  *Source bitrate* = max(source×pixelRatio, 0.12 bpp). Hard clamp 0.5–120 Mbps.
  Exact output size/bitrate/estimated file size are shown **before** export.
- **Audio:** AAC stream-copied untouched; other codecs transcoded to AAC
  (192 kbps stereo / 128 kbps mono). If a device can't decode the audio, the
  export still succeeds video-only **with a warning** — never a silent drop
  presented as success.
- **Codecs:** H.264 (universal) or HEVC/H.265 (smaller; picked only if the
  device has an encoder). I-frames every 2 s for scrubbing/editing.
- **Photos:** PNG = pixel-lossless; JPEG = quality 100. Source decode capped
  at ~32 MP / 8192 px for memory safety, and to the GPU texture limit if
  smaller — any cap is reported in the result message.

### Import integrity
Imports are byte-copies into app cache. The user's original file is opened
read-only and never modified, renamed, or deleted.

## Format support matrix (v1)

| Input | Preview | Mode L | Mode R |
|---|---|---|---|
| MP4/MOV/M4V (H.264/HEVC) | ✅ | ✅ | ✅ |
| WebM (VP8/VP9/Opus) | device-dependent | ➖ (VP9 copy → MP4 not muxable) | ✅ if device decodes |
| MKV (H.264/HEVC) | device-dependent | ➖ | ✅ if device decodes |
| 3GP, TS, others | device-dependent | ➖ | ✅ if device decodes |
| JPG/PNG/WebP/HEIF photos | ✅ | n/a | ✅ PNG/JPG out |

"Device-dependent" = relies on the phone's built-in codecs (the same codecs
its gallery uses). Unsupported files produce a readable error, never a crash.
Bundled FFmpeg for exotic containers is a v2 option (see ROADMAP) — it would
add tens of MB plus LGPL/GPL obligations, so it is not shipped silently.

## Known limitations (documented, not hidden)

- HDR/10-bit sources are tone-mapped by the platform decoder into the SDR
  shader path in v1; the Bypass preset is pixel-faithful in geometry.
- Oval bokeh is *simulated* from image brightness (no depth map in v1).
- Long exports should keep the app open (a partial WakeLock is held; a
  foreground-service export is on the roadmap).
