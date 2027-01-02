package com.unanamorphic.app.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
import android.opengl.GLES20
import android.opengl.GLES11Ext
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.unanamorphic.app.model.LensParams
import java.io.File
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Live lens player surface.
 *
 * Video: ExoPlayer (Media3) → SurfaceTexture (external OES) → [LensGL] → screen.
 * Image: Bitmap → 2D texture → [LensGL] → screen.
 * Both honour the same [LensParams]; frame-available signals drive
 * `RENDERMODE_WHEN_DIRTY` so an idle player costs no GPU.
 *
 * ── v1.2 hardening — root cause of the field "black preview" report ──────────
 * Android destroys the EGL context whenever this surface goes away — which
 * happens EVERY time the system file picker opens for an import. The old code
 * created its texture/shaders once and reused those (now dead) handles after
 * the context was recreated → permanently black preview, invisible playback,
 * sliders with no effect. Everything GL-owned is now rebuilt on EVERY
 * [onSurfaceCreated], and the player is re-bound to the fresh surface.
 */
class PreviewController(
    private val appContext: Context,
    val glView: GLSurfaceView,
    /** Direct (non-GL) video view — the guaranteed-visible fallback path. */
    private val directView: TextureView,
    private val listener: Listener
) : GLSurfaceView.Renderer {

    interface Listener {
        fun onPrepared(durationMs: Long)
        fun onError(message: String)
        fun onPositionHint()
    }

    enum class Mode { NONE, VIDEO, IMAGE }

    @Volatile
    var params: LensParams = LensParams()

    @Volatile
    var mode: Mode = Mode.NONE
        private set

    // ---------------------------------------------------------- diagnostics
    /** GPU driver string (captured with the context current). */
    @Volatile
    var glRenderer: String = "not yet initialised"
        private set

    @Volatile
    var framesDrawn: Long = 0
        private set

    /** One-line live status surfaced on the player + in Share diagnostics. */
    @Volatile
    var statusText: String = "engine starting"
        private set

    @Volatile
    private var playerStateText: String = "idle"

    @Volatile
    private var lastError: String? = null

    /**
     * True after the watchdog fell back to rendering the video straight into
     * the TextureView (no lens effects). Guarantees the user ALWAYS sees the
     * footage even if this device's GL/OES chain never presents a frame.
     */
    @Volatile
    private var directMode: Boolean = false

    /** Before/After compare: true renders the ORIGINAL frame (no lens). */
    @Volatile
    private var bypass: Boolean = false

    // ------------------------------------------------------- user rotation
    @Volatile
    private var userRotation: Int = 0

    @Volatile
    private var metaRotation: Int = 0

    /** Position to resume at after an export rebind (see releasePlayerForExport). */
    @Volatile
    private var pendingResumeMs: Long = 0L

    /** Normalized crop rect (x, y, w, h) in displayed-source space. */
    @Volatile
    private var cropRect: FloatArray = floatArrayOf(0f, 0f, 1f, 1f)

    /**
     * True while the user is INSIDE the crop editor: render the FULL frame
     * (identity crop) so the overlay box sits on an undistorted image, like
     * mainstream photo editors. On Done, editing flips back and the preview
     * refits to the cropped region — pixel-exact WYSIWYG.
     */
    @Volatile
    private var cropEditing: Boolean = false

    /** User flip (mirrors the displayed view; baked into rendered exports). */
    @Volatile
    private var flipH: Boolean = false

    @Volatile
    private var flipV: Boolean = false

    /** Viewfinder zoom/pan — inspection only, never exported. */
    @Volatile
    private var zoom: Float = 1f

    @Volatile
    private var panX: Float = 0f

    @Volatile
    private var panY: Float = 0f

    // ---------------------------------------------------------------- state
    private var surfaceTexture: SurfaceTexture? = null
    private var oesTextureId: Int = 0
    private var imageTextureId: Int = 0
    private var pendingBitmap: Bitmap? = null
    private var lastImageBitmap: Bitmap? = null
    private var attachedVideo: File? = null
    private var attachedRotation: Int = 0
    private var pendingW: Int = 16
    private var pendingH: Int = 9

    @Volatile
    private var rotation: Int = 0

    @Volatile
    private var srcW: Int = 16

    @Volatile
    private var srcH: Int = 9

    private val texMatrix = FloatArray(16)
    private val lens = LensGL()
    private var viewW: Int = 2
    private var viewH: Int = 2

    @Volatile
    private var glReady: Boolean = false

    private var exoPlayer: ExoPlayer? = null

    init {
        glView.setEGLContextClientVersion(2)
        glView.setRenderer(this)
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        glView.isFocusable = false
        refreshStatus()
    }

    // ------------------------------------------------------------------ API

    fun loadVideo(file: File, rotation: Int, displayW: Int, displayH: Int) {
        mode = Mode.VIDEO
        userRotation = 0
        metaRotation = rotation
        flipH = false
        flipV = false
        zoom = 1f
        panX = 0f
        panY = 0f
        cropEditing = false
        pendingBitmap = null
        attachedVideo = file
        attachedRotation = rotation
        pendingW = displayW.coerceAtLeast(2)
        pendingH = displayH.coerceAtLeast(2)
        recomputeDisplayDims()
        playerStateText = "opening"
        // While video plays, render continuously: updateTexImage then runs
        // every vsync even if a device's frame-available callbacks never
        // fire — the difference between a live preview and a black one.
        glView.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        if (directMode) {
            glView.post { directView.visibility = View.VISIBLE }
        }
        // Player work always happens on the main thread.
        glView.post { attachVideo(file, resetMedia = true) }
        glView.requestRender()
        refreshStatus()
    }

    fun loadImage(bitmap: Bitmap, rotation: Int = 0) {
        mode = Mode.IMAGE
        userRotation = 0
        metaRotation = rotation
        flipH = false
        flipV = false
        zoom = 1f
        panX = 0f
        panY = 0f
        cropEditing = false
        pendingW = bitmap.width.coerceAtLeast(2)
        pendingH = bitmap.height.coerceAtLeast(2)
        recomputeDisplayDims()
        attachedVideo = null
        pendingBitmap = bitmap
        lastImageBitmap = bitmap
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        glView.post {
            runCatching { exoPlayer?.pause() }
            directView.visibility = View.GONE
        }
        glView.requestRender()
        refreshStatus()
    }

    fun clear() {
        mode = Mode.NONE
        attachedVideo = null
        pendingBitmap = null
        lastImageBitmap = null
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        glView.post {
            runCatching { exoPlayer?.pause() }
            directView.visibility = View.GONE
        }
        glView.requestRender()
        refreshStatus()
    }

    fun requestRedraw() = glView.requestRender()

    /** Hold-to-compare "Before": draw the untouched source frame. */
    fun setBypass(b: Boolean) {
        bypass = b
        glView.requestRender()
    }

    /** Rotates the MEDIA (not the UI): preview, guides and export follow. */
    fun rotateBy(deg: Int) {
        userRotation = ((userRotation + deg) % 360 + 360) % 360
        recomputeDisplayDims()
        glView.requestRender()
        refreshStatus()
    }

    fun userRotationDeg(): Int = userRotation

    /** Live crop (x, y, w, h normalized) — the shader samples inside it. */
    fun setCrop(rect: FloatArray) {
        cropRect = rect.copyOf()
        glView.requestRender()
    }

    /** Enters/exits the crop EDITOR (full-frame view while adjusting). */
    fun setCropEditing(editing: Boolean) {
        cropEditing = editing
        glView.requestRender()
    }

    /** User flip of the displayed view. */
    fun setFlip(h: Boolean, v: Boolean) {
        flipH = h
        flipV = v
        glView.requestRender()
    }

    fun flipState(): Pair<Boolean, Boolean> = flipH to flipV

    /** Zoom/pan for pinch inspection (clamped by the caller). */
    fun setZoom(z: Float, px: Float, py: Float) {
        zoom = z.coerceIn(1f, 8f)
        panX = px
        panY = py
        glView.requestRender()
    }

    fun resetZoom() {
        zoom = 1f
        panX = 0f
        panY = 0f
        glView.requestRender()
    }

    fun zoomState(): Triple<Float, Float, Float> = Triple(zoom, panX, panY)

    /** Effective crop: identity while editing, the committed rect otherwise. */
    private fun effCrop(): FloatArray =
        if (cropEditing) IDENTITY_CROP else cropRect

    companion object {
        private val IDENTITY_CROP = floatArrayOf(0f, 0f, 1f, 1f)
    }

    /** Displayed dims: cropped (post-rotation full frame when editing). */
    private fun displayDims(crop: FloatArray): Pair<Int, Int> {
        val cw = crop.getOrElse(2) { 1f }.coerceIn(0.05f, 1f)
        val ch = crop.getOrElse(3) { 1f }.coerceIn(0.05f, 1f)
        val w = Math.round(srcW * cw).toInt().coerceAtLeast(2)
        val h = Math.round(srcH * ch).toInt().coerceAtLeast(2)
        return w to h
    }

    private fun recomputeDisplayDims() {
        rotation = ((metaRotation + userRotation) % 360 + 360) % 360
        val swapped = rotation == 90 || rotation == 270
        val w = pendingW.coerceAtLeast(2)
        val h = pendingH.coerceAtLeast(2)
        srcW = if (swapped) h else w
        srcH = if (swapped) w else h
    }

    fun play() {
        glView.post { runCatching { exoPlayer?.play() } }
        glView.requestRender()
    }

    fun pause() {
        glView.post { runCatching { exoPlayer?.pause() } }
        glView.requestRender()
    }

    fun seekTo(ms: Long) {
        glView.post {
            runCatching {
                val p = exoPlayer ?: return@post
                val dur = p.duration
                val target = if (dur != C.TIME_UNSET && dur > 0) ms.coerceIn(0L, dur) else ms
                p.seekTo(target)
            }
        }
        glView.requestRender()
    }

    fun currentPositionMs(): Long = runCatching { exoPlayer?.currentPosition ?: 0L }
        .getOrDefault(0L)

    fun durationMs(): Long = runCatching {
        val d = exoPlayer?.duration ?: 0L
        if (d == C.TIME_UNSET) 0L else d
    }.getOrDefault(0L)

    fun stepFrame(deltaMs: Long) {
        val wasPlaying = isPlaying()
        pause()
        seekTo((currentPositionMs() + deltaMs).coerceAtLeast(0L))
        if (wasPlaying) play()
    }

    fun isPlaying(): Boolean = runCatching { exoPlayer?.isPlaying == true }
        .getOrDefault(false)

    fun onActivityPause() {
        runCatching { glView.onPause() }
        runCatching { exoPlayer?.pause() }
    }

    fun onActivityResume() {
        runCatching { glView.onResume() }
        glView.requestRender()
    }

    fun releasePlayer() {
        // Player.release() unbinds its video surface internally; clearing the
        // SurfaceTexture binding beforehand is unnecessary here.
        runCatching { exoPlayer?.release() }
        exoPlayer = null
    }

    /**
     * Frees the hardware decoder (ExoPlayer) so a hardware ENCODER can claim
     * the codec block — several Qualcomm OMX chips fail encoder init with
     * NO_MEMORY while a decoder instance is still live. Returns the playback
     * position to resume at afterwards (see [rebindAfterExport]).
     */
    fun releasePlayerForExport(): Long {
        val pos = currentPositionMs()
        runCatching { exoPlayer?.release() }
        exoPlayer = null
        playerStateText = "released for export"
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        refreshStatus()
        return pos
    }

    /** Re-creates the player after an export and resumes at [resumeMs]. */
    fun rebindAfterExport(resumeMs: Long) {
        val file = attachedVideo ?: return
        mode = Mode.VIDEO
        pendingResumeMs = resumeMs
        playerStateText = "reopening"
        glView.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        if (directMode) directView.visibility = View.VISIBLE
        glView.post { attachVideo(file, resetMedia = true) }
        refreshStatus()
    }

    /** True when the GL path can actually present video frames. */
    fun glVideoReady(): Boolean = directMode || (lens.available && lens.hasOesProgram)

    // ------------------------------------------------------------- internal

    /**
     * Watchdog fallback: hand the video to the plain TextureView so playback
     * is ALWAYS visible. Effects are disabled in this mode; the status chip
     * and Share diagnostics carry the reason back to development.
     */
    fun enableDirectVideo(reason: String) {
        if (directMode) return
        directMode = true
        playerStateText = "$playerStateText · direct view"
        lastError = "GL preview showed no frames — switched to direct view ($reason)"
        glView.post {
            runCatching {
                exoPlayer?.setVideoTextureView(directView)
                directView.visibility = View.VISIBLE
            }
        }
        refreshStatus()
        glView.requestRender()
    }

    fun isDirectMode(): Boolean = directMode

    /** Must run on the main thread. */
    private fun attachVideo(file: File, resetMedia: Boolean) {
        val st = surfaceTexture
        if (st == null) {
            // Surface not ready yet — onSurfaceCreated will rebind.
            attachedVideo = file
            return
        }
        val p = exoPlayer ?: createPlayer()
        exoPlayer = p
        if (directMode) {
            runCatching { p.setVideoTextureView(directView) }
        } else {
            // media3 outputs to a Surface; wrapping our SurfaceTexture keeps
            // the GL-consumer side (updateTexImage on the GL thread) unchanged.
            runCatching { p.setVideoSurface(Surface(st)) }
        }
        if (resetMedia) {
            p.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            p.prepare()
            p.playWhenReady = true
            playerStateText = "preparing"
        } else if (p.playbackState == Player.STATE_IDLE) {
            p.prepare()
            p.playWhenReady = true
            playerStateText = "preparing"
        }
        refreshStatus()
        glView.requestRender()
    }

    private fun createPlayer(): ExoPlayer {
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val p = ExoPlayer.Builder(appContext)
            .setAudioAttributes(attrs, /* handleAudioFocus= */ true)
            .build()
        p.repeatMode = Player.REPEAT_MODE_OFF
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                playerStateText = when (state) {
                    Player.STATE_IDLE -> "idle"
                    Player.STATE_BUFFERING -> "buffering"
                    Player.STATE_READY -> "ready"
                    else -> "ended"
                }
                if (state == Player.STATE_READY) {
                    val d = p.duration
                    listener.onPrepared(if (d != C.TIME_UNSET && d > 0) d else 0L)
                    if (pendingResumeMs > 0L) {
                        val target = if (d != C.TIME_UNSET && d > 0) {
                            pendingResumeMs.coerceIn(0L, d)
                        } else pendingResumeMs
                        runCatching { p.seekTo(target) }
                        pendingResumeMs = 0L
                    }
                }
                if (state == Player.STATE_ENDED) listener.onPositionHint()
                refreshStatus()
                glView.requestRender()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                refreshStatus()
                glView.requestRender()
            }

            override fun onRenderedFirstFrame() {
                glView.requestRender()
            }

            override fun onPlayerError(error: PlaybackException) {
                lastError = readableError(error)
                listener.onError(lastError ?: "Playback failed")
                refreshStatus()
                glView.requestRender()
            }
        })
        return p
    }

    private fun readableError(e: PlaybackException): String {
        val base = when (e.errorCode) {
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "Video file not found"
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "No permission to read the video"
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "Could not read the video file"
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
                "This video's format isn't decodable on this device"
            else -> "Playback failed"
        }
        return "$base (${e.errorCodeName})"
    }

    fun refreshStatus() {
        statusText = buildString {
            if (directMode) append("DIRECT VIEW (no lens) · ")
            append(lens.modeName)
            append(" · ").append(framesDrawn).append(" frames")
            append(" · ").append(playerStateText)
            lastError?.let { append(" · ⚠ ").append(it.take(72)) }
        }
    }

    // --------------------------------------------------------- GLSurfaceView

    /**
     * Runs on the GL thread with a FRESH context — rebuild every GL object.
     * Never throws: a failure here must not take the app down.
     */
    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
      try {
        glReady = true
        GLES20.glClearColor(0.02f, 0.02f, 0.03f, 1f)
        glRenderer = runCatching {
            GLES20.glGetString(GLES20.GL_RENDERER)?.take(60) ?: "GL ES 2.0"
        }.getOrDefault("GL ES 2.0")

        // Programs belong to this context — always recompile.
        runCatching { lens.release() }
        lens.init()

        // Fresh external texture + SurfaceTexture for this context.
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        oesTextureId = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glTexParameterf(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR.toFloat()
        )
        GLES20.glTexParameterf(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR.toFloat()
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE
        )
        val st = SurfaceTexture(oesTextureId)
        surfaceTexture = st
        // Explicit main-thread Handler: requestRender() is thread-safe, and a
        // Handler is required on every Android level for this callback.
        st.setOnFrameAvailableListener(
            { glView.requestRender() },
            Handler(Looper.getMainLooper())
        )

        // Old image texture belongs to the dead context — re-upload.
        imageTextureId = 0
        if (mode == Mode.IMAGE) pendingBitmap = lastImageBitmap

        // Re-bind the player to the new surface (main thread) — unless the
        // direct TextureView path is active (it survives context recreation).
        if (mode == Mode.VIDEO && attachedVideo != null && !directMode) {
            val file = attachedVideo
            glView.post {
                if (file != null) attachVideo(file, resetMedia = false)
            }
        }
        refreshStatus()
        glView.requestRender()
      } catch (t: Throwable) {
        // A dead GL thread must never take the whole app down with it.
        Log.e("PreviewController", "onSurfaceCreated failed (continuing)", t)
        glReady = false
        lastError = "GL init failed: ${t.message ?: t.javaClass.simpleName}"
        refreshStatus()
      }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width.coerceAtLeast(2)
        viewH = height.coerceAtLeast(2)
        GLES20.glViewport(0, 0, width, height)
    }

    private var drawFrameLogged = false

    override fun onDrawFrame(gl: GL10?) {
      try {
        if (!glReady) return
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val timeSec = (SystemClock.uptimeMillis() % 60_000L) / 1000f
        when (mode) {
            Mode.VIDEO -> {
                if (directMode) return  // TextureView is showing the video
                val st = surfaceTexture ?: return
                runCatching {
                    st.updateTexImage()
                    st.getTransformMatrix(texMatrix)
                }
                // Only count frames when a program actually draws — otherwise
                // the watchdog would believe a dead GL pipeline is alive.
                if (lens.available && lens.hasOesProgram) {
                    val crop = effCrop()
                    val disp = displayDims(crop)
                    lens.draw(
                        texture = oesTextureId,
                        useExternal = true,
                        texMatrix = texMatrix,
                        params = if (bypass) LensParams.bypass() else params,
                        displayW = disp.first,
                        displayH = disp.second,
                        outW = viewW,
                        outH = viewH,
                        rotation = rotation,
                        timeSec = timeSec,
                        crop = crop,
                        flipH = flipH,
                        flipV = flipV,
                        zoom = zoom,
                        panX = panX,
                        panY = panY,
                        srcFullW = srcW,
                        srcFullH = srcH
                    )
                    framesDrawn++
                }
            }
            Mode.IMAGE -> {
                pendingBitmap?.let { bmp ->
                    if (imageTextureId == 0) {
                        val ids = IntArray(1)
                        GLES20.glGenTextures(1, ids, 0)
                        imageTextureId = ids[0]
                    }
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, imageTextureId)
                    GLES20.glTexParameteri(
                        GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR
                    )
                    GLES20.glTexParameteri(
                        GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR
                    )
                    GLES20.glTexParameteri(
                        GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE
                    )
                    GLES20.glTexParameteri(
                        GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE
                    )
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                    pendingBitmap = null
                    srcW = bmp.width.coerceAtLeast(2)
                    srcH = bmp.height.coerceAtLeast(2)
                }
                if (imageTextureId != 0) {
                    val crop = effCrop()
                    val disp = displayDims(crop)
                    lens.draw(
                        texture = imageTextureId,
                        useExternal = false,
                        texMatrix = LensGL.identityMatrix(),
                        params = if (bypass) LensParams.bypass() else params,
                        displayW = disp.first,
                        displayH = disp.second,
                        outW = viewW,
                        outH = viewH,
                        rotation = rotation,
                        timeSec = 0f,  // static grain plate for photos
                        crop = crop,
                        flipH = flipH,
                        flipV = flipV,
                        zoom = zoom,
                        panX = panX,
                        panY = panY,
                        srcFullW = srcW,
                        srcFullH = srcH
                    )
                    framesDrawn++
                }
            }
            Mode.NONE -> Unit
        }
        LensGL.checkGlError("preview draw")
      } catch (t: Throwable) {
        if (!drawFrameLogged) {
            drawFrameLogged = true
            android.util.Log.e("PreviewController", "onDrawFrame failed", t)
            lastError = "draw error: ${t.message ?: t.javaClass.simpleName}"
            refreshStatus()
        }
      }
    }
}
