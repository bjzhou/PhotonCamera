package com.hinnka.mycamera.processor

import com.hinnka.mycamera.processor.GlesMgcGreenDemosaicShaders.PLANE_PADDING
import com.hinnka.mycamera.processor.GlesMgcGreenDemosaicShaders.chromaOps
import com.hinnka.mycamera.processor.GlesMgcGreenDemosaicShaders.header
import com.hinnka.mycamera.processor.GlesMgcGreenDemosaicShaders.sabreOps

/** Classic Sabre Resolve with a common white point for CFA color reconstruction. */
internal object GlesMgcSabreResolveShaders {
    /**
     * Apply shading before integer interpolation so all CFA sites share calculation white.
     *
     * Clamping at local neutralWhite = min_c(wb_c * shading_c) (capped by uMaxShadedValue)
     * preserves unclipped off-axis highlights when shading > 1 while forcing sensor-saturated
     * white pixels to exact R == G == B before DemosaicGreenRaw16, preventing green/magenta
     * edge ringing across high-contrast light borders.
     */
    val convertToInt = """
        ${header.prependIndent("        ").trimStart()}
        uniform highp sampler2D uAccumulated;
        uniform ivec2 uImageSize;
        uniform ivec2 uRedSite;
        uniform highp sampler2D uLensShading;
        uniform float uQuantizationScale;
        uniform float uMaxShadedValue;
        uniform vec3 uWhiteBalance;
        layout(location = 0) out highp ivec4 oConverted;

        void main() {
            ivec2 virtualSite = ivec2(gl_FragCoord.xy) - ivec2($PLANE_PADDING);
            ivec2 source = clamp(virtualSite + uRedSite, ivec2(0), uImageSize - ivec2(1));
            vec4 color = texelFetch(uAccumulated, source, 0);
            int cfaColor = (virtualSite.x & 1) + (virtualSite.y & 1);
            float sampleValue = cfaColor == 0 ? color.r : (cfaColor == 1 ? color.g : color.b);
            int channel = cfaColor == 1 ? 1 + (virtualSite.y & 1) : (cfaColor == 0 ? 0 : 3);
            vec2 uv = (vec2(source) + 0.5) / vec2(uImageSize);
            vec4 shadingMap = texture(uLensShading, uv);
            float greenShading = 0.5 * (shadingMap.g + shadingMap.b);
            float neutralWhite = min(
                uWhiteBalance.r * shadingMap.r,
                min(greenShading, uWhiteBalance.b * shadingMap.a)
            );
            float ceiling = min(neutralWhite, uMaxShadedValue);
            float shaded = sampleValue * shadingMap[channel];
            float scaled = clamp(shaded, 0.0, ceiling) * uQuantizationScale;
            oConverted = ivec4(int(clamp(roundEven(scaled), 0.0, 32767.0)), 0, 0, 0);
        }
    """.trimIndent()

    /**
     * Converts the single ultrashort RAW frame directly on its native unwarped CFA grid before
     * DemosaicGreenRaw16. Demosaicing in native CFA coordinates and warping the resulting RGB
     * eliminates single-frame Bayer-phase chromatic fringing along high-contrast highlight edges.
     */
    val convertShortRawToInt = """
        ${header.prependIndent("        ").trimStart()}
        precision highp usampler2D;
        uniform highp usampler2D uRaw;
        uniform ivec2 uImageSize;
        uniform ivec2 uRedSite;
        uniform highp sampler2D uLensShading;
        uniform vec4 uRawGains;
        uniform vec4 uRawBlackTerms;
        uniform float uQuantizationScale;
        uniform float uMaxShadedValue;
        uniform vec3 uWhiteBalance;
        layout(location = 0) out highp ivec4 oConverted;

        float rawCodeToFloat(uint code) {
            return uintBitsToFloat(0x4B000000u | code) - 8388608.0;
        }

        int clampToPhase(int coord, int extent) {
            int phase = coord & 1;
            if (phase >= extent) return extent - 1;
            int last = phase + 2 * ((extent - 1 - phase) / 2);
            return clamp(coord, phase, last);
        }

        void main() {
            ivec2 virtualSite = ivec2(gl_FragCoord.xy) - ivec2($PLANE_PADDING);
            ivec2 rawCoord = virtualSite + uRedSite;
            ivec2 source = ivec2(
                clampToPhase(rawCoord.x, uImageSize.x),
                clampToPhase(rawCoord.y, uImageSize.y)
            );
            int cfaColor = (virtualSite.x & 1) + (virtualSite.y & 1);
            int canonicalChannel = cfaColor == 0
                ? 0
                : (cfaColor == 2 ? 3 : 1 + (virtualSite.y & 1));
            float rawValue = rawCodeToFloat(texelFetch(uRaw, source, 0).r);
            float sampleValue = rawValue * uRawGains[canonicalChannel] +
                uRawBlackTerms[canonicalChannel];
            vec2 uv = (vec2(source) + 0.5) / vec2(uImageSize);
            vec4 shadingMap = texture(uLensShading, uv);
            float greenShading = 0.5 * (shadingMap.g + shadingMap.b);
            float neutralWhite = min(
                uWhiteBalance.r * shadingMap.r,
                min(greenShading, uWhiteBalance.b * shadingMap.a)
            );
            float ceiling = min(neutralWhite, uMaxShadedValue);
            float shaded = sampleValue * shadingMap[canonicalChannel];
            float scaled = clamp(shaded, 0.0, ceiling) * uQuantizationScale;
            oConverted = ivec4(int(clamp(roundEven(scaled), 0.0, 32767.0)), 0, 0, 0);
        }
    """.trimIndent()

    /** Resolves the native-CFA demosaiced ultrashort frame into linear RGBA16F for RGB warping. */
    val resolveShortOutput = """
        ${header.prependIndent("        ").trimStart()}
        uniform highp isampler2D uConverted;
        uniform highp isampler2D uGreen;
        uniform ivec2 uImageSize;
        uniform ivec2 uPlaneSize;
        uniform ivec2 uRedSite;
        uniform highp sampler2D uLensShading;
        uniform float uInverseQuantizationScale;
        uniform float uMaxShadedValue;
        uniform vec3 uWhiteBalance;
        uniform vec3 uFinalGains;
        layout(location = 0) out highp vec4 oResolved;

        ${sabreOps.prependIndent("        ").trimStart()}

        int converted(int u, int v) { return planeAt(uConverted, uPlaneSize, u, v); }
        int green(int u, int v) { return planeAt(uGreen, uPlaneSize, u, v); }

        ${chromaOps.prependIndent("        ").trimStart()}

        void main() {
            ivec2 site = ivec2(gl_FragCoord.xy);
            int u = site.x;
            int v = site.y;
            int cfaColor = (u & 1) + (v & 1);
            int demosaicedRed = cfaColor == 0 ? converted(u, v) : chroma(u, v, false);
            int demosaicedGreen = green(u, v);
            int demosaicedBlue = cfaColor == 2 ? converted(u, v) : chroma(u, v, true);
            ivec2 source = clamp(site + uRedSite, ivec2(0), uImageSize - ivec2(1));
            vec2 uv = (vec2(source) + 0.5) / vec2(uImageSize);
            vec4 shadingMap = texture(uLensShading, uv);
            float greenShading = 0.5 * (shadingMap.g + shadingMap.b);
            float neutralWhite = min(
                uWhiteBalance.r * shadingMap.r,
                min(greenShading, uWhiteBalance.b * shadingMap.a)
            );
            float ceiling = min(neutralWhite, uMaxShadedValue);
            vec3 demosaiced = clamp(
                vec3(demosaicedRed, demosaicedGreen, demosaicedBlue) * uInverseQuantizationScale,
                vec3(0.0),
                vec3(ceiling)
            );
            vec3 camera = demosaiced * uFinalGains;
            float finalPeak = max(camera.r, max(camera.g, camera.b));
            if (finalPeak > 1.0) {
                camera /= finalPeak;
            }
            oResolved = vec4(clamp(camera, 0.0, 1.0), 1.0);
        }
    """.trimIndent()

    /** Coverage blends luminance while the interpolated CFA supplies chromaticity. */
    val resolveOutput = """
        ${header.prependIndent("        ").trimStart()}
        uniform highp sampler2D uAccumulated;
        uniform highp isampler2D uConverted;
        uniform highp isampler2D uGreen;
        uniform ivec2 uImageSize;
        uniform ivec2 uPlaneSize;
        uniform ivec2 uRedSite;
        uniform float uBlendBias;
        uniform float uBlendScale;
        uniform float uInverseQuantizationScale;
        uniform float uMaxShadedValue;
        uniform float uOutputExposureScale;
        uniform vec3 uWhiteBalance;
        uniform vec3 uFinalGains;
        // RGGB gains of the lens shading map; a 1x1 map of ones when the capture has none.
        uniform highp sampler2D uLensShading;
        layout(location = 0) out highp uvec4 oResolved;

        ${sabreOps.prependIndent("        ").trimStart()}

        int converted(int u, int v) { return planeAt(uConverted, uPlaneSize, u, v); }
        int green(int u, int v) { return planeAt(uGreen, uPlaneSize, u, v); }

        ${chromaOps.prependIndent("        ").trimStart()}

        void main() {
            ivec2 site = ivec2(gl_FragCoord.xy);
            int u = site.x;
            int v = site.y;
            int cfaColor = (u & 1) + (v & 1);
            int demosaicedRed = cfaColor == 0 ? converted(u, v) : chroma(u, v, false);
            int demosaicedGreen = green(u, v);
            int demosaicedBlue = cfaColor == 2 ? converted(u, v) : chroma(u, v, true);

            ivec2 source = clamp(site + uRedSite, ivec2(0), uImageSize - ivec2(1));
            vec4 color = texelFetch(uAccumulated, source, 0);
            float weight = clamp(uBlendBias + color.a * uBlendScale, 0.0, 1.0);
            vec2 uv = (vec2(source) + 0.5) / vec2(uImageSize);
            vec4 shading = texture(uLensShading, uv);
            float greenShading = 0.5 * (shading.g + shading.b);
            float neutralWhite = min(
                uWhiteBalance.r * shading.r,
                min(greenShading, uWhiteBalance.b * shading.a)
            );
            float ceiling = min(neutralWhite, uMaxShadedValue);
            vec3 demosaiced = clamp(
                vec3(demosaicedRed, demosaicedGreen, demosaicedBlue) * uInverseQuantizationScale,
                vec3(0.0),
                vec3(ceiling)
            );
            vec3 shadingRgb = vec3(shading.r, greenShading, shading.a);
            vec3 accumulated = clamp(color.rgb * shadingRgb, vec3(0.0), vec3(ceiling));
            const vec3 luma = ${GlesMgcRawChromaReconstructionShaders.lumaWeights};
            float nativeY = dot(demosaiced, luma);
            float y = mix(dot(accumulated, luma), nativeY, weight);
            vec3 camera = demosaiced * uFinalGains;
            if (nativeY > 0.0) {
                camera *= y / nativeY;
            } else {
                camera = accumulated * uFinalGains * (1.0 - weight);
            }
            camera *= uOutputExposureScale;
            float finalPeak = max(camera.r, max(camera.g, camera.b));
            if (finalPeak > 1.0) {
                camera /= finalPeak;
            }
            vec3 resolved = clamp(camera, 0.0, 1.0);
            oResolved = uvec4(uvec3(round(resolved * 65535.0)), 65535u);
        }
    """.trimIndent()

    /**
     * Monochrome-priority Sabre Resolve:
     * - Well-covered multi-frame sites (weight -> 0) directly keep the true subpixel-merged
     *   multi-frame RGB from uAccumulated (zero single-frame CFA demosaic blur, preserving full
     *   resolution even under strong optical color filters such as Red/Orange).
     * - Low-coverage / motion sites (weight -> 1) replace the conservative color-demosaiced
     *   luminance with local chroma-offset-subtracted 1:1 native-pixel luma while keeping smooth
     *   channel ratios so optical filters remain non-destructively switchable in post.
     */
    val resolveMonochromeOutput = """
        ${header.prependIndent("        ").trimStart()}
        uniform highp sampler2D uAccumulated;
        uniform highp isampler2D uConverted;
        uniform highp isampler2D uGreen;
        uniform ivec2 uImageSize;
        uniform ivec2 uPlaneSize;
        uniform ivec2 uRedSite;
        uniform float uBlendBias;
        uniform float uBlendScale;
        uniform float uInverseQuantizationScale;
        uniform float uMaxShadedValue;
        uniform float uOutputExposureScale;
        uniform vec3 uWhiteBalance;
        uniform vec3 uFinalGains;
        uniform highp sampler2D uLensShading;
        layout(location = 0) out highp uvec4 oResolved;

        ${sabreOps.prependIndent("        ").trimStart()}

        int converted(int u, int v) { return planeAt(uConverted, uPlaneSize, u, v); }
        int green(int u, int v) { return planeAt(uGreen, uPlaneSize, u, v); }

        ${chromaOps.prependIndent("        ").trimStart()}

        float reconstructMonochromePriorityLuma(
            int u,
            int v,
            int cfaColor,
            vec3 demosaiced,
            vec3 luma,
            float ceiling
        ) {
            float baseY = dot(demosaiced, luma);
            float cfaVal = float(converted(u, v)) * uInverseQuantizationScale;
            float spread;
            float sharpY;
            if (cfaColor == 1) {
                float dRG0, dRG1, dBG0, dBG1;
                if ((v & 1) == 0) {
                    dRG0 = float(converted(u - 1, v) - green(u - 1, v));
                    dRG1 = float(converted(u + 1, v) - green(u + 1, v));
                    dBG0 = float(converted(u, v - 1) - green(u, v - 1));
                    dBG1 = float(converted(u, v + 1) - green(u, v + 1));
                } else {
                    dRG0 = float(converted(u, v - 1) - green(u, v - 1));
                    dRG1 = float(converted(u, v + 1) - green(u, v + 1));
                    dBG0 = float(converted(u - 1, v) - green(u - 1, v));
                    dBG1 = float(converted(u + 1, v) - green(u + 1, v));
                }
                float avgRG = 0.5 * (dRG0 + dRG1) * uInverseQuantizationScale;
                float avgBG = 0.5 * (dBG0 + dBG1) * uInverseQuantizationScale;
                spread = max(abs(dRG0 - dRG1), abs(dBG0 - dBG1)) * uInverseQuantizationScale;
                sharpY = clamp(cfaVal + luma.r * avgRG + luma.b * avgBG, 0.0, ceiling);
            } else {
                float s0 = float(converted(u - 2, v) - green(u - 2, v));
                float s1 = float(converted(u + 2, v) - green(u + 2, v));
                float s2 = float(converted(u, v - 2) - green(u, v - 2));
                float s3 = float(converted(u, v + 2) - green(u, v + 2));
                float sameAvg = 0.25 * (s0 + s1 + s2 + s3) * uInverseQuantizationScale;
                float sameSpread = (max(max(s0, s1), max(s2, s3)) - min(min(s0, s1), min(s2, s3))) *
                    uInverseQuantizationScale;

                float o0 = float(converted(u - 1, v - 1) - green(u - 1, v - 1));
                float o1 = float(converted(u + 1, v - 1) - green(u + 1, v - 1));
                float o2 = float(converted(u - 1, v + 1) - green(u - 1, v + 1));
                float o3 = float(converted(u + 1, v + 1) - green(u + 1, v + 1));
                float oppAvg = 0.25 * (o0 + o1 + o2 + o3) * uInverseQuantizationScale;
                float oppSpread = (max(max(o0, o1), max(o2, o3)) - min(min(o0, o1), min(o2, o3))) *
                    uInverseQuantizationScale;

                sharpY = cfaColor == 0
                    ? clamp(cfaVal - (1.0 - luma.r) * sameAvg + luma.b * oppAvg, 0.0, ceiling)
                    : clamp(cfaVal - (1.0 - luma.b) * sameAvg + luma.r * oppAvg, 0.0, ceiling);
                spread = max(sameSpread, oppSpread);
            }
            float edgeScale = max(baseY, 0.08);
            float guard = smoothstep(0.10 * edgeScale, 0.35 * edgeScale, spread);
            return mix(sharpY, baseY, guard);
        }

        void main() {
            ivec2 site = ivec2(gl_FragCoord.xy);
            int u = site.x;
            int v = site.y;
            int cfaColor = (u & 1) + (v & 1);
            int demosaicedRed = cfaColor == 0 ? converted(u, v) : chroma(u, v, false);
            int demosaicedGreen = green(u, v);
            int demosaicedBlue = cfaColor == 2 ? converted(u, v) : chroma(u, v, true);

            ivec2 source = clamp(site + uRedSite, ivec2(0), uImageSize - ivec2(1));
            vec4 color = texelFetch(uAccumulated, source, 0);
            float weight = clamp(uBlendBias + color.a * uBlendScale, 0.0, 1.0);
            vec2 uv = (vec2(source) + 0.5) / vec2(uImageSize);
            vec4 shading = texture(uLensShading, uv);
            float greenShading = 0.5 * (shading.g + shading.b);
            float neutralWhite = min(
                uWhiteBalance.r * shading.r,
                min(greenShading, uWhiteBalance.b * shading.a)
            );
            float ceiling = min(neutralWhite, uMaxShadedValue);
            vec3 demosaiced = clamp(
                vec3(demosaicedRed, demosaicedGreen, demosaicedBlue) * uInverseQuantizationScale,
                vec3(0.0),
                vec3(ceiling)
            );
            vec3 shadingRgb = vec3(shading.r, greenShading, shading.a);
            vec3 accumulated = clamp(color.rgb * shadingRgb, vec3(0.0), vec3(ceiling));

            const vec3 luma = ${GlesMgcRawChromaReconstructionShaders.lumaWeights};
            float nativeY = dot(demosaiced, luma);
            float monoPriorityY = reconstructMonochromePriorityLuma(u, v, cfaColor, demosaiced, luma, ceiling);
            vec3 demosaicedSharp = nativeY > 1e-6
                ? clamp(demosaiced * (monoPriorityY / nativeY), vec3(0.0), vec3(ceiling))
                : vec3(monoPriorityY);
            // Multi-frame covered regions keep full-resolution accumulated RGB directly;
            // uncovered/motion regions transition smoothly to luma-priority monochrome reconstruction.
            vec3 mergedWb = mix(accumulated, demosaicedSharp, weight);
            vec3 camera = mergedWb * uFinalGains * uOutputExposureScale;
            float finalPeak = max(camera.r, max(camera.g, camera.b));
            if (finalPeak > 1.0) {
                camera /= finalPeak;
            }
            vec3 resolved = clamp(camera, 0.0, 1.0);
            oResolved = uvec4(uvec3(round(resolved * 65535.0)), 65535u);
        }
    """.trimIndent()

    /**
     * Warps the native-CFA demosaiced ultrashort RGB by the verified Bento flow and composites it
     * with the resolved reference RGB in the shared ultrashort exposure domain.
     */
    val bracketComposite = """
        #version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        layout(local_size_x = ${GlesComputeWorkGroup.IMAGE_TILE_SIZE}, local_size_y = ${GlesComputeWorkGroup.IMAGE_TILE_SIZE}) in;
        layout(rgba16ui, binding = 0) readonly uniform highp uimage2D uReferenceRgb;
        layout(rgba16ui, binding = 1) writeonly uniform highp uimage2D uOutput;
        uniform highp sampler2D uUltrashortRgb;
        uniform highp sampler2D uUltrashortWeight;
        uniform highp sampler2D uFlow;
        uniform vec4 uFlowScaleOffset;
        uniform ivec2 uImageSize;
        uniform ivec2 uRedSite;

        void main() {
            ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
            if (any(greaterThanEqual(pixel, uImageSize))) return;

            vec2 invSize = 1.0 / vec2(uImageSize);
            ivec2 rawPixel = min(pixel + uRedSite, uImageSize - ivec2(1));
            vec2 refRawUv = (vec2(rawPixel) + 0.5) * invSize;
            float weight = clamp(textureLod(uUltrashortWeight, refRawUv, 0.0).r, 0.0, 1.0);
            vec2 flowUv = refRawUv * uFlowScaleOffset.xy + uFlowScaleOffset.zw;
            vec2 flow = textureLod(uFlow, flowUv, 0.0).xy;
            vec2 halfTexel = 0.5 * invSize;
            vec2 shortUv = clamp(
                (vec2(pixel) + 0.5) * invSize + flow,
                halfTexel,
                vec2(1.0) - halfTexel
            );
            vec3 reference = vec3(imageLoad(uReferenceRgb, pixel).rgb);
            vec3 ultrashort = textureLod(uUltrashortRgb, shortUv, 0.0).rgb * 65535.0;
            vec3 stored = mix(reference, ultrashort, weight);
            imageStore(uOutput, pixel, uvec4(uvec3(roundEven(stored)), 65535u));
        }
    """.trimIndent()
}
