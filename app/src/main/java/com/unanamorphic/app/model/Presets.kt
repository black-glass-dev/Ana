package com.unanamorphic.app.model

/**
 * Built-in "virtual glass" presets. Every value here is a real slider in the
 * app — picking a preset is identical to setting the sliders by hand, and
 * users can save the result as their own preset (see MainActivity).
 */
data class LensPreset(
    val name: String,
    val tagline: String,
    val params: LensParams
)

object Presets {
    val builtIns: List<LensPreset> = listOf(
        LensPreset(
            "Classic 2×", "Panavision-style front anamorphic",
            LensParams(
                squeeze = 2.0f, squeezeMode = 0, targetAspect = 0f,
                mumps = 0.35f, edgeDistortion = 0.30f,
                flareIntensity = 0.65f, flareLength = 0.75f, flareThreshold = 0.70f,
                flareHue = 215f, flareSaturation = 0.80f, halation = 0.40f,
                bokehBlur = 0.45f, ovalBokeh = 0.80f, edgeSoftness = 0.35f,
                astigmatism = 0.30f,
                chromaticAberration = 0.40f, vignette = 0.40f,
                liftBlacks = 0.12f, contrastCurve = 0.30f, saturation = 1.02f,
                coatingTint = 0.30f, tintHue = 220f, grain = 0.08f, grainSize = 1.0f
            )
        ),
        LensPreset(
            "Modern 1.5×", "The digital-cinema sweet spot · 2.39:1",
            LensParams(
                squeeze = 1.5f, squeezeMode = 0, targetAspect = 2.39f,
                mumps = 0.18f, edgeDistortion = 0.15f,
                flareIntensity = 0.45f, flareLength = 0.60f, flareThreshold = 0.74f,
                flareHue = 215f, flareSaturation = 0.65f, halation = 0.28f,
                bokehBlur = 0.32f, ovalBokeh = 0.60f, edgeSoftness = 0.22f,
                astigmatism = 0.18f,
                chromaticAberration = 0.25f, vignette = 0.28f,
                liftBlacks = 0.08f, contrastCurve = 0.35f, saturation = 1.05f,
                coatingTint = 0.20f, tintHue = 220f, grain = 0.05f, grainSize = 1.0f
            )
        ),
        LensPreset(
            "Subtle 1.33×", "On 16:9 lands on 2.37:1, almost no crop",
            LensParams(
                squeeze = 1.33f, squeezeMode = 0, targetAspect = 0f,
                mumps = 0.10f, edgeDistortion = 0.08f,
                flareIntensity = 0.25f, flareLength = 0.45f, flareThreshold = 0.80f,
                flareHue = 215f, flareSaturation = 0.50f, halation = 0.18f,
                bokehBlur = 0.22f, ovalBokeh = 0.40f, edgeSoftness = 0.12f,
                astigmatism = 0.10f,
                chromaticAberration = 0.15f, vignette = 0.18f,
                liftBlacks = 0.05f, contrastCurve = 0.30f, saturation = 1.03f,
                coatingTint = 0.12f, tintHue = 220f, grain = 0.03f, grainSize = 1.0f
            )
        ),
        LensPreset(
            "Blockbuster Flare", "Maximum blue streaks, 2.39:1",
            LensParams(
                squeeze = 2.0f, squeezeMode = 0, targetAspect = 2.39f,
                mumps = 0.25f, edgeDistortion = 0.20f,
                flareIntensity = 1.00f, flareLength = 1.00f, flareThreshold = 0.55f,
                flareHue = 210f, flareSaturation = 0.90f, halation = 0.60f,
                bokehBlur = 0.50f, ovalBokeh = 0.85f, edgeSoftness = 0.30f,
                astigmatism = 0.25f,
                chromaticAberration = 0.35f, vignette = 0.35f,
                liftBlacks = 0.15f, contrastCurve = 0.40f, saturation = 1.08f,
                coatingTint = 0.35f, tintHue = 215f, grain = 0.06f, grainSize = 1.0f
            )
        ),
        LensPreset(
            "Vintage 1970s", "Amber streaks, heavy mumps, soft edges",
            LensParams(
                squeeze = 2.0f, squeezeMode = 0, targetAspect = 2.39f,
                mumps = 0.70f, edgeDistortion = 0.50f,
                flareIntensity = 0.70f, flareLength = 0.70f, flareThreshold = 0.65f,
                flareHue = 35f, flareSaturation = 0.75f, halation = 0.55f,
                bokehBlur = 0.55f, ovalBokeh = 0.75f, edgeSoftness = 0.60f,
                astigmatism = 0.45f,
                chromaticAberration = 0.70f, vignette = 0.65f,
                liftBlacks = 0.28f, contrastCurve = 0.10f, saturation = 0.85f,
                coatingTint = 0.50f, tintHue = 35f, grain = 0.35f, grainSize = 1.6f
            )
        ),
        LensPreset(
            "Clean Commercial", "Scope frame, barely-there glass",
            LensParams(
                squeeze = 1.5f, squeezeMode = 0, targetAspect = 2.39f,
                mumps = 0.05f, edgeDistortion = 0.05f,
                flareIntensity = 0.12f, flareLength = 0.40f, flareThreshold = 0.85f,
                flareHue = 215f, flareSaturation = 0.40f, halation = 0.10f,
                bokehBlur = 0.12f, ovalBokeh = 0.30f, edgeSoftness = 0.05f,
                astigmatism = 0.05f,
                chromaticAberration = 0.08f, vignette = 0.12f,
                liftBlacks = 0.03f, contrastCurve = 0.45f, saturation = 1.10f,
                coatingTint = 0.06f, tintHue = 220f, grain = 0.0f, grainSize = 1.0f
            )
        ),
        LensPreset(
            "Bypass · No Lens", "Identity — for A/B quality checks",
            LensParams(
                squeeze = 1.0f, squeezeMode = 0, targetAspect = 0f,
                mumps = 0f, edgeDistortion = 0f,
                flareIntensity = 0f, flareLength = 0f, flareThreshold = 0.72f,
                flareHue = 215f, flareSaturation = 0f, halation = 0f,
                bokehBlur = 0f, ovalBokeh = 0f, edgeSoftness = 0f, astigmatism = 0f,
                chromaticAberration = 0f, vignette = 0f,
                liftBlacks = 0f, contrastCurve = 0f, saturation = 1.0f,
                coatingTint = 0f, tintHue = 220f, grain = 0f, grainSize = 1.0f
            )
        )
    )
}
