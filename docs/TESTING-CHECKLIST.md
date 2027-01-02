# Device Testing Checklist (owner QA)

CI proves the app *builds* and the maths is right. Only a real phone proves
the *experience*. Work through this list top-to-bottom on your phone, in
order, and report anything that fails with: preset name + slider values +
file type (screen recording helps!). — CI শুধু বিল্ড ও ম্যাথস যাচাই করে;
আসল অভিজ্ঞতা যাচাই হবে আপনার ফোনে। নিচের চেকলিস্টটা ধারাবাহিকভাবে করুন।

## 1. Install & first launch
- [ ] APK installs (allow "install unknown apps" if prompted), icon looks right
- [ ] App opens without crash; empty state shows Import / Test chart
- [ ] Buttons/pills spring-pop when pressed; tab switches slide panels in
- [ ] **Status chip** at the top of the player should read like
      `full shader · N frames · ready` — if it says `FALLBACK shader` or
      `shader UNAVAILABLE`, the GPU rejected the lens shader (effects limited)
      — report it via Share diagnostics
- [ ] **If it ever crashes:** reopen the app → **Lens tab → Share diagnostics**
      → send that text. It contains the exact crash stack trace — that is how
      the fix gets made (the app now records crashes instead of dying silently).
- [ ] Title bar shows **C++ NDK** badge (means the native lib loaded). If it
      says "Kotlin", report it — specify phone model.

## 2. Test chart (no footage needed)
- [ ] Open **Test chart** → circles are round in Bypass preset
- [ ] Classic 2× preset → circles stretch wide; black-strip dots grow long
      horizontal blue streaks; grid lines near edges bow slightly
- [ ] Vintage preset → amber streaks, obvious grain, soft corners
- [ ] Drag each slider in Geometry/Flares/Bokeh/Optics/Colour → preview
      updates live and smoothly
- [ ] Guides toggle hides/shows the overlay; blue frame shows current aspect

## 3. Your own video (the real test)
- [ ] Import a normal phone MP4 → plays, scrub bar works, −1f/+1f step
- [ ] Portrait phone video (rotation metadata) → plays **upright**
      (⚠️ if it plays sideways/upside-down, report the phone + file — the
      rotation direction is a one-line fix)
- [ ] Squeezed anamorphic-style footage (people look tall/thin) → De-squeeze
      2× makes them normal again
- [ ] Flare test: bright lights/headlights at night → horizontal streaks

## 4. Your own photo
- [ ] Import a JPG → preview sharp, sliders work, portrait EXIF photo upright

## 5. Export — video (check quality mercilessly)
- [ ] Rendered export (Modern 1.5×, High) → opens in Gallery, plays smoothly,
      sound present & in sync, resolution/fps match the sheet's promise
- [ ] Compare exported frame-by-frame vs original (Bypass preset): no mush,
      no banding surprises, no dropped frames
- [ ] Lossless copy export → file plays; check size ≈ original (copy, so
      near-identical); note effects are NOT baked (expected)
- [ ] HEVC export (if offered) → plays in Gallery/YouTube upload test
- [ ] Cancel an export mid-way → app stays healthy, no leftover huge temp files
- [ ] Exported file location: Gallery → Movies/Unanamorphic most likely

## 6. Export — photo
- [ ] PNG export → pixel-peppy, opens fine, compare vs original at 200% zoom
- [ ] JPEG export → much smaller, still clean

## 7. Abuse it (studio apps must not die)
- [ ] Very long video (10+ min), 4K video, HEVC video, screen recording
- [ ] Huge photo (main-camera 48MP+) — watch for slowness/crash; report size
- [ ] Rotate phone during playback; background the app during preview
- [ ] Try a weird file (WhatsApp forward, .mkv, .webm) → expect either
      success or a *readable* error, never a crash

## 8. Crop (v1.5 — the squeeze no longer stretches)
- [ ] Import a normal (non-squeezed) video/photo → the picture must look
      UNSTRETCHED now (defaults no longer apply a squeeze factor)
- [ ] Lens tab → "Crop" card → tap "✂ Crop" → dimmed frame with blue crop box
- [ ] Drag a corner handle → box resizes freely; drag inside → box moves
- [ ] Preview updates LIVE while dragging; what you see is what exports
- [ ] Tap "✓ Done" → crop box hides; "Reset full" → box snaps back to full frame
- [ ] Aspect presets (2.39 / 2.00 / 1.85 / 16:9 / 4:3) → box snaps to that
      shape, centred, and you can still drag it around afterwards
- [ ] Crop a corner of a photo → export → exported image contains exactly the
      cropped region, sharp, at the cropped size (no stretching, no letterbox)
- [ ] Crop a video → rendered export → plays cropped, AR matches the crop box
- [ ] Rotate media ±90° → crop box resets (expected: crop lives in the
      displayed frame); re-crop and export again
- [ ] Tiny crop (near the minimum) → still smooth, no crash

## 9. Noise reduction (v1.5 — RAW / high-ISO colour speckle)
- [ ] Import a RAW/DNG (or a dark high-ISO JPEG) → green/blue speckle visibly
      reduced by default (Noise reduction slider = 0.25)
- [ ] Lens tab → Optics group → "Noise reduction" 0 → speckle returns;
      0.6–1.0 → strong smoothing, fine detail should mostly survive
- [ ] Edges stay crisp (text, window frames) — denoise must not smear lines
- [ ] Export a denoised photo → exported file matches the preview

## 10. Look & veil (v1.5)
- [ ] Default look: picture should be clean/punchy — NO milky white haze
- [ ] "Lift blacks" slider low (0.05 default) → deep blacks back; slider still
      reaches 1.0 if you want the faded-film look on purpose
- [ ] Flare/halation/bokeh defaults feel softer; sliders still span 0–1

## 11. Crop WYSIWYG (v1.6)
- [ ] ✂ Crop → the FULL frame is visible with the dimmed-out box (editor style)
- [ ] Inside the box: image is NOT stretched and NOT white-washed anymore
- [ ] Drag the box → it moves; pinch gestures do NOT trigger while cropping
- [ ] ✓ Done → the preview refits to the cropped region, SHARP and unstretched
- [ ] Portrait crop (taller than wide) → the player box goes portrait properly
- [ ] Export the crop → matches the preview exactly, correct size, no stretch
- [ ] Video crop → rendered export follows the same crop

## 12. Flip & orientation (v1.6)
- [ ] Import the DNG/photo that looked mirrored → preview now matches Gallery
- [ ] Media rotation & flip card → Flip H / Flip V toggle, preview mirrors live
- [ ] Rendered export carries the flip; lossless copy does not (expected)
- [ ] Rotate 90° still works with flip applied

## 13. Viewfinder zoom (v1.6)
- [ ] Pinch on the picture → zooms in, SHARP (full-resolution texture)
- [ ] Drag while zoomed → pans; image never smears at the edges
- [ ] Double-tap → zoom resets to 1×
- [ ] Zoom is inspection-only: exports are always the full (cropped) frame
- [ ] Hold-press (Before/After) still works at 1× zoom

## 14. Film grain & noise (v1.6)
- [ ] Grain slider mid-level → grain looks like fine FILM texture, no squares
- [ ] Zoom 400% into an exported photo → grain is tiny clumps, NOT boxes
- [ ] Video preview with grain → grain visibly ANIMATES frame to frame
- [ ] Photo preview with grain → grain is a STABLE plate (no flicker on edits)
- [ ] RAW (DNG) import → clean decode, no red/orange blotch cells in the sky
- [ ] Noise reduction slider → 2-scale smoothing, edges stay crisp
- [ ] Export sheet (photo) → "PNG · 16-bit · studio float" option exists;
      exporting it produces a 16-bit PNG that matches the preview

## Report format
`Phone model · Android version · file (type/res/duration) · preset+sliders ·
what happened (screenshot/video)` — one bug per message is fastest.
