package com.unanamorphic.app.export

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.opengl.GLES11Ext
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.unanamorphic.app.model.LensParams
import com.unanamorphic.app.native.NativeBridge
import com.unanamorphic.app.render.LensGL
import com.unanamorphic.app.util.MediaProbeInfo
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Rendered-export quality tiers. Factors are >= 1: rendered output is never
 * encoded below the source bitrate unless the pixel count itself shrinks.
 */
enum class ExportQuality(val label: String, val factor: Double, val bitsPerPixelFloor: Double) {
    VISUALLY_LOSSLESS("Visually lossless", 2.0, 0.32),
    HIGH("High quality", 1.5, 0.22),
    SOURCE_RATE("Source bitrate", 1.0, 0.12)
}

enum class CodecPreference(val label: String) {
    H264("H.264 · most compatible"),
    HEVC("HEVC · smaller files")
}

data class VideoExportResult(
    val success: Boolean,
    val outputFile: File?,
    val width: Int,
    val height: Int,
    val codecLabel: String,
    val modeLabel: String,
    val bitrateBps: Long,
    val audioIncluded: Boolean,
    val message: String
)

/**
 * Two export engines:
 *
 *  Mode L — [exportRemux]: MediaExtractor -> MediaMuxer sample copy. The
 *  elementary streams are bit-identical (true lossless, near-instant).
 *  Only when the container/codec is muxer-compatible; otherwise it fails
 *  loudly and the UI offers Mode R.
 *
 *  Mode R — [exportRendered]: MediaCodec decode -> SurfaceTexture -> the
 *  shared LensGL shader -> MediaCodec hardware encoder -> MediaMuxer.
 *  AAC audio is stream-copied; other audio is transcoded to AAC in the
 *  same pump. Audio failure degrades to video-only with a warning
 *  instead of failing the whole job.
 */
object VideoExporter {

    private const val TAG = "VideoExporter"
    private const val MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val MIME_HEVC = MediaFormat.MIMETYPE_VIDEO_HEVC
    private const val MIME_AAC = MediaFormat.MIMETYPE_AUDIO_AAC

    class ExportCancelled : Exception("Export cancelled")

    private enum class AudioMode { NONE, COPY, TRANSCODE }


    // ------------------------------------------------------------ Mode L

    fun exportRemux(
        input: File,
        info: MediaProbeInfo,
        extraRotation: Int = 0,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ): VideoExportResult {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        val temp = File(input.parentFile, "remux_${System.nanoTime()}.mp4")
        var muxerStarted = false
        try {
            extractor.setDataSource(input.path)
            val trackFormats = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
            // Compatibility gate — refuse rather than corrupt.
            for (f in trackFormats) {
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                val ok = when {
                    mime.startsWith("video/") -> mime in setOf(
                        MIME_AVC, MIME_HEVC, MediaFormat.MIMETYPE_VIDEO_MPEG4
                    )
                    mime.startsWith("audio/") -> mime in setOf(
                        MIME_AAC, MediaFormat.MIMETYPE_AUDIO_AC3,
                        MediaFormat.MIMETYPE_AUDIO_MPEG, MediaFormat.MIMETYPE_AUDIO_AMR_NB,
                        MediaFormat.MIMETYPE_AUDIO_AMR_WB
                    )
                    else -> true // data/subtitle tracks are skipped below
                }
                require(ok) { "Lossless copy isn't supported for $mime in MP4. Use Rendered export." }
            }

            muxer = MediaMuxer(temp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val mux: MediaMuxer = muxer ?: error("muxer missing")
            val trackIndex = IntArray(trackFormats.size) { -1 }
            var muxTrackCount = 0
            var maxInputSize = 1024 * 1024
            for (i in trackFormats.indices) {
                val mime = trackFormats[i].getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                trackIndex[i] = muxer!!.addTrack(trackFormats[i])
                muxTrackCount++
                if (trackFormats[i].containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    maxInputSize = max(
                        maxInputSize,
                        trackFormats[i].getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                    )
                }
            }
            require(muxTrackCount > 0) { "No copyable media tracks were found." }
            val remuxRot = ((info.rotation + extraRotation) % 360 + 360) % 360
            if (remuxRot != 0) {
                runCatching { muxer!!.setOrientationHint(remuxRot) }
            }
            muxer!!.start()
            muxerStarted = true

            // Standard remux pattern: select every copyable track once; the
            // extractor then always presents the earliest pending sample and
            // getSampleTrackIndex() identifies its track. Correct interleave,
            // and global t=0 falls out of the first sample automatically.
            val copyable = trackFormats.indices.filter { trackIndex[it] >= 0 }
            copyable.forEach { extractor.selectTrack(it) }
            var globalFirstPts = extractor.sampleTime
            if (globalFirstPts < 0) globalFirstPts = 0L

            val buffer = ByteBuffer.allocate(maxInputSize.coerceIn(1024 * 1024, 8 * 1024 * 1024))
            var writtenSamples = 0L
            var lastPts = globalFirstPts

            while (true) {
                if (isCancelled()) throw ExportCancelled()
                val srcTrack = extractor.sampleTrackIndex
                if (srcTrack < 0) break
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val pts = extractor.sampleTime
                val outPts = max(0L, pts - globalFirstPts)
                val sampleInfo = MediaCodec.BufferInfo().apply {
                    this.offset = 0
                    this.size = size
                    this.presentationTimeUs = outPts
                    this.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                        MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                }
                muxer!!.writeSampleData(trackIndex[srcTrack], buffer, sampleInfo)
                extractor.advance()
                writtenSamples++
                lastPts = pts
                if (writtenSamples % 200L == 0L && info.durationMs > 0) {
                    onProgress(((lastPts - globalFirstPts) / 1000f / info.durationMs)
                        .coerceIn(0f, 1f) * 0.99f)
                }
            }
            muxer!!.stop()
            muxerStarted = false
            onProgress(1f)
            return VideoExportResult(
                success = true,
                outputFile = temp,
                width = info.storedWidth,
                height = info.storedHeight,
                codecLabel = "Stream copy (original codec)",
                modeLabel = "Lossless copy",
                bitrateBps = info.bitRateBps,
                audioIncluded = trackFormats.any {
                    (it.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")
                },
                message = "Pixel-identical copy — no re-encode, no quality loss."
            )
        } catch (c: ExportCancelled) {
            if (muxerStarted) runCatching { muxer?.stop() }
            temp.delete()
            throw c
        } catch (t: Throwable) {
            Log.e(TAG, "Remux failed", t)
            if (muxerStarted) runCatching { muxer?.stop() }
            temp.delete()
            return VideoExportResult(
                false, null, 0, 0, "", "Lossless copy", 0, false,
                "Lossless copy failed: ${t.message ?: t.javaClass.simpleName}. " +
                    "Rendered export usually works."
            )
        } finally {
            runCatching { extractor.release() }
            runCatching { muxer?.release() }
        }
    }

    // ------------------------------------------------------------ Mode R

    fun exportRendered(
        input: File,
        info: MediaProbeInfo,
        params: LensParams,
        quality: ExportQuality,
        codecPref: CodecPreference,
        extraRotation: Int = 0,
        crop: FloatArray = floatArrayOf(0f, 0f, 1f, 1f),
        flipH: Boolean = false,
        flipV: Boolean = false,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ): VideoExportResult {
        val effRot = ((info.rotation + extraRotation) % 360 + 360) % 360
        val rotSwap = effRot == 90 || effRot == 270
        val cw = crop.getOrElse(2) { 1f }.coerceIn(0.05f, 1f)
        val ch = crop.getOrElse(3) { 1f }.coerceIn(0.05f, 1f)
        val displayW = Math.round(
            (if (rotSwap) info.displayHeight else info.displayWidth) * cw
        ).toInt().coerceAtLeast(16)
        val displayH = Math.round(
            (if (rotSwap) info.displayWidth else info.displayHeight) * ch
        ).toInt().coerceAtLeast(16)
        val fps = info.frameRate.takeIf { it > 0f } ?: 30f
        val maxDim = if (codecPref == CodecPreference.HEVC) 7680 else 4096
        val (wantW, wantH) = NativeBridge.computeOutputSize(
            displayW, displayH, params, maxDim, maxDim
        )
        val pixelRatio = (wantW.toDouble() * wantH) /
            (displayW.toDouble() * displayH).coerceAtLeast(1.0)
        val scaled = NativeBridge.scaledBitrate(info.bitRateBps, pixelRatio, quality.factor)
        val floor = (wantW.toDouble() * wantH * fps * quality.bitsPerPixelFloor).toLong()
        val wantBitrate = max(scaled, floor).coerceIn(512_000L, 120_000_000L)

        // Real device encoders reject arbitrary sizes (2554×1080 etc.) and
        // oversized bitrates. Query actual VideoCapabilities and adapt so the
        // encoder `configure` SUCCEEDS on the user's hardware instead of
        // failing both codecs — previously the #1 cause of export failures.
        // Attempt ladder — each attempt is independent and self-contained:
        //  1. user's codec, capability-matched at the full requested raster
        //  2. the other codec, capability-matched
        //  3. the universally-supported "safe profile": H.264-class size
        //     (≤1920 long edge), 30 fps, ~16 Mbps, audio only if AAC
        val attempts = LinkedHashMap<String, Pair<EncoderPick, AudioMode?>>()
        val mimeOrder = if (codecPref == CodecPreference.HEVC) {
            listOf(MIME_HEVC, MIME_AVC)
        } else {
            listOf(MIME_AVC, MIME_HEVC)
        }
        for (mime in mimeOrder) {
            pickEncoder(wantW, wantH, fps, wantBitrate, mime)?.let { pick ->
                attempts.putIfAbsent("${pick.codecName}:${pick.width}x${pick.height}", pick to null)
            }
        }
        val safeLong = maxOf(displayW, displayH)
        val safeScale = if (safeLong > 1920) 1920.0 / safeLong else 1.0
        val safeW = evenDown((displayW * safeScale).roundToInt().coerceAtLeast(16))
        val safeH = evenDown((displayH * safeScale).roundToInt().coerceAtLeast(16))
        pickEncoder(safeW, safeH, 30f, 16_000_000L, MIME_AVC)?.let { pick ->
            attempts.putIfAbsent("${pick.codecName}:${pick.width}x${pick.height}:safe", pick to AudioMode.COPY)
        }
        if (attempts.isEmpty()) {
            return VideoExportResult(
                false, null, 0, 0, "", "Rendered", 0, false,
                "No usable H.264/HEVC encoder was found on this device."
            )
        }
        val errors = StringBuilder()
        for ((pick, audioOverride) in attempts.values) {
            try {
                return exportRenderedWithEncoder(
                    input, info, params, quality, pick, audioOverride, effRot,
                    crop, flipH, flipV, isCancelled, onProgress
                )
            } catch (c: ExportCancelled) {
                throw c
            } catch (t: Throwable) {
                Log.w(TAG, "Encoder attempt ${pick.codecName} ${pick.width}x${pick.height} failed", t)
                errors.append("${pick.width}×${pick.height}·${pick.codecName}: ")
                    .append(t.message?.take(180) ?: "(init failed: ${t.javaClass.simpleName})")
                    .append("\n")
            }
        }
        return VideoExportResult(
            false, null, 0, 0, "", "Rendered", 0, false,
            "Rendered export failed on ${attempts.size} encoder attempt(s).\n$errors" +
                "Try Pass-through copy (no re-encode) or a shorter clip."
        )
    }

    // ---- Encoder capability resolution --------------------------------------

    private class EncoderPick(
        val codecName: String,
        val mime: String,
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitrate: Long,
        val scaled: Boolean,
        val requestedW: Int,
        val requestedH: Int
    )

    private fun evenDown(v: Int): Int = if (v % 2 == 0) v else v - 1

    /** Finds a device encoder that can actually encode (w,h,fps,bitrate). */
    private fun pickEncoder(
        desiredW: Int, desiredH: Int, desiredFps: Float, desiredBitrate: Long,
        mime: String
    ): EncoderPick? {
        val mcl = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        var best: EncoderPick? = null
        for (ci in mcl.codecInfos) {
            val pick = runCatching {
                if (!ci.isEncoder) return@runCatching null
                if (!ci.supportedTypes.any { it.equals(mime, ignoreCase = true) }) {
                    return@runCatching null
                }
                val caps = ci.getCapabilitiesForType(mime)
                val vc = caps.videoCapabilities ?: return@runCatching null
                val bitrate = runCatching {
                    val range = vc.getBitrateRange()
                    desiredBitrate.coerceIn(
                        range.lower.toLong(), range.upper.toLong()
                    )
                }.getOrDefault(desiredBitrate)
                val fps = desiredFps.roundToInt().coerceIn(1, 120)
                // Vendor encoders commonly require width/height multiples of
                // their alignment (e.g. 16 on Qualcomm OMX) — a 4096×1714
                // request passes the advertised ranges but fails configure.
                val wAlign = runCatching { vc.widthAlignment }.getOrDefault(2)
                    .coerceAtLeast(2)
                val hAlign = runCatching { vc.heightAlignment }.getOrDefault(2)
                    .coerceAtLeast(2)
                fun alignDown(v: Int, a: Int): Int = (v / a) * a
                // Shrink (aspect-preserving, aligned) until the encoder agrees.
                val scales = floatArrayOf(
                    1f, 0.95f, 0.9f, 0.85f, 0.8f, 0.75f, 0.7f, 0.6f, 0.5f, 0.4f, 0.25f
                )
                val fpsOptions = intArrayOf(fps, 30, 24)
                var chosen: IntArray? = null
                var chosenFps = fps
                outer@ for (fpsOpt in fpsOptions) {
                    for (sc in scales) {
                        val w = alignDown(
                            (desiredW * sc).roundToInt().coerceAtLeast(16), wAlign
                        ).coerceAtLeast(16)
                        val h = alignDown(
                            (desiredH * sc).roundToInt().coerceAtLeast(16), hAlign
                        ).coerceAtLeast(16)
                        if (vc.areSizeAndRateSupported(w, h, fpsOpt.toDouble())) {
                            chosen = intArrayOf(w, h)
                            chosenFps = fpsOpt
                            break@outer
                        }
                    }
                }
                val size = chosen ?: return@runCatching null
                EncoderPick(
                    ci.name, mime, size[0], size[1], chosenFps, bitrate,
                    scaled = size[0] != desiredW || size[1] != desiredH,
                    requestedW = desiredW, requestedH = desiredH
                )
            }.getOrNull()
            if (pick != null) {
                val better = when (val cur = best) {
                    null -> true
                    else -> (cur.scaled && !pick.scaled) ||
                        (cur.scaled == pick.scaled &&
                            pick.width.toLong() * pick.height >
                            cur.width.toLong() * cur.height)
                }
                if (better) best = pick
            }
        }
        return best
    }

    private fun exportRenderedWithEncoder(
        input: File,
        info: MediaProbeInfo,
        params: LensParams,
        quality: ExportQuality,
        pick: EncoderPick,
        audioModeOverride: AudioMode?,
        extraRotation: Int,
        crop: FloatArray,
        flipH: Boolean,
        flipV: Boolean,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ): VideoExportResult {
        val rotation = ((info.rotation + extraRotation) % 360 + 360) % 360
        val rotSwap = rotation == 90 || rotation == 270
        val displayW = (if (rotSwap) info.displayHeight else info.displayWidth)
            .coerceAtLeast(16)
        val displayH = (if (rotSwap) info.displayWidth else info.displayHeight)
            .coerceAtLeast(16)
        val encoderMime = pick.mime
        val fps = pick.fps.toFloat()
        val outW = pick.width
        val outH = pick.height
        val outBitrate = pick.bitrate
        val sizeNote = if (pick.scaled) {
            " Device encoder limit applied: ${outW}×${outH}" +
                " (requested ${pick.requestedW}×${pick.requestedH})."
        } else ""

        val temp = File(input.parentFile, "render_${System.nanoTime()}.mp4")

        // ---- Sources ------------------------------------------------------
        val extractor = MediaExtractor().apply { setDataSource(input.path) }
        var videoTrack = -1
        var audioTrack = -1
        var videoFormat: MediaFormat? = null
        var audioFormat: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (videoTrack < 0 && mime.startsWith("video/")) {
                videoTrack = i; videoFormat = f
            } else if (audioTrack < 0 && mime.startsWith("audio/")) {
                audioTrack = i; audioFormat = f
            }
        }
        require(videoTrack >= 0 && videoFormat != null) { "No video track found in the file." }

        val audioExtractor: MediaExtractor? = if (audioTrack >= 0) {
            MediaExtractor().apply {
                setDataSource(input.path)
                selectTrack(audioTrack)
            }
        } else null
        extractor.selectTrack(videoTrack)

        val audioMime = audioFormat?.getString(MediaFormat.KEY_MIME)
        val audioMode = audioModeOverride ?: when {
            audioFormat == null || audioExtractor == null -> AudioMode.NONE
            audioMime == MIME_AAC -> AudioMode.COPY
            else -> AudioMode.TRANSCODE
        }

        // ---- Encoder configuration ---------------------------------------
        val encoderFormat = MediaFormat.createVideoFormat(encoderMime, outW, outH).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, outBitrate.toInt())
            setInteger(MediaFormat.KEY_FRAME_RATE, fps.roundToInt().coerceIn(1, 240))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            )
            runCatching {
                setInteger(
                    MediaFormat.KEY_BITRATE_MODE,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                )
            }
        }
        val encoder = MediaCodec.createByCodecName(pick.codecName)
        encoder.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)

        // ---- Audio transcode pair (AAC) -----------------------------------
        var audioDecoder: MediaCodec? = null
        var audioEncoder: MediaCodec? = null
        var audioMuxTrack = -1
        var audioFailed = false
        if (audioMode == AudioMode.TRANSCODE) {
            try {
                val srcRate = audioFormat!!.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val srcChannels =
                    audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
                audioDecoder = MediaCodec.createDecoderByType(audioMime!!).apply {
                    configure(audioFormat, null, null, 0)
                }
                val aEncFormat = MediaFormat.createAudioFormat(
                    MIME_AAC, srcRate.coerceIn(8000, 192000), srcChannels
                ).apply {
                    setInteger(
                        MediaFormat.KEY_BIT_RATE,
                        if (srcChannels >= 2) 192_000 else 128_000
                    )
                    setInteger(
                        MediaFormat.KEY_AAC_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AACObjectLC
                    )
                }
                audioEncoder = MediaCodec.createEncoderByType(MIME_AAC).apply {
                    configure(aEncFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Audio transcode unavailable, exporting video-only", t)
                runCatching { audioDecoder?.release() }
                runCatching { audioEncoder?.release() }
                audioDecoder = null
                audioEncoder = null
                audioFailed = true
            }
        }

        // ---- GL / EGL -------------------------------------------------------
        val eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val eglVersion = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, eglVersion, 0, eglVersion, 1)) {
            "eglInitialize failed"
        }
        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        check(
            EGL14.eglChooseConfig(
                eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0
            )
        ) { "eglChooseConfig failed" }
        val eglConfig = configs[0]!!
        val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        val eglContext = EGL14.eglCreateContext(
            eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, contextAttribs, 0
        )
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }

        val lens = LensGL()
        var encoderSurface: Surface? = null
        var decoderSurface: Surface? = null
        var decoder: MediaCodec? = null
        var eglSurface: android.opengl.EGLSurface = EGL14.EGL_NO_SURFACE
        var decoderSurfaceTexture: SurfaceTexture? = null
        var handlerThread: HandlerThread? = null
        val frameLatch = AtomicReference(CountDownLatch(1))
        val texMatrix = FloatArray(16)
        val oesIds = IntArray(1)

        var muxer: MediaMuxer? = null
        var videoMuxTrack = -1
        var muxerStarted = false

        var success = false
        var audioIncluded = false
        try {
            encoderSurface = encoder.createInputSurface()
            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(
                eglDisplay, eglConfig, encoderSurface, surfAttribs, 0
            )
            check(eglSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface failed" }
            check(
                EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            ) { "eglMakeCurrent failed" }
            GLES20.glViewport(0, 0, outW, outH)
            lens.init()
            check(lens.available) {
                "This device's GPU rejected the lens shader, so the lens look " +
                    "cannot be rendered here. Use Pass-through copy (no re-encode)."
            }

            // Decoder -> SurfaceTexture (OES). The frame-availability
            // listener is registered once from a HandlerThread (has a
            // Looper, satisfying the single-arg API on every Android level)
            // and counts down whichever latch the pump is currently awaiting.
            GLES20.glGenTextures(1, oesIds, 0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesIds[0])
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE
            )
            decoderSurfaceTexture = SurfaceTexture(oesIds[0])
            handlerThread = HandlerThread("unanamorphic-st").apply { start() }
            Handler(handlerThread!!.looper).post {
                decoderSurfaceTexture?.setOnFrameAvailableListener {
                    frameLatch.get().countDown()
                }
            }
            decoderSurface = Surface(decoderSurfaceTexture)

            val videoFmt: MediaFormat = videoFormat ?: error("video format missing")
            decoder = MediaCodec.createDecoderByType(
                videoFmt.getString(MediaFormat.KEY_MIME)!!
            ).apply { configure(videoFmt, decoderSurface, null, 0) }
            val dec: MediaCodec = decoder ?: error("decoder missing")

            encoder.start()
            dec.start()
            audioDecoder?.start()
            audioEncoder?.start()

            muxer = MediaMuxer(temp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val mux: MediaMuxer = muxer ?: error("muxer missing")
            if (audioMode == AudioMode.COPY && audioFormat != null) {
                audioMuxTrack = mux.addTrack(audioFormat)
                audioIncluded = true
            }

            fun tryStartMuxer() {
                if (muxerStarted || videoMuxTrack < 0) return
                val needAudio = audioMode == AudioMode.TRANSCODE && !audioFailed
                if (needAudio && audioMuxTrack < 0) return
                muxer!!.start()
                muxerStarted = true
            }

            // ---- Pump state --------------------------------------------------
            var videoInputDone = false
            var videoDecoderEos = false
            var encoderEos = false
            var audioInputDone = audioMode == AudioMode.NONE
            var audioDecoderEos = false
            var audioEncoderEos = false
            var latchTimeouts = 0
            var firstVideoPtsUs = -1L
            var firstAudioPtsUs = -1L
            var lastVideoOutPtsUs = -1L
            var lastAudioOutPtsUs = -1L
            var lastProgressAt = 0L
            var idleRounds = 0
            val frameDurUs = (1_000_000.0 / fps).toLong().coerceAtLeast(1L)

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            val audDecInfo = MediaCodec.BufferInfo()
            val audEncInfo = MediaCodec.BufferInfo()
            var pcmPending: ByteBuffer? = null
            val audioCopyBuf = ByteBuffer.allocate(1024 * 1024)

            fun relVideoPts(ptsUs: Long): Long {
                if (firstVideoPtsUs < 0) firstVideoPtsUs = ptsUs
                return max(0L, ptsUs - firstVideoPtsUs)
            }

            fun relAudioPts(ptsUs: Long): Long {
                if (firstAudioPtsUs < 0) firstAudioPtsUs = ptsUs
                return max(0L, ptsUs - firstAudioPtsUs)
            }

            while (true) {
                if (isCancelled()) throw ExportCancelled()

                // -- feed video decoder
                if (!videoInputDone) {
                    val inIdx = dec.dequeueInputBuffer(0)
                    if (inIdx >= 0) {
                        val buf = dec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            dec.queueInputBuffer(
                                inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            videoInputDone = true
                        } else {
                            val pts = extractor.sampleTime
                            dec.queueInputBuffer(inIdx, 0, size, relVideoPts(pts), 0)
                            extractor.advance()
                        }
                    }
                }

                // -- drain decoder -> GL -> encoder surface
                var madeProgress = false
                if (!videoDecoderEos) {
                    val outIdx = dec.dequeueOutputBuffer(decInfo, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            Log.i(TAG, "decoder format changed")
                        }
                        outIdx >= 0 -> {
                            madeProgress = true
                            idleRounds = 0
                            if (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                dec.releaseOutputBuffer(outIdx, false)
                                videoDecoderEos = true
                                runCatching { encoder.signalEndOfInputStream() }
                            } else {
                                val latch = CountDownLatch(1)
                                frameLatch.set(latch)
                                dec.releaseOutputBuffer(outIdx, true)
                                val signalled = latch.await(2, TimeUnit.SECONDS)
                                // Some devices never fire SurfaceTexture frame
                                // callbacks on a foreign HandlerThread. After two
                                // timeouts we stop waiting and present the frame
                                // anyway — updateTexImage without a fresh frame is
                                // a harmless no-op, and the encoder keeps fed.
                                if (signalled) latchTimeouts = 0 else latchTimeouts++
                                if (signalled || latchTimeouts >= 2) {
                                    runCatching {
                                        decoderSurfaceTexture?.updateTexImage()
                                        decoderSurfaceTexture?.getTransformMatrix(texMatrix)
                                        lens.draw(
                                            texture = oesIds[0],
                                            useExternal = true,
                                            texMatrix = texMatrix,
                                            params = params,
                                            displayW = displayW,
                                            displayH = displayH,
                                            outW = outW,
                                            outH = outH,
                                            rotation = rotation,
                                            timeSec = decInfo.presentationTimeUs / 1_000_000f,
                                            crop = crop,
                                            flipH = flipH,
                                            flipV = flipV
                                        )
                                        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
                                    }
                                }
                            }
                        }
                        else -> Unit
                    }
                }

                // -- audio: copy (AAC) ---------------------------------------
                if (audioMode == AudioMode.COPY && audioExtractor != null &&
                    muxerStarted && !audioInputDone
                ) {
                    val aInfo = MediaCodec.BufferInfo()
                    val buf = audioCopyBuf
                    buf.clear()
                    val size = audioExtractor.readSampleData(buf, 0)
                    if (size < 0) {
                        audioInputDone = true
                    } else {
                        val pts = relAudioPts(audioExtractor.sampleTime)
                        val outPts = max(pts, lastAudioOutPtsUs + 1)
                        lastAudioOutPtsUs = outPts
                        val flags = if (audioExtractor.sampleFlags and
                            MediaExtractor.SAMPLE_FLAG_SYNC != 0
                        ) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        aInfo.set(0, size, outPts, flags)
                        runCatching { mux.writeSampleData(audioMuxTrack, buf, aInfo) }
                            .onFailure { audioInputDone = true }
                        audioExtractor.advance()
                        madeProgress = true
                    }
                }

                // -- audio: transcode to AAC -----------------------------------
                val aDec = audioDecoder
                val aEnc = audioEncoder
                if (audioMode == AudioMode.TRANSCODE && aDec != null &&
                    aEnc != null && !audioFailed
                ) {
                    try {
                        if (!audioInputDone) {
                            val aIn = aDec.dequeueInputBuffer(0)
                            if (aIn >= 0) {
                                val buf = aDec.getInputBuffer(aIn)!!
                                val size = audioExtractor!!.readSampleData(buf, 0)
                                if (size < 0) {
                                    aDec.queueInputBuffer(
                                        aIn, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                    )
                                    audioInputDone = true
                                } else {
                                    val pts = relAudioPts(audioExtractor.sampleTime)
                                    aDec.queueInputBuffer(aIn, 0, size, pts, 0)
                                    audioExtractor.advance()
                                }
                            }
                        }
                        if (!audioDecoderEos) {
                            val aOut = aDec.dequeueOutputBuffer(audDecInfo, 10_000)
                            if (aOut >= 0) {
                                val buf = aDec.getOutputBuffer(aOut)!!
                                if (audDecInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                    audioDecoderEos = true
                                    runCatching { aEnc.signalEndOfInputStream() }
                                } else if (audDecInfo.size > 0) {
                                    val chunk = ByteBuffer.allocate(audDecInfo.size)
                                    val dup = buf.duplicate()
                                    dup.position(audDecInfo.offset)
                                    dup.limit(audDecInfo.offset + audDecInfo.size)
                                    chunk.put(dup)
                                    chunk.flip()
                                    pcmPending = chunk
                                }
                                aDec.releaseOutputBuffer(aOut, false)
                            }
                        }
                        val pending = pcmPending
                        if (pending != null && pending.hasRemaining()) {
                            val eIn = aEnc.dequeueInputBuffer(0)
                            if (eIn >= 0) {
                                val buf = aEnc.getInputBuffer(eIn)!!
                                val n = minOf(buf.remaining(), pending.remaining())
                                buf.clear()
                                val lim = pending.limit()
                                pending.limit(pending.position() + n)
                                buf.put(pending)
                                pending.limit(lim)
                                buf.flip()
                                aEnc.queueInputBuffer(
                                    eIn, 0, n, max(0L, lastAudioOutPtsUs), 0
                                )
                                if (!pending.hasRemaining()) pcmPending = null
                            }
                        }
                        if (!audioEncoderEos) {
                            val eOut = aEnc.dequeueOutputBuffer(audEncInfo, 10_000)
                            when {
                                eOut == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                    audioMuxTrack = muxer!!.addTrack(aEnc.outputFormat)
                                    audioIncluded = true
                                    tryStartMuxer()
                                }
                                eOut >= 0 -> {
                                    if (muxerStarted && audEncInfo.size > 0) {
                                        val buf = aEnc.getOutputBuffer(eOut)!!
                                        val pts = max(
                                            audEncInfo.presentationTimeUs,
                                            lastAudioOutPtsUs + 1
                                        )
                                        lastAudioOutPtsUs = pts
                                        val writeInfo = MediaCodec.BufferInfo().apply {
                                            val fl = if (audEncInfo.flags and
                                                MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                                            ) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                                            set(audEncInfo.offset, audEncInfo.size, pts, fl)
                                        }
                                        runCatching {
                                            mux.writeSampleData(audioMuxTrack, buf, writeInfo)
                                        }
                                    }
                                    if (audEncInfo.flags and
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                                    ) {
                                        audioEncoderEos = true
                                    }
                                    aEnc.releaseOutputBuffer(eOut, false)
                                }
                                else -> Unit
                            }
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "Audio transcode stopped (continuing video-only)", t)
                        audioFailed = true
                    }
                }
                tryStartMuxer()

                // -- drain encoder -> muxer
                if (!encoderEos) {
                    val eOut = encoder.dequeueOutputBuffer(encInfo, 10_000)
                    when {
                        eOut == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            videoMuxTrack = muxer!!.addTrack(encoder.outputFormat)
                            tryStartMuxer()
                            madeProgress = true
                        }
                        eOut >= 0 -> {
                            madeProgress = true
                            if (muxerStarted && encInfo.size > 0) {
                                val buf = encoder.getOutputBuffer(eOut)!!
                                var pts = encInfo.presentationTimeUs
                                if (pts <= lastVideoOutPtsUs) {
                                    pts = lastVideoOutPtsUs + frameDurUs
                                }
                                lastVideoOutPtsUs = pts
                                val writeInfo = MediaCodec.BufferInfo().apply {
                                    val fl = if (encInfo.flags and
                                        MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                                    ) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                                    set(encInfo.offset, encInfo.size, pts, fl)
                                }
                                mux.writeSampleData(videoMuxTrack, buf, writeInfo)
                            }
                            if (encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                encoderEos = true
                            }
                            encoder.releaseOutputBuffer(eOut, false)
                        }
                        else -> Unit
                    }
                }

                // -- termination / progress ------------------------------------
                val audioDone = when (audioMode) {
                    AudioMode.NONE -> true
                    AudioMode.COPY -> audioInputDone
                    AudioMode.TRANSCODE -> audioFailed || audioEncoderEos
                }
                if (encoderEos && (audioDone || !muxerStarted)) break

                if (madeProgress) idleRounds = 0 else idleRounds++
                if (idleRounds > 2000) {
                    throw IllegalStateException(
                        "Export stalled (codec pump idle ${idleRounds} rounds; " +
                            "encoder=${pick.codecName}, latchTimeouts=$latchTimeouts). " +
                            "Try a shorter clip, or Pass-through copy."
                    )
                }
                val now = System.currentTimeMillis()
                if (now - lastProgressAt > 200 && info.durationMs > 0) {
                    lastProgressAt = now
                    val posUs = if (firstVideoPtsUs >= 0) {
                        max(0L, extractor.sampleTime - firstVideoPtsUs)
                    } else 0L
                    onProgress(
                        (((posUs / 1000f) / info.durationMs) * 0.98f).coerceIn(0f, 1f)
                    )
                }
            }

            if (muxerStarted) {
                runCatching { muxer?.stop() }
                muxerStarted = false
            }
            success = temp.exists() && temp.length() > 0 &&
                videoMuxTrack >= 0
            check(success) { "Encoder produced no output (unsupported size/codec on this device)." }
            onProgress(1f)
            return VideoExportResult(
                success = true,
                outputFile = temp,
                width = outW,
                height = outH,
                codecLabel = if (encoderMime == MIME_HEVC) "HEVC (H.265)" else "H.264",
                modeLabel = "Rendered · ${quality.label}",
                bitrateBps = outBitrate,
                audioIncluded = audioIncluded && !audioFailed,
                message = if (audioMode != AudioMode.NONE && audioFailed) {
                    "Exported video successfully; audio could not be kept on this device.$sizeNote"
                } else {
                    "Rendered at ${outW}×${outH}.$sizeNote"
                }
            )
        } catch (c: ExportCancelled) {
            if (muxerStarted) runCatching { muxer?.stop() }
            temp.delete()
            throw c
        } finally {
            runCatching {
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, eglSurface)
                }
            }
            runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
            runCatching { EGL14.eglTerminate(eglDisplay) }
            runCatching { decoderSurfaceTexture?.release() }
            runCatching { handlerThread?.quitSafely() }
            runCatching { decoderSurface?.release() }
            runCatching { encoderSurface?.release() }
            runCatching { decoder?.release() }
            runCatching { encoder.release() }
            runCatching { audioDecoder?.release() }
            runCatching { audioEncoder?.release() }
            runCatching { extractor.release() }
            runCatching { audioExtractor?.release() }
            runCatching { muxer?.release() }
            lens.release()
            if (!success) temp.delete()
        }
    }
}
