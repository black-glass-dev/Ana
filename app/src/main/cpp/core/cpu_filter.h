// cpu_filter.h — CPU fallback image filter (RGBA8).
// Used only if OpenGL ES is unavailable for a still-image export. The GPU
// shader (render/Shaders.kt) is the primary path; this kernel implements the
// same core operations (de-squeeze resample, lateral CA, vignette, lifted
// blacks, grain) deterministically so behaviour is testable on a host.
#pragma once

#include <cstdint>
#include <vector>

namespace unanamorphic {

struct CpuFilterParams {
    float squeeze = 1.5f;
    float chromaticAberration = 0.0f;  // 0..1 (scaled internally)
    float vignette = 0.0f;             // 0..1
    float liftBlacks = 0.0f;           // 0..1
    float grain = 0.0f;                // 0..1
    float denoise = 0.0f;              // 0..1 chroma-weighted noise reduction
    uint32_t seed = 0x9E3779B9u;
};

// Transforms [inW x inH] RGBA8 -> newly allocated RGBA8 at the de-squeezed
// size (height preserved, width * squeeze, even-rounded). Returns empty
// vector only on invalid input.
std::vector<uint8_t> applyCpuFilter(const uint8_t* rgba, int32_t inW, int32_t inH,
                                    const CpuFilterParams& params, int32_t& outW, int32_t& outH);

}  // namespace unanamorphic
