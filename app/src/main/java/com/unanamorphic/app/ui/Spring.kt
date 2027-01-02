package com.unanamorphic.app.ui

import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min

/**
 * Tiny physics spring animator (UIKit `dampingRatio` + `response` style).
 *
 * Integrates a damped harmonic oscillator on the frame clock:
 *   a = -k·(x − target) − c·v,  k = ω²,  c = 2ζω,  ω = 2π/response
 * ζ < 1 gives the bouncy overshoot Apple-style springs are known for;
 * ζ ≈ 0.8–1.0 is critically damped (smooth, no overshoot) — used for layout.
 *
 * Main-thread only (Choreographer). Multiple springs can run concurrently;
 * each settles itself and stops posting callbacks.
 */
class SpringValue(
    initial: Float,
    private val onUpdate: (Float) -> Unit
) {
    var value: Float = initial
        private set
    private var velocity: Float = 0f
    private var target: Float = initial
    private var running = false
    private var lastEmitted = initial

    /** Only notifies when the value actually changed (prevents layout loops). */
    private fun emit(v: Float) {
        if (v != lastEmitted) {
            lastEmitted = v
            onUpdate(v)
        }
    }

    var responseSec: Float = 0.4f
    var dampingRatio: Float = 0.7f

    private val callback = object : Choreographer.FrameCallback {
        private var lastNs = 0L
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            if (lastNs == 0L) lastNs = frameTimeNanos
            var dt = (frameTimeNanos - lastNs) / 1_000_000_000f
            lastNs = frameTimeNanos
            if (dt <= 0f) {
                Choreographer.getInstance().postFrameCallback(this)
                return
            }
            dt = min(dt, 0.05f)
            val omega = (2.0 * PI / responseSec).toFloat().coerceAtLeast(0.1f)
            val k = omega * omega
            val c = 2f * dampingRatio * omega
            var remaining = dt
            while (remaining > 0f) {
                val h = min(remaining, 1f / 240f)
                val accel = -k * (value - target) - c * velocity
                velocity += accel * h
                value += velocity * h
                remaining -= h
            }
            emit(value)
            if (abs(value - target) < 0.0006f && abs(velocity) < 0.006f) {
                value = target
                velocity = 0f
                emit(value)
                running = false
                lastNs = 0L
                return
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun animateTo(newTarget: Float, response: Float = responseSec, damping: Float = dampingRatio) {
        target = newTarget
        responseSec = response.coerceAtLeast(0.05f)
        dampingRatio = damping.coerceIn(0.05f, 2f)
        if (running) return
        // Already there: don't start a new animation cycle (a spring bound to
        // layout parameters would otherwise re-layout every frame forever).
        if (abs(value - target) < 0.0006f) {
            value = target
            emit(value)
            return
        }
        running = true
        Choreographer.getInstance().postFrameCallback(callback)
    }

    fun snapTo(v: Float) {
        target = v
        value = v
        velocity = 0f
        emit(v)
    }

    fun cancel() {
        running = false
    }
}

/**
 * Apple-style press physics: the view springs down to [downScale] on touch
 * (fast, slightly damped), then springs back with a gentle overshoot.
 * The listener never consumes the event, so clicks still fire normally.
 */
object SpringPress {

    fun attach(view: View, downScale: Float = 0.94f) {
        val sx = SpringValue(view.scaleX) { view.scaleX = it }
        val sy = SpringValue(view.scaleY) { view.scaleY = it }
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx.animateTo(downScale, response = 0.26f, damping = 0.8f)
                    sy.animateTo(downScale, response = 0.26f, damping = 0.8f)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    sx.animateTo(1f, response = 0.42f, damping = 0.5f)
                    sy.animateTo(1f, response = 0.42f, damping = 0.5f)
                }
            }
            false
        }
    }
}

/** Fade + rise entrance used when switching tabs / showing panels. */
object PanelMotion {

    fun animateIn(view: View) {
        val rise = 34f
        view.alpha = 0f
        view.translationY = rise
        val spring = SpringValue(rise) { v ->
            view.translationY = v
            view.alpha = 1f - (v / rise).coerceIn(0f, 1f)
        }
        spring.animateTo(0f, response = 0.48f, damping = 0.82f)
    }

    /** Small overshoot pop (tab pills, play toggle confirmations). */
    fun pop(view: View) {
        view.scaleX = 0.9f
        view.scaleY = 0.9f
        val sx = SpringValue(0.9f) { view.scaleX = it }
        val sy = SpringValue(0.9f) { view.scaleY = it }
        sx.animateTo(1f, response = 0.4f, damping = 0.45f)
        sy.animateTo(1f, response = 0.4f, damping = 0.45f)
    }
}
