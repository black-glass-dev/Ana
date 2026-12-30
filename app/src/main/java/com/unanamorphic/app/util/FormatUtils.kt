package com.unanamorphic.app.util

import java.util.Locale
import kotlin.math.abs

object FormatUtils {

    /** 123456 ms -> "02:03" (or "1:02:03" beyond an hour). */
    fun formatTime(ms: Long): String {
        val clamped = if (ms < 0) 0 else ms
        val totalSec = clamped / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "unknown size"
        val units = arrayOf("B", "KB", "MB", "GB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return if (unit == 0) "$bytes B"
        else String.format(Locale.US, "%.1f %s", value, units[unit])
    }

    fun formatBitrate(bps: Long): String = when {
        bps <= 0 -> "original"
        bps >= 1_000_000 -> String.format(Locale.US, "%.1f Mbps", bps / 1_000_000.0)
        else -> String.format(Locale.US, "%.0f kbps", bps / 1_000.0)
    }

    /** Signed 2-decimal display for sliders that can go negative. */
    fun formatSigned2(v: Float): String =
        if (abs(v) < 0.005f) "0.00" else String.format(Locale.US, "%+.2f", v)
}
