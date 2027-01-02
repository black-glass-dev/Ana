#include "cpu_filter.h"

#include <cmath>
#include "params_core.h"

namespace unanamorphic {
namespace {

inline float clamp01(float v) { return clampFloat(v, 0.0f, 1.0f); }

inline uint32_t hash32(uint32_t x) {
    // xorshift/multiply hash — deterministic grain without <random> state.
    x ^= x << 13;
    x ^= x >> 17;
    x ^= x << 5;
    x *= 0x2545F4914F6CDD1DULL >> 32;
    return x;
}

inline float sampleChannel(const uint8_t* rgba, int32_t w, int32_t h, float fx, float fy, int ch) {
    // Bilinear sample with edge clamp.
    fx = clampFloat(fx, 0.0f, static_cast<float>(w - 1));
    fy = clampFloat(fy, 0.0f, static_cast<float>(h - 1));
    const int32_t x0 = static_cast<int32_t>(fx);
    const int32_t y0 = static_cast<int32_t>(fy);
    const int32_t x1 = (x0 + 1 < w) ? x0 + 1 : x0;
    const int32_t y1 = (y0 + 1 < h) ? y0 + 1 : y0;
    const float tx = fx - static_cast<float>(x0);
    const float ty = fy - static_cast<float>(y0);
    auto px = [&](int32_t x, int32_t y) -> float {
        return static_cast<float>(rgba[(static_cast<size_t>(y) * w + x) * 4 + ch]) / 255.0f;
    };
    const float top = px(x0, y0) * (1.0f - tx) + px(x1, y0) * tx;
    const float bot = px(x0, y1) * (1.0f - tx) + px(x1, y1) * tx;
    return top * (1.0f - ty) + bot * ty;
}

}  // namespace

std::vector<uint8_t> applyCpuFilter(const uint8_t* rgba, int32_t inW, int32_t inH,
                                    const CpuFilterParams& params, int32_t& outW, int32_t& outH) {
    outW = 0;
    outH = 0;
    if (rgba == nullptr || inW <= 0 || inH <= 0) return {};

    const OutputRequest req{inW, inH, params.squeeze, 0, 0.0f, 0, 0};
    const OutputSize size = computeOutputSize(req);
    outW = size.width;
    outH = size.height;

    std::vector<uint8_t> dst(static_cast<size_t>(outW) * outH * 4);

    // Denoise pre-pass (mirrors the GPU shader): chroma-weighted 5-tap cross
    // average with an edge guard, plus gentle luma smoothing. Operates on a
    // copy so later stages (CA offsets, de-squeeze resample) read clean pixels.
    std::vector<uint8_t> src;
    const uint8_t* sourcePx = rgba;
    const float dn = clamp01(params.denoise);
    if (dn > 0.001f) {
        src.assign(rgba, rgba + static_cast<size_t>(inW) * inH * 4);
        auto tap = [&src, inW, inH](int32_t x, int32_t y) -> const uint8_t* {
            x = static_cast<int32_t>(clampFloat(static_cast<float>(x), 0.0f,
                                                static_cast<float>(inW - 1)));
            y = static_cast<int32_t>(clampFloat(static_cast<float>(y), 0.0f,
                                                static_cast<float>(inH - 1)));
            return &src[(static_cast<size_t>(y) * inW + x) * 4];
        };
        auto lum = [](const uint8_t* p) -> float {
            return (0.2126f * p[0] + 0.7152f * p[1] + 0.0722f * p[2]) / 255.0f;
        };
        for (int32_t y = 0; y < inH; ++y) {
            for (int32_t x = 0; x < inW; ++x) {
                const uint8_t* c = tap(x, y);
                const uint8_t* n1 = tap(x + 1, y);
                const uint8_t* n2 = tap(x - 1, y);
                const uint8_t* n3 = tap(x, y + 1);
                const uint8_t* n4 = tap(x, y - 1);
                const float l0 = lum(c);
                const float ln = (lum(n1) + lum(n2) + lum(n3) + lum(n4)) * 0.25f;
                const float edgeGuard = 1.0f - clamp01(std::abs(l0 - ln) * 4.0f) * 0.9f;
                const float mixAmt = dn * edgeGuard;
                // Chroma-only averaging kills colour speckle, keeps detail.
                float rgb[3];
                for (int ch = 0; ch < 3; ++ch) {
                    const float c0 = static_cast<float>(c[ch]) / 255.0f;
                    const float q1 = static_cast<float>(n1[ch]) / 255.0f;
                    const float q2 = static_cast<float>(n2[ch]) / 255.0f;
                    const float q3 = static_cast<float>(n3[ch]) / 255.0f;
                    const float q4 = static_cast<float>(n4[ch]) / 255.0f;
                    const float chromaAvg =
                        ((c0 - l0) + (q1 - lum(n1)) + (q2 - lum(n2)) +
                         (q3 - lum(n3)) + (q4 - lum(n4))) / 5.0f;
                    const float cleaned = l0 + chromaAvg;
                    rgb[ch] = c0 + (cleaned - c0) * mixAmt;
                }
                const float lumaAvg = (l0 + ln) * 0.5f;
                for (int ch = 0; ch < 3; ++ch) {
                    rgb[ch] += (lumaAvg - rgb[ch]) * (dn * 0.22f);
                    src[(static_cast<size_t>(y) * inW + x) * 4 + ch] =
                        static_cast<uint8_t>(std::lround(clamp01(rgb[ch]) * 255.0f));
                }
            }
        }
        sourcePx = src.data();
    }

    const float squeeze = clampFloat(params.squeeze, 1.0f, 3.0f);
    const float caPx = clamp01(params.chromaticAberration) * 0.01f;  // fraction of width
    const float vig = clamp01(params.vignette);
    const float lift = clamp01(params.liftBlacks) * 0.25f;

    for (int32_t y = 0; y < outH; ++y) {
        const float v = (static_cast<float>(y) + 0.5f) / static_cast<float>(outH);  // 0..1
        const float sy = v * static_cast<float>(inH - 1);
        for (int32_t x = 0; x < outW; ++x) {
            const float u = (static_cast<float>(x) + 0.5f) / static_cast<float>(outW);
            // Inverse de-squeeze: display u -> source u (centre-anchored).
            float su = (u - 0.5f) / squeeze + 0.5f;
            const float sx = su * static_cast<float>(inW - 1);

            // Lateral CA: channels pushed radially outward from centre.
            const float dx = su - 0.5f;
            const float dy = v - 0.5f;
            const float ca = caPx * std::sqrt(dx * dx + dy * dy) * static_cast<float>(inW);
            const float ox = (std::abs(dx) > 1e-6f) ? (dx / std::sqrt(dx * dx + dy * dy + 1e-9f)) : 0.0f;
            const float oy = (std::abs(dy) > 1e-6f) ? (dy / std::sqrt(dx * dx + dy * dy + 1e-9f)) : 0.0f;

            float r = sampleChannel(sourcePx, inW, inH, sx + ox * ca, sy + oy * ca, 0);
            float g = sampleChannel(sourcePx, inW, inH, sx, sy, 1);
            float b = sampleChannel(sourcePx, inW, inH, sx - ox * ca, sy - oy * ca, 2);

            // Vignette (elliptical falloff).
            const float d2 = dx * dx * 1.6f + dy * dy * 2.2f;
            const float vfactor = 1.0f - vig * 0.75f * clamp01(d2 * 1.4f);

            // Grain (deterministic per-pixel).
            float grainTerm = 0.0f;
            if (params.grain > 0.0f) {
                const uint32_t hsh = hash32(params.seed ^ (static_cast<uint32_t>(y) * 1973u) ^
                                            (static_cast<uint32_t>(x) * 9277u));
                grainTerm = (static_cast<float>(hsh & 0xFFFFu) / 32767.5f - 1.0f) *
                            clamp01(params.grain) * 0.18f;
            }

            auto finish = [&](float c) -> uint8_t {
                c = c * vfactor;
                c = c * (1.0f - lift) + lift;
                c = clamp01(c + grainTerm);
                return static_cast<uint8_t>(std::lround(c * 255.0f));
            };

            uint8_t* o = &dst[(static_cast<size_t>(y) * outW + x) * 4];
            o[0] = finish(r);
            o[1] = finish(g);
            o[2] = finish(b);
            o[3] = 255;
        }
    }
    return dst;
}

}  // namespace unanamorphic
