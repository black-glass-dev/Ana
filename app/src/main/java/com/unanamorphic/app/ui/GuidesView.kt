package com.unanamorphic.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/**
 * Monitoring overlay drawn above the preview (compositor's-viewfinder style):
 * thirds grid, centre cross, 90% safe area and the presented frame for the
 * current de-squeezed aspect. View-only — guides are never exported.
 */
class GuidesView(context: Context) : View(context) {

    var displayAR: Float = 16f / 9f
        set(v) {
            field = v.coerceIn(0.5f, 4.0f)
            invalidate()
        }

    var showFrame: Boolean = true
        set(v) {
            field = v
            invalidate()
        }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55FFFFFF.toInt()
        strokeWidth = 1.5f
        // FIELD-PROVEN BUG: style defaulted to FILL, so the "90% safe area"
        // drawRect painted a translucent WHITE FILLED RECT over 90% of the
        // preview — the milky veil users reported. Guides are outlines.
        style = Paint.Style.STROKE
    }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF4DA3FF.toInt()
        strokeWidth = 2.5f
        style = Paint.Style.STROKE
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFBFD9FF.toInt()
        textSize = 26f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Thirds
        for (i in 1..2) {
            val x = w * i / 3f
            canvas.drawLine(x, 0f, x, h, linePaint)
            val y = h * i / 3f
            canvas.drawLine(0f, y, w, y, linePaint)
        }
        // Centre cross
        val cx = w / 2f
        val cy = h / 2f
        val arm = 26f
        canvas.drawLine(cx - arm, cy, cx + arm, cy, framePaint)
        canvas.drawLine(cx, cy - arm, cx, cy + arm, framePaint)

        // 90% safe area
        canvas.drawRect(w * 0.05f, h * 0.05f, w * 0.95f, h * 0.95f, linePaint)

        if (!showFrame) return
        // Presented frame for displayAR, cover-fit into this view.
        val viewAR = w / h
        val fw: Float
        val fh: Float
        if (displayAR > viewAR) {
            fw = w
            fh = w / displayAR
        } else {
            fh = h
            fw = h * displayAR
        }
        val left = (w - fw) / 2f
        val top = (h - fh) / 2f
        canvas.drawRect(left, top, left + fw, top + fh, framePaint)
        // Viewfinder corner brackets (pro-monitor touch)
        val cl = 54f
        val sw = 5f
        val corner = Paint(framePaint).apply { strokeWidth = sw * 1.6f }
        // top-left
        canvas.drawLine(left, top, left + cl, top, corner)
        canvas.drawLine(left, top, left, top + cl, corner)
        // top-right
        canvas.drawLine(left + fw - cl, top, left + fw, top, corner)
        canvas.drawLine(left + fw, top, left + fw, top + cl, corner)
        // bottom-left
        canvas.drawLine(left, top + fh - cl, left, top + fh, corner)
        canvas.drawLine(left, top + fh, left + cl, top + fh, corner)
        // bottom-right
        canvas.drawLine(left + fw, top + fh - cl, left + fw, top + fh, corner)
        canvas.drawLine(left + fw - cl, top + fh, left + fw, top + fh, corner)
        val label = String.format(java.util.Locale.US, "%.2f:1", displayAR)
        canvas.drawText(label, left + 10f, top + fh - 14f, textPaint)
    }
}
