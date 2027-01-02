package com.unanamorphic.app.native

import com.unanamorphic.app.model.LensParams

/**
 * JNI facade for the C++17 core (`libunanamorphic.so`, built by CMake/NDK).
 *
 * Every function has a pure-Kotlin mirror so the app keeps working (and the
 * maths stays unit-testable) even on an ABI without a native build. The
 * native side is the same code the host tests in native/tests/test_core.cpp
 * exercise — one maths implementation, two toolchains, CI-verified equality
 * of behaviour on the documented cases.
 */
object NativeBridge {

    val isAvailable: Boolean = try {
        System.loadLibrary("unanamorphic")
        true
    } catch (t: Throwable) {
        false
    }

    @JvmStatic
    external fun nativeVersion(): String

    @JvmStatic
    external fun nativeComputeOutputSize(
        srcW: Int, srcH: Int, squeeze: Float, squeezeMode: Int,
        targetAspect: Float, maxW: Int, maxH: Int
    ): IntArray

    @JvmStatic
    external fun nativeScaledBitrate(srcBitrateBps: Long, pixelRatio: Double, factor: Double): Long

    @JvmStatic
    external fun nativeApplyCpuFilter(
        pixels: ByteArray, w: Int, h: Int,
        squeeze: Float, chromAbb: Float, vignette: Float, lift: Float, grain: Float,
        denoise: Float, seed: Int, outDims: IntArray
    ): ByteArray?

    /** PC-grade RAW decode (LibRaw): 16-bit RGB, dims in outDims. */
    external fun nativeDecodeRaw(path: String, outDims: IntArray): ByteArray?

    /** Studio float pipeline: 16-bit RGB in -> processed 16-bit RGB out. */
    external fun nativeStudioFilter(
        pixels: ByteArray, w: Int, h: Int,
        squeeze: Float, squeezeMode: Int, targetAspect: Float,
        mumps: Float, edgeDistortion: Float,
        flareIntensity: Float, flareLength: Float, flareThreshold: Float,
        flareHue: Float, flareSaturation: Float,
        halation: Float, bokehBlur: Float, ovalBokeh: Float,
        edgeSoftness: Float, astigmatism: Float,
        chromAbb: Float, vignette: Float,
        lift: Float, contrast: Float, saturation: Float,
        coatingTint: Float, tintHue: Float,
        grain: Float, grainSize: Float, denoise: Float,
        rotation: Int, flipH: Int, flipV: Int,
        cropX: Float, cropY: Float, cropW: Float, cropH: Float,
        outDims: IntArray
    ): ByteArray?

    fun version(): String =
        if (isAvailable) runCatching { nativeVersion() }.getOrDefault("Kotlin fallback") else "Kotlin fallback"

    fun computeOutputSize(
        srcW: Int, srcH: Int, p: LensParams, maxW: Int = 0, maxH: Int = 0
    ): Pair<Int, Int> {
        if (isAvailable) {
            runCatching {
                val r = nativeComputeOutputSize(
                    srcW, srcH, p.squeeze, p.squeezeMode, p.targetAspect, maxW, maxH
                )
                if (r.size == 2 && r[0] > 0 && r[1] > 0) return r[0] to r[1]
            }
        }
        return LensParams.computeOutputSize(srcW, srcH, p, maxW, maxH)
    }

    fun scaledBitrate(srcBitrateBps: Long, pixelRatio: Double, factor: Double): Long {
        if (isAvailable) {
            runCatching {
                val v = nativeScaledBitrate(srcBitrateBps, pixelRatio, factor)
                if (v > 0) return v
            }
        }
        val v = if (srcBitrateBps > 0) {
            srcBitrateBps.toDouble() * (if (pixelRatio > 0) pixelRatio else 1.0) * factor
        } else {
            12_000_000.0 * factor
        }
        return v.toLong().coerceIn(512_000L, 120_000_000L)
    }

    /**
     * CPU fallback filter for still images (RGBA8 in, RGBA8 out).
     * Returns (pixels, width, height) or null when native is unavailable.
     */
    fun decodeRaw(path: String): Triple<ByteArray, Int, Int>? {
        if (!isAvailable) return null
        return runCatching {
            val dims = IntArray(2)
            val out = nativeDecodeRaw(path, dims) ?: return null
            if (dims[0] <= 0 || dims[1] <= 0) null
            else Triple(out, dims[0], dims[1])
        }.getOrNull()
    }

    @Suppress("LongParameterList")
    fun applyStudio(
        rgb16: ByteArray, w: Int, h: Int, p: LensParams,
        crop: FloatArray, rotation: Int, flipH: Boolean, flipV: Boolean
    ): Triple<ByteArray, Int, Int>? {
        if (!isAvailable) return null
        return runCatching {
            val dims = IntArray(2)
            val out = nativeStudioFilter(
                rgb16, w, h,
                p.squeeze, p.squeezeMode, p.targetAspect,
                p.mumps, p.edgeDistortion,
                p.flareIntensity, p.flareLength, p.flareThreshold,
                p.flareHue, p.flareSaturation,
                p.halation, p.bokehBlur, p.ovalBokeh,
                p.edgeSoftness, p.astigmatism,
                p.chromaticAberration, p.vignette,
                p.liftBlacks, p.contrastCurve, p.saturation,
                p.coatingTint, p.tintHue,
                p.grain, p.grainSize, p.denoise,
                rotation, if (flipH) 1 else 0, if (flipV) 1 else 0,
                crop.getOrElse(0) { 0f }, crop.getOrElse(1) { 0f },
                crop.getOrElse(2) { 1f }, crop.getOrElse(3) { 1f },
                dims
            ) ?: return null
            if (dims[0] <= 0 || dims[1] <= 0) null
            else Triple(out, dims[0], dims[1])
        }.getOrNull()
    }

    fun applyCpuFilter(
        rgba: ByteArray, w: Int, h: Int, p: LensParams
    ): Triple<ByteArray, Int, Int>? {
        if (!isAvailable) return null
        return runCatching {
            val dims = IntArray(2)
            val out = nativeApplyCpuFilter(
                rgba, w, h, p.squeeze, p.chromaticAberration, p.vignette,
                p.liftBlacks, p.grain, p.denoise, 0x9E3779B9.toInt(), dims
            ) ?: return null
            if (dims[0] <= 0 || dims[1] <= 0) null else Triple(out, dims[0], dims[1])
        }.getOrNull()
    }
}
