package com.unanamorphic.app.render

import android.opengl.GLES20
import android.opengl.GLES11Ext
import android.util.Log
import com.unanamorphic.app.model.LensParams
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Owns the two compiled lens programs (OES + 2D) and the single draw routine
 * shared by screen preview, video export and image export.
 *
 * Threading: all methods must be called with the owning GL context current:
 *  - preview  -> GLSurfaceView thread
 *  - export   -> the exporter's EGL thread
 *  - image    -> a short-lived EGL thread created by ImageExporter
 */
class LensGL {

    private class Program(val handle: Int, val useExternal: Boolean) {
        private val locations = HashMap<String, Int>()
        fun loc(name: String): Int = locations.getOrPut(name) {
            GLES20.glGetUniformLocation(handle, name)
        }
        fun attrib(name: String): Int = GLES20.glGetAttribLocation(handle, name)
    }

    private var progOes: Program? = null
    private var prog2d: Program? = null

    /** False if even the fallback program failed — draw() then no-ops. */
    @Volatile
    var available: Boolean = false
        private set

    /** "full" | "fallback" | "disabled" — surfaced in the on-screen status. */
    @Volatile
    var modeName: String = "uninitialized"
        private set

    private val quadPositions: FloatBuffer = quad(
        floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    )
    private val quadCoords: FloatBuffer = quad(
        floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
    )

    private fun quad(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().apply { put(data); position(0) }

    /**
     * Compiles the lens programs. NEVER throws: a GPU driver that rejects
     * the full shader gets the minimal passthrough instead, and if even
     * that fails we mark unavailable (draw no-ops) — the app must survive
     * its own first frame on every device. (v1.0 crashed here via an
     * uncaught IllegalStateException on the GL thread.)
     */
    fun init() {
        if (progOes != null) return
        try {
            progOes = Program(compileProgram(Shaders.fragmentOes), true)
            prog2d = Program(compileProgram(Shaders.fragment2d), false)
            available = true
            modeName = "full shader"
            Log.i(TAG, "LensGL ready (OES=${progOes!!.handle}, 2D=${prog2d!!.handle})")
        } catch (t: Throwable) {
            Log.e(TAG, "Full lens shader failed, trying fallback passthrough", t)
            runCatching { progOes?.let { GLES20.glDeleteProgram(it.handle) } }
            runCatching { prog2d?.let { GLES20.glDeleteProgram(it.handle) } }
            progOes = null
            prog2d = null
            try {
                progOes = Program(compileProgram(Shaders.fragmentFallbackOes), true)
                prog2d = Program(compileProgram(Shaders.fragmentFallback2d), false)
                available = true
                modeName = "FALLBACK shader"
                Log.w(TAG, "LensGL FALLBACK passthrough active (effects degraded)")
            } catch (t2: Throwable) {
                Log.e(TAG, "Fallback shader also failed; rendering disabled", t2)
                available = false
                modeName = "shader UNAVAILABLE"
            }
        }
    }

    fun release() {
        progOes?.let { GLES20.glDeleteProgram(it.handle) }
        prog2d?.let { GLES20.glDeleteProgram(it.handle) }
        progOes = null
        prog2d = null
    }

    private fun compileProgram(fragmentSrc: String): Int {
        fun compile(type: Int, src: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(shader)
                Log.e(TAG, "Shader compile failed: $log\n---\n$src")
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("Shader compile failed: $log")
            }
            return shader
        }
        val vs = compile(GLES20.GL_VERTEX_SHADER, Shaders.vertex)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(prog)
            Log.e(TAG, "Program link failed: $log")
            throw IllegalStateException("Program link failed: $log")
        }
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return prog
    }

    /**
     * Draws one frame.
     *
     * @param texture GL texture id bound to unit 0 (OES or 2D per [useExternal])
     * @param texMatrix SurfaceTexture transform (identity for 2D textures)
     * @param displayW/displayH source size *after* rotation correction
     * @param outW/outH current render target size in pixels
     * @param rotation metadata rotation of the source (0/90/180/270)
     * @param timeSec monotonic seconds for animated grain
     */
    fun draw(
        texture: Int,
        useExternal: Boolean,
        texMatrix: FloatArray,
        params: LensParams,
        displayW: Int,
        displayH: Int,
        outW: Int,
        outH: Int,
        rotation: Int,
        timeSec: Float
    ) {
        if (!available) return
        val prog = (if (useExternal) progOes else prog2d) ?: return
        GLES20.glUseProgram(prog.handle)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(
            if (useExternal) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D,
            texture
        )
        GLES20.glUniform1i(prog.loc("uTex"), 0)
        GLES20.glUniformMatrix4fv(prog.loc("uTexMatrix"), 1, false, texMatrix, 0)

        val displayAR = LensParams.displayAspect(displayW, displayH, params)
        val effStretch = if (params.squeezeMode == 1) 1f / params.squeeze else params.squeeze

        GLES20.glUniform2f(prog.loc("uSrcSize"), displayW.toFloat(), displayH.toFloat())
        GLES20.glUniform2f(prog.loc("uOutSize"), outW.toFloat(), outH.toFloat())
        GLES20.glUniform1f(prog.loc("uDisplayAR"), displayAR)
        GLES20.glUniform1f(prog.loc("uEffStretch"), effStretch)
        GLES20.glUniform1f(prog.loc("uMumps"), params.mumps)
        GLES20.glUniform1f(prog.loc("uEdgeDistortion"), params.edgeDistortion)
        GLES20.glUniform1f(prog.loc("uRotation"), rotation.toFloat())
        GLES20.glUniform1f(prog.loc("uTime"), timeSec)
        GLES20.glUniform1f(prog.loc("uFlareIntensity"), params.flareIntensity)
        GLES20.glUniform1f(prog.loc("uFlareLength"), params.flareLength)
        GLES20.glUniform1f(prog.loc("uFlareThreshold"), params.flareThreshold)
        GLES20.glUniform1f(prog.loc("uFlareHue"), params.flareHue)
        GLES20.glUniform1f(prog.loc("uFlareSaturation"), params.flareSaturation)
        GLES20.glUniform1f(prog.loc("uHalation"), params.halation)
        GLES20.glUniform1f(prog.loc("uBokehBlur"), params.bokehBlur)
        GLES20.glUniform1f(prog.loc("uOvalBokeh"), params.ovalBokeh)
        GLES20.glUniform1f(prog.loc("uEdgeSoftness"), params.edgeSoftness)
        GLES20.glUniform1f(prog.loc("uAstigmatism"), params.astigmatism)
        GLES20.glUniform1f(prog.loc("uChromAbb"), params.chromaticAberration)
        GLES20.glUniform1f(prog.loc("uVignette"), params.vignette)
        GLES20.glUniform1f(prog.loc("uLift"), params.liftBlacks)
        GLES20.glUniform1f(prog.loc("uContrast"), params.contrastCurve)
        GLES20.glUniform1f(prog.loc("uSaturation"), params.saturation)
        GLES20.glUniform1f(prog.loc("uCoatingTint"), params.coatingTint)
        GLES20.glUniform1f(prog.loc("uTintHue"), params.tintHue)
        GLES20.glUniform1f(prog.loc("uGrain"), params.grain)
        GLES20.glUniform1f(prog.loc("uGrainSize"), params.grainSize)

        val posLoc = prog.attrib("aPosition")
        val coordLoc = prog.attrib("aTexCoord")
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glEnableVertexAttribArray(coordLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, quadPositions)
        GLES20.glVertexAttribPointer(coordLoc, 2, GLES20.GL_FLOAT, false, 0, quadCoords)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(coordLoc)

        GLES20.glBindTexture(
            if (useExternal) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D, 0
        )
        GLES20.glUseProgram(0)
    }

    companion object {
        private const val TAG = "LensGL"

        fun identityMatrix(): FloatArray = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f
        )

        /** Compiles a shader; exposed for lightweight failure diagnostics. */
        fun checkGlError(where: String) {
            val err = GLES20.glGetError()
            if (err != GLES20.GL_NO_ERROR) {
                Log.w(TAG, "GL error $err at $where")
            }
        }
    }
}
