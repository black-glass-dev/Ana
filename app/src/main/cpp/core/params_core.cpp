#include "params_core.h"

namespace unanamorphic {

OutputSize computeOutputSize(const OutputRequest& req) {
    OutputSize out;
    if (req.srcWidth <= 0 || req.srcHeight <= 0) {
        return out;  // defensive 16x16; callers validate before this happens
    }

    const float desiredAR = displayAspect(req.srcWidth, req.srcHeight, req.squeeze,
                                          req.squeezeMode, req.targetAspect);

    // Height-preserving rule (see header): width follows the aspect.
    int32_t w = static_cast<int32_t>(std::lround(static_cast<float>(req.srcHeight) * desiredAR));
    int32_t h = req.srcHeight;

    // Respect caps by uniform down-scale (never distort the geometry).
    const bool overW = req.maxWidth > 0 && w > req.maxWidth;
    const bool overH = req.maxHeight > 0 && h > req.maxHeight;
    if (overW || overH) {
        float scale = 1.0f;
        if (overW) scale = std::min(scale, static_cast<float>(req.maxWidth) / static_cast<float>(w));
        if (overH) scale = std::min(scale, static_cast<float>(req.maxHeight) / static_cast<float>(h));
        w = static_cast<int32_t>(std::lround(static_cast<float>(w) * scale));
        h = static_cast<int32_t>(std::lround(static_cast<float>(h) * scale));
    }

    out.width = std::max<int32_t>(16, toEven(w));
    out.height = std::max<int32_t>(16, toEven(h));
    return out;
}

int64_t scaledBitrateBps(int64_t srcBitrateBps, double pixelRatio, double factor) {
    constexpr int64_t kMin = 512'000;      // 0.5 Mbps floor
    constexpr int64_t kMax = 120'000'000;  // 120 Mbps ceiling (4K-class headroom)
    double v;
    if (srcBitrateBps > 0) {
        const double ratio = (pixelRatio > 0.0 && std::isfinite(pixelRatio)) ? pixelRatio : 1.0;
        v = static_cast<double>(srcBitrateBps) * ratio * factor;
    } else {
        // Unknown source bitrate: caller supplies pixelRatio = outPixels and
        // factor already includes a bits-per-pixel budget; handled in Kotlin.
        // Fall back to a safe mid-range value rather than 0.
        v = 12'000'000.0 * factor;
    }
    if (!std::isfinite(v) || v <= 0.0) v = 12'000'000.0;
    const auto clamped = static_cast<int64_t>(std::min<double>(kMax, std::max<double>(kMin, v)));
    return clamped;
}

}  // namespace unanamorphic
