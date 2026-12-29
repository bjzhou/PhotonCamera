package com.hinnka.mycamera.raw

import android.opengl.GLES30
import android.opengl.GLES31
import com.hinnka.mycamera.processor.GlesComputeWorkGroup
import com.hinnka.mycamera.processor.GlesGpuScheduler
import com.hinnka.mycamera.processor.GlesMgcGreenDemosaicShaders
import com.hinnka.mycamera.utils.PLog

/**
 * Single-frame standard-Bayer Sabre Resolve demosaic shaders.
 *
 * Uses the continuous-weight directional green reconstruction and ratio-corrected chroma
 * interpolation from [GlesMgcGreenDemosaicShaders], operating on a virtual RGGB plane
 * padded by [GlesMgcGreenDemosaicShaders.PLANE_PADDING] on each side.
 */
internal object SabreResolveDemosaicShaders {
    private const val PLANE_PADDING = GlesMgcGreenDemosaicShaders.PLANE_PADDING

    private val commonOps = """
        const int PLANE_PADDING = $PLANE_PADDING;

        int shadd(int a, int b) { return (a + b) >> 1; }
        int srhadd(int a, int b) { return (a + b + 1) >> 1; }
        int sabd(int a, int b) { return abs(a - b); }
        int u16(int v) { return v & 0xffff; }
        int urhadd(int a, int b) { return (a + b + 1) >> 1; }

        float secondWeight(vec2 costs) {
            float total = costs.x + costs.y;
            return total > 0.0 ? costs.x / total : 0.5;
        }

        int ig2(int costX, int costY, int x, int y) {
            vec2 costs = vec2(costX, costY);
            return int(round(mix(float(x), float(y), secondWeight(costs * costs))));
        }

        int ratioCorrectPair(ivec2 costs, ivec2 samples, int centerGuide, ivec2 guides) {
            float weight = secondWeight(vec2(costs));
            float sampleValue = mix(float(samples.x), float(samples.y), weight);
            float guide = mix(float(guides.x), float(guides.y), weight);
            float slope = sampleValue / max(1.0, max(sampleValue, guide));
            float estimate = sampleValue + slope * (float(centerGuide) - guide);
            return int(round(clamp(estimate, 0.0, 32767.0)));
        }
    """.trimIndent()

    /**
     * Pass 1: Normalize packed RGBA16UI RAW, apply CFA-aware LSC, calculation WB, optional
     * opposed-color highlight reconstruction, neutral-white ceiling clamping, and quantize into
     * the padded virtual-RGGB R16I plane via framebuffer rendering.
     */
    val PREPARE_CONVERT = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        precision highp usampler2D;

        uniform highp usampler2D uRawTexture;
        uniform highp sampler2D uLensShadingMap;

        uniform ivec2 uImageSize;
        uniform ivec2 uFullImageSize;
        uniform ivec2 uGlobalOrigin;
        uniform ivec2 uPhaseOffset;
        uniform int uCfaPattern;
        uniform vec4 uBlackLevel;
        uniform float uWhiteLevel;
        uniform vec4 uCalculationGains;
        uniform float uQuantizationScale;
        uniform float uMaxShadedValue;
        uniform float uHighlightClipThreshold;
        uniform float uHighlightCeiling;
        uniform bool uHighlightReconstructionEnabled;
        uniform bool uLensShadingEnabled;
        uniform bool uLensShadingUsesDngGrid;
        uniform vec2 uLensShadingMapSize;
        uniform vec4 uLensShadingGrid;
        uniform vec2 uLensShadingBoundsOrigin;
        uniform vec2 uLensShadingBoundsSize;

        layout(location = 0) out int oConverted;

        const int PLANE_PADDING = $PLANE_PADDING;

        int colorAt(int pattern, ivec2 p) {
            int index = (p.x & 1) + ((p.y & 1) << 1);
            if (pattern == 0) return index == 0 ? 0 : (index == 3 ? 2 : 1);
            if (pattern == 1) return index == 1 ? 0 : (index == 2 ? 2 : 1);
            if (pattern == 2) return index == 2 ? 0 : (index == 1 ? 2 : 1);
            return index == 3 ? 0 : (index == 0 ? 2 : 1);
        }

        int channelAt(int pattern, ivec2 p) {
            int index = (p.x & 1) + ((p.y & 1) << 1);
            if (pattern == 0) return index;
            if (pattern == 1) {
                if (index == 0) return 1;
                if (index == 1) return 0;
                if (index == 2) return 3;
                return 2;
            }
            if (pattern == 2) {
                if (index == 0) return 2;
                if (index == 1) return 3;
                if (index == 2) return 0;
                return 1;
            }
            if (index == 0) return 3;
            if (index == 1) return 2;
            if (index == 2) return 1;
            return 0;
        }

        int mirrorPairIndex(int index, int extent) {
            if (extent <= 1) return 0;
            int period = 2 * extent;
            int lifted = index < 0 ? index + period * ((period - 1 - index) / period) : index;
            int folded = lifted % period;
            return folded < extent ? folded : period - 1 - folded;
        }

        int mirrorSite(int site, int extent) {
            if (extent <= 1) return 0;
            int pairCount = extent >> 1;
            if (pairCount <= 0) return 0;
            int mirrored = 2 * mirrorPairIndex(site >> 1, pairCount) + (site & 1);
            return clamp(mirrored, 0, extent - 1);
        }

        ivec2 safeCoord(ivec2 p) {
            return ivec2(
                mirrorSite(p.x, uImageSize.x),
                mirrorSite(p.y, uImageSize.y)
            );
        }

        vec4 sampleLensShadingMap(ivec2 p) {
            if (!uLensShadingEnabled) return vec4(1.0);
            ivec2 globalPosition = p + uGlobalOrigin;
            vec2 norm = (vec2(globalPosition) + vec2(0.5)) / vec2(uFullImageSize);
            vec2 uv = norm;
            if (uLensShadingUsesDngGrid) {
                vec2 boundsSize = max(uLensShadingBoundsSize, vec2(1.0));
                norm = (vec2(globalPosition) + vec2(0.5) - uLensShadingBoundsOrigin) / boundsSize;
                vec2 mapIndex = (norm - uLensShadingGrid.xy) /
                    max(uLensShadingGrid.zw, vec2(1e-8));
                uv = (mapIndex + vec2(0.5)) / max(uLensShadingMapSize, vec2(1.0));
            }
            return max(texture(uLensShadingMap, uv), vec4(0.0));
        }

        int lensShadingChannelAt(int channel, ivec2 p) {
            if (uLensShadingUsesDngGrid || channel == 0 || channel == 3) return channel;
            return (p.y & 1) == 0 ? 1 : 2;
        }

        float sensorAt(ivec2 p, int channel) {
            ivec2 q = safeCoord(p);
            uvec4 packedRaw = texelFetch(uRawTexture, ivec2(q.x / 4, q.y), 0);
            uint code = packedRaw[q.x & 3];
            float raw = uintBitsToFloat(0x4B000000u | code) - 8388608.0;
            float black = uBlackLevel[channel];
            return max(raw - black, 0.0) / max(uWhiteLevel - black, 1.0);
        }

        float calculationAt(ivec2 p, int channel) {
            ivec2 q = safeCoord(p);
            vec4 gains = sampleLensShadingMap(q);
            float value = sensorAt(q, channel) * gains[lensShadingChannelAt(channel, q)] *
                max(uCalculationGains[channel], 1e-6);
            return clamp(value, 0.0, uHighlightCeiling);
        }

        float opposedEstimate(ivec2 p, int ownColor, float fallback) {
            vec3 sum = vec3(0.0);
            vec3 count = vec3(0.0);
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    ivec2 q = safeCoord(p + ivec2(dx, dy));
                    int channel = channelAt(uCfaPattern, q);
                    int color = colorAt(uCfaPattern, q);
                    sum[color] += calculationAt(q, channel);
                    count[color] += 1.0;
                }
            }
            const float power = 3.0;
            vec3 roots = pow(max(sum / max(count, vec3(1.0)), vec3(0.0)),
                vec3(1.0 / power));
            float opposed = ownColor == 0 ? 0.5 * (roots.g + roots.b) :
                (ownColor == 1 ? 0.5 * (roots.r + roots.b) : 0.5 * (roots.r + roots.g));
            return max(pow(max(opposed, 0.0), power), fallback);
        }

        void main() {
            ivec2 planeCoord = ivec2(gl_FragCoord.xy);
            ivec2 virtualSite = planeCoord - ivec2(PLANE_PADDING);
            ivec2 source = safeCoord(virtualSite - uPhaseOffset);
            int channel = channelAt(uCfaPattern, source);
            int color = colorAt(uCfaPattern, source);
            float sensor = sensorAt(source, channel);
            vec4 shadingMap = sampleLensShadingMap(source);
            float lscGain = shadingMap[lensShadingChannelAt(channel, source)];
            float value = clamp(
                sensor * lscGain * max(uCalculationGains[channel], 1e-6),
                0.0,
                uHighlightCeiling
            );
            if (uHighlightReconstructionEnabled) {
                float clipMask = smoothstep(uHighlightClipThreshold, 1.0, sensor);
                if (clipMask > 0.0) {
                    value = min(mix(value, opposedEstimate(source, color, value), clipMask),
                        uHighlightCeiling);
                }
            }

            float greenShading = 0.5 * (shadingMap.g + shadingMap.b);
            float neutralWhite = min(
                max(uCalculationGains.r, 1e-6) * shadingMap.r,
                min(greenShading, max(uCalculationGains.a, 1e-6) * shadingMap.a)
            );
            float ceiling = min(neutralWhite, uMaxShadedValue);
            float scaled = clamp(value, 0.0, ceiling) * uQuantizationScale;
            oConverted = int(clamp(roundEven(scaled), 0.0, 32767.0));
        }
    """.trimIndent()

    /**
     * Fused Pass 2+3: Collaboratively loads a 14x14 tile of the R16I converted plane via
     * cached isampler2D texelFetch into shared memory, reconstructs the 10x10 directional green
     * tile in shared memory (eliminating the global green plane entirely), and resolves the 8x8
     * Camera-RGB output tile from shared memory.
     */
    val RESOLVE_FUSED = """
        #version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        precision highp isampler2D;
        precision highp image2D;

        layout(local_size_x = 8, local_size_y = 8) in;

        uniform highp isampler2D uConverted;
        uniform highp sampler2D uLensShadingMap;
        layout(rgba16f, binding = 0) writeonly uniform highp image2D outCameraRgb;

        uniform ivec2 uImageSize;
        uniform ivec2 uFullImageSize;
        uniform ivec2 uGlobalOrigin;
        uniform ivec2 uPlaneSize;
        uniform ivec2 uPhaseOffset;
        uniform float uInverseQuantizationScale;
        uniform float uMaxShadedValue;
        uniform vec3 uCalculationGains;
        uniform int uMonochromeLumaPriority;
        uniform vec3 uMonochromeWeights;
        uniform bool uLensShadingEnabled;
        uniform bool uLensShadingUsesDngGrid;
        uniform vec2 uLensShadingMapSize;
        uniform vec4 uLensShadingGrid;
        uniform vec2 uLensShadingBoundsOrigin;
        uniform vec2 uLensShadingBoundsSize;

        shared int sConv[14][14];
        shared int sGreen[10][10];

        ivec2 gConvOrigin;
        ivec2 gGreenOrigin;

        ${commonOps.prependIndent("        ").trimStart()}

        int reconstructGreen(int cx, int cy, int c) {
            int cL = sConv[cy][cx - 2];
            int cR = sConv[cy][cx + 2];
            int cU = sConv[cy - 2][cx];
            int cD = sConv[cy + 2][cx];
            int gl = sConv[cy][cx - 1];
            int gr = sConv[cy][cx + 1];
            int gu = sConv[cy - 1][cx];
            int gd = sConv[cy + 1][cx];
            int ul = sConv[cy - 1][cx - 1];
            int ur = sConv[cy - 1][cx + 1];
            int dl = sConv[cy + 1][cx - 1];
            int dr = sConv[cy + 1][cx + 1];

            int eH = srhadd(shadd(gl, gr), c);
            int eR = srhadd(shadd(c, cR), gr);
            int eL = srhadd(shadd(cL, c), gl);
            int eV = srhadd(shadd(gu, gd), c);
            int eD = srhadd(shadd(c, cD), gd);
            int eU = srhadd(shadd(cU, c), gu);

            int cH = shadd(srhadd(gl, gr), c);
            int cV = shadd(srhadd(gu, gd), c);
            int eHUpDown = srhadd(
                shadd(srhadd(sConv[cy - 2][cx - 1], sConv[cy - 2][cx + 1]), cU),
                shadd(srhadd(sConv[cy + 2][cx - 1], sConv[cy + 2][cx + 1]), cD)
            );
            int eVLeftRight = srhadd(
                shadd(srhadd(sConv[cy - 1][cx - 2], sConv[cy + 1][cx - 2]), cL),
                shadd(srhadd(sConv[cy - 1][cx + 2], sConv[cy + 1][cx + 2]), cR)
            );
            int pl = shadd(srhadd(ul, dl), gl);
            int pr = shadd(srhadd(ur, dr), gr);
            int pu = shadd(srhadd(ul, ur), gu);
            int pd = shadd(srhadd(dl, dr), gd);
            int costA = u16(
                (u16((sabd(cV, eVLeftRight) >> 2) * 9) >> 3) +
                    (sabd(cV, srhadd(pl, pr)) >> 3) + (sabd(pl, pr) >> 1)
            );
            int costB = u16(
                (u16((sabd(cH, eHUpDown) >> 2) * 9) >> 3) +
                    (sabd(cH, srhadd(pu, pd)) >> 3) + (sabd(pu, pd) >> 1)
            );

            int greenH = ratioCorrectPair(ivec2(sabd(eH, eR), sabd(eH, eL)), ivec2(gr, gl), eH, ivec2(eR, eL));
            int greenV = ratioCorrectPair(ivec2(sabd(eV, eD), sabd(eV, eU)), ivec2(gd, gu), eV, ivec2(eD, eU));
            return ig2(costB, costA, greenV, greenH);
        }

        int converted(int u, int v) {
            return sConv[v - gConvOrigin.y][u - gConvOrigin.x];
        }

        int green(int u, int v) {
            return sGreen[v - gGreenOrigin.y][u - gGreenOrigin.x];
        }

        ${GlesMgcGreenDemosaicShaders.chromaOps.prependIndent("        ").trimStart()}

        float localGreenEstimate(int u, int v) {
            return 0.25 * float(
                converted(u - 1, v) + converted(u + 1, v) +
                converted(u, v - 1) + converted(u, v + 1)
            );
        }

        // Luma-priority monochrome reconstruction via local low-frequency chroma offset subtraction.
        // In neutral/low-saturation detail, avgRG and avgBG vanish so every R/G/B site keeps its
        // native 1:1 physical sample; across colored surfaces, the 2x2 Bayer mosaic cancels cleanly.
        float reconstructMonochromeLuma(int u, int v, int cfaColor, vec3 demosaiced, float ceiling) {
            vec3 w = uMonochromeWeights;
            float baseY = dot(demosaiced, w);
            float cfaVal = float(converted(u, v)) * uInverseQuantizationScale;
            float avgRG;
            float avgBG;
            float spread;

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
                avgRG = 0.5 * (dRG0 + dRG1) * uInverseQuantizationScale;
                avgBG = 0.5 * (dBG0 + dBG1) * uInverseQuantizationScale;
                spread = max(abs(dRG0 - dRG1), abs(dBG0 - dBG1)) * uInverseQuantizationScale;
                float sharpY = clamp(cfaVal + w.r * avgRG + w.b * avgBG, 0.0, ceiling);
                float edgeScale = max(baseY, 0.08);
                float guard = smoothstep(0.10 * edgeScale, 0.35 * edgeScale, spread);
                return mix(sharpY, baseY, guard);
            } else {
                // Same-color neighbors at +/-2 stay within sConv's 14x14 tile radius [-3, +10].
                float s0 = float(converted(u - 2, v)) - localGreenEstimate(u - 2, v);
                float s1 = float(converted(u + 2, v)) - localGreenEstimate(u + 2, v);
                float s2 = float(converted(u, v - 2)) - localGreenEstimate(u, v - 2);
                float s3 = float(converted(u, v + 2)) - localGreenEstimate(u, v + 2);
                float sameAvg = 0.25 * (s0 + s1 + s2 + s3) * uInverseQuantizationScale;
                float sameSpread = (max(max(s0, s1), max(s2, s3)) - min(min(s0, s1), min(s2, s3))) *
                    uInverseQuantizationScale;

                // Diagonal opposite-color neighbors at (+/-1, +/-1) stay within sGreen's 10x10 tile.
                float o0 = float(converted(u - 1, v - 1) - green(u - 1, v - 1));
                float o1 = float(converted(u + 1, v - 1) - green(u + 1, v - 1));
                float o2 = float(converted(u - 1, v + 1) - green(u - 1, v + 1));
                float o3 = float(converted(u + 1, v + 1) - green(u + 1, v + 1));
                float oppAvg = 0.25 * (o0 + o1 + o2 + o3) * uInverseQuantizationScale;
                float oppSpread = (max(max(o0, o1), max(o2, o3)) - min(min(o0, o1), min(o2, o3))) *
                    uInverseQuantizationScale;

                float sharpY = cfaColor == 0
                    ? clamp(cfaVal - (1.0 - w.r) * sameAvg + w.b * oppAvg, 0.0, ceiling)
                    : clamp(cfaVal - (1.0 - w.b) * sameAvg + w.r * oppAvg, 0.0, ceiling);
                spread = max(sameSpread, oppSpread);
                float edgeScale = max(baseY, 0.08);
                float guard = smoothstep(0.10 * edgeScale, 0.35 * edgeScale, spread);
                return mix(sharpY, baseY, guard);
            }
        }

        vec4 sampleLensShadingMap(ivec2 p) {
            if (!uLensShadingEnabled) return vec4(1.0);
            ivec2 globalPosition = p + uGlobalOrigin;
            vec2 norm = (vec2(globalPosition) + vec2(0.5)) / vec2(uFullImageSize);
            vec2 uv = norm;
            if (uLensShadingUsesDngGrid) {
                vec2 boundsSize = max(uLensShadingBoundsSize, vec2(1.0));
                norm = (vec2(globalPosition) + vec2(0.5) - uLensShadingBoundsOrigin) / boundsSize;
                vec2 mapIndex = (norm - uLensShadingGrid.xy) /
                    max(uLensShadingGrid.zw, vec2(1e-8));
                uv = (mapIndex + vec2(0.5)) / max(uLensShadingMapSize, vec2(1.0));
            }
            return max(texture(uLensShadingMap, uv), vec4(0.0));
        }

        void main() {
            ivec2 blockVirtualOrigin = ivec2(gl_WorkGroupID.xy) * 8 + uPhaseOffset;
            gConvOrigin = blockVirtualOrigin - ivec2(3);
            gGreenOrigin = blockVirtualOrigin - ivec2(1);
            ivec2 maxPlaneCoord = uPlaneSize - ivec2(1);
            int linearId = int(gl_LocalInvocationIndex);

            for (int idx = linearId; idx < 196; idx += 64) {
                int sy = idx / 14;
                int sx = idx - sy * 14;
                ivec2 p = clamp(gConvOrigin + ivec2(sx, sy) + ivec2(PLANE_PADDING), ivec2(0), maxPlaneCoord);
                sConv[sy][sx] = texelFetch(uConverted, p, 0).r;
            }
            barrier();

            for (int idx = linearId; idx < 100; idx += 64) {
                int gy = idx / 10;
                int gx = idx - gy * 10;
                ivec2 virtualSite = gGreenOrigin + ivec2(gx, gy);
                int cx = gx + 2;
                int cy = gy + 2;
                int c = sConv[cy][cx];
                sGreen[gy][gx] = (((virtualSite.x + virtualSite.y) & 1) != 0)
                    ? c
                    : reconstructGreen(cx, cy, c);
            }
            barrier();

            ivec2 outputPos = ivec2(gl_GlobalInvocationID.xy);
            if (any(greaterThanEqual(outputPos, uImageSize))) return;

            ivec2 virtualSite = outputPos + uPhaseOffset;
            int u = virtualSite.x;
            int v = virtualSite.y;
            int cfaColor = (u & 1) + (v & 1);
            int demosaicedRed = cfaColor == 0 ? converted(u, v) : chroma(u, v, false);
            int demosaicedGreen = green(u, v);
            int demosaicedBlue = cfaColor == 2 ? converted(u, v) : chroma(u, v, true);

            vec4 shadingMap = sampleLensShadingMap(outputPos);
            float greenShading = 0.5 * (shadingMap.g + shadingMap.b);
            float neutralWhite = min(
                max(uCalculationGains.r, 1e-6) * shadingMap.r,
                min(greenShading, max(uCalculationGains.b, 1e-6) * shadingMap.a)
            );
            float ceiling = min(neutralWhite, uMaxShadedValue);
            vec3 demosaiced = clamp(
                vec3(demosaicedRed, demosaicedGreen, demosaicedBlue) * uInverseQuantizationScale,
                vec3(0.0),
                vec3(ceiling)
            );
            vec3 balancedOut;
            if (uMonochromeLumaPriority != 0) {
                // Inject 1:1 native-pixel luma into the smooth demosaiced RGB ratios so single-frame
                // captures retain full monochrome micro-contrast AND full spectral chromaticity for
                // Yellow/Orange/Red/Green optical glass filters in MonochromeToneAlgorithm.
                float baseY = dot(demosaiced, uMonochromeWeights);
                float monoPriorityY = reconstructMonochromeLuma(u, v, cfaColor, demosaiced, ceiling);
                balancedOut = baseY > 1e-6
                    ? clamp(demosaiced * (monoPriorityY / baseY), vec3(0.0), vec3(ceiling))
                    : vec3(monoPriorityY);
            } else {
                balancedOut = demosaiced;
            }
            vec3 cameraRgb = max(balancedOut / max(uCalculationGains, vec3(1e-6)), vec3(0.0));
            imageStore(outCameraRgb, outputPos, vec4(cameraRgb, 1.0));
        }
    """.trimIndent()
}

internal class SabreResolveDemosaicAlgorithm {

    data class Input(
        val metadata: RawMetadata,
        val rawTextureId: Int,
        val outputTextureId: Int,
        val lensShadingTextureId: Int,
        val width: Int,
        val height: Int,
        val highlightReconstructionEnabled: Boolean,
        val globalOriginX: Int = 0,
        val globalOriginY: Int = 0,
        val calculationWhiteBalanceGains: FloatArray,
        val hotPixelNoiseSlope: FloatArray,
        val hotPixelNoiseOffset: FloatArray,
        val lensShadingDescription: String,
        val monochromeLumaPriority: Boolean = false,
        val monochromeWeights: FloatArray = MonochromeOpticalFilter.DEFAULT.weights,
        val bindLensShading: (programId: Int, globalOriginX: Int, globalOriginY: Int) -> Unit,
    )

    data class Output(val textureId: Int, val width: Int, val height: Int)

    private data class PoolBucketKey(
        val packedWidth: Int,
        val height: Int,
        val planeWidth: Int,
        val planeHeight: Int,
    )

    private class PooledSurfaces(
        val key: PoolBucketKey,
        val hotPixelMask: Int,
        val repairedRaw: Int,
        val converted: Int,
        val convertedFbo: Int,
    ) {
        fun release() {
            MgcGlesSurfaces.deleteFramebuffers(convertedFbo)
            MgcGlesSurfaces.deleteTextures(hotPixelMask, repairedRaw, converted)
        }
    }

    private val quad = RawFullscreenQuad()
    private var prepareProgram = 0
    private var resolveProgram = 0
    private val uniformCache = HashMap<Int, HashMap<String, Int>>()
    private val hotPixelCorrection = RawHotPixelCorrectionAlgorithm()

    private var largePool: PooledSurfaces? = null
    private var smallPool: PooledSurfaces? = null

    fun initialize(): Boolean {
        if (prepareProgram == 0) {
            prepareProgram = quad.createProgram(
                SabreResolveDemosaicShaders.PREPARE_CONVERT,
                "SABRE_RESOLVE_PREPARE_CONVERT",
            )
        }
        if (resolveProgram == 0) {
            resolveProgram = RawGlesProgram.compileCompute(
                SabreResolveDemosaicShaders.RESOLVE_FUSED,
                "SABRE_RESOLVE_FUSED",
            )
        }
        return prepareProgram != 0 &&
            resolveProgram != 0 &&
            hotPixelCorrection.initialize()
    }

    fun execute(input: Input): Output? {
        if (!initialize()) return null
        run(input)
        return Output(input.outputTextureId, input.width, input.height)
    }

    fun setTileTexturePoolingEnabled(enabled: Boolean) {
        if (!enabled) clearPool()
    }

    fun clearPool() {
        largePool?.release()
        largePool = null
        smallPool?.release()
        smallPool = null
    }

    fun release() {
        if (prepareProgram != 0) {
            GLES31.glDeleteProgram(prepareProgram)
            prepareProgram = 0
        }
        if (resolveProgram != 0) {
            GLES31.glDeleteProgram(resolveProgram)
            resolveProgram = 0
        }
        uniformCache.clear()
        hotPixelCorrection.release()
        clearPool()
    }

    private fun uniformLocation(program: Int, name: String): Int {
        val map = uniformCache.getOrPut(program, ::HashMap)
        return map.getOrPut(name) { GLES31.glGetUniformLocation(program, name) }
    }

    private fun acquireSurfaces(
        width: Int,
        height: Int,
        planeWidth: Int,
        planeHeight: Int,
    ): Pair<PooledSurfaces, Boolean> {
        val packedWidth = (width + 3) / 4
        val key = PoolBucketKey(packedWidth, height, planeWidth, planeHeight)
        val isSmall = width.toLong() * height.toLong() <= SMALL_BUCKET_MAX_PIXELS
        val existing = if (isSmall) smallPool else largePool
        if (existing != null && existing.key == key) {
            return existing to true
        }
        existing?.release()
        if (isSmall) smallPool = null else largePool = null

        var hotPixelMask = 0
        var repairedRaw = 0
        var converted = 0
        var convertedFbo = 0
        try {
            hotPixelMask = MgcGlesSurfaces.texture(
                GLES30.GL_RGBA8UI,
                packedWidth,
                height,
                "SabreResolve hot-pixel mask",
            )
            repairedRaw = MgcGlesSurfaces.texture(
                GLES30.GL_RGBA16UI,
                packedWidth,
                height,
                "SabreResolve repaired RAW",
            )
            converted = MgcGlesSurfaces.texture(
                GLES30.GL_R16I,
                planeWidth,
                planeHeight,
                "SabreResolve converted",
            )
            convertedFbo = MgcGlesSurfaces.framebuffer("SabreResolve converted", converted)
            val created = PooledSurfaces(
                key = key,
                hotPixelMask = hotPixelMask,
                repairedRaw = repairedRaw,
                converted = converted,
                convertedFbo = convertedFbo,
            )
            if (isSmall) smallPool = created else largePool = created
            return created to false
        } catch (error: Throwable) {
            MgcGlesSurfaces.deleteFramebuffers(convertedFbo)
            MgcGlesSurfaces.deleteTextures(hotPixelMask, repairedRaw, converted)
            throw error
        }
    }

    private fun unbindImages() {
        for (unit in 0..1) {
            GLES31.glBindImageTexture(
                unit,
                0,
                0,
                false,
                0,
                GLES31.GL_READ_ONLY,
                GLES30.GL_RGBA16F,
            )
        }
    }

    private fun maxLensShadingGain(metadata: RawMetadata): Float {
        val map = metadata.lensShadingMap ?: return 1f
        if (metadata.lensShadingMapWidth <= 0 || metadata.lensShadingMapHeight <= 0) return 1f
        var maximum = 1f
        for (value in map) {
            if (value.isFinite() && value > maximum) {
                maximum = value
            }
        }
        return maximum.coerceIn(1f, MAX_SHADED_HEADROOM)
    }

    private fun run(input: Input) {
        val metadata = input.metadata
        val width = input.width
        val height = input.height
        val globalOriginX = input.globalOriginX
        val globalOriginY = input.globalOriginY
        val startNs = System.nanoTime()
        require(metadata.cfaPattern in RawMetadata.CFA_RGGB..RawMetadata.CFA_BGGR) {
            "Sabre Resolve requires a standard 2x2 Bayer CFA, got ${metadata.cfaPattern}"
        }

        val phaseX = if (metadata.cfaPattern == RawMetadata.CFA_GRBG ||
            metadata.cfaPattern == RawMetadata.CFA_BGGR
        ) 1 else 0
        val phaseY = if (metadata.cfaPattern == RawMetadata.CFA_GBRG ||
            metadata.cfaPattern == RawMetadata.CFA_BGGR
        ) 1 else 0
        val padding = GlesMgcGreenDemosaicShaders.PLANE_PADDING
        val planeWidth = width + phaseX + 2 * padding
        val planeHeight = height + phaseY + 2 * padding
        val groupsOutputX = GlesComputeWorkGroup.imageGroupCount(width)
        val groupsOutputY = GlesComputeWorkGroup.imageGroupCount(height)
        val calculationGains = input.calculationWhiteBalanceGains
        val blackLevel4 = FloatArray(4) { index ->
            metadata.blackLevel.getOrElse(index) { metadata.blackLevel.firstOrNull() ?: 0f }
                .coerceAtLeast(0f)
        }
        val maxShadedValue = maxLensShadingGain(metadata)
        val quantizationScale = Short.MAX_VALUE.toFloat() / maxShadedValue

        val (surfaces, poolReused) = acquireSurfaces(width, height, planeWidth, planeHeight)
        val passWindow = GlesGpuScheduler.PassWindow(TAG, PASS_WINDOW_SIZE)
        try {
            unbindImages()

            checkNotNull(
                hotPixelCorrection.execute(
                    RawHotPixelCorrectionAlgorithm.Input(
                        sourceTextureId = input.rawTextureId,
                        maskTextureId = surfaces.hotPixelMask,
                        repairedTextureId = surfaces.repairedRaw,
                        width = width,
                        height = height,
                        globalOriginX = globalOriginX,
                        globalOriginY = globalOriginY,
                        cfaPattern = metadata.cfaPattern,
                        blackLevel = blackLevel4,
                        whiteLevel = metadata.whiteLevel,
                        noiseSlope = input.hotPixelNoiseSlope,
                        noiseOffset = input.hotPixelNoiseOffset,
                        frameCount = metadata.frameCount,
                        passWindow = passWindow,
                    ),
                ),
            ) { "RAW hot-pixel correction programs are unavailable" }
            // Retire hot-pixel fences before queueing the dependent fragment + fused compute passes
            // so Mali drivers never observe a consumer queued behind an unretired producer fence.
            passWindow.drain("SabreResolve hot-pixel handoff")

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, surfaces.convertedFbo)
            GLES30.glViewport(0, 0, planeWidth, planeHeight)
            GLES30.glUseProgram(prepareProgram)
            quad.bindIdentityTextureMatrix(prepareProgram)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, surfaces.repairedRaw)
            GLES30.glUniform1i(uniformLocation(prepareProgram, "uRawTexture"), 0)
            input.bindLensShading(prepareProgram, globalOriginX, globalOriginY)
            GLES30.glUniform2i(uniformLocation(prepareProgram, "uImageSize"), width, height)
            GLES30.glUniform2i(uniformLocation(prepareProgram, "uFullImageSize"), metadata.width, metadata.height)
            GLES30.glUniform2i(uniformLocation(prepareProgram, "uGlobalOrigin"), globalOriginX, globalOriginY)
            GLES30.glUniform2i(uniformLocation(prepareProgram, "uPhaseOffset"), phaseX, phaseY)
            GLES30.glUniform1i(uniformLocation(prepareProgram, "uCfaPattern"), metadata.cfaPattern)
            GLES30.glUniform4fv(uniformLocation(prepareProgram, "uBlackLevel"), 1, blackLevel4, 0)
            GLES30.glUniform1f(uniformLocation(prepareProgram, "uWhiteLevel"), metadata.whiteLevel)
            GLES30.glUniform4fv(uniformLocation(prepareProgram, "uCalculationGains"), 1, calculationGains, 0)
            GLES30.glUniform1f(uniformLocation(prepareProgram, "uQuantizationScale"), quantizationScale)
            GLES30.glUniform1f(uniformLocation(prepareProgram, "uMaxShadedValue"), maxShadedValue)
            GLES30.glUniform1f(uniformLocation(prepareProgram, "uHighlightClipThreshold"), RcdShaders.HIGHLIGHT_RECONSTRUCTION_THRESHOLD)
            GLES30.glUniform1f(uniformLocation(prepareProgram, "uHighlightCeiling"), RcdShaders.HIGHLIGHT_RECONSTRUCTION_CEILING)
            GLES30.glUniform1i(
                uniformLocation(prepareProgram, "uHighlightReconstructionEnabled"),
                if (input.highlightReconstructionEnabled) 1 else 0,
            )
            quad.draw(prepareProgram)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES31.glMemoryBarrier(
                GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or GLES31.GL_FRAMEBUFFER_BARRIER_BIT,
            )
            RawGlesProgram.logErrors("SabreResolve prepare convert")

            GLES31.glUseProgram(resolveProgram)
            GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
            GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, surfaces.converted)
            GLES31.glUniform1i(uniformLocation(resolveProgram, "uConverted"), 0)
            input.bindLensShading(resolveProgram, globalOriginX, globalOriginY)
            GLES31.glUniform2i(uniformLocation(resolveProgram, "uImageSize"), width, height)
            GLES31.glUniform2i(uniformLocation(resolveProgram, "uFullImageSize"), metadata.width, metadata.height)
            GLES31.glUniform2i(uniformLocation(resolveProgram, "uGlobalOrigin"), globalOriginX, globalOriginY)
            GLES31.glUniform2i(uniformLocation(resolveProgram, "uPlaneSize"), planeWidth, planeHeight)
            GLES31.glUniform2i(uniformLocation(resolveProgram, "uPhaseOffset"), phaseX, phaseY)
            GLES31.glUniform1f(uniformLocation(resolveProgram, "uInverseQuantizationScale"), 1f / quantizationScale)
            GLES31.glUniform1f(uniformLocation(resolveProgram, "uMaxShadedValue"), maxShadedValue)
            GLES31.glUniform3f(
                uniformLocation(resolveProgram, "uCalculationGains"),
                calculationGains[0],
                1f,
                calculationGains[3],
            )
            GLES31.glUniform1i(
                uniformLocation(resolveProgram, "uMonochromeLumaPriority"),
                if (input.monochromeLumaPriority) 1 else 0,
            )
            val weights = input.monochromeWeights
            GLES31.glUniform3f(
                uniformLocation(resolveProgram, "uMonochromeWeights"),
                weights.getOrElse(0) { MonochromeOpticalFilter.DEFAULT.weightR },
                weights.getOrElse(1) { MonochromeOpticalFilter.DEFAULT.weightG },
                weights.getOrElse(2) { MonochromeOpticalFilter.DEFAULT.weightB },
            )
            GLES31.glBindImageTexture(0, input.outputTextureId, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
            GLES31.glDispatchCompute(groupsOutputX, groupsOutputY, 1)
            GlesGpuScheduler.memoryBarrier()
            RawGlesProgram.logErrors("SabreResolve fused green+camera RGB")
            unbindImages()

            PLog.d(
                TAG,
                "Standard Bayer SabreResolve complete: size=${width}x$height plane=${planeWidth}x$planeHeight " +
                    "cfa=${metadata.cfaPattern} maxShaded=$maxShadedValue " +
                    "pool=${if (poolReused) "reused" else "allocated"} " +
                    "tookMs=${(System.nanoTime() - startNs) / 1_000_000} " +
                    "calculationWb=${calculationGains.contentToString()} lsc=${input.lensShadingDescription}",
            )
        } finally {
            passWindow.drain("SabreResolve cleanup")
            unbindImages()
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glUseProgram(0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
    }

    private companion object {
        const val TAG = "SabreResolveDemosaic"
        const val MAX_SHADED_HEADROOM = 4f
        const val PASS_WINDOW_SIZE = 2
        const val SMALL_BUCKET_MAX_PIXELS = 512L * 1024L
    }
}
