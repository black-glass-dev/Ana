// jni_bridge.cpp — thin JNI layer over the platform-independent core.
// Kotlin mirror: com.unanamorphic.app.native.NativeBridge
#include <jni.h>

#include <cstdint>
#include <vector>

#include "core/cpu_filter.h"
#include "core/params_core.h"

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

}  // extern "C"
