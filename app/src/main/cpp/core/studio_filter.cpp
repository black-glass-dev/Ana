// studio_filter.cpp — float32 studio pipeline. Mirrors render/Shaders.kt
// (same warp -> CA -> denoise -> blurs -> bokeh spread -> halation -> streak
// flare -> highlight knee -> colour finish -> film grain -> dither order and
// formulas) so a studio PNG-16 export matches the on-device preview.
// Deterministic, multi-threaded across row bands, no RNG state.
#include "studio_filter.h"

#include <algorithm>
#include <cmath>
#include <thread>
#include <vector>

#include "params_core.h"

namespace unanamorphic {
namespace {

inline float clamp01(float v) { return clampFloat(v, 0.0f, 1.0f); }

inline float smoothstepf(float e0, float e1, float x) {
    const float t = clampFloat((x - e0) / (e1 - e0), 0.0f, 1.0f);
    return t * t * (3.0f - 2.0f * t);
}

inline float luminance(float r, float g, float b) {
    return 0.299f * r + 0.587f * g + 0.114f * b;
}

// Mirrors hsl2rgb() in the shader.
void hsl2rgb(float h, float s, float l, float* out) {
    h = h / 360.0f;
    h -= std::floor(h);
    const float c = (1.0f - std::fabs(2.0f * l - 1.0f)) * s;
    const float x = c * (1.0f - std::fabs(std::fmod(h * 6.0f, 2.0f) - 1.0f));
    const float m = l - c * 0.5f;
    if (h < 1.0f / 6.0f)      { out[0] = c; out[1] = x; out[2] = 0.0f; }
    else if (h < 2.0f / 6.0f) { out[0] = x; out[1] = c; out[2] = 0.0f; }
    else if (h < 3.0f / 6.0f) { out[0] = 0.0f; out[1] = c; out[2] = x; }
    else if (h < 4.0f / 6.0f) { out[0] = 0.0f; out[1] = x; out[2] = c; }
    else if (h < 5.0f / 6.0f) { out[0] = x; out[1] = 0.0f; out[2] = c; }
    else                      { out[0] = c; out[1] = 0.0f; out[2] = x; }
    out[0] += m; out[1] += m; out[2] += m;
}

inline float hash21(float px, float py) {
    float x = px * 234.34f;
    float y = py * 435.345f;
    x -= std::floor(x);
    y -= std::floor(y);
    const float d = x * (y + 34.23f) + y * (x + 34.23f);
    const float v = x * y + d;
    return v - std::floor(v);
}

// Smooth value noise in [0,1] — bilinear over hashed lattice corners, so
// grain clumps are continuous blobs, never square blocks.
inline float valueNoise(float x, float y) {
    const float xi = std::floor(x);
    const float yi = std::floor(y);
    float fx = x - xi;
    float fy = y - yi;
    fx = fx * fx * (3.0f - 2.0f * fx);
    fy = fy * fy * (3.0f - 2.0f * fy);
    const float a = hash21(xi, yi);
    const float b = hash21(xi + 1.0f, yi);
    const float c = hash21(xi, yi + 1.0f);
    const float d = hash21(xi + 1.0f, yi + 1.0f);
    const float top = a * (1.0f - fx) + b * fx;
    const float bot = c * (1.0f - fx) + d * fx;
    return top * (1.0f - fy) + bot * fy;
}

// Bilinear sampler over the stored-frame buffer (full frame; crop/flip/
// rotation are resolved into the sampled coordinate before calling).
struct Source {
    const uint16_t* rgb;
    int w;
    int h;
    inline void sample(float u, float v, float* out) const {
        u = clampFloat(u, 0.0f, 1.0f) * static_cast<float>(w - 1);
        v = clampFloat(v, 0.0f, 1.0f) * static_cast<float>(h - 1);
        const int x0 = static_cast<int>(u);
        const int y0 = static_cast<int>(v);
        const int x1 = std::min(x0 + 1, w - 1);
        const int y1 = std::min(y0 + 1, h - 1);
        const float tx = u - static_cast<float>(x0);
        const float ty = v - static_cast<float>(y0);
        const size_t i00 = (static_cast<size_t>(y0) * w + x0) * 3;
        const size_t i10 = (static_cast<size_t>(y0) * w + x1) * 3;
        const size_t i01 = (static_cast<size_t>(y1) * w + x0) * 3;
        const size_t i11 = (static_cast<size_t>(y1) * w + x1) * 3;
        for (int ch = 0; ch < 3; ++ch) {
            const float top = (static_cast<float>(rgb[i00 + ch]) * (1.0f - tx) +
                               static_cast<float>(rgb[i10 + ch]) * tx) / 65535.0f;
            const float bot = (static_cast<float>(rgb[i01 + ch]) * (1.0f - tx) +
                               static_cast<float>(rgb[i11 + ch]) * tx) / 65535.0f;
            out[ch] = top * (1.0f - ty) + bot * ty;
        }
    }
};

struct Ctx {
    Source src;
    int outW;
    int outH;
    float displayAR;
    float dstAR;
    float effStretch;
    float rot;
    // crop window (displayed-source space)
    float cropX;
    float cropY;
    float cropW;
    float cropH;
    bool flipH;
    bool flipV;
    // tint caches
    float flareTint[3];
    float coatingTint[3];
    float warmTint[3];
    float flareReach;
    float grainPeriod;
    float clumpPeriod;
    // params (copied for cache-friendly access)
    float mumps, edgeDistortion, flareIntensity, flareThreshold, flareSaturation;
    float halation, bokehBlur, ovalBokeh, edgeSoftness, astigmatism;
    float chromaticAberration, vignette, liftBlacks, contrastCurve, saturation;
    float coatingTintAmt, grain, grainSize, denoise;
    float KNEE = 0.82f;

    // displayed-source uv -> stored-frame uv (metadata rotation).
    inline void toStored(float uu, float vv, float* o) const {
        if (rot > 45.0f && rot < 135.0f)       { o[0] = 1.0f - vv; o[1] = uu; }
        else if (rot > 135.0f && rot < 225.0f) { o[0] = 1.0f - uu; o[1] = 1.0f - vv; }
        else if (rot > 225.0f && rot < 315.0f) { o[0] = vv; o[1] = 1.0f - uu; }
        else                                   { o[0] = uu; o[1] = vv; }
    }

    // Mirrors sampleAt(): flip -> crop window -> rotation -> bilinear sample.
    inline void sampleDisplayed(float suvX, float suvY, float* out) const {
        float tX = flipH ? (1.0f - suvX) : suvX;
        float tY = flipV ? (1.0f - suvY) : suvY;
        float dX = cropX + tX * cropW;
        float dY = cropY + tY * cropH;
        float s[2];
        toStored(dX, dY, s);
        src.sample(s[0], s[1], out);
    }
};

void processBand(const Ctx& c, const StudioParams& p, uint16_t* dst,
                 int y0, int y1) {
    const float outWf = static_cast<float>(c.outW);
    const float outHf = static_cast<float>(c.outH);
    const float srcPxW = static_cast<float>(c.src.w);
    const float srcPxH = static_cast<float>(c.src.h);
    const float texX = 1.0f / outWf;
    const float texY = 1.0f / outHf;
    const float baseRadius = std::max(c.outW, c.outH) * 0.0045f;
    const float vLen = baseRadius * (0.5f + clamp01(p.ovalBokeh) * 1.6f);
    const float hLen = baseRadius * (1.3f - clamp01(p.ovalBokeh) * 0.6f);
    const float flareDenom = std::max(1.0f - clamp01(p.flareThreshold), 0.02f);

    for (int oy = y0; oy < y1; ++oy) {
        const float uvY = (static_cast<float>(oy) + 0.5f) / outHf;
        for (int ox = 0; ox < c.outW; ++ox) {
            const float uvX = (static_cast<float>(ox) + 0.5f) / outWf;

            // ---- warp: cover-crop -> bow -> mumps -> un-squeeze ------------
            float cuvX = uvX;
            float cuvY = uvY;
            if (c.displayAR > c.dstAR) {
                cuvX = 0.5f + (uvX - 0.5f) * (c.dstAR / c.displayAR);
            } else if (c.dstAR > 0.0f) {
                cuvY = 0.5f + (uvY - 0.5f) * (c.displayAR / c.dstAR);
            }
            float px = cuvX - 0.5f;
            float py = cuvY - 0.5f;
            const float prX = px * c.displayAR;
            const float r2 = prX * prX + py * py;
            const float r = std::sqrt(r2);
            px += clamp01(p.edgeDistortion) * 0.10f * px * r2;
            py += clamp01(p.edgeDistortion) * 0.025f * py * r2;
            const float mumpsFall = smoothstepf(0.02f, 0.55f, r);
            float stretch = c.effStretch *
                (1.0f + clamp01(p.mumps) * (0.28f - 0.56f * mumpsFall));
            stretch = std::max(stretch, 0.05f);
            const float suvX = 0.5f + px / stretch;
            const float suvY = 0.5f + py;

            const float radN = std::sqrt(
                (uvX - 0.5f) * (uvX - 0.5f) * c.displayAR * c.displayAR +
                (uvY - 0.5f) * (uvY - 0.5f)) /
                std::max(std::sqrt(0.25f * c.displayAR * c.displayAR + 0.25f), 0.001f);
            const float edgeMask = smoothstepf(0.35f, 1.0f, radN);

            // ---- lateral CA ------------------------------------------------
            const float dirX = suvX - 0.5f;
            const float dirY = suvY - 0.5f;
            const float radC = std::sqrt(dirX * dirX * c.displayAR * c.displayAR +
                                         dirY * dirY);
            float caX = 0.0f;
            float caY = 0.0f;
            if (radC > 0.0001f) {
                const float amt = clamp01(p.chromaticAberration) * 0.014f * radC;
                caX = (dirX / radC) * amt * (1.0f + 0.8f * edgeMask);
                caY = (dirY / radC) * amt * (0.6f + 0.6f * edgeMask);
            }
            float col[3];
            float centre[3];
            float sR[3];
            float sB[3];
            {
                float rs[2];
                float bs[2];
                float cs[2];
                c.toStored(suvX + caX, suvY + caY, rs);
                c.toStored(suvX - caX, suvY - caY, bs);
                c.toStored(suvX, suvY, cs);
                c.src.sample(rs[0], rs[1], sR);
                c.src.sample(bs[0], bs[1], sB);
                c.src.sample(cs[0], cs[1], centre);
            }
            col[0] = sR[0];
            col[1] = centre[1];
            col[2] = sB[2];

            // ---- 2-scale chroma/luma denoise (bilateral, RAW speckle) ------
            if (p.denoise > 0.001f) {
                const float dn = clamp01(p.denoise);
                const float px1 = 1.4f / srcPxW;
                const float px2 = 3.2f / srcPxW;
                const float py1 = 1.4f / srcPxH;
                const float py2 = 3.2f / srcPxH;
                const float offsets[8][2] = {
                    {px1, 0}, {-px1, 0}, {0, py1}, {0, -py1},
                    {px2, py2}, {-px2, py2}, {px2, -py2}, {-px2, -py2}
                };
                const float l0 = luminance(col[0], col[1], col[2]);
                float chromaAvg[3] = {col[0] - l0, col[1] - l0, col[2] - l0};
                float lnSum = 0.0f;
                float nb[3];
                for (int i = 0; i < 8; ++i) {
                    c.sampleDisplayed(suvX + offsets[i][0], suvY + offsets[i][1], nb);
                    const float ln = luminance(nb[0], nb[1], nb[2]);
                    lnSum += ln;
                    for (int k = 0; k < 3; ++k) chromaAvg[k] += nb[k] - ln;
                }
                for (int k = 0; k < 3; ++k) chromaAvg[k] /= 9.0f;
                const float ln = lnSum * 0.125f;
                const float edgeGuard =
                    1.0f - clamp01(std::fabs(l0 - ln) * 4.0f) * 0.9f;
                const float mixAmt = dn * edgeGuard;
                for (int k = 0; k < 3; ++k) {
                    col[k] = l0 + chromaAvg[k];
                    col[k] = (col[k] - l0) * mixAmt + l0;  // chroma-only clean
                }
                // gentle luma smoothing (keeps ~82% detail)
                const float lumaAvg = (l0 + ln) * 0.5f;
                const float lmix = dn * 0.18f;
                for (int k = 0; k < 3; ++k) col[k] += (lumaAvg - col[k]) * lmix;
                for (int k = 0; k < 3; ++k) centre[k] = col[k];
            }

            // ---- directional blurs (7-tap v + h) ----------------------------
            float vBlur[3] = {0.0f, 0.0f, 0.0f};
            float hBlur[3] = {0.0f, 0.0f, 0.0f};
            const float ob = clamp01(p.ovalBokeh);
            const float es = clamp01(p.edgeSoftness);
            const float ast = clamp01(p.astigmatism);
            const float bb = clamp01(p.bokehBlur);
            const float hal = clamp01(p.halation);
            const float fi = clamp01(p.flareIntensity);
            if (ob > 0.001f || es > 0.001f || hal > 0.001f || fi > 0.001f) {
                float vW = 0.0f;
                float hW = 0.0f;
                float s[3];
                for (int i = 0; i < 7; ++i) {
                    const float fIdx = static_cast<float>(i) - 3.0f;
                    const float wgt = 1.0f / (1.0f + std::fabs(fIdx) * 0.9f);
                    c.sampleDisplayed(suvX, suvY + fIdx * vLen * texY, s);
                    for (int k = 0; k < 3; ++k) vBlur[k] += s[k] * wgt;
                    vW += wgt;
                    c.sampleDisplayed(suvX + fIdx * hLen * texX, suvY, s);
                    for (int k = 0; k < 3; ++k) hBlur[k] += s[k] * wgt;
                    hW += wgt;
                }
                for (int k = 0; k < 3; ++k) { vBlur[k] /= vW; hBlur[k] /= hW; }
            } else {
                for (int k = 0; k < 3; ++k) { vBlur[k] = col[k]; hBlur[k] = col[k]; }
            }
            const float mixAxis = 0.35f + 0.4f * ast;
            float softBlur[3];
            for (int k = 0; k < 3; ++k) {
                softBlur[k] = hBlur[k] * (1.0f - mixAxis) + vBlur[k] * mixAxis;
            }
            // Edge softness.
            {
                const float amt = clamp01(es * edgeMask * 0.9f);
                for (int k = 0; k < 3; ++k) col[k] += (softBlur[k] - col[k]) * amt;
            }
            // Oval-bokeh highlight spread.
            const float blurLuma = luminance(softBlur[0], softBlur[1], softBlur[2]);
            {
                const float gate = smoothstepf(0.50f, 0.95f, blurLuma);
                for (int k = 0; k < 3; ++k) {
                    col[k] += softBlur[k] * gate * bb * 0.85f;
                    col[k] += (softBlur[k] - col[k]) * clamp01(bb * 0.16f);
                }
            }
            // Halation: bright cores bleed a warm glow.
            if (hal > 0.001f) {
                const float core = smoothstepf(0.60f, 1.0f, blurLuma);
                for (int k = 0; k < 3; ++k) {
                    col[k] += c.warmTint[k] * softBlur[k] * core * hal * 0.85f;
                }
                const float hotGlow = std::pow(
                    std::max(luminance(col[0], col[1], col[2]) - 0.65f, 0.0f), 2.0f);
                const float hg[3] = {1.0f, 0.82f, 0.62f};
                for (int k = 0; k < 3; ++k) col[k] += hg[k] * hotGlow * hal * 0.30f;
            }
            // Horizontal streak flare: 25-tap additive convolution.
            if (fi > 0.001f) {
                float energy[3] = {0.0f, 0.0f, 0.0f};
                float hits = 0.0f;
                float s[3];
                for (int i = 0; i < 25; ++i) {
                    const float fIdx = static_cast<float>(i) - 12.0f;
                    const float tt = std::fabs(fIdx) / 12.0f;
                    const float off = (fIdx < 0.0f ? -1.0f : 1.0f) *
                        c.flareReach * std::pow(std::max(tt, 0.001f), 1.35f);
                    c.sampleDisplayed(suvX + off, suvY, s);
                    float b = clamp01((luminance(s[0], s[1], s[2]) -
                                       clamp01(p.flareThreshold)) / flareDenom);
                    b *= b;
                    const float kern = (std::fabs(fIdx) < 0.5f)
                        ? 0.0f : std::exp(-tt * 2.4f);
                    for (int k = 0; k < 3; ++k) energy[k] += c.flareTint[k] * s[k] * b * kern;
                    hits += b * kern;
                }
                float cb = clamp01((luminance(centre[0], centre[1], centre[2]) -
                                    clamp01(p.flareThreshold)) / flareDenom);
                cb *= cb;
                const float line = clamp01(hits * 0.55f);
                const float lineTerm = line * line * fi * 0.22f;
                const float amb[3] = {0.5f, 0.6f, 0.7f};
                for (int k = 0; k < 3; ++k) {
                    col[k] += c.flareTint[k] * centre[k] * cb * fi * 0.9f;
                    col[k] += energy[k] * fi * 1.35f;
                    col[k] += c.flareTint[k] * amb[k] * lineTerm;
                }
            }

            // ---- per-channel soft-clip knee (kills additive blowout) -------
            for (int k = 0; k < 3; ++k) {
                const float over = std::max(col[k] - c.KNEE, 0.0f);
                if (over > 0.0f) {
                    col[k] = c.KNEE + (1.0f - c.KNEE) *
                        (1.0f - std::exp(-over / (1.0f - c.KNEE)));
                }
            }

            // ---- colour finish ----------------------------------------------
            const float luma0 = luminance(col[0], col[1], col[2]);
            const float lift = clamp01(p.liftBlacks);
            const float ct = clamp01(p.coatingTint);
            for (int k = 0; k < 3; ++k) {
                col[k] = col[k] * (1.0f - lift) + lift * c.coatingTint[k] * 0.38f;
                const float shadow = 1.0f - clamp01(luma0);
                const float tintMul = 1.0f + ct * shadow * 0.55f *
                    (c.coatingTint[k] * 1.18f - 1.0f);
                col[k] *= tintMul;
            }
            {
                const float cc = clamp01(p.contrastCurve);
                for (int k = 0; k < 3; ++k) {
                    const float cv = clamp01(col[k]);
                    const float curved = cv * cv * (3.0f - 2.0f * cv);
                    col[k] = cv + (curved - cv) * cc * 0.65f;
                }
            }
            const float luma2 = luminance(col[0], col[1], col[2]);
            {
                const float sat = clampFloat(p.saturation, 0.0f, 2.0f);
                for (int k = 0; k < 3; ++k) col[k] = luma2 + (col[k] - luma2) * sat;
            }
            // ---- vignette -----------------------------------------------------
            {
                const float vig = smoothstepf(0.42f, 1.05f, radN);
                const float vf = 1.0f - clamp01(p.vignette) * 0.75f * vig;
                for (int k = 0; k < 3; ++k) col[k] *= vf;
            }
            // ---- film grain: two-octave clumped plate (source-pixel scale) ---
            if (p.grain > 0.001f) {
                const float gpx = suvX * srcPxW;
                const float gpy = suvY * srcPxH;
                const float fine = valueNoise(gpx / c.grainPeriod, gpy / c.grainPeriod);
                const float clump = valueNoise(gpx / c.clumpPeriod, gpy / c.clumpPeriod);
                const float gauss = (fine * 0.62f + clump * 0.38f - 0.5f) * 2.6f;
                const float mid = std::exp(-std::pow((luma2 - 0.38f) * 2.2f, 2.0f));
                const float gAmt = clamp01(p.grain) * 0.14f * (0.30f + 0.70f * mid);
                const float chroma =
                    (hash21(gpx * 0.731f, gpy * 0.731f) - 0.5f) * 0.35f;
                col[0] += (gauss + chroma) * gAmt;
                col[1] += gauss * gAmt;
                col[2] += (gauss - chroma) * gAmt;
            }
            // ---- dither + quantise to 16-bit ---------------------------------
            const size_t di = (static_cast<size_t>(oy) * c.outW + ox) * 3;
            for (int k = 0; k < 3; ++k) {
                const float dith = (hash21(
                    static_cast<float>(ox) * 0.731f + static_cast<float>(k) * 17.13f,
                    static_cast<float>(oy) * 0.731f + static_cast<float>(k) * 3.7f) -
                    0.5f) / 32768.0f;
                const float outv = clamp01(col[k] + dith);
                dst[di + k] = static_cast<uint16_t>(std::lround(outv * 65535.0f));
            }
        }
    }
}

}  // namespace

std::vector<uint16_t> studioProcess(const uint16_t* rgb, int32_t inW, int32_t inH,
                                    const StudioParams& p,
                                    int32_t& outW, int32_t& outH) {
    outW = 0;
    outH = 0;
    if (rgb == nullptr || inW <= 0 || inH <= 0) return {};

    // Crop-aware output size: the crop window defines the working source
    // dims (mirrors ImageExporter's computeOutputSize(cropped) call).
    const int cwid = std::max(2, static_cast<int>(std::lround(
        static_cast<double>(inW) * clampFloat(p.crop[2], 0.02f, 1.0f))));
    const int chei = std::max(2, static_cast<int>(std::lround(
        static_cast<double>(inH) * clampFloat(p.crop[3], 0.02f, 1.0f))));
    const OutputRequest req{cwid, chei, p.squeeze, p.squeezeMode, p.targetAspect, 0, 0};
    const OutputSize size = computeOutputSize(req);
    outW = size.width;
    outH = size.height;
    if (outW <= 0 || outH <= 0) return {};

    Ctx c;
    c.src = Source{rgb, inW, inH};
    c.outW = outW;
    c.outH = outH;
    const float squeeze = clampFloat(p.squeeze, 1.0f, 3.0f);
    c.effStretch = (p.squeezeMode == 1) ? 1.0f / squeeze : squeeze;
    // displayAR mirrors LensParams.displayAspect(cropped dims, params):
    // explicit targetAspect wins, otherwise source AR × stretch.
    const float srcAR = static_cast<float>(cwid) / static_cast<float>(chei);
    c.displayAR = (p.targetAspect > 0.0f) ? p.targetAspect : srcAR * c.effStretch;
    c.dstAR = static_cast<float>(outW) / static_cast<float>(outH);
    c.rot = static_cast<float>(((p.rotation % 360) + 360) % 360);
    c.cropX = clampFloat(p.crop[0], 0.0f, 1.0f);
    c.cropY = clampFloat(p.crop[1], 0.0f, 1.0f);
    c.cropW = clampFloat(p.crop[2], 0.02f, 1.0f);
    c.cropH = clampFloat(p.crop[3], 0.02f, 1.0f);
    c.flipH = p.flipH != 0;
    c.flipV = p.flipV != 0;
    {
        const float sat = clamp01(p.flareSaturation);
        const float mixAmt = clamp01(p.flareSaturation + 0.15f);
        float tinted[3];
        hsl2rgb(p.flareHue, sat, 0.62f, tinted);
        for (int i = 0; i < 3; ++i) c.flareTint[i] = (1.0f - mixAmt) + tinted[i] * mixAmt;
    }
    hsl2rgb(p.tintHue, 0.55f, 0.60f, c.coatingTint);
    {
        float base[3];
        hsl2rgb(28.0f, 0.55f, 0.62f, base);
        for (int i = 0; i < 3; ++i) c.warmTint[i] = base[i] * 0.6f + 0.4f;
    }
    c.flareReach = 0.05f + clamp01(p.flareLength) * 0.45f;
    const float gs = clampFloat(p.grainSize, 0.5f, 4.0f);
    c.grainPeriod = std::max(1.4f, 1.5f * gs);
    c.clumpPeriod = 4.2f + 3.0f * gs;
    c.mumps = clamp01(p.mumps);
    c.edgeDistortion = clamp01(p.edgeDistortion);
    c.flareIntensity = clamp01(p.flareIntensity);
    c.flareThreshold = clamp01(p.flareThreshold);
    c.flareSaturation = clamp01(p.flareSaturation);
    c.halation = clamp01(p.halation);
    c.bokehBlur = clamp01(p.bokehBlur);
    c.ovalBokeh = clamp01(p.ovalBokeh);
    c.edgeSoftness = clamp01(p.edgeSoftness);
    c.astigmatism = clamp01(p.astigmatism);
    c.chromaticAberration = clamp01(p.chromaticAberration);
    c.vignette = clamp01(p.vignette);
    c.liftBlacks = clamp01(p.liftBlacks);
    c.contrastCurve = clamp01(p.contrastCurve);
    c.saturation = clampFloat(p.saturation, 0.0f, 2.0f);
    c.coatingTintAmt = clamp01(p.coatingTint);
    c.grain = clamp01(p.grain);
    c.grainSize = gs;
    c.denoise = clamp01(p.denoise);

    std::vector<uint16_t> dst(static_cast<size_t>(outW) * outH * 3);
    const int threads = std::max(1u, std::min(
        std::thread::hardware_concurrency(), 8u));
    std::vector<std::thread> pool;
    for (int t = 1; t < threads; ++t) {
        pool.emplace_back([&c, &p, &dst, &outH, t, threads]() {
            processBand(c, p, dst.data(), outH * t / threads, outH * (t + 1) / threads);
        });
    }
    processBand(c, p, dst.data(), 0, outH / threads);
    for (auto& th : pool) th.join();
    return dst;
}

}  // namespace unanamorphic
