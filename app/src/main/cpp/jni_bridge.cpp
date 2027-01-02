// jni_bridge.cpp — thin JNI layer over the platform-independent core.
// Kotlin mirror: com.unanamorphic.app.native.NativeBridge
#include <jni.h>

#include <cstdint>
#include <cstring>
#include <vector>

#include "core/cpu_filter.h"
#include "core/params_core.h"
#include "core/studio_filter.h"
#include "core/raw_decoder.h"

namespace {

using namespace unanamorphic;

jintArray toIntArray(JNIEnv* env, int32_t a, int32_t b) {
    jintArray arr = env->NewIntArray(2);
    if (arr == nullptr) return nullptr;
    const jint vals[2] = {a, b};
    env->SetIntArrayRegion(arr, 0, 2, vals);
    return arr;
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_unanamorphic_app_native_NativeBridge_nativeVersion(JNIEnv* env, jclass /*clazz*/) {
    return env->NewStringUTF("unanamorphic-core/1.0 (C++17, NDK)");
}

JNIEXPORT jintArray JNICALL
Java_com_unanamorphic_app_native_NativeBridge_nativeComputeOutputSize(
        JNIEnv* env, jclass /*clazz*/, jint srcW, jint srcH, jfloat squeeze,
        jint squeezeMode, jfloat targetAspect, jint maxW, jint maxH) {
    const OutputRequest req{srcW, srcH, squeeze, squeezeMode, targetAspect, maxW, maxH};
    const OutputSize size = computeOutputSize(req);
    return toIntArray(env, size.width, size.height);
}

JNIEXPORT jlong JNICALL
Java_com_unanamorphic_app_native_NativeBridge_nativeScaledBitrate(
        JNIEnv* /*env*/, jclass /*clazz*/, jlong srcBitrate, jdouble pixelRatio, jdouble factor) {
    return static_cast<jlong>(scaledBitrateBps(srcBitrate, pixelRatio, factor));
}

JNIEXPORT jbyteArray JNICALL
Java_com_unanamorphic_app_native_NativeBridge_nativeApplyCpuFilter(
        JNIEnv* env, jclass /*clazz*/, jbyteArray pixels, jint w, jint h,
        jfloat squeeze, jfloat chromAbb, jfloat vignette, jfloat lift, jfloat grain,
        jfloat denoise, jint seed, jintArray outDims) {
    if (pixels == nullptr || w <= 0 || h <= 0) return nullptr;
    const jsize len = env->GetArrayLength(pixels);
    if (len < w * h * 4) return nullptr;

    std::vector<uint8_t> in(static_cast<size_t>(len));
    env->GetByteArrayRegion(pixels, 0, len, reinterpret_cast<jbyte*>(in.data()));

    CpuFilterParams p;
    p.squeeze = squeeze;
    p.chromaticAberration = chromAbb;
    p.vignette = vignette;
    p.liftBlacks = lift;
    p.grain = grain;
    p.denoise = denoise;
    p.seed = static_cast<uint32_t>(seed);

    int32_t outW = 0, outH = 0;
    std::vector<uint8_t> out = applyCpuFilter(in.data(), w, h, p, outW, outH);
    if (out.empty()) return nullptr;

    if (outDims != nullptr && env->GetArrayLength(outDims) >= 2) {
        const jint dims[2] = {outW, outH};
        env->SetIntArrayRegion(outDims, 0, 2, dims);
    }

    jbyteArray result = env->NewByteArray(static_cast<jsize>(out.size()));
    if (result == nullptr) return nullptr;
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(out.size()),
                            reinterpret_cast<const jbyte*>(out.data()));
    return result;
}

// PC-grade RAW decode: returns 16-bit RGB interleaved (LE pairs), dims in
// outDims[0..1]. Null + dims[0]==0 on failure (message goes to logcat only —
// the Kotlin layer surfaces its own readable errors).
JNIEXPORT jbyteArray JNICALL
Java_com_unanamorphic_app_native_NativeBridge_nativeDecodeRaw(
        JNIEnv* env, jclass /*clazz*/, jstring path, jintArray outDims) {
    if (path == nullptr || outDims == nullptr) return nullptr;
    const char* pathChars = env->GetStringUTFChars(path, nullptr);
    if (pathChars == nullptr) return nullptr;
    const unanamorphic::RawDecodeResult r =
        unanamorphic::decodeRawFile(pathChars);
    env->ReleaseStringUTFChars(path, pathChars);

    const jint dims[2] = {r.width, r.height};
    env->SetIntArrayRegion(outDims, 0, 2, dims);
    if (!r.ok || r.rgb.empty()) return nullptr;

    jbyteArray result = env->NewByteArray(static_cast<jsize>(r.rgb.size() * 2));
    if (result == nullptr) return nullptr;
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(r.rgb.size() * 2),
                            reinterpret_cast<const jbyte*>(r.rgb.data()));
    return result;
}

// Studio float pipeline: 16-bit RGB in -> processed 16-bit RGB out, dims in
// outDims. Params arrive positionally (mirrors the GLSL uniform set).
JNIEXPORT jbyteArray JNICALL
Java_com_unanamorphic_app_native_NativeBridge_nativeStudioFilter(
        JNIEnv* env, jclass /*clazz*/, jbyteArray pixels, jint w, jint h,
        jfloat squeeze, jint squeezeMode, jfloat targetAspect,
        jfloat mumps, jfloat edgeDistortion,
        jfloat flareIntensity, jfloat flareLength, jfloat flareThreshold,
        jfloat flareHue, jfloat flareSaturation,
        jfloat halation, jfloat bokehBlur, jfloat ovalBokeh,
        jfloat edgeSoftness, jfloat astigmatism,
        jfloat chromAbb, jfloat vignette,
        jfloat lift, jfloat contrast, jfloat saturation,
        jfloat coatingTint, jfloat tintHue,
        jfloat grain, jfloat grainSize, jfloat denoise,
        jint rotation, jint flipH, jint flipV,
        jfloat cropX, jfloat cropY, jfloat cropW, jfloat cropH,
        jintArray outDims) {
    if (pixels == nullptr || w <= 0 || h <= 0 || outDims == nullptr) return nullptr;
    const jsize len = env->GetArrayLength(pixels);
    if (len < w * h * 3 * 2) return nullptr;

    std::vector<uint16_t> in(static_cast<size_t>(len) / 2);
    {
        std::vector<jbyte> raw(static_cast<size_t>(len));
        env->GetByteArrayRegion(pixels, 0, len, raw.data());
        std::memcpy(in.data(), raw.data(), raw.size());
    }

    unanamorphic::StudioParams p;
    p.squeeze = squeeze;
    p.squeezeMode = squeezeMode;
    p.targetAspect = targetAspect;
    p.mumps = mumps;
    p.edgeDistortion = edgeDistortion;
    p.flareIntensity = flareIntensity;
    p.flareLength = flareLength;
    p.flareThreshold = flareThreshold;
    p.flareHue = flareHue;
    p.flareSaturation = flareSaturation;
    p.halation = halation;
    p.bokehBlur = bokehBlur;
    p.ovalBokeh = ovalBokeh;
    p.edgeSoftness = edgeSoftness;
    p.astigmatism = astigmatism;
    p.chromaticAberration = chromAbb;
    p.vignette = vignette;
    p.liftBlacks = lift;
    p.contrastCurve = contrast;
    p.saturation = saturation;
    p.coatingTint = coatingTint;
    p.tintHue = tintHue;
    p.grain = grain;
    p.grainSize = grainSize;
    p.denoise = denoise;
    p.rotation = rotation;
    p.flipH = flipH;
    p.flipV = flipV;
    p.crop[0] = cropX;
    p.crop[1] = cropY;
    p.crop[2] = cropW;
    p.crop[3] = cropH;

    int32_t outW = 0, outH = 0;
    std::vector<uint16_t> out =
        unanamorphic::studioProcess(in.data(), w, h, p, outW, outH);
    if (out.empty() || outW <= 0 || outH <= 0) return nullptr;

    const jint dims[2] = {outW, outH};
    env->SetIntArrayRegion(outDims, 0, 2, dims);
    jbyteArray result = env->NewByteArray(static_cast<jsize>(out.size() * 2));
    if (result == nullptr) return nullptr;
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(out.size() * 2),
                            reinterpret_cast<const jbyte*>(out.data()));
    return result;
}

}  // extern "C"
