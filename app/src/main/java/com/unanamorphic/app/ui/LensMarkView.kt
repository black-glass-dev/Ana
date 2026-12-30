package com.unanamorphic.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Choreographer
import android.view.View
import kotlin.math.sin

/**
 * Animated brand mark for the empty state: a vertical anamorphic lens
 * ellipse with the signature horizontal streak, gently pulsing like a
 * breathing lens element. Pure canvas, no assets.
 */
class LensMarkView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        color = UiColors.accent
    }
    private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        color = UiColors.accent
    }
    private val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
        color = UiColors.textHi
        strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = UiColors.textHi
    }

    private var phase = 0f
    private var running = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            phase += 0.016f
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!running) {
            running = true
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    override fun onDetachedFromWindow() {
        running = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val pulse = 0.82f + 0.18f * sin(phase * 1.8f).toFloat()
        val glowAlpha = (0.55f + 0.45f * pulse).coerceIn(0f, 1f)

        val rx = w * 0.30f
        val ry = h * 0.42f
        rimPaint.alpha = (150 * glowAlpha).toInt()
        canvas.drawOval(cx - rx * 1.12f, cy - ry * 1.06f, cx + rx * 1.12f, cy + ry * 1.06f, rimPaint)
        rimPaint.alpha = 255
        canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, rimPaint)
        innerPaint.alpha = (140 * glowAlpha).toInt()
        canvas.drawOval(cx - rx * 0.62f, cy - ry * 0.62f, cx + rx * 0.62f, cy + ry * 0.62f, innerPaint)

        streakPaint.alpha = (200 * glowAlpha).toInt()
        canvas.drawLine(w * 0.04f, cy, w * 0.96f, cy, streakPaint)
        dotPaint.alpha = 255
        canvas.drawCircle(cx, cy, 3.2f * density, dotPaint)
    }
}
