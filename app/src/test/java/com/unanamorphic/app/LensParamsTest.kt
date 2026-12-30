package com.unanamorphic.app

import com.unanamorphic.app.model.LensParams
import com.unanamorphic.app.model.ParamSpecs
import com.unanamorphic.app.model.Presets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the pure parameter/geometry maths (mirrors the C++ host tests). */
class LensParamsTest {

    private fun assertNear(expected: Float, actual: Float, eps: Float = 0.01f) {
        assertTrue("expected $expected ±$eps, got $actual", kotlin.math.abs(expected - actual) <= eps)
    }

    @Test
    fun displayAspect_table() {
        // 16:9 x 1.33 ~= 2.37 (almost exactly scope, no crop)
        assertNear(2.37f, LensParams.displayAspect(1920, 1080, LensParams(squeeze = 1.33f)), 0.02f)
        // 4:3 x 2.0 = 2.67
        assertNear(2.6667f, LensParams.displayAspect(1440, 1080, LensParams(squeeze = 2.0f)))
        // Squeeze mode divides
        assertNear(
            0.8889f,
            LensParams.displayAspect(1920, 1080, LensParams(squeeze = 2.0f, squeezeMode = 1))
        )
        // Target aspect wins
        assertNear(
            2.39f,
            LensParams.displayAspect(1920, 1080, LensParams(squeeze = 1.5f, targetAspect = 2.39f))
        )
        // Degenerate input falls back to 16:9
        assertNear(16f / 9f, LensParams.displayAspect(0, 0, LensParams()))
    }

    @Test
    fun computeOutputSize_rules() {
        val (w1, h1) = LensParams.computeOutputSize(1920, 1080, LensParams(squeeze = 1.33f))
        assertEquals(1080, h1) // height preserved (anamorphic rule)
        assertTrue(kotlin.math.abs(w1 - 2554) <= 2)
        assertEquals(0, w1 % 2)
        assertEquals(0, h1 % 2)

        val (w2, h2) = LensParams.computeOutputSize(1440, 1080, LensParams(squeeze = 2.0f))
        assertEquals(2880, w2)
        assertEquals(1080, h2)

        // Scope target on 16:9 with 1.5x
        val (w3, _) = LensParams.computeOutputSize(
            1920, 1080, LensParams(squeeze = 1.5f, targetAspect = 2.39f)
        )
        assertTrue(kotlin.math.abs(w3 - 2581) <= 1)

        // Caps scale uniformly and keep aspect
        val (w4, h4) = LensParams.computeOutputSize(
            3840, 2160, LensParams(squeeze = 2.0f), maxW = 4096
        )
        assertTrue(w4 <= 4096)
        assertNear(3.5556f, w4.toFloat() / h4, 0.01f)

        assertEquals(16 to 16, LensParams.computeOutputSize(0, 0, LensParams()))
    }

    @Test
    fun validated_clampsEverything() {
        val wild = LensParams(
            squeeze = 9f, mumps = 5f, flareThreshold = 0.01f,
            saturation = 99f, grain = -3f, vignette = 2f
        ).validated()
        assertEquals(2.2f, wild.squeeze)
        assertEquals(1.0f, wild.mumps)
        assertEquals(0.30f, wild.flareThreshold)
        assertEquals(1.6f, wild.saturation)
        assertEquals(0f, wild.grain)
        assertEquals(1f, wild.vignette)
    }

    @Test
    fun storage_roundTrip() {
        val original = LensParams(
            squeeze = 1.8f, squeezeMode = 1, targetAspect = 2.76f,
            flareHue = 35f, grain = 0.42f, saturation = 0.9f
        )
        val restored = LensParams.fromStorageString(original.toStorageString())
        assertEquals(original, restored)
    }

    @Test
    fun storage_tolerant() {
        assertEquals(LensParams(), LensParams.fromStorageString(null))
        assertEquals(LensParams(), LensParams.fromStorageString(""))
        assertEquals(LensParams(), LensParams.fromStorageString("garbage;;;=;;"))
        val partial = LensParams.fromStorageString("squeeze=1.6;unknown=3;mumps=0.5")
        assertEquals(1.6f, partial.squeeze)
        assertEquals(0.5f, partial.mumps)
    }

    @Test
    fun everySpecKey_roundTripsThroughGetWith() {
        var p = LensParams()
        for (spec in ParamSpecs.all) {
            p = p.with(spec.key, spec.min)
            assertNear(spec.min, p.get(spec.key), 0.0001f)
            p = p.with(spec.key, spec.max)
            assertNear(spec.max, p.get(spec.key), 0.0001f)
        }
        // Plus the non-slider keys.
        p = p.with("squeeze", 1.7f)
        assertEquals(1.7f, p.get("squeeze"))
        p = p.with("targetAspect", 2.39f)
        assertEquals(2.39f, p.get("targetAspect"))
    }

    @Test
    fun presets_areSane_andBypassIsIdentity() {
        assertTrue(Presets.builtIns.size >= 6)
        for (preset in Presets.builtIns) {
            assertEquals(
                "preset ${preset.name} must survive validation unchanged",
                preset.params, preset.params.validated()
            )
        }
        val bypass = Presets.builtIns.last { it.name.startsWith("Bypass") }.params
        assertEquals(1.0f, bypass.squeeze)
        assertEquals(0f, bypass.targetAspect)
        assertEquals(0f, bypass.flareIntensity)
        assertEquals(0f, bypass.vignette)
        assertEquals(0f, bypass.grain)
        assertEquals(1.0f, bypass.saturation)
        // Classic preset is the genuine 2x.
        val classic = Presets.builtIns.first { it.name == "Classic 2×" }.params
        assertEquals(2.0f, classic.squeeze)
    }
}
