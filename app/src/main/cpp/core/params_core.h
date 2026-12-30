// params_core.h — platform-independent maths for Unanamorphic.
// This header + params_core.cpp have NO Android dependencies so the exact
// same code paths that run on-device are compiled and unit-tested on a host
// (see native/tests/test_core.cpp and the CI "Host C++ tests" step).
#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>

namespace unanamorphic {

struct OutputRequest {
    int32_t srcWidth = 0;
    int32_t srcHeight = 0;
    float squeeze = 1.5f;      // >= 1.0 (clamped defensively in the core)
    int32_t squeezeMode = 0;   // 0 = de-squeeze (widen), 1 = squeeze (narrow)
    float targetAspect = 0.0f; // 0 = automatic (srcAR * squeeze^±1)
    int32_t maxWidth = 0;      // 0 = no cap
    int32_t maxHeight = 0;     // 0 = no cap
};

struct OutputSize {
    int32_t width = 16;
    int32_t height = 16;
};

inline float clampFloat(float v, float lo, float hi) {
    return std::min(hi, std::max(lo, v));
}

inline int32_t toEven(int32_t v) {
    // Codecs (H.264/HEVC + most muxers) require even dimensions.
    return (v & 1) ? v + 1 : v;
}

// Computes the export raster for a de-squeeze/squeeze operation.
// Invariant: source height is preserved (anamorphic optics keep the vertical
// axis untouched — all of the change happens horizontally, exactly like real
// cylindrical glass). Width = height * desiredAspect, even-rounded, capped.
OutputSize computeOutputSize(const OutputRequest& req);

// Aspect-correct de-squeeze result for preview letterboxing.
inline float displayAspect(int32_t srcW, int32_t srcH, float squeeze, int32_t squeezeMode,
                           float targetAspect) {
    if (srcW <= 0 || srcH <= 0) return 16.0f / 9.0f;
    const float srcAR = static_cast<float>(srcW) / static_cast<float>(srcH);
    if (targetAspect > 0.0f) return targetAspect;
    const float s = clampFloat(squeeze, 0.5f, 3.0f);
    return squeezeMode == 1 ? srcAR / s : srcAR * s;
}

// Scales a source bitrate to an output raster, clamped to sane encoder
// limits. Never returns less than the requested quality floor unless the
// caller explicitly passes a factor < 1 (the Kotlin presets pass >= 1.0).
int64_t scaledBitrateBps(int64_t srcBitrateBps, double pixelRatio, double factor);

}  // namespace unanamorphic
