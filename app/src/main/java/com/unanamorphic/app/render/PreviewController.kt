package com.unanamorphic.app.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.opengl.GLES20
import android.opengl.GLES11Ext
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.SystemClock
import android.view.Surface
import com.unanamorphic.app.model.LensParams
import java.io.File
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Live lens player surface.
 *
 * Video: MediaPlayer → SurfaceTexture (external OES) → [LensGL] → screen.
 * Image: Bitmap → 2D texture → [LensGL] → screen.
 * Both honour the same [LensParams]; frame-available signals drive
 * `RENDERMODE_WHEN_DIRTY` so an idle player costs no GPU.
 */
class PreviewController(
    context: Context,
    val glView: GLSurfaceView,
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

    @Volatile
    private var rotation: Int = 0

    @Volatile
    private var srcW: Int = 16

    @Volatile
    private var srcH: Int = 9

    private var surfaceTexture: SurfaceTexture? = null
    private var oesTextureId: Int = 0
    private var imageTextureId: Int = 0
    private var pendingBitmap: Bitmap? = null
    private var pendingVideo: File? = null
    private var pendingRotation: Int = 0
    private var pendingW: Int = 16
    private var pendingH: Int = 9

    private val texMatrix = FloatArray(16)
    private val lens = LensGL()
    private var viewW: Int = 2
    private var viewH: Int = 2
    private var glReady: Boolean = false

    private var player: MediaPlayer? = null
    private var playerSurface: Surface? = null
    private var wantsPlaying: Boolean = false

    init {
        glView.setEGLContextClientVersion(2)
        glView.setRenderer(this)
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        glView.isFocusable = false
    }

    // ------------------------------------------------------------------ API

    fun loadVideo(file: File, rotation: Int, displayW: Int, displayH: Int) {
        mode = Mode.VIDEO
        this.rotation = rotation
        srcW = displayW.coerceAtLeast(2)
        srcH = displayH.coerceAtLeast(2)
        pendingBitmap = null
        pendingVideo = file
        pendingRotation = rotation
        pendingW = srcW
        pendingH = srcH
        val st = surfaceTexture
        if (st != null) {
            attachPlayer(file, st)
        }
        // else: onSurfaceCreated will attach when the texture exists.
        glView.requestRender()
    }

    fun loadImage(bitmap: Bitmap, rotation: Int = 0) {
        mode = Mode.IMAGE
        this.rotation = rotation
        srcW = bitmap.width.coerceAtLeast(2)
        srcH = bitmap.height.coerceAtLeast(2)
        pendingVideo = null
        pendingBitmap = bitmap
        pausePlayer()
        glView.requestRender()
    }

    fun clear() {
        mode = Mode.NONE
        pendingVideo = null
        pendingBitmap = null
        pausePlayer()
        glView.requestRender()
    }

    fun requestRedraw() = glView.requestRender()

    fun play() {
        wantsPlaying = true
        val p = player ?: return
        runCatching { if (!p.isPlaying) p.start() }
    }

    fun pause() {
        wantsPlaying = false
        pausePlayer()
    }

    private fun pausePlayer() {
        runCatching { if (player?.isPlaying == true) player?.pause() }
    }

    fun seekTo(ms: Long) {
        val p = player ?: return
        runCatching {
            val dur = p.duration.toLong()
            val target = ms.coerceIn(0L, if (dur > 0) dur else ms)
            p.seekTo(target.toInt())
        }
        glView.requestRender()
    }

    fun currentPositionMs(): Long = runCatching { player?.currentPosition?.toLong() ?: 0L }
        .getOrDefault(0L)

    fun durationMs(): Long = runCatching { player?.duration?.toLong() ?: 0L }.getOrDefault(0L)

    fun stepFrame(deltaMs: Long) {
        val wasPlaying = player?.isPlaying == true
        pausePlayer()
        val next = (currentPositionMs() + deltaMs).coerceAtLeast(0L)
        seekTo(next)
        if (wasPlaying) wantsPlaying = true
    }

    fun isPlaying(): Boolean = runCatching { player?.isPlaying == true }.getOrDefault(false)

    fun releasePlayer() {
        runCatching { player?.release() }
        runCatching { playerSurface?.release() }
        player = null
        playerSurface = null
    }

    // ------------------------------------------------------------- internal

    private fun attachPlayer(file: File, st: SurfaceTexture) {
        pendingVideo = null
        val p = player ?: MediaPlayer().also { player = it }
        runCatching {
            p.reset()
            p.setDataSource(file.path)
            playerSurface?.release()
            val surface = Surface(st)
            playerSurface = surface
            p.setSurface(surface)
            p.isLooping = false
            p.setOnPreparedListener {
                it.seekTo(0)
                glView.requestRender()
                listener.onPrepared(it.duration.toLong())
                if (wantsPlaying) runCatching { it.start() }
            }
            p.setOnVideoSizeChangedListener { _, w, h ->
                if (w > 0 && h > 0) {
                    val swapped = pendingRotation == 90 || pendingRotation == 270
                    srcW = if (swapped) h else w
                    srcH = if (swapped) w else h
                }
                glView.requestRender()
            }
            p.setOnCompletionListener {
                wantsPlaying = false
                glView.requestRender()
                listener.onPositionHint()
            }
            p.setOnErrorListener { _, what, extra ->
                listener.onError("Playback failed (error $what/$extra). Try exporting a still frame, or another file.")
                true
            }
            p.prepareAsync()
        }.onFailure { t ->
            listener.onError("Could not open this video: ${t.message}")
        }
    }

    // --------------------------------------------------------- GLSurfaceView

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
      try {
        lens.init()
        glReady = true
        GLES20.glClearColor(0.02f, 0.02f, 0.03f, 1f)

        if (surfaceTexture == null) {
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
            // Listener must be registered from a thread with a Looper (main).
            glView.post {
                runCatching {
                    st.setOnFrameAvailableListener { glView.requestRender() }
                }
            }
            pendingVideo?.let { attachPlayer(it, st) }
        }
      } catch (t: Throwable) {
        // A dead GL thread must never take the whole app down with it.
        android.util.Log.e("PreviewController", "onSurfaceCreated failed (continuing)", t)
        glReady = false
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
                val st = surfaceTexture ?: return
                runCatching {
                    st.updateTexImage()
                    st.getTransformMatrix(texMatrix)
                }
                lens.draw(
                    texture = oesTextureId,
                    useExternal = true,
                    texMatrix = texMatrix,
                    params = params,
                    displayW = srcW,
                    displayH = srcH,
                    outW = viewW,
                    outH = viewH,
                    rotation = rotation,
                    timeSec = timeSec
                )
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
                    lens.draw(
                        texture = imageTextureId,
                        useExternal = false,
                        texMatrix = LensGL.identityMatrix(),
                        params = params,
                        displayW = srcW,
                        displayH = srcH,
                        outW = viewW,
                        outH = viewH,
                        rotation = rotation,
                        timeSec = timeSec
                    )
                }
            }
            Mode.NONE -> Unit
        }
        LensGL.checkGlError("preview draw")
      } catch (t: Throwable) {
        if (!drawFrameLogged) {
            drawFrameLogged = true
            android.util.Log.e("PreviewController", "onDrawFrame failed", t)
        }
      }
    }
}
