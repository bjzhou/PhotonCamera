package com.hinnka.mycamera.processor

import com.hinnka.mycamera.processor.GlesMgcGreenDemosaicShaders.PLANE_PADDING
import com.hinnka.mycamera.processor.GlesMgcGreenDemosaicShaders.chromaOps
import com.hinnka.mycamera.processor.GlesMgcGreenDemosaicShaders.header
import com.hinnka.mycamera.processor.GlesMgcGreenDemosaicShaders.sabreOps

/** Classic Sabre Resolve with a common white point for CFA color reconstruction. */
internal object GlesMgcSabreResolveShaders {
    /** Apply shading before integer interpolation so all CFA sites share calculation white. */
    val convertToInt = """
        ${header.prependIndent("        ").trimStart()}
        uniform highp sampler2D uAccumulated;
        uniform ivec2 uImageSize;
        uniform ivec2 uRedSite;
        uniform highp sampler2D uLensShading;
        uniform float uQuantizationScale;
        layout(location = 0) out highp ivec4 oConverted;

        void main() {
            ivec2 virtualSite = ivec2(gl_FragCoord.xy) - ivec2($PLANE_PADDING);
            ivec2 source = clamp(virtualSite + uRedSite, ivec2(0), uImageSize - ivec2(1));
            vec4 color = texelFetch(uAccumulated, source, 0);
            int cfaColor = (virtualSite.x & 1) + (virtualSite.y & 1);
            float sampleValue = cfaColor == 0 ? color.r : (cfaColor == 1 ? color.g : color.b);
            int channel = cfaColor == 1 ? 1 + (source.y & 1) : (cfaColor == 0 ? 0 : 3);
            vec2 uv = (vec2(source) + 0.5) / vec2(uImageSize);
            float shaded = sampleValue * texture(uLensShading, uv)[channel];
            float scaled = clamp(shaded, 0.0, 1.0) * uQuantizationScale;
            oConverted = ivec4(int(roundEven(scaled)), 0, 0, 0);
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
            vec3 demosaiced = vec3(demosaicedRed, demosaicedGreen, demosaicedBlue) *
                uInverseQuantizationScale;

            ivec2 source = clamp(site + uRedSite, ivec2(0), uImageSize - ivec2(1));
            vec4 color = texelFetch(uAccumulated, source, 0);
            float weight = clamp(uBlendBias + color.a * uBlendScale, 0.0, 1.0);
            vec2 uv = (vec2(source) + 0.5) / vec2(uImageSize);
            vec4 shading = texture(uLensShading, uv);
            vec3 accumulated = max(color.rgb, vec3(0.0)) *
                vec3(shading.r, 0.5 * (shading.g + shading.b), shading.a);
            const vec3 luma = ${GlesMgcRawChromaReconstructionShaders.lumaWeights};
            demosaiced = clamp(demosaiced, 0.0, 1.0);
            float nativeY = dot(demosaiced, luma);
            float y = mix(dot(accumulated, luma), nativeY, weight);
            vec3 camera = demosaiced * uFinalGains;
            if (nativeY > 0.0) {
                float peak = max(camera.r, max(camera.g, camera.b));
                camera *= min(y / nativeY, 1.0 / peak);
            } else {
                camera = accumulated * uFinalGains * (1.0 - weight);
            }
            vec3 resolved = clamp(camera, 0.0, 1.0);
            oResolved = uvec4(uvec3(round(resolved * 65535.0)), 65535u);
        }
    """.trimIndent()

    /** Mix the two independently resolved images in the ultrashort exposure domain. */
    val bracketComposite = """
        #version 310 es
        precision highp float;
        precision highp int;
        layout(local_size_x = ${GlesComputeWorkGroup.IMAGE_TILE_SIZE}, local_size_y = ${GlesComputeWorkGroup.IMAGE_TILE_SIZE}) in;
        layout(rgba16ui, binding = 0) readonly uniform highp uimage2D uReferenceRgb;
        layout(rgba16ui, binding = 1) readonly uniform highp uimage2D uUltrashortRgb;
        layout(rgba16ui, binding = 2) writeonly uniform highp uimage2D uOutput;
        uniform highp sampler2D uUltrashortWeight;
        uniform ivec2 uImageSize;
        uniform ivec2 uRedSite;
        uniform float uOutputExposureScale;

        void main() {
            ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
            if (any(greaterThanEqual(pixel, uImageSize))) return;

            // Both RGB inputs are already Resolve-aligned. The Bento mask is still on the RAW grid.
            ivec2 rawPixel = min(pixel + uRedSite, uImageSize - ivec2(1));
            vec2 maskUv = (vec2(rawPixel) + 0.5) / vec2(uImageSize);
            float weight = textureLod(uUltrashortWeight, maskUv, 0.0).r;
            vec3 reference = vec3(imageLoad(uReferenceRgb, pixel).rgb) * uOutputExposureScale;
            vec3 ultrashort = vec3(imageLoad(uUltrashortRgb, pixel).rgb);
            vec3 stored = mix(reference, ultrashort, weight);
            imageStore(uOutput, pixel, uvec4(uvec3(roundEven(stored)), 65535u));
        }
    """.trimIndent()
}
