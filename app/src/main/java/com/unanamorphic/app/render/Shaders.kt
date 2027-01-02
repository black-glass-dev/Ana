package com.unanamorphic.app.render

/**
 * GLSL ES 2.0 sources for the lens simulation.
 *
 * One shader body is compiled in two variants — `samplerExternalOES` (decoder
 * / camera surfaces) and `sampler2D` (bitmap textures) — so preview, video
 * export and image export can never drift apart. ES 2.0 (not 3.0) keeps the
 * app runnable on the widest range of devices.
 *
 * Coordinate conventions:
 *  - `vUv` is the display quad UV (0..1, origin bottom-left).
 *  - The warp converts display UV -> presented-image UV -> displayed-source UV.
 *  - Rotation (metadata) maps displayed-source UV -> stored-frame UV.
 *  - `uTexMatrix` (SurfaceTexture transform) maps stored UV -> sampled UV.
 *    For 2D textures it is identity.
 */
object Shaders {

    /** highp in fragment shaders is NOT guaranteed on every GLES2 GPU. */
    private val precisionDecl: String =
        "#ifdef GL_FRAGMENT_PRECISION_HIGH\n" +
        "precision highp float;\n" +
        "#else\n" +
        "precision mediump float;\n" +
        "#endif\n"

    val vertex: String = """
        attribute vec4 aPosition;
        attribute vec2 aTexCoord;
        varying vec2 vUv;
        void main() {
            vUv = aTexCoord;
            gl_Position = vec4(aPosition.xy, 0.0, 1.0);
        }
    """.trimIndent()

    private val fragmentBody: String = """
        uniform mat4 uTexMatrix;
        uniform vec2 uSrcSize;
        uniform vec4 uCrop;      // displayed-source crop rect: x, y, width, height
        uniform float uDenoise;
        uniform float uFlipX;    // user horizontal flip (0/1)
        uniform float uFlipY;    // user vertical flip (0/1)
        uniform float uZoom;     // viewfinder zoom (inspection only)
        uniform vec2 uPan;       // viewfinder pan (display space)
        uniform vec2 uSrcFullSize; // full stored-frame dims (grain scale)
        uniform vec2 uOutSize;
        uniform float uDisplayAR;
        uniform float uEffStretch;
        uniform float uMumps;
        uniform float uEdgeDistortion;
        uniform float uRotation;
        uniform float uTime;
        uniform float uFlareIntensity;
        uniform float uFlareLength;
        uniform float uFlareThreshold;
        uniform float uFlareHue;
        uniform float uFlareSaturation;
        uniform float uHalation;
        uniform float uBokehBlur;
        uniform float uOvalBokeh;
        uniform float uEdgeSoftness;
        uniform float uAstigmatism;
        uniform float uChromAbb;
        uniform float uVignette;
        uniform float uLift;
        uniform float uContrast;
        uniform float uSaturation;
        uniform float uCoatingTint;
        uniform float uTintHue;
        uniform float uGrain;
        uniform float uGrainSize;
        varying vec2 vUv;

        vec3 hsl2rgb(float h, float s, float l) {
            h = fract(h / 360.0);
            float c = (1.0 - abs(2.0 * l - 1.0)) * s;
            float x = c * (1.0 - abs(mod(h * 6.0, 2.0) - 1.0));
            float m = l - c * 0.5;
            vec3 rgb;
            if (h < 1.0 / 6.0) rgb = vec3(c, x, 0.0);
            else if (h < 2.0 / 6.0) rgb = vec3(x, c, 0.0);
            else if (h < 3.0 / 6.0) rgb = vec3(0.0, c, x);
            else if (h < 4.0 / 6.0) rgb = vec3(0.0, x, c);
            else if (h < 5.0 / 6.0) rgb = vec3(x, 0.0, c);
            else rgb = vec3(c, 0.0, x);
            return rgb + m;
        }

        float luminance(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }

        vec2 rotateStored(vec2 d) {
            // displayed-source UV -> stored-frame UV (metadata rotation, CW).
            if (uRotation > 45.0 && uRotation < 135.0) return vec2(1.0 - d.y, d.x);
            if (uRotation > 135.0 && uRotation < 225.0) return vec2(1.0 - d.x, 1.0 - d.y);
            if (uRotation > 225.0 && uRotation < 315.0) return vec2(d.y, 1.0 - d.x);
            return d;
        }

        vec4 sampleAt(vec2 displayedUv) {
            // User flip mirrors the DISPLAYED view; the crop rect lives in
            // that same displayed space, so flip first, then map into it,
            // then apply metadata rotation for the stored frame.
            vec2 t = displayedUv;
            t.x = mix(t.x, 1.0 - t.x, uFlipX);
            t.y = mix(t.y, 1.0 - t.y, uFlipY);
            vec2 d = uCrop.xy + t * uCrop.zw;
            vec2 s = rotateStored(d);
            vec4 tm = uTexMatrix * vec4(s, 0.0, 1.0);
            return texture2D(uTex, tm.xy);
        }

        // Displayed-source coords of a sample — used to keep the film grain
        // glued to the SOURCE pixels (stationary under crop/zoom moves).
        vec2 grainCoords(vec2 displayedUv) {
            vec2 t = displayedUv;
            t.x = mix(t.x, 1.0 - t.x, uFlipX);
            t.y = mix(t.y, 1.0 - t.y, uFlipY);
            return (uCrop.xy + t * uCrop.zw) * uSrcFullSize;
        }

        // Display UV -> displayed-source UV: cover-crop to the presented
        // aspect, cylindrical edge bow, radial mumps, then un-squeeze.
        vec2 warpUv(vec2 uv) {
            float dstAR = uOutSize.x / max(uOutSize.y, 1.0);
            vec2 cuv = uv;
            if (uDisplayAR > dstAR) {
                float visible = dstAR / uDisplayAR;
                cuv.x = 0.5 + (uv.x - 0.5) * visible;
            } else if (uDisplayAR < dstAR && dstAR > 0.0) {
                float visible = uDisplayAR / dstAR;
                cuv.y = 0.5 + (uv.y - 0.5) * visible;
            }
            vec2 p = cuv - 0.5;
            vec2 pr = vec2(p.x * uDisplayAR, p.y);
            float r = length(pr);
            float r2 = dot(pr, pr);
            // Cylindrical edge distortion (mostly horizontal bow).
            p.x += uEdgeDistortion * 0.10 * p.x * r2;
            p.y += uEdgeDistortion * 0.025 * p.y * r2;
            // Mumps: stretch is stronger near the centre than at the edges.
            float fall = smoothstep(0.02, 0.55, r);
            float stretch = uEffStretch * (1.0 + uMumps * (0.28 - 0.56 * fall));
            stretch = max(stretch, 0.05);
            float sx = 0.5 + p.x / stretch;
            float sy = 0.5 + p.y;
            return vec2(sx, sy);
        }

        float hash21(vec2 p) {
            p = fract(p * vec2(234.34, 435.345));
            p += dot(p, p + 34.23);
            return fract(p.x * p.y);
        }

        // Smooth value noise: bilinear over hashed lattice corners — the
        // interpolation removes blockiness entirely (contrast to floor()).
        float vnoise(vec2 x) {
            vec2 i = floor(x);
            vec2 f = fract(x);
            f = f * f * (3.0 - 2.0 * f);
            float a = hash21(i);
            float b = hash21(i + vec2(1.0, 0.0));
            float c = hash21(i + vec2(0.0, 1.0));
            float d = hash21(i + vec2(1.0, 1.0));
            return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
        }

        void main() {
            // Viewfinder zoom/pan: inspect at full source resolution. This is
            // a LOOK-ONLY aid — exports always render the un-zoomed frame.
            vec2 vuv = (vUv - 0.5) / max(uZoom, 1.0) + 0.5 - uPan;
            vec2 suv = warpUv(vuv);
            vec4 centre = sampleAt(suv);

            vec2 pd = vuv - 0.5;
            float radN = length(vec2(pd.x * uDisplayAR, pd.y)) /
                max(sqrt(0.25 * uDisplayAR * uDisplayAR + 0.25), 0.001);
            float edgeMask = smoothstep(0.35, 1.0, radN);

            // --- lateral chromatic aberration (edge-weighted, mostly
            //     horizontal — like a cylindrical element) -------------------
            vec2 dirC = suv - 0.5;
            float radC = length(dirC * vec2(uDisplayAR, 1.0));
            vec2 caOff = vec2(0.0);
            if (radC > 0.0001) {
                caOff = (dirC / radC) * (uChromAbb * 0.014 * radC);
                caOff.x *= 1.0 + 0.8 * edgeMask;
                caOff.y *= 0.6 + 0.6 * edgeMask;
            }
            vec3 col;
            col.r = sampleAt(suv + caOff).r;
            col.g = centre.g;
            col.b = sampleAt(suv - caOff).b;

            // --- chroma/luma denoise (2-scale bilateral, RAW / high-ISO) ---
            // Fine cross (1.4 px) + coarse diagonal (3.2 px): kills RAW colour
            // speckle at both scales while the edge guards keep real detail.
            if (uDenoise > 0.001) {
                vec2 pxS = 1.4 / max(uSrcSize, vec2(1.0));
                vec2 pxC = 3.2 / max(uSrcSize, vec2(1.0));
                float l0 = luminance(col);
                vec3 chromaAvg = col - vec3(l0);
                float lnSum = 0.0;
                vec3 nb;
                nb = sampleAt(suv + vec2(pxS.x, 0.0)).rgb;
                lnSum += luminance(nb); chromaAvg += nb - vec3(luminance(nb));
                nb = sampleAt(suv + vec2(-pxS.x, 0.0)).rgb;
                lnSum += luminance(nb); chromaAvg += nb - vec3(luminance(nb));
                nb = sampleAt(suv + vec2(0.0, pxS.y)).rgb;
                lnSum += luminance(nb); chromaAvg += nb - vec3(luminance(nb));
                nb = sampleAt(suv + vec2(0.0, -pxS.y)).rgb;
                lnSum += luminance(nb); chromaAvg += nb - vec3(luminance(nb));
                nb = sampleAt(suv + vec2(pxC.x, pxC.y)).rgb;
                lnSum += luminance(nb); chromaAvg += nb - vec3(luminance(nb));
                nb = sampleAt(suv + vec2(-pxC.x, pxC.y)).rgb;
                lnSum += luminance(nb); chromaAvg += nb - vec3(luminance(nb));
                nb = sampleAt(suv + vec2(pxC.x, -pxC.y)).rgb;
                lnSum += luminance(nb); chromaAvg += nb - vec3(luminance(nb));
                nb = sampleAt(suv + vec2(-pxC.x, -pxC.y)).rgb;
                lnSum += luminance(nb); chromaAvg += nb - vec3(luminance(nb));
                chromaAvg /= 9.0;
                float ln = lnSum * 0.125;
                float edgeGuard = 1.0 - clamp(abs(l0 - ln) * 4.0, 0.0, 0.9);
                // chroma-only clean: re-anchor to the own luma
                col = mix(vec3(l0), vec3(l0) + chromaAvg, uDenoise * edgeGuard);
                // gentle luma smoothing (keeps ~82% luminance detail)
                float lumaAvg = (l0 + ln) * 0.5;
                col = mix(col, vec3(lumaAvg), uDenoise * 0.18);
                centre = vec4(col, 1.0);  // downstream stages see clean pixels
            }

            // --- directional blurs (bokeh / softness / astigmatism) ---------
            vec2 texel = 1.0 / max(uOutSize, vec2(1.0));
            float baseRadius = max(uOutSize.x, uOutSize.y) * 0.0045;
            float vLen = baseRadius * (0.5 + uOvalBokeh * 1.6);
            float hLen = baseRadius * (1.3 - uOvalBokeh * 0.6);
            vec3 vBlur = vec3(0.0);
            float vW = 0.0;
            vec3 hBlur = vec3(0.0);
            float hW = 0.0;
            for (int i = 0; i < 7; i++) {
                float fi = float(i) - 3.0;
                float wgt = 1.0 / (1.0 + abs(fi) * 0.9);
                vec3 vs = sampleAt(suv + vec2(0.0, fi * vLen) * texel).rgb;
                vec3 hs = sampleAt(suv + vec2(fi * hLen, 0.0) * texel).rgb;
                vBlur += vs * wgt;
                vW += wgt;
                hBlur += hs * wgt;
                hW += wgt;
            }
            vBlur /= max(vW, 0.001);
            hBlur /= max(hW, 0.001);
            // Astigmatism biases which axis' blur dominates the soft areas.
            vec3 softBlur = mix(hBlur, vBlur, 0.35 + 0.4 * uAstigmatism);

            // Edge softness: blend toward the blurred image near the edges.
            col = mix(col, softBlur, clamp(uEdgeSoftness * edgeMask * 0.9, 0.0, 1.0));

            // --- oval-bokeh: SPREAD highlights into ovals instead of
            //     blurring the whole frame -----------------------------------
            float blurLuma = luminance(softBlur);
            vec3 hotSpread = softBlur * smoothstep(0.50, 0.95, blurLuma);
            col += hotSpread * uBokehBlur * 0.85;
            col = mix(col, softBlur, clamp(uBokehBlur * 0.16, 0.0, 0.30));

            // --- halation: bright cores bleed a WARM glow into the surround
            //     (film back-reflectance) ------------------------------------
            vec3 warmTint = mix(vec3(1.0), hsl2rgb(28.0, 0.55, 0.62), 0.6);
            float core = smoothstep(0.60, 1.0, blurLuma);
            col += warmTint * softBlur * core * uHalation * 0.85;
            float hotGlow = pow(max(luminance(col) - 0.65, 0.0), 2.0);
            col += vec3(1.0, 0.82, 0.62) * hotGlow * uHalation * 0.30;

            // --- horizontal streak flare --------------------------------------
            if (uFlareIntensity > 0.001) {
                // Researched model: bright-pass -> horizontal 1D convolution
                // -> tint -> ADD over the scene. Real cylindrical elements
                // scatter light energy sideways; they never average it.
                float reach = 0.05 + uFlareLength * 0.45;
                vec3 flareTint = mix(vec3(1.0), hsl2rgb(uFlareHue, uFlareSaturation, 0.62),
                                     clamp(uFlareSaturation + 0.15, 0.0, 1.0));
                float denom = max(1.0 - uFlareThreshold, 0.02);
                vec3 energy = vec3(0.0);
                float hits = 0.0;
                for (int i = 0; i < 25; i++) {
                    float fi = float(i) - 12.0;
                    float t = abs(fi) / 12.0;
                    float off = sign(fi) * reach * pow(max(t, 0.001), 1.35);
                    vec3 s = sampleAt(suv + vec2(off, 0.0)).rgb;
                    float b = clamp((luminance(s) - uFlareThreshold) / denom, 0.0, 1.0);
                    b = b * b;                       // hot sources dominate
                    float kern = exp(-t * 2.4);      // exponential falloff
                    if (abs(fi) < 0.5) { kern = 0.0; }
                    energy += flareTint * s * b * kern;
                    hits += b * kern;
                }
                float centreB = clamp((luminance(centre.rgb) - uFlareThreshold) / denom, 0.0, 1.0);
                col += flareTint * centre.rgb * centreB * centreB * uFlareIntensity * 0.9;
                col += energy * uFlareIntensity * 1.35;
                // soft ambient bloom hugging the streak line
                float line = clamp(hits * 0.55, 0.0, 1.0);
                col += flareTint * vec3(0.5, 0.6, 0.7) * line * line * uFlareIntensity * 0.22;
            }

            // --- highlight soft-clip knee ----------------------------------------
            // Additive stages can push pixels past 1.0; a hard clamp there
            // posterises into colour blotches. This shoulder compresses the
            // excess smoothly (per channel), like film hitting the shoulder.
            {
                vec3 KNEE = vec3(0.82);
                vec3 over = max(col - KNEE, vec3(0.0));
                vec3 soft = KNEE + (vec3(1.0) - KNEE) *
                    (vec3(1.0) - exp(-over / (vec3(1.0) - KNEE)));
                col = mix(col, soft, min(over * 40.0, vec3(1.0)));
            }

            // --- colour finish ---------------------------------------------------
            float luma = luminance(col);
            vec3 tint = mix(vec3(1.0), hsl2rgb(uTintHue, 0.55, 0.60), uCoatingTint);
            // Lift blacks toward a tinted floor (veiling glare).
            col = col * (1.0 - uLift) + uLift * tint * 0.38;
            // Coating tint pooled in the shadows.
            float shadow = 1.0 - clamp(luma, 0.0, 1.0);
            col *= mix(vec3(1.0), tint * 1.18, uCoatingTint * shadow * 0.55);
            // S-curve.
            vec3 curved = col * col * (3.0 - 2.0 * col);
            col = mix(col, curved, uContrast * 0.65);
            // Saturation.
            float luma2 = luminance(col);
            col = mix(vec3(luma2), col, uSaturation);
            // Elliptical vignette.
            float vig = smoothstep(0.42, 1.05, radN);
            col *= 1.0 - uVignette * 0.75 * vig;
            // --- film grain (researched model) ------------------------------------
            // Real silver-halide grain is a FINE, spatially clumped, roughly
            // Gaussian modulation — never square blocks. Two smooth octaves
            // (fine plate + soft clumps) at SOURCE-pixel scale, weighted to
            // the midtones (grain dies in the blacks and the shoulder), with
            // a slight per-pixel chroma split. For video the pattern re-seeds
            // per frame (floor(uTime*24)) so grain lives like a film plate;
            // for photos time is static so the plate is rock-stable.
            if (uGrain > 0.001) {
                vec2 gpix = grainCoords(suv);
                float gs = clamp(uGrainSize, 0.5, 4.0);
                float fineP = max(1.4, 1.5 * gs);
                float clumpP = 4.2 + 3.0 * gs;
                float fine = vnoise(gpix / fineP);
                float clump = vnoise(gpix / clumpP);
                float gauss = (fine * 0.62 + clump * 0.38 - 0.5) * 2.6;
                float mid = exp(-pow((luma2 - 0.38) * 2.2, 2.0));
                float frameSeed = floor(uTime * 24.0) * 7.13;
                float chroma = (hash21(gpix * 0.731 + vec2(frameSeed, frameSeed * 1.37)) - 0.5) * 0.35;
                float gAmt = uGrain * 0.14 * (0.30 + 0.70 * mid);
                col += vec3(gauss + chroma, gauss, gauss - chroma) * gAmt;
            }

            // Fine dither kills 8-bit banding in smooth skies and bokeh.
            float dither = (hash21(gl_FragCoord.xy * 0.731 + fract(uTime)) - 0.5) / 128.0;
            gl_FragColor = vec4(clamp(col + vec3(dither), 0.0, 1.0), 1.0);
        }
    """.trimIndent()

    private fun oesFull(directive: String): String =
        directive + precisionDecl +
            "uniform samplerExternalOES uTex;\n" +
            fragmentBody

    private fun oesFallback(directive: String): String =
        directive +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uTex;\n" +
            fallbackBody

    /**
     * OES variants, tried in order by LensGL.init().
     *
     * FIELD-PROVEN BUG: we shipped '#extension GL_OES_texture_external :
     * require' — an extension name that does not exist. Strict Qualcomm
     * compilers turn a bad directive into a compile ERROR, so every OES
     * shader (full AND fallback) failed and the whole preview went black
     * ("shader UNAVAILABLE" in the status chip). Android accepts
     * samplerExternalOES with no directive at all; the CORRECT directive
     * name is GL_OES_EGL_image_external. We try: no directive → correct
     * directive → fallback passthrough (both forms).
     */
    val fragmentOesVariants: List<String> = listOf(
        oesFull(""),
        oesFull("#extension GL_OES_EGL_image_external : require\n"),
        oesFallback(""),
        oesFallback("#extension GL_OES_EGL_image_external : require\n")
    )

    /** Fragment shader sampling a regular 2D texture — bitmaps / images. */
    val fragment2d: String =
        precisionDecl +
            "uniform sampler2D uTex;\n" +
            fragmentBody

    // ---- Emergency fallbacks -------------------------------------------------
    // If a device GPU driver rejects the full lens program, LensGL falls back
    // to these minimal passthroughs (mediump = universally supported) so the
    // app still plays media instead of dying on its GL thread at launch.

    private val fallbackBody: String = """
        varying vec2 vUv;
        void main() {
            gl_FragColor = texture2D(uTex, vUv);
        }
    """.trimIndent()

    // (fallback OES variants are generated by oesFallback() above)

    val fragmentFallback2d: String =
        "precision mediump float;\n" +
            "uniform sampler2D uTex;\n" +
            fallbackBody
}
