package com.unanamorphic.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/**
 * Photo-editor style interactive crop overlay.
 *
 * Draws a dimmed-out region with a bright crop rectangle and corner handles.
 * Drag a corner to resize, drag inside to move. The rect is NORMALIZED
 * (0..1) against the displayed source frame; live preview applies it through
 * the shader, so what you see while dragging is exactly what exports.
 */
class CropOverlayView(context: Context) : View(context) {

    interface Listener {
        fun onRectChanged()
    }

    var listener: Listener? = null

    var rect = RectF(0f, 0f, 1f, 1f)
        private set

    /** Pixel dimensions of the displayed source (for aspect-locked presets). */
    var sourceWidth: Int = 16
    var sourceHeight: Int = 9

    private val density = resources.displayMetrics.density
    private val dimPaint = Paint().apply { color = 0xB3000000.toInt() }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = 0xFF4DA3FF.toInt()
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = 0x66FFFFFF.toInt()
    }
    private val minSize = 0.06f

    private var dragCorner = -1   // 0 TL, 1 TR, 2 BL, 3 BR, 4 move
    private var lastX = 0f
    private var lastY = 0f

    fun setRect(x: Float, y: Float, w: Float, h: Float) {
        rect = RectF(x, y, x + w, y + h)
        invalidate()
    }

    fun reset() {
        rect = RectF(0f, 0f, 1f, 1f)
        invalidate()
        listener?.onRectChanged()
    }

    /** Largest centered rect with the given pixel aspect (ar = w/h in px). */
    fun setAspect(ar: Float) {
        val srcAR = if (sourceHeight > 0) sourceWidth.toFloat() / sourceHeight else 16f / 9f
        // rect pixel AR = (w * srcW) / (h * srcH) = ar  →  w/h = ar / srcAR
        val ratio = ar / srcAR
        var w = 1f
        var h = 1f
        if (ratio >= 1f) h = 1f / ratio else w = ratio
        val cx = 0.5f
        val cy = 0.5f
        rect = RectF(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        clampRect()
        invalidate()
        listener?.onRectChanged()
    }

    private fun clampRect() {
        val w = (rect.width()).coerceIn(minSize, 1f)
        val h = (rect.height()).coerceIn(minSize, 1f)
        var left = rect.left
        var top = rect.top
        if (left < 0f) left = 0f
        if (top < 0f) top = 0f
        if (left + w > 1f) left = 1f - w
        if (top + h > 1f) top = 1f - h
        rect = RectF(left, top, left + w, top + h)
    }

    private fun cornerAt(x: Float, y: Float): Int {
        val r = 26f * density
        val px = arrayOf(rect.left, rect.right, rect.left, rect.right)
        val py = arrayOf(rect.top, rect.top, rect.bottom, rect.bottom)
        for (i in 0..3) {
            val dx = x - px[i] * width
            val dy = y - py[i] * height
            if (dx * dx + dy * dy <= r * r) return i
        }
        if (rect.contains(x / width, y / height)) return 4
        return -1
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val nx = (event.x / width).coerceIn(0f, 1f)
        val ny = (event.y / height).coerceIn(0f, 1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragCorner = cornerAt(event.x, event.y)
                lastX = nx
                lastY = ny
                return dragCorner >= 0
            }
            MotionEvent.ACTION_MOVE -> {
                when (dragCorner) {
                    4 -> {
                        val dx = nx - lastX
                        val dy = ny - lastY
                        rect.offset(dx, dy)
                        clampRect()
                    }
                    0 -> {
                        rect.left = nx.coerceAtMost(rect.right - minSize)
                        rect.top = ny.coerceAtMost(rect.bottom - minSize)
                    }
                    1 -> {
                        rect.right = nx.coerceAtLeast(rect.left + minSize)
                        rect.top = ny.coerceAtMost(rect.bottom - minSize)
                    }
                    2 -> {
                        rect.left = nx.coerceAtMost(rect.right - minSize)
                        rect.bottom = ny.coerceAtLeast(rect.top + minSize)
                    }
                    3 -> {
                        rect.right = nx.coerceAtLeast(rect.left + minSize)
                        rect.bottom = ny.coerceAtLeast(rect.top + minSize)
                    }
                }
                if (dragCorner >= 0) {
                    clampRect()
                    invalidate()
                    listener?.onRectChanged()
                }
                lastX = nx
                lastY = ny
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragCorner = -1
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val l = rect.left * width
        val t = rect.top * height
        val r = rect.right * width
        val b = rect.bottom * height
        // Dim outside the crop rect.
        canvas.drawRect(0f, 0f, width.toFloat(), t, dimPaint)
        canvas.drawRect(0f, b, width.toFloat(), height.toFloat(), dimPaint)
        canvas.drawRect(0f, t, l, b, dimPaint)
        canvas.drawRect(r, t, width.toFloat(), b, dimPaint)
        // Thirds grid inside the rect.
        for (i in 1..2) {
            val x = l + (r - l) * i / 3f
            val y = t + (b - t) * i / 3f
            canvas.drawLine(x, t, x, b, gridPaint)
            canvas.drawLine(l, y, r, y, gridPaint)
        }
        canvas.drawRect(l, t, r, b, borderPaint)
        // Corner handles.
        val hr = 5f * density
        val px = arrayOf(l, r, l, r)
        val py = arrayOf(t, t, b, b)
        for (i in 0..3) canvas.drawCircle(px[i], py[i], hr, handlePaint)
    }
}
