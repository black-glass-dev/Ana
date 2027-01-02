package com.unanamorphic.app.model

/**
 * The single parameter model ("the virtual glass"). Preview, video export
 * and image export all consume this exact object, so what you see is
 * literally what exports. Pure Kotlin — unit-tested on the host JVM.
 */
data class LensParams(
    // --- Geometry -------------------------------------------------------
    /** Horizontal squeeze factor of the simulated lens, 1.00–2.20.
     *  Default 1.00 = imported media keeps its ORIGINAL aspect (no stretch);
     *  raise it only for genuinely squeezed footage or deliberate simulation. */
    val squeeze: Float = 1.0f,
    /** 0 = de-squeeze (widen, correct squeezed footage), 1 = squeeze (narrow). */
    val squeezeMode: Int = 0,
    /** 0 = automatic (source AR × squeeze^±1); otherwise crop/fit to this AR. */
    val targetAspect: Float = 0f,
    /** Non-uniform squeeze across the field ("anamorphic mumps"). 0–1. */
    val mumps: Float = 0.25f,
    /** Cylindrical-perspective edge bow. -1 (pinch) … 1 (barrel). */
    val edgeDistortion: Float = 0.15f,

    // --- Flares & glow ----------------------------------------------------
    val flareIntensity: Float = 0.40f,
    /** How far the horizontal streak reaches across the frame. */
    val flareLength: Float = 0.65f,
    /** Brightness above which streaks form. */
    val flareThreshold: Float = 0.72f,
    val flareHue: Float = 215f,
    val flareSaturation: Float = 0.75f,
    /** Soft bloom around highlights. */
    val halation: Float = 0.28f,

    // --- Bokeh & focus character -----------------------------------------
    /** Amount of simulated out-of-focus highlight spread. */
    val bokehBlur: Float = 0.28f,
    /** 0 = round bokeh … 1 = fully oval (vertical) bokeh. */
    val ovalBokeh: Float = 0.65f,
    /** Corner/edge softness falloff. */
    val edgeSoftness: Float = 0.22f,
    /** Horizontal-vs-vertical focus difference. */
    val astigmatism: Float = 0.25f,

    // --- Optics ------------------------------------------------------------
    val chromaticAberration: Float = 0.28f,
    val vignette: Float = 0.30f,

    // --- Colour & finish ---------------------------------------------------
    /** Lifted blacks / washed highlights (veiling glare). */
    val liftBlacks: Float = 0.05f,
    /** S-curve strength. */
    val contrastCurve: Float = 0.25f,
    val saturation: Float = 1.05f,
    /** Coating tint strength applied in the shadows. */
    val coatingTint: Float = 0.25f,
    val tintHue: Float = 220f,
    val grain: Float = 0.08f,
    val grainSize: Float = 1.0f,
    /** Chroma/luma noise reduction for RAW / high-ISO sources, 0–1. */
    val denoise: Float = 0.25f
) {
    /** Clamps every field into its sane operating range (never trusts input). */
    fun validated(): LensParams = copy(
        squeeze = squeeze.coerceIn(1.0f, 2.2f),
        squeezeMode = if (squeezeMode == 1) 1 else 0,
        targetAspect = if (targetAspect <= 0f || targetAspect.isNaN()) 0f
            else targetAspect.coerceIn(1.0f, 4.0f),
        mumps = mumps.coerceIn(0f, 1f),
        edgeDistortion = edgeDistortion.coerceIn(-1f, 1f),
        flareIntensity = flareIntensity.coerceIn(0f, 1.5f),
        flareLength = flareLength.coerceIn(0f, 1f),
        flareThreshold = flareThreshold.coerceIn(0.30f, 0.98f),
        flareHue = ((flareHue % 360f) + 360f) % 360f,
        flareSaturation = flareSaturation.coerceIn(0f, 1f),
        halation = halation.coerceIn(0f, 1f),
        bokehBlur = bokehBlur.coerceIn(0f, 1f),
        ovalBokeh = ovalBokeh.coerceIn(0f, 1f),
        edgeSoftness = edgeSoftness.coerceIn(0f, 1f),
        astigmatism = astigmatism.coerceIn(0f, 1f),
        chromaticAberration = chromaticAberration.coerceIn(0f, 1f),
        vignette = vignette.coerceIn(0f, 1f),
        liftBlacks = liftBlacks.coerceIn(0f, 0.5f),
        contrastCurve = contrastCurve.coerceIn(0f, 1f),
        saturation = saturation.coerceIn(0f, 1.6f),
        coatingTint = coatingTint.coerceIn(0f, 1f),
        tintHue = ((tintHue % 360f) + 360f) % 360f,
        grain = grain.coerceIn(0f, 1f),
        grainSize = grainSize.coerceIn(0.5f, 2.5f),
        denoise = denoise.coerceIn(0f, 1f)
    )

    fun get(key: String): Float = when (key) {
        "squeeze" -> squeeze
        "targetAspect" -> targetAspect
        "mumps" -> mumps
        "edgeDistortion" -> edgeDistortion
        "flareIntensity" -> flareIntensity
        "flareLength" -> flareLength
        "flareThreshold" -> flareThreshold
        "flareHue" -> flareHue
        "flareSaturation" -> flareSaturation
        "halation" -> halation
        "bokehBlur" -> bokehBlur
        "ovalBokeh" -> ovalBokeh
        "edgeSoftness" -> edgeSoftness
        "astigmatism" -> astigmatism
        "chromaticAberration" -> chromaticAberration
        "vignette" -> vignette
        "liftBlacks" -> liftBlacks
        "contrastCurve" -> contrastCurve
        "saturation" -> saturation
        "coatingTint" -> coatingTint
        "tintHue" -> tintHue
        "grain" -> grain
        "grainSize" -> grainSize
        "denoise" -> denoise
        else -> 0f
    }

    fun with(key: String, value: Float): LensParams = when (key) {
        "squeeze" -> copy(squeeze = value)
        "targetAspect" -> copy(targetAspect = value)
        "mumps" -> copy(mumps = value)
        "edgeDistortion" -> copy(edgeDistortion = value)
        "flareIntensity" -> copy(flareIntensity = value)
        "flareLength" -> copy(flareLength = value)
        "flareThreshold" -> copy(flareThreshold = value)
        "flareHue" -> copy(flareHue = value)
        "flareSaturation" -> copy(flareSaturation = value)
        "halation" -> copy(halation = value)
        "bokehBlur" -> copy(bokehBlur = value)
        "ovalBokeh" -> copy(ovalBokeh = value)
        "edgeSoftness" -> copy(edgeSoftness = value)
        "astigmatism" -> copy(astigmatism = value)
        "chromaticAberration" -> copy(chromaticAberration = value)
        "vignette" -> copy(vignette = value)
        "liftBlacks" -> copy(liftBlacks = value)
        "contrastCurve" -> copy(contrastCurve = value)
        "saturation" -> copy(saturation = value)
        "coatingTint" -> copy(coatingTint = value)
        "tintHue" -> copy(tintHue = value)
        "grain" -> copy(grain = value)
        "grainSize" -> copy(grainSize = value)
        "denoise" -> copy(denoise = value)
        else -> this
    }.validated()

    /**
     * Compact, tolerant storage format (SharedPreferences / files):
     * `squeeze=1.500;squeezeMode=0;...` — deliberately NOT JSON so this file
     * stays free of Android dependencies and is trivially unit-testable.
     */
    fun toStorageString(): String {
        val entries = listOf(
            "squeeze" to squeeze.toString(),
            "squeezeMode" to squeezeMode.toString(),
            "targetAspect" to targetAspect.toString(),
            "mumps" to mumps.toString(),
            "edgeDistortion" to edgeDistortion.toString(),
            "flareIntensity" to flareIntensity.toString(),
            "flareLength" to flareLength.toString(),
            "flareThreshold" to flareThreshold.toString(),
            "flareHue" to flareHue.toString(),
            "flareSaturation" to flareSaturation.toString(),
            "halation" to halation.toString(),
            "bokehBlur" to bokehBlur.toString(),
            "ovalBokeh" to ovalBokeh.toString(),
            "edgeSoftness" to edgeSoftness.toString(),
            "astigmatism" to astigmatism.toString(),
            "chromaticAberration" to chromaticAberration.toString(),
            "vignette" to vignette.toString(),
            "liftBlacks" to liftBlacks.toString(),
            "contrastCurve" to contrastCurve.toString(),
            "saturation" to saturation.toString(),
            "coatingTint" to coatingTint.toString(),
            "tintHue" to tintHue.toString(),
            "grain" to grain.toString(),
            "grainSize" to grainSize.toString(),
            "denoise" to denoise.toString()
        )
        return entries.joinToString(";") { "${it.first}=${it.second}" }
    }

    companion object {
        /** Neutral "Before" state: the original frame, no lens at all. */
        fun bypass(): LensParams = LensParams(
            squeeze = 1f, squeezeMode = 0, targetAspect = 0f,
            mumps = 0f, edgeDistortion = 0f,
            flareIntensity = 0f, flareLength = 0f, flareThreshold = 0.95f,
            flareHue = 215f, flareSaturation = 0f, halation = 0f,
            bokehBlur = 0f, ovalBokeh = 0f, edgeSoftness = 0f, astigmatism = 0f,
            chromaticAberration = 0f, vignette = 0f,
            liftBlacks = 0f, contrastCurve = 0f, saturation = 1f,
            coatingTint = 0f, tintHue = 220f, grain = 0f, grainSize = 1f,
            denoise = 0f
        )

        fun fromStorageString(raw: String?): LensParams {
            if (raw.isNullOrBlank()) return LensParams()
            var p = LensParams()
            for (part in raw.split(";")) {
                val kv = part.split("=", limit = 2)
                if (kv.size != 2) continue
                val key = kv[0].trim()
                val value = kv[1].trim().toFloatOrNull() ?: continue
                p = if (key == "squeezeMode") {
                    p.copy(squeezeMode = value.toInt())
                } else {
                    p.with(key, value)
                }
            }
            return p.validated()
        }

        /** Display aspect after this lens (mirrors the C++ core exactly). */
        fun displayAspect(srcW: Int, srcH: Int, p: LensParams): Float {
            if (srcW <= 0 || srcH <= 0) return 16f / 9f
            if (p.targetAspect > 0f) return p.targetAspect
            val srcAR = srcW.toFloat() / srcH.toFloat()
            val s = p.squeeze.coerceIn(0.5f, 3.0f)
            return if (p.squeezeMode == 1) srcAR / s else srcAR * s
        }

        /**
         * Export raster (mirrors the C++ core): height preserved, width
         * follows the aspect, even dimensions, optional caps. NativeBridge
         * prefers the C++ implementation; this is the tested fallback.
         */
        fun computeOutputSize(
            srcW: Int, srcH: Int, p: LensParams, maxW: Int = 0, maxH: Int = 0
        ): Pair<Int, Int> {
            if (srcW <= 0 || srcH <= 0) return 16 to 16
            val ar = displayAspect(srcW, srcH, p)
            var w = kotlin.math.round(srcH * ar).toInt()
            var h = srcH
            val overW = maxW > 0 && w > maxW
            val overH = maxH > 0 && h > maxH
            if (overW || overH) {
                var scale = 1.0f
                if (overW) scale = minOf(scale, maxW.toFloat() / w)
                if (overH) scale = minOf(scale, maxH.toFloat() / h)
                w = kotlin.math.round(w * scale).toInt()
                h = kotlin.math.round(h * scale).toInt()
            }
            return maxOf(16, even(w)) to maxOf(16, even(h))
        }

        private fun even(v: Int): Int = if (v % 2 != 0) v + 1 else v
    }
}

/** Slider descriptors that drive the whole settings UI from one table. */
data class ParamSpec(
    val key: String,
    val title: String,
    val group: String,
    val min: Float,
    val max: Float,
    val hint: String,
    val format: (Float) -> String = { "%.2f".format(it) }
)

object ParamSpecs {
    const val GROUP_GEOMETRY = "Geometry"
    const val GROUP_FLARES = "Flares & Glow"
    const val GROUP_BOKEH = "Bokeh & Focus"
    const val GROUP_OPTICS = "Optics"
    const val GROUP_COLOR = "Colour & Grain"

    val all: List<ParamSpec> = listOf(
        ParamSpec("mumps", "Anamorphic mumps", GROUP_GEOMETRY, 0f, 1f,
            "Non-uniform squeeze — faces swell near the centre"),
        ParamSpec("edgeDistortion", "Edge distortion", GROUP_GEOMETRY, -1f, 1f,
            "Cylindrical-perspective bow near the frame edges"),
        ParamSpec("flareIntensity", "Streak flare", GROUP_FLARES, 0f, 1.5f,
            "Horizontal streaks from bright sources"),
        ParamSpec("flareLength", "Flare length", GROUP_FLARES, 0f, 1f,
            "How far the streak reaches"),
        ParamSpec("flareThreshold", "Flare threshold", GROUP_FLARES, 0.30f, 0.98f,
            "Only sources brighter than this flare"),
        ParamSpec("flareHue", "Flare colour", GROUP_FLARES, 0f, 359f,
            "Classic blue ≈ 215°, amber ≈ 35°", { "${it.toInt()}°" }),
        ParamSpec("flareSaturation", "Flare saturation", GROUP_FLARES, 0f, 1f,
            "0 = white streaks"),
        ParamSpec("halation", "Halation glow", GROUP_FLARES, 0f, 1f,
            "Soft bloom around highlights"),
        ParamSpec("bokehBlur", "Bokeh blur", GROUP_BOKEH, 0f, 1f,
            "Out-of-focus highlight spread (simulated)"),
        ParamSpec("ovalBokeh", "Oval bokeh", GROUP_BOKEH, 0f, 1f,
            "Vertical-oval highlights, the anamorphic signature"),
        ParamSpec("edgeSoftness", "Edge softness", GROUP_BOKEH, 0f, 1f,
            "Corners fall softer than the centre"),
        ParamSpec("astigmatism", "Astigmatism", GROUP_BOKEH, 0f, 1f,
            "Horizontal/vertical focus difference"),
        ParamSpec("chromaticAberration", "Chromatic aberration", GROUP_OPTICS, 0f, 1f,
            "Colour fringing grows toward the edges"),
        ParamSpec("vignette", "Vignetting", GROUP_OPTICS, 0f, 1f,
            "Corner darkening"),
        ParamSpec("denoise", "Noise reduction", GROUP_OPTICS, 0f, 1f,
            "Cleans colour speckle & grain (RAW / high-ISO sources)"),
        ParamSpec("liftBlacks", "Lifted blacks", GROUP_COLOR, 0f, 0.5f,
            "Washed highlights / veiling glare"),
        ParamSpec("contrastCurve", "Contrast curve", GROUP_COLOR, 0f, 1f,
            "S-curve strength"),
        ParamSpec("saturation", "Saturation", GROUP_COLOR, 0f, 1.6f,
            "Colour intensity"),
        ParamSpec("coatingTint", "Coating tint", GROUP_COLOR, 0f, 1f,
            "Tint pooled in the shadows"),
        ParamSpec("tintHue", "Tint colour", GROUP_COLOR, 0f, 359f,
            "Shadow-coating hue", { "${it.toInt()}°" }),
        ParamSpec("grain", "Film grain", GROUP_COLOR, 0f, 1f,
            "Animated grain for video"),
        ParamSpec("grainSize", "Grain size", GROUP_COLOR, 0.5f, 2.5f,
            "Larger = coarser grain")
    )

    fun byGroup(group: String): List<ParamSpec> = all.filter { it.group == group }
    val groups: List<String> = listOf(
        GROUP_GEOMETRY, GROUP_FLARES, GROUP_BOKEH, GROUP_OPTICS, GROUP_COLOR
    )
}
