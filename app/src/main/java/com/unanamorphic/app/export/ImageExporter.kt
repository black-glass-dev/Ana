package com.unanamorphic.app.export

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import com.unanamorphic.app.model.LensParams
import com.unanamorphic.app.io.Png16Writer
import com.unanamorphic.app.native.NativeBridge
import com.unanamorphic.app.render.LensGL
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class ImageFormat(val extension: String, val mime: Bitmap.CompressFormat, val label: String) {
    PNG("png", Bitmap.CompressFormat.PNG, "PNG · lossless"),
    JPEG("jpg", Bitmap.CompressFormat.JPEG, "JPEG · quality 100"),
    PNG16("png", Bitmap.CompressFormat.PNG, "PNG · 16-bit · studio float")
}

data class ImageExportResult(
    val success: Boolean,
    val outputFile: File?,
    val width: Int,
    val height: Int,
    val message: String
)

/**
 * Still-image export through the same LensGL shader.
 *
 * Primary path: bitmap -> 2D texture -> FBO sized by the native geometry
 * core -> readback -> PNG (pixel-lossless) or JPEG q100.
 * Fallback path: the C++/NDK CPU kernel (geometry + CA + vignette + lift +
 * grain subset) if GL/EGL is unavailable on the device.
 *
 * Safety caps (reported in the message, never silent): the source bitmap is
 * expected to be pre-capped by the caller (Activity decode); if it exceeds
 * the device GL texture limit it is downscaled to that limit.
 */
object ImageExporter {

    private const val TAG = "ImageExporter"

    fun exportImage(
        source: Bitmap,
        params: LensParams,
        format: ImageFormat,
        outputFile: File,
        onProgress: (Float) -> Unit,
        extraRotation: Int = 0,
        crop: FloatArray = floatArrayOf(0f, 0f, 1f, 1f),
        flipH: Boolean = false,
        flipV: Boolean = false
    ): ImageExportResult {
        onProgress(0.15f)
        return try {
            exportWithGl(
                source, params, format, outputFile, onProgress, extraRotation,
                crop, flipH, flipV
            )
        } catch (t: Throwable) {
            Log.w(TAG, "GL image export failed, trying CPU fallback", t)
            exportWithCpu(
                source, params, format, outputFile, onProgress, crop, flipH, flipV
            )
        }
    }

    /**
     * STUDIO 16-bit path: true float processing in the C++ core, TRUE 16-bit
     * PNG out. Preferred for RAW sources (16-bit end-to-end); for 8-bit
     * sources the bitmap is upscaled into the 16-bit container (noted in the
     * dialog, never silent).
     */
    fun exportStudio16(
        rgb16: ByteArray?,
        rawW: Int,
        rawH: Int,
        source8: Bitmap,
        params: LensParams,
        crop: FloatArray,
        extraRotation: Int,
        flipH: Boolean,
        flipV: Boolean,
        outputFile: File,
        onProgress: (Float) -> Unit
    ): ImageExportResult {
        onProgress(0.1f)
        return try {
            var w = rawW
            var h = rawH
            var bytes16 = rgb16
            if (bytes16 == null) {
                // 8-bit source -> 16-bit container (8→16 upscale, lossless).
                w = source8.width
                h = source8.height
                val argb = IntArray(w * h)
                source8.getPixels(argb, 0, w, 0, 0, w, h)
                bytes16 = ByteArray(w.toLong() * h * 6)
                var o = 0
                for (px in argb) {
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    bytes16[o++] = r.toByte(); bytes16[o++] = r.toByte()
                    bytes16[o++] = g.toByte(); bytes16[o++] = g.toByte()
                    bytes16[o++] = b.toByte(); bytes16[o++] = b.toByte()
                }
            }
            val res = NativeBridge.applyStudio(
                bytes16!!, w, h, params, crop, extraRotation, flipH, flipV
            ) ?: return ImageExportResult(
                false, null, 0, 0,
                "Studio export is unavailable on this device (native core missing)."
            )
            onProgress(0.75f)
            val (out16, ow, oh) = res
            Png16Writer.write(outputFile, out16, ow, oh)
            onProgress(1f)
            ImageExportResult(true, outputFile, ow, oh, "")
        } catch (t: Throwable) {
            Log.w(TAG, "Studio 16-bit export failed", t)
            ImageExportResult(
                false, null, 0, 0,
                "Studio export failed: ${t.message ?: t.javaClass.simpleName}"
            )
        }
    }

    private fun exportWithGl(
        source: Bitmap,
        params: LensParams,
        format: ImageFormat,
        outputFile: File,
        onProgress: (Float) -> Unit,
        extraRotation: Int,
        crop: FloatArray,
        flipH: Boolean,
        flipV: Boolean
    ): ImageExportResult {
        val eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }
        var context: android.opengl.EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: android.opengl.EGLSurface = EGL14.EGL_NO_SURFACE
        var fbo = 0
        var fboTexture = 0
        var srcTexture = 0
        var cappedNote = ""
        try {
            val configAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            check(
                EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0)
            ) { "eglChooseConfig failed" }
            val config = configs[0]!!
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }

            val pbAttribs = intArrayOf(EGL14.EGL_WIDTH, 64, EGL14.EGL_HEIGHT, 64, EGL14.EGL_NONE)
            surface = EGL14.eglCreatePbufferSurface(eglDisplay, config, pbAttribs, 0)
            check(surface != EGL14.EGL_NO_SURFACE) { "eglCreatePbufferSurface failed" }
            check(
                EGL14.eglMakeCurrent(eglDisplay, surface, surface, context)
            ) { "eglMakeCurrent failed" }

            // Device texture limit: downscale (with a note) instead of failing.
            val maxTex = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0)
            val maxSize = maxTex[0].coerceAtLeast(1024)
            var work = source
            if (source.width > maxSize || source.height > maxSize) {
                val scale = minOf(
                    maxSize.toFloat() / source.width,
                    maxSize.toFloat() / source.height
                )
                val nw = (source.width * scale).toInt().coerceAtLeast(2)
                val nh = (source.height * scale).toInt().coerceAtLeast(2)
                cappedNote = " Source exceeded the GPU texture limit ($maxSize px) and was " +
                    "fitted to ${nw}×$nh before filtering."
                work = Bitmap.createScaledBitmap(source, nw, nh, true)
            }

            val effRot = ((extraRotation % 360) + 360) % 360
            val rotSwap = effRot == 90 || effRot == 270
            val cw = crop.getOrElse(2) { 1f }.coerceIn(0.05f, 1f)
            val ch = crop.getOrElse(3) { 1f }.coerceIn(0.05f, 1f)
            val srcW = Math.round(work.width * cw).toInt().coerceAtLeast(2)
            val srcH = Math.round(work.height * ch).toInt().coerceAtLeast(2)
            val (outW, outH) = NativeBridge.computeOutputSize(
                if (rotSwap) srcH else srcW,
                if (rotSwap) srcW else srcH,
                params
            )

            // Source texture.
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            srcTexture = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTexture)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, work, 0)

            // FBO target at the exact export raster.
            GLES20.glGenTextures(1, ids, 0)
            fboTexture = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexture)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, outW, outH, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
            )
            val fboIds = IntArray(1)
            GLES20.glGenFramebuffers(1, fboIds, 0)
            fbo = fboIds[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, fboTexture, 0
            )
            val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
            check(status == GLES20.GL_FRAMEBUFFER_COMPLETE) {
                "FBO incomplete ($status) for ${outW}x$outH"
            }
            GLES20.glViewport(0, 0, outW, outH)

            val lens = LensGL()
            try {
                lens.init()
                // If the GPU rejected the lens shader, drawing would produce a
                // BLACK export — fail loudly instead so the CPU fallback (real
                // pixels, subset of effects) takes over.
                check(lens.available) { "GPU rejected the lens shader" }
                lens.draw(
                    texture = srcTexture,
                    useExternal = false,
                    texMatrix = LensGL.identityMatrix(),
                    params = params,
                    displayW = if (rotSwap) srcH else srcW,
                    displayH = if (rotSwap) srcW else srcH,
                    outW = outW,
                    outH = outH,
                    rotation = effRot,
                    timeSec = 0f,
                    crop = crop,
                    flipH = flipH,
                    flipV = flipV
                )
            } finally {
                lens.release()
            }
            GLES20.glFinish()
            onProgress(0.55f)

            // Readback (bottom-up rows -> flip to Bitmap top-down).
            val buffer = ByteBuffer.allocateDirect(outW * outH * 4)
                .order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, outW, outH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
            val pixels = IntArray(outW * outH)
            val row = ByteArray(outW * 4)
            buffer.position(0)
            for (y in 0 until outH) {
                buffer.get(row, 0, row.size)
                val destY = outH - 1 - y
                for (x in 0 until outW) {
                    val i = x * 4
                    pixels[destY * outW + x] =
                        ((row[i].toInt() and 0xFF) shl 16) or
                            ((row[i + 1].toInt() and 0xFF) shl 8) or
                            (row[i + 2].toInt() and 0xFF) or
                            (0xFF shl 24)
                }
            }
            val result = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            result.setPixels(pixels, 0, outW, 0, 0, outW, outH)
            onProgress(0.8f)

            outputFile.parentFile?.mkdirs()
            FileOutputStream(outputFile).use { out ->
                val ok = if (format == ImageFormat.PNG) {
                    result.compress(Bitmap.CompressFormat.PNG, 100, out)
                } else {
                    result.compress(Bitmap.CompressFormat.JPEG, 100, out)
                }
                check(ok) { "Bitmap compress failed" }
            }
            if (work !== source) work.recycle()
            onProgress(1f)
            return ImageExportResult(
                true, outputFile, outW, outH,
                "Rendered ${outW}×${outH} as ${format.label}.$cappedNote"
            )
        } finally {
            if (fboTexture != 0) GLES20.glDeleteTextures(1, intArrayOf(fboTexture), 0)
            if (srcTexture != 0) GLES20.glDeleteTextures(1, intArrayOf(srcTexture), 0)
            if (fbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
            if (surface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, surface)
            }
            if (context != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, context)
            }
            EGL14.eglTerminate(eglDisplay)
        }
    }

    private fun exportWithCpu(
        source: Bitmap,
        params: LensParams,
        format: ImageFormat,
        outputFile: File,
        onProgress: (Float) -> Unit,
        crop: FloatArray = floatArrayOf(0f, 0f, 1f, 1f),
        flipH: Boolean = false,
        flipV: Boolean = false
    ): ImageExportResult {
        try {
            val cw = crop.getOrElse(2) { 1f }.coerceIn(0.05f, 1f)
            val chh = crop.getOrElse(3) { 1f }.coerceIn(0.05f, 1f)
            val mirrored: Bitmap = if (flipH || flipV) {
                val m = android.graphics.Matrix()
                m.postScale(if (flipH) -1f else 1f, if (flipV) -1f else 1f)
                Bitmap.createBitmap(source, 0, 0, source.width, source.height, m, true)
            } else source
            val cropped: Bitmap = if (cw < 0.999f || chh < 0.999f) {
                val cx = (mirrored.width * crop.getOrElse(0) { 0f }).toInt()
                    .coerceIn(0, mirrored.width - 1)
                val cy = (mirrored.height * crop.getOrElse(1) { 0f }).toInt()
                    .coerceIn(0, mirrored.height - 1)
                val cwidth = (mirrored.width * cw).toInt()
                    .coerceAtMost(mirrored.width - cx).coerceAtLeast(1)
                val cheight = (mirrored.height * chh).toInt()
                    .coerceAtMost(mirrored.height - cy).coerceAtLeast(1)
                Bitmap.createBitmap(mirrored, cx, cy, cwidth, cheight)
            } else mirrored
            val w = cropped.width
            val h = cropped.height
            val argb = IntArray(w * h)
            cropped.getPixels(argb, 0, w, 0, 0, w, h)
            val rgba = ByteArray(w * h * 4)
            for (i in argb.indices) {
                val p = argb[i]
                rgba[i * 4] = ((p shr 16) and 0xFF).toByte()
                rgba[i * 4 + 1] = ((p shr 8) and 0xFF).toByte()
                rgba[i * 4 + 2] = (p and 0xFF).toByte()
                rgba[i * 4 + 3] = 0xFF.toByte()
            }
            onProgress(0.4f)
            val filtered = NativeBridge.applyCpuFilter(rgba, w, h, params)
                ?: return ImageExportResult(
                    false, null, 0, 0,
                    "Image export is unavailable on this device (no GL, no native CPU path)."
                )
            val (bytes, outW, outH) = filtered
            val outPixels = IntArray(outW * outH)
            for (i in outPixels.indices) {
                val r = bytes[i * 4].toInt() and 0xFF
                val g = bytes[i * 4 + 1].toInt() and 0xFF
                val b = bytes[i * 4 + 2].toInt() and 0xFF
                outPixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            val result = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            result.setPixels(outPixels, 0, outW, 0, 0, outW, outH)
            outputFile.parentFile?.mkdirs()
            FileOutputStream(outputFile).use { out ->
                val ok = if (format == ImageFormat.PNG) {
                    result.compress(Bitmap.CompressFormat.PNG, 100, out)
                } else {
                    result.compress(Bitmap.CompressFormat.JPEG, 100, out)
                }
                check(ok) { "Bitmap compress failed" }
            }
            onProgress(1f)
            return ImageExportResult(
                true, outputFile, outW, outH,
                "Rendered ${outW}×${outH} via CPU fallback as ${format.label}."
            )
        } catch (t: Throwable) {
            Log.e(TAG, "CPU image export failed", t)
            return ImageExportResult(
                false, null, 0, 0,
                "Image export failed: ${t.message ?: t.javaClass.simpleName}"
            )
        }
    }
}
