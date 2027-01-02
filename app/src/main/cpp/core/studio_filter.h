// studio_filter.h — float32 "studio" still-image pipeline (16-bit in/out).
// The premium export path for RAW/high-quality photos: everything is
// processed in 32-bit float and handed back as 16-bit RGB, mirroring the
// GPU shader math (same formulas, same order) so results match the preview.
#pragma once

#include <cstdint>
#include <vector>

namespace unanamorphic {

struct StudioParams {
    float squeeze = 1.0f;
    int squeezeMode = 0;
    float targetAspect = 0.0f;   // 0 = automatic (source AR × squeeze)
    float mumps = 0.0f;
    float edgeDistortion = 0.0f;
    float flareIntensity = 0.0f;
    float flareLength = 0.0f;
    float flareThreshold = 0.72f;
    float flareHue = 215.0f;
    float flareSaturation = 0.0f;
    float halation = 0.0f;
    float bokehBlur = 0.0f;
    float ovalBokeh = 0.0f;
    float edgeSoftness = 0.0f;
    float astigmatism = 0.0f;
    float chromaticAberration = 0.0f;
    float vignette = 0.0f;
    float liftBlacks = 0.0f;
    float contrastCurve = 0.0f;
    float saturation = 1.0f;
    float coatingTint = 0.0f;
    float tintHue = 220.0f;
    float grain = 0.0f;
    float grainSize = 1.0f;
    float denoise = 0.0f;
    int rotation = 0;               // metadata + user rotation (0/90/180/270)
    int flipH = 0;                  // user horizontal flip
    int flipV = 0;                  // user vertical flip
    float crop[4] = {0.0f, 0.0f, 1.0f, 1.0f};  // displayed-source rect x,y,w,h
};

// 16-bit RGB interleaved -> processed 16-bit RGB at the de-squeezed size.
// Multi-threaded across row bands; deterministic (no RNG state, fixed seed).
std::vector<uint16_t> studioProcess(const uint16_t* rgb, int32_t inW, int32_t inH,
                                    const StudioParams& p,
                                    int32_t& outW, int32_t& outH);

}  // namespace unanamorphic
