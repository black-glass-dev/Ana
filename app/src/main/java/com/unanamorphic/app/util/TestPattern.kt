package com.unanamorphic.app.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF

/**
 * Built-in QA test chart (no footage needed to evaluate the lens):
 * circles (oval-bokeh / squeeze check), bright point sources on black
 * (streak-flare check), colour bars, a zone plate (edge softness / CA),
 * diagonals (edge distortion) and 2.39 frame markers.
 */
object TestPattern {

    fun create(width: Int = 1600, height: Int = 900): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val w = width.toFloat()
        val h = height.toFloat()

        // Background: vertical gradient dark blue -> warm dark.
        val gradPaint = Paint()
        for (y in 0 until height step 4) {
            val t = y.toFloat() / height
            val r = (14 + 26 * t).toInt()
            val g = (18 + 10 * t).toInt()
            val b = (30 - 6 * t).toInt()
            gradPaint.color = Color.rgb(r, g, b)
            c.drawRect(0f, y.toFloat(), w, (y + 4).toFloat(), gradPaint)
        }

        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(90, 255, 255, 255)
            strokeWidth = 2f
        }
        // Grid
        for (i in 0..8) {
            val x = w * i / 8f
            c.drawLine(x, 0f, x, h, line)
        }
        for (i in 0..4) {
            val y = h * i / 4f
            c.drawLine(0f, y, w, y, line)
        }

        // Circles row (squeeze / oval check) — identical circles across frame.
        val circleCols = intArrayOf(
            Color.rgb(255, 70, 70), Color.rgb(255, 180, 60), Color.rgb(255, 240, 140),
            Color.rgb(120, 230, 120), Color.rgb(80, 180, 255), Color.rgb(200, 140, 255)
        )
        val rowY = h * 0.30f
        val rad = h * 0.075f
        for (i in circleCols.indices) {
            val cx = w * (0.13f + 0.145f * i)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = circleCols[i]
                style = Paint.Style.FILL
            }
            c.drawCircle(cx, rowY, rad, paint)
            val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 3f
            }
            c.drawCircle(cx, rowY, rad, ring)
        }

        // Bright point sources on black strip (flare / halation check).
        val stripTop = h * 0.48f
        val stripBottom = h * 0.62f
        c.drawRect(0f, stripTop, w, stripBottom, Paint().apply { color = Color.BLACK })
        val dotXs = floatArrayOf(0.12f, 0.30f, 0.50f, 0.70f, 0.88f)
        val dotCols = intArrayOf(
            Color.WHITE, Color.rgb(255, 240, 200), Color.rgb(255, 255, 255),
            Color.rgb(255, 220, 160), Color.WHITE
        )
        for (i in dotXs.indices) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dotCols[i] }
            c.drawCircle(w * dotXs[i], (stripTop + stripBottom) / 2f, h * 0.016f, p)
        }

        // Zone plate (concentric rings) right side — softness/CA check.
        val zx = w * 0.82f
        val zy = h * 0.78f
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(220, 230, 245)
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }
        for (r in 1..9) {
            c.drawCircle(zx, zy, r * h * 0.018f, ringPaint)
        }
        c.drawCircle(zx, zy, h * 0.006f, Paint().apply { color = Color.WHITE })

        // Diagonal lines from corners (edge distortion check).
        val diag = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(160, 255, 255, 255)
            strokeWidth = 3f
        }
        c.drawLine(0f, 0f, w * 0.35f, h * 0.5f, diag)
        c.drawLine(w, 0f, w * 0.65f, h * 0.5f, diag)
        c.drawLine(0f, h, w * 0.35f, h * 0.5f, diag)
        c.drawLine(w, h, w * 0.65f, h * 0.5f, diag)

        // Colour bars bottom-left.
        val barCols = intArrayOf(
            Color.WHITE, Color.YELLOW, Color.CYAN, Color.GREEN,
            Color.MAGENTA, Color.RED, Color.BLUE, Color.BLACK
        )
        val barW = w * 0.055f
        val barTop = h * 0.80f
        for (i in barCols.indices) {
            c.drawRect(
                RectF(w * 0.04f + i * barW, barTop, w * 0.04f + (i + 1) * barW, h * 0.94f),
                Paint().apply { color = barCols[i] }
            )
        }

        // Centre cross + labels.
        val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeWidth = 3f
        }
        c.drawLine(w / 2f - 30f, h / 2f, w / 2f + 30f, h / 2f, cross)
        c.drawLine(w / 2f, h / 2f - 30f, w / 2f, h / 2f + 30f, cross)

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = h * 0.032f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        c.drawText("UNANAMORPHIC TEST CHART", w * 0.04f, h * 0.10f, labelPaint)
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(210, 210, 225, 245)
            textSize = h * 0.022f
        }
        c.drawText("circles = squeeze check · dots = flare check · rings = CA/softness", w * 0.04f, h * 0.145f, small)
        c.drawText("2.39 frame ->", w * 0.80f, h * 0.145f, small)

        // 2.39 frame markers (top/bottom lines for 2.39:1 within 16:9).
        val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 179, 71)
            strokeWidth = 4f
        }
        val fh = w / 2.39f
        val top = (h - fh) / 2f
        c.drawLine(0f, top, w, top, marker)
        c.drawLine(0f, top + fh, w, top + fh, marker)

        return bmp
    }
}
