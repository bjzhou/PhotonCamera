package com.hinnka.mycamera.processor

/** Guide, alignment and mask stages shared by the RAW and YUV fusion pipelines. */
internal object GlesMgcFusionSharedShaders {
    val unpackPackedRawFragment = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp usampler2D;

        uniform highp usampler2D uPackedRaw;
        // X is log2(pixels per group) (2 for RAW10, 1 for RAW12); Y is crop X phase.
        uniform ivec2 uRawPacking;
        out uint fragValue;

        void main() {
            ivec2 p = ivec2(gl_FragCoord.xy);
            int groupShift = uRawPacking.x;
            int groupPixels = 1 << groupShift;
            int lowBitCount = 8 >> groupShift;
            int x = p.x + uRawPacking.y;
            int groupStart = (x >> groupShift) * (groupPixels + 1);
            int siteIndex = x & (groupPixels - 1);
            uint highByte = texelFetch(uPackedRaw, ivec2(groupStart + siteIndex, p.y), 0).r;
            uint lowByte = texelFetch(uPackedRaw, ivec2(groupStart + groupPixels, p.y), 0).r;
            uint lowMask = (1u << lowBitCount) - 1u;
            uint lowBits = (lowByte >> uint(siteIndex * lowBitCount)) & lowMask;
            fragValue = (highByte << uint(lowBitCount)) | lowBits;
        }
    """.trimIndent()

    val guide = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp usampler2D;
        uniform highp usampler2D uRaw;
        uniform ivec2 uRawSize;
        uniform ivec2 uGuideSize;
        uniform int uCfaPattern;
        uniform vec4 uGains;
        uniform vec4 uBlackLevelsTimesGains;
        uniform sampler2D uNoiseEstimates;
        uniform vec4 uNoiseTextureScaleBias;
        uniform float uGreenClippingPoint;
        uniform float uForceReferenceColorRgb;
        out vec4 oGuide;

        vec4 rawQuad(ivec2 quad) {
            ivec2 p = clamp(quad * 2, ivec2(0), uRawSize - ivec2(2));
            float p00 = float(texelFetch(uRaw, p, 0).r);
            float p10 = float(texelFetch(uRaw, p + ivec2(1, 0), 0).r);
            float p01 = float(texelFetch(uRaw, p + ivec2(0, 1), 0).r);
            float p11 = float(texelFetch(uRaw, p + ivec2(1, 1), 0).r);
            vec4 raw;
            if (uCfaPattern == 0) raw = vec4(p00, p10, p01, p11);
            else if (uCfaPattern == 1) raw = vec4(p10, p00, p11, p01);
            else if (uCfaPattern == 2) raw = vec4(p01, p11, p00, p10);
            else raw = vec4(p11, p01, p10, p00);
            return (raw + vec4(1.0e-4)) * uGains + uBlackLevelsTimesGains;
        }

        float luma(vec3 rgb) {
            return dot(rgb, vec3(0.25, 0.5, 0.25));
        }

        float kernelWeight(int offset) {
            return offset == 0 ? 0.5 : 0.25;
        }

        int mirrorGuideCenter(int coordinate, int extent) {
            int maximum = extent - 2;
            coordinate = coordinate < 1 ? 2 - coordinate : coordinate;
            return coordinate > maximum ? 2 * maximum - coordinate : coordinate;
        }

        void main() {
            ivec2 outputPosition = ivec2(gl_FragCoord.xy);
            ivec2 center = ivec2(
                mirrorGuideCenter(outputPosition.x, uGuideSize.x),
                mirrorGuideCenter(outputPosition.y, uGuideSize.y)
            );
            vec3 m0Rgb = vec3(0.0);
            vec3 m1Rgb = vec3(0.0);
            float m0Green = 0.0;
            float m1Green = 0.0;
            vec3 averageRgb = vec3(0.0);
            float centerGreen = 0.0;
            for (int y = -1; y <= 1; ++y) {
                for (int x = -1; x <= 1; ++x) {
                    vec4 rggb = rawQuad(center + ivec2(x, y));
                    vec3 rgb = vec3(rggb.x, 0.5 * (rggb.y + rggb.z), rggb.w);
                    averageRgb += rgb * kernelWeight(x) * kernelWeight(y);
                    if (x == 0 && y == 0) centerGreen = rgb.y;
                    m0Rgb += rgb;
                    m1Rgb += rgb * rgb;
                    m0Green += rggb.y + rggb.z;
                    m1Green += rggb.y * rggb.y + rggb.z * rggb.z;
                }
            }
            m0Rgb /= 9.0;
            m1Rgb /= 9.0;
            vec3 rgbVariance = max(vec3(0.0), m1Rgb - m0Rgb * m0Rgb);
            m0Green /= 18.0;
            m1Green /= 18.0;
            float greenVariance = max(0.0, m1Green - m0Green * m0Green);
            float averageLuma = luma(averageRgb);
            vec2 noiseUv =
                vec2(averageLuma, 1.0) * uNoiseTextureScaleBias.xy +
                uNoiseTextureScaleBias.zw;
            float greenVarianceNoise =
                2.0 * texture(uNoiseEstimates, noiseUv).y;
            vec3 referenceColor;
            float referenceVariance;
            if (greenVariance > 3.0 * greenVarianceNoise &&
                uForceReferenceColorRgb == 0.0) {
                referenceColor = vec3(averageRgb.x, centerGreen, averageRgb.z);
                referenceVariance = -max(rgbVariance.y, greenVariance);
            } else {
                referenceColor = averageRgb;
                referenceVariance = dot(rgbVariance, vec3(1.0 / 3.0));
            }
            if (centerGreen >= uGreenClippingPoint) {
                referenceColor = vec3(10000.0);
            }
            oGuide = vec4(referenceColor, referenceVariance * 1024.0);
        }
    """.trimIndent()

    val dilateRejection = buildDilateRejection(includePixelDifference = false)

    fun buildDilateRejection(includePixelDifference: Boolean) = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uRejection;
        uniform ivec2 uInputSize;
        layout(location = 0) out float oWeight;
        ${if (includePixelDifference) """
        uniform sampler2D uPixelDifference;
        layout(location = 1) out float oPixelDifference;
        float valueAt(ivec2 p) {
            return texelFetch(
                uPixelDifference,
                clamp(p, ivec2(0), uInputSize - ivec2(1)),
                0
            ).r;
        }
        """ else ""}
        float rejectionAt(vec2 p) {
            return texture(uRejection, p / vec2(uInputSize)).r;
        }
        void main() {
            // Exact DilateMask mapping from guide-sized RAW/2 rejection to the half-sized
            // RAW/4 merge-weight texture. The nine bilinear reads and
            // coefficients are the factored form of a 5x5 box sum.
            vec2 texCoord =
                2.0 * floor(gl_FragCoord.xy - vec2(0.5)) + vec2(1.5);
            float rejection =
                4.0 * rejectionAt(texCoord + vec2(-1.5, -1.5)) +
                4.0 * rejectionAt(texCoord + vec2( 0.5, -1.5)) +
                2.0 * rejectionAt(texCoord + vec2( 2.0, -1.5)) +
                4.0 * rejectionAt(texCoord + vec2(-1.5,  0.5)) +
                4.0 * rejectionAt(texCoord + vec2( 0.5,  0.5)) +
                2.0 * rejectionAt(texCoord + vec2( 2.0,  0.5)) +
                2.0 * rejectionAt(texCoord + vec2(-1.5,  2.0)) +
                2.0 * rejectionAt(texCoord + vec2( 0.5,  2.0)) +
                      rejectionAt(texCoord + vec2( 2.0,  2.0));
            rejection = (rejection - 0.2) * 0.5;
            oWeight = 1.0 - rejection;
            ${if (includePixelDifference) """
            ivec2 source = ivec2(gl_FragCoord.xy) * 2;
            oPixelDifference = 0.25 * (
                valueAt(source) +
                valueAt(source + ivec2(1, 0)) +
                valueAt(source + ivec2(0, 1)) +
                valueAt(source + ivec2(1, 1))
            );
            """ else ""}
        }
    """.trimIndent()

    // Embedded OpenCL source: Mask_GenerateHighlightMask.
    val bentoGenerateHighlightMask = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uBaseFrame;
        uniform sampler2D uSensorClipping;
        uniform ivec2 uSize;
        uniform float uMaxRgbClippingThreshold;
        out float oHighlightMask;
        void main() {
            ivec2 p = clamp(
                ivec2(gl_FragCoord.xy),
                ivec2(0),
                uSize - ivec2(1)
            );
            vec3 rgb = round(
                65535.0 * clamp(texelFetch(uBaseFrame, p, 0).rgb, 0.0, 1.0)
            ) / 65535.0;
            float maxIntensity = max(rgb.r, max(rgb.g, rgb.b));
            float clippedRatio =
                (maxIntensity - uMaxRgbClippingThreshold) /
                (1.0 - uMaxRgbClippingThreshold);
            // The WB-balanced, filtered guide can stay below the ramp while a native CFA
            // phase is already saturated. Those reference samples carry no highlight detail
            // and must be replaced by the ultrashort like guide-detected clipping.
            float sensorClipped = texelFetch(uSensorClipping, p, 0).r;
            oHighlightMask = max(clamp(clippedRatio, 0.0, 1.0), sensorClipped);
        }
    """.trimIndent()

    /**
     * Counts non-zero R8 highlight-mask pixels without materializing the full mask on the CPU.
     * One atomic update is issued per 8x8 work group rather than per active pixel.
     */
    val bentoCountHighlightMask = """
        #version 310 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        layout(local_size_x = 8, local_size_y = 8, local_size_z = 1) in;
        uniform highp sampler2D uMask;
        uniform ivec2 uSize;
        layout(std430, binding = 0) buffer ActiveCountBuffer {
            uint activeCount;
        };
        shared uint localCounts[64];

        void main() {
            uint lane = gl_LocalInvocationIndex;
            ivec2 p = ivec2(gl_GlobalInvocationID.xy);
            localCounts[lane] =
                all(lessThan(p, uSize)) && texelFetch(uMask, p, 0).r > 0.0
                    ? 1u
                    : 0u;
            barrier();
            for (uint stride = 32u; stride > 0u; stride >>= 1u) {
                if (lane < stride) {
                    localCounts[lane] += localCounts[lane + stride];
                }
                barrier();
            }
            if (lane == 0u && localCounts[0] != 0u) {
                atomicAdd(activeCount, localCounts[0]);
            }
        }
    """.trimIndent()

    /**
     * Continuous sensor-domain highlight blend and core-protection masks on the RAW/2 guide grid.
     *
     * Uses the maximum normalized native CFA code over each 3x3 Bayer-quad neighborhood (covering
     * the demosaic/RBF stencil so saturated neighbors never contaminate the reference branch):
     * - .r (blend): C1 smoothstep over [uRampLow, uRampHigh] inside the unclipped linear overlap.
     * - .g (core):  C1 smoothstep over [uCoreLow, uCoreHigh] that reaches 1.0 before full well,
     *               preserving a 100% ultrashort core through subsequent spatial feathering.
     */
    val bentoContinuousHighlightMask = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp usampler2D;
        uniform highp usampler2D uRaw;
        uniform ivec2 uRawSize;
        uniform ivec2 uGuideSize;
        uniform vec4 uPhaseBlackLevels;
        uniform vec4 uPhaseInvRanges;
        uniform vec4 uPhaseWbScales;
        uniform float uRampLow;
        uniform float uRampHigh;
        uniform float uCoreLow;
        uniform float uCoreHigh;
        out vec2 oContinuousMask;

        float rawCodeToFloat(uint code) {
            return uintBitsToFloat(0x4B000000u | code) - 8388608.0;
        }

        float quadMaxNormalized(ivec2 quad) {
            quad = clamp(quad, ivec2(0), uGuideSize - ivec2(1));
            ivec2 rawOrigin = quad * 2;
            float maximum = 0.0;
            for (int phase = 0; phase < 4; ++phase) {
                ivec2 phaseOffset = ivec2(phase & 1, phase >> 1);
                ivec2 rawPixel = min(rawOrigin + phaseOffset, uRawSize - ivec2(1));
                float rawValue = rawCodeToFloat(texelFetch(uRaw, rawPixel, 0).r);
                float normalized = (rawValue - uPhaseBlackLevels[phase]) * uPhaseInvRanges[phase];
                // uPhaseWbScales[phase] = wb[phase] / minWb >= 1.0, so wbNormalized reaches 1.0
                // at the exact neutral-white / CameraWhite ceiling of the reference branch.
                float wbNormalized = normalized * uPhaseWbScales[phase];
                maximum = max(maximum, max(normalized, wbNormalized));
            }
            return maximum;
        }

        void main() {
            ivec2 quad = clamp(ivec2(gl_FragCoord.xy), ivec2(0), uGuideSize - ivec2(1));
            float localMax = 0.0;
            for (int y = -1; y <= 1; ++y) {
                for (int x = -1; x <= 1; ++x) {
                    localMax = max(localMax, quadMaxNormalized(quad + ivec2(x, y)));
                }
            }
            float blend = smoothstep(uRampLow, uRampHigh, localMax);
            float core = smoothstep(uCoreLow, uCoreHigh, localMax);
            oContinuousMask = vec2(blend, core);
        }
    """.trimIndent()

    val bentoCollarSupport = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uBaseGuide;
        uniform sampler2D uShortGuide;
        uniform sampler2D uHighlightMask;
        uniform sampler2D uForwardAlignment;
        uniform sampler2D uReverseAlignment;
        uniform ivec2 uGuideSize;
        uniform ivec2 uGridSize;
        uniform int uTileStride;
        out vec4 oSupport;
        void main() {
            ivec2 tile = ivec2(gl_FragCoord.xy);
            vec2 forward = texelFetch(uForwardAlignment, tile, 0).xy;
            vec2 center = (vec2(tile) + 0.5) * float(uTileStride);
            vec2 mapped = center + forward;
            if (!(abs(forward.x) < 1.0e5 && abs(forward.y) < 1.0e5) ||
                any(lessThan(mapped, vec2(0.0))) ||
                any(greaterThanEqual(mapped, vec2(uGuideSize))) ||
                !(mapped.x >= 0.0 && mapped.y >= 0.0)) {
                oSupport = vec4(0.0);
                return;
            }
            ivec2 reverseTile = clamp(
                ivec2(floor(mapped / float(uTileStride))),
                ivec2(0), uGridSize - ivec2(1)
            );
            vec2 reverse = texelFetch(uReverseAlignment, reverseTile, 0).xy;
            if (!(abs(reverse.x) < 1.0e5 && abs(reverse.y) < 1.0e5)) {
                oSupport = vec4(0.0);
                return;
            }
            float fbError = length(forward + reverse);
            if (!(fbError <= 2.0)) {
                oSupport = vec4(0.0);
                return;
            }
            float agreement = 0.0;
            float valid = 0.0;
            float clipped = 0.0;
            float sumBaseLuma = 0.0;
            float sumShortLuma = 0.0;
            float ratioSamples = 0.0;
            float minRatioBaseLuma = 1.0e9;
            float maxRatioBaseLuma = -1.0e9;
            for (int y = 0; y < 4; ++y) {
                for (int x = 0; x < 4; ++x) {
                    ivec2 p = tile * uTileStride +
                        ivec2((2 * x + 1) * uTileStride / 8,
                              (2 * y + 1) * uTileStride / 8);
                    vec2 q = vec2(p) + forward;
                    if (any(lessThan(p, ivec2(0))) ||
                        any(greaterThanEqual(p, uGuideSize)) ||
                        any(lessThan(q, vec2(0.0))) ||
                        any(greaterThanEqual(q, vec2(uGuideSize)))) continue;
                    if (texelFetch(uHighlightMask, p, 0).r > 0.0) {
                        clipped += 1.0;
                        continue;
                    }
                    vec3 base = texelFetch(uBaseGuide, p, 0).rgb;
                    vec3 shortValue = texture(uShortGuide,
                        (q + vec2(0.5)) / vec2(uGuideSize)).rgb;
                    if (any(greaterThan(abs(base), vec3(2.0))) ||
                        any(greaterThan(abs(shortValue), vec3(2.0)))) continue;
                    float delta = dot(abs(base - shortValue), vec3(0.25, 0.5, 0.25));
                    agreement += 1.0 - smoothstep(0.04, 0.16, delta);
                    valid += 1.0;

                    float basePeak = max(base.r, max(base.g, base.b));
                    float shortPeak = max(shortValue.r, max(shortValue.g, shortValue.b));
                    float baseLuma = dot(base, vec3(0.25, 0.5, 0.25));
                    float shortLuma = dot(shortValue, vec3(0.25, 0.5, 0.25));
                    if (fbError <= 0.75 &&
                        basePeak < 0.78 && shortPeak < 0.90 &&
                        baseLuma >= 0.12 && shortLuma >= 0.08) {
                        sumBaseLuma += baseLuma;
                        sumShortLuma += shortLuma;
                        ratioSamples += 1.0;
                        minRatioBaseLuma = min(minRatioBaseLuma, baseLuma);
                        maxRatioBaseLuma = max(maxRatioBaseLuma, baseLuma);
                    }
                }
            }
            float confidence = valid >= 4.0 && clipped == 0.0
                ? (agreement / valid) * (1.0 - smoothstep(0.75, 2.0, fbError))
                : 0.0;
            bool flatTile = (maxRatioBaseLuma - minRatioBaseLuma) <= 0.22;
            float ratioSample = confidence >= 0.4 && ratioSamples >= 4.0 && flatTile &&
                sumShortLuma > 1.0e-5
                ? (sumBaseLuma / sumShortLuma)
                : 0.0;
            float ratioWeight = ratioSample > 0.0
                ? confidence * (ratioSamples / 16.0)
                : 0.0;
            oSupport = vec4(confidence, ratioSample, ratioWeight, clipped / 16.0);
        }
    """.trimIndent()

    // Continuous ghost fallback and inpainting-hole assessment.
    // Adjusted continuous blend/core channels remain smooth across ghost boundaries while
    // oInpaintingMask preserves the strict core-hole acceptance criterion.
    val bentoAdjustHighlightMask = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uBaseFrame;
        uniform sampler2D uUltrashortFrame;
        uniform sampler2D uHighlightMask;
        uniform sampler2D uContinuousMask;
        uniform sampler2D uFlow;
        uniform vec4 uFlowScaleOffset;
        uniform ivec2 uSize;
        uniform float uExposureRatio;
        uniform float uMinNormalizedIntensityError;
        uniform float uFallbackLow;
        uniform float uMaxRgbClippingThreshold;
        uniform float uMinRgbForInpainting;
        layout(location = 0) out vec2 oAdjustedHighlightMask;
        layout(location = 1) out float oInpaintingMask;

        vec2 mirrorUv(vec2 uv) {
            uv = mod(uv, 2.0);
            return mix(uv, 2.0 - uv, greaterThan(uv, vec2(1.0)));
        }

        void main() {
            ivec2 p = clamp(
                ivec2(gl_FragCoord.xy),
                ivec2(0),
                uSize - ivec2(1)
            );
            vec2 uv = gl_FragCoord.xy / vec2(uSize);
            vec2 flowUv = uv * uFlowScaleOffset.xy + uFlowScaleOffset.zw;
            vec2 flow = texture(uFlow, flowUv).xy;
            vec3 base = clamp(texelFetch(uBaseFrame, p, 0).rgb, 0.0, 1.0);
            vec3 ultrashort = clamp(
                texture(uUltrashortFrame, mirrorUv(uv + flow)).rgb,
                0.0,
                1.0
            );
            vec3 gainedUltrashort = clamp(ultrashort * uExposureRatio, 0.0, 1.0);
            vec3 difference = min(gainedUltrashort - base, vec3(0.0));
            float normalizedIntensityError = length(difference);
            float smoothFallback = smoothstep(
                uFallbackLow,
                uMinNormalizedIntensityError,
                normalizedIntensityError
            );
            vec2 continuousMask = texelFetch(uContinuousMask, p, 0).rg;
            float retain = 1.0 - smoothFallback;
            oAdjustedHighlightMask = vec2(
                continuousMask.r * retain,
                continuousMask.g * retain
            );

            float highlight = texelFetch(uHighlightMask, p, 0).r;
            bool hardFallback = highlight > 0.0 &&
                normalizedIntensityError >= uMinNormalizedIntensityError;
            vec3 base8 = round(base * 255.0) / 255.0;
            float smallest = min(base8.r, min(base8.g, base8.b));
            float largest = max(base8.r, max(base8.g, base8.b));
            float middle = base8.r + base8.g + base8.b - smallest - largest;
            // A rejected short over a fully clipped reference (guide ramp complete or a
            // sensor-clipped CFA phase) leaves only the clipped plateau, which renders as a
            // flat gray patch in the ultrashort domain. It is a hole regardless of its hue.
            oInpaintingMask =
                hardFallback &&
                (highlight >= 1.0 ||
                    (smallest >= uMinRgbForInpainting &&
                        middle >= uMaxRgbClippingThreshold))
                    ? 1.0
                    : 0.0;
        }
    """.trimIndent()

    /**
     * Separable edge-aware feathering of the RAW/2 Bento blend weight.
     *
     * Guided by the reference guide's max-channel intensity so smooth highlight gradients
     * (lamp shades, wall reflections, sky glow) feather cleanly across photon-noise fluctuations,
     * while hard physical edges (e.g. metal fixture against glowing glass) stop the feather.
     * In the vertical pass, max(core, feathered * gate) guarantees zero clipped reference leakage
     * inside saturated cores and zero outward bleed into dark midtones/shadows.
     */
    val bentoFeatherMask = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uSourceMask;
        uniform sampler2D uBaseGuide;
        uniform ivec2 uSize;
        uniform ivec2 uDirection;
        uniform float uSpatialSigma;
        uniform float uRangeSigma;
        uniform float uGateLow;
        uniform float uGateHigh;
        uniform int uApplyCoreAndGate;
        out vec2 oFeatheredMask;

        float guidePeak(ivec2 p) {
            vec3 rgb = clamp(texelFetch(uBaseGuide, p, 0).rgb, 0.0, 1.0);
            return max(rgb.r, max(rgb.g, rgb.b));
        }

        void main() {
            ivec2 p = clamp(ivec2(gl_FragCoord.xy), ivec2(0), uSize - ivec2(1));
            vec2 centerMask = texelFetch(uSourceMask, p, 0).rg;
            float centerGuide = guidePeak(p);
            float invTwoSpatialVar = 0.5 / (uSpatialSigma * uSpatialSigma);
            float invTwoRangeVar = 0.5 / (uRangeSigma * uRangeSigma);
            float weightedSum = 0.0;
            float weightSum = 0.0;
            for (int offset = -6; offset <= 6; ++offset) {
                ivec2 q = clamp(p + uDirection * offset, ivec2(0), uSize - ivec2(1));
                float dSpace = float(offset);
                float dRange = guidePeak(q) - centerGuide;
                float w = exp(-(dSpace * dSpace) * invTwoSpatialVar -
                    (dRange * dRange) * invTwoRangeVar);
                weightedSum += w * texelFetch(uSourceMask, q, 0).r;
                weightSum += w;
            }
            float feathered = weightSum > 1.0e-6 ? (weightedSum / weightSum) : centerMask.r;
            if (uApplyCoreAndGate != 0) {
                float gate = smoothstep(uGateLow, uGateHigh, centerGuide);
                float combined = clamp(max(centerMask.g, feathered * gate), 0.0, 1.0);
                oFeatheredMask = vec2(combined, centerMask.g);
            } else {
                oFeatheredMask = vec2(feathered, centerMask.g);
            }
        }
    """.trimIndent()

    // Embedded OpenCL source: MaskRejectionWithClippedHighlights.
    val bentoRewriteWeight = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uExistingWeight;
        uniform sampler2D uBentoMask;
        uniform ivec2 uSize;
        uniform int uHasExistingWeight;
        out float oWeight;
        void main() {
            vec2 uv = gl_FragCoord.xy / vec2(uSize);
            float existingWeight = uHasExistingWeight != 0
                ? texture(uExistingWeight, uv).r
                : 1.0;
            float maskWeight = texture(uBentoMask, uv).r;
            oWeight = existingWeight * (1.0 - maskWeight);
        }
    """.trimIndent()

    /**
     * First integer-to-float conversion stays in compute image load/store. Some Mali drivers
     * incorrectly lower the equivalent fragment-sampler uint16 conversion to FP16.
     */
    val copyRgb16ToFloat = """
        #version 310 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp uimage2D;
        precision highp image2D;
        layout(local_size_x = 8, local_size_y = 8) in;
        layout(rgba16ui, binding = 0) readonly uniform highp uimage2D uRgb16;
        layout(rgba16f, binding = 1) writeonly uniform highp image2D uRgb16f;
        uniform ivec2 uImageSize;

        void main() {
            ivec2 p = ivec2(gl_GlobalInvocationID.xy);
            if (any(greaterThanEqual(p, uImageSize))) return;
            uvec3 encoded = imageLoad(uRgb16, p).rgb;
            imageStore(uRgb16f, p, vec4(vec3(encoded) * (1.0 / 65535.0), 1.0));
        }
    """.trimIndent()

    /**
     * Detect source-frame sensor clipping after transporting its RAW into reference
     * coordinates. Detection stays in the unnormalized sensor domain so exposure scaling cannot
     * make a clipped sample appear valid.
     */
    val alignedRawClippingMask = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp usampler2D;

        uniform highp usampler2D uRaw;
        uniform sampler2D uFlow;
        uniform vec4 uFlowScaleOffset;
        uniform ivec2 uRawSize;
        uniform ivec2 uBayerSize;
        uniform ivec2 uOutputSize;
        uniform int uBayerQuadsPerTexel;
        uniform vec4 uPhaseClippingLevels;

        out float oClippingMask;

        bool quadIsNearClipping(ivec2 quad) {
            quad = clamp(quad, ivec2(0), uBayerSize - ivec2(1));
            ivec2 rawOrigin = quad * 2;
            for (int phase = 0; phase < 4; ++phase) {
                ivec2 phaseOffset = ivec2(phase & 1, phase >> 1);
                ivec2 rawPixel = min(rawOrigin + phaseOffset, uRawSize - ivec2(1));
                // Keep sensor codes integer through the comparison. Converting uint16
                // samples in a fragment shader can be lowered to FP16 by Mali drivers.
                uint rawValue = texelFetch(uRaw, rawPixel, 0).r;
                if (rawValue >= uint(ceil(uPhaseClippingLevels[phase]))) {
                    return true;
                }
            }
            return false;
        }

        void main() {
            ivec2 outputPixel = ivec2(gl_FragCoord.xy);
            if (any(greaterThanEqual(outputPixel, uOutputSize))) {
                oClippingMask = 1.0;
                return;
            }

            // Long-frame acceptance uses RAW/4 (2x2 quads); Bento admission uses
            // RAW/2 (one quad). Evaluate the center in the requested domain.
            ivec2 referenceQuad = min(
                outputPixel * uBayerQuadsPerTexel +
                    ivec2(uBayerQuadsPerTexel / 2),
                uBayerSize - ivec2(1)
            );
            vec2 referenceUv =
                (vec2(referenceQuad) + vec2(0.5)) / vec2(uBayerSize);
            vec2 flowUv =
                referenceUv * uFlowScaleOffset.xy +
                uFlowScaleOffset.zw;
            vec2 sourceFlow = texture(uFlow, flowUv).xy * vec2(uBayerSize);
            ivec2 sourceAnchor = ivec2(roundEven(vec2(referenceQuad) + sourceFlow));

            bool clipped = false;
            for (int y = -1; y <= 1; ++y) {
                for (int x = -1; x <= 1; ++x) {
                    clipped = clipped || quadIsNearClipping(sourceAnchor + ivec2(x, y));
                }
            }
            oClippingMask = clipped ? 1.0 : 0.0;
        }
    """.trimIndent()

    /**
     * V25 DownsampleRaw16ToGrayHalide (wrapper 0x3c0430c, worker 0x3c0108c):
     * sum each Bayer quad, apply its asymmetric U16 separable half-add filter, then
     * subtract the four-phase black sum and apply the scalar alignment gain.
     */
    val rawToGray = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp usampler2D;
        uniform highp usampler2D uRaw;
        uniform ivec2 uRawSize;
        uniform ivec2 uGraySize;
        uniform int uCfaPattern;
        uniform vec4 uBlackLevels;
        uniform float uGain;
        layout(location = 0) out highp int oGray;

        uint quadSum(ivec2 q) {
            q = clamp(q, ivec2(0), uGraySize - ivec2(1));
            ivec2 p = clamp(q * 2, ivec2(0), uRawSize - ivec2(2));
            return texelFetch(uRaw, p, 0).r +
                texelFetch(uRaw, p + ivec2(1, 0), 0).r +
                texelFetch(uRaw, p + ivec2(0, 1), 0).r +
                texelFetch(uRaw, p + ivec2(1, 1), 0).r;
        }

        uint hadd(uint a, uint b) {
            return (a + b) >> 1;
        }

        uint rhadd(uint a, uint b) {
            return (a + b + 1u) >> 1;
        }

        uint verticalAt(ivec2 q) {
            // V25 uses VHADD for the two outer rows, then VRHADD with the center.
            return rhadd(
                hadd(quadSum(q + ivec2(0, -1)), quadSum(q + ivec2(0, 1))),
                quadSum(q)
            );
        }

        void main() {
            ivec2 q = ivec2(gl_FragCoord.xy);
            // The horizontal stage deliberately reverses the rounding pair: VRHADD for
            // the outer columns, then VHADD with the center. Keeping these stages in U16
            // is observable at clipped/high-contrast edges before alignment or rejection.
            uint filtered = hadd(
                rhadd(verticalAt(q + ivec2(-1, 0)), verticalAt(q + ivec2(1, 0))),
                verticalAt(q)
            );
            float scale = uGain * 0.25;
            float blackSum = ((uBlackLevels.x + uBlackLevels.y) +
                uBlackLevels.z) + uBlackLevels.w;
            float offset = 0.5 - scale * blackSum;
            float value = offset + scale * float(filtered);
            // V25 truncates after the bias and clamps the Fixed14 guide symmetrically.
            oGray = int(clamp(value, -16383.0, 16383.0));
        }
    """.trimIndent()

    /**
     * Bit-identical [rawToGray] that reads precomputed 2x2 quad sums emitted by
     * [GlesMgcRawSabreShaders.extractBayerWithQuadSum], reducing 36 full-res RAW fetches per
     * output pixel to 9 half-res quad-sum fetches.
     */
    val rawToGrayFromQuadSum = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp usampler2D;
        uniform highp usampler2D uQuadSum;
        uniform ivec2 uGraySize;
        uniform vec4 uBlackLevels;
        uniform float uGain;
        layout(location = 0) out highp int oGray;

        uint quadSum(ivec2 q) {
            return texelFetch(
                uQuadSum,
                clamp(q, ivec2(0), uGraySize - ivec2(1)),
                0
            ).r;
        }

        uint hadd(uint a, uint b) {
            return (a + b) >> 1;
        }

        uint rhadd(uint a, uint b) {
            return (a + b + 1u) >> 1;
        }

        uint verticalAt(ivec2 q) {
            return rhadd(
                hadd(quadSum(q + ivec2(0, -1)), quadSum(q + ivec2(0, 1))),
                quadSum(q)
            );
        }

        void main() {
            ivec2 q = ivec2(gl_FragCoord.xy);
            uint filtered = hadd(
                rhadd(verticalAt(q + ivec2(-1, 0)), verticalAt(q + ivec2(1, 0))),
                verticalAt(q)
            );
            float scale = uGain * 0.25;
            float blackSum = ((uBlackLevels.x + uBlackLevels.y) +
                uBlackLevels.z) + uBlackLevels.w;
            float offset = 0.5 - scale * blackSum;
            float value = offset + scale * float(filtered);
            oGray = int(clamp(value, -16383.0, 16383.0));
        }
    """.trimIndent()

    val grayDownsample = buildGrayDownsample(linearOutput = false)

    val yuvGrayDownsample = buildGrayDownsample(linearOutput = true)

    private fun buildGrayDownsample(linearOutput: Boolean) = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp isampler2D;
        uniform highp isampler2D uInput;
        uniform ivec2 uInputSize;
        layout(location = 0) out highp int oGray;
        ${if (linearOutput) "layout(location = 1) out highp vec2 oLinearGray;" else ""}
        float valueAt(ivec2 p) {
            return float(texelFetch(
                uInput,
                clamp(p, ivec2(0), uInputSize - ivec2(1)),
                0
            ).r);
        }
        void main() {
            ivec2 p = ivec2(gl_FragCoord.xy) * 2;
            float value = 0.0;
            for (int y = -1; y <= 1; ++y) {
                float wy = y == 0 ? 0.5 : 0.25;
                for (int x = -1; x <= 1; ++x) {
                    float wx = x == 0 ? 0.5 : 0.25;
                    value += valueAt(p + ivec2(x, y)) * wx * wy;
                }
            }
            // GrayPyramidDownsample converts the complete 3x3 result to S16 once,
            // using floor(value + 0.5) for signed samples.
            oGray = int(clamp(floor(value + 0.5), -32768.0, 32767.0));
            ${if (linearOutput) "float coarseGray = floor(float(oGray) / 16.0); oLinearGray = vec2(coarseGray, float(oGray) - coarseGray * 16.0);" else ""}
        }
    """.trimIndent()

    /**
     * GrayPyramidDownsampleS16_4xHalide (worker 0x3c1c740, called by 0x38cd9b8).
     * Two 2x triangle stages each round to S16. Collapsing their seven-tap kernel
     * into one floating-point sum loses the intermediate rounding. Evaluate the
     * intermediate halo from the clamped source, just as the original worker does.
     */
    val grayDownsample4 = buildGrayDownsample4(linearOutput = false)

    val yuvGrayDownsample4 = buildGrayDownsample4(linearOutput = true)

    private fun buildGrayDownsample4(linearOutput: Boolean) = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp isampler2D;
        uniform highp isampler2D uInput;
        uniform ivec2 uInputSize;
        layout(location = 0) out highp int oGray;
        ${if (linearOutput) "layout(location = 1) out highp vec2 oLinearGray;" else ""}
        int valueAt(ivec2 p) {
            return texelFetch(
                uInput,
                clamp(p, ivec2(0), uInputSize - ivec2(1)),
                0
            ).r;
        }
        int firstStageAt(ivec2 p) {
            int sum = 0;
            for (int y = -1; y <= 1; ++y) {
                for (int x = -1; x <= 1; ++x) {
                    sum += valueAt(p + ivec2(x, y)) *
                        (2 - abs(x)) * (2 - abs(y));
                }
            }
            return (sum + 8) >> 4;
        }
        void main() {
            ivec2 p = ivec2(gl_FragCoord.xy) * 4;
            int sum = 0;
            for (int y = -1; y <= 1; ++y) {
                for (int x = -1; x <= 1; ++x) {
                    sum += firstStageAt(p + 2 * ivec2(x, y)) *
                        (2 - abs(x)) * (2 - abs(y));
                }
            }
            oGray = (sum + 8) >> 4;
            ${if (linearOutput) "float coarseGray = floor(float(oGray) / 16.0); oLinearGray = vec2(coarseGray, float(oGray) - coarseGray * 16.0);" else ""}
        }
    """.trimIndent()

    /**
     * GradientAndGradientProductsHalide (0x3bf25c0; worker 0x3be9a1c). The generated kernel
     * stores central differences as saturated S16. Cache the Hessian as xx, yy, xy, det(H).
     * LK accumulates the image residual directly, so reference intensity products are not
     * needed. Materializing det(H) before adding its +1 regularizer also prevents GLES
     * reassociation from losing that unit beside the much larger xx*yy product.
     */
    val alignmentGradientProducts = buildAlignmentGradientProducts(sparseFineLevels = false)

    val yuvAlignmentGradientProducts = buildAlignmentGradientProducts(sparseFineLevels = true)

    private fun buildAlignmentGradientProducts(sparseFineLevels: Boolean) = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp isampler2D;
        uniform highp isampler2D uReference;
        uniform ivec2 uImageSize;
        uniform int uTileStride;
        uniform int uTileSize;
        layout(location = 0) out vec4 oProducts0;

        float valueAt(ivec2 p) {
            return float(texelFetch(
                uReference,
                clamp(p, ivec2(0), uImageSize - ivec2(1)),
                0
            ).r);
        }
        vec2 gradientAt(ivec2 p) {
            return clamp(
                vec2(
                    valueAt(p + ivec2(1, 0)) - valueAt(p - ivec2(1, 0)),
                    valueAt(p + ivec2(0, 1)) - valueAt(p - ivec2(0, 1))
                ),
                vec2(-32768.0),
                vec2(32767.0)
            );
        }
        void main() {
            ivec2 tile = ivec2(gl_FragCoord.xy);
            // Halide's LK buffers have min=(1,1); the texture stores only that
            // interior extent, so local texel zero is logical tile (1,1).
            ivec2 origin = (tile + ivec2(1)) * uTileStride;
            int sampleStep = ${if (sparseFineLevels) "uTileSize >= 32 ? 2 : 1" else "1"};
            float count = float((uTileSize / sampleStep) * (uTileSize / sampleStep));
            float xx = 0.0;
            float yy = 0.0;
            float xy = 0.0;
            for (int y = 0; y < 64; y += sampleStep) {
                if (y >= uTileSize) break;
                for (int x = 0; x < 64; x += sampleStep) {
                    if (x >= uTileSize) break;
                    ivec2 p = origin + ivec2(x, y);
                    vec2 gradient = gradientAt(p);
                    xx += gradient.x * gradient.x;
                    yy += gradient.y * gradient.y;
                    xy += gradient.x * gradient.y;
                }
            }
            float inverseCount = 1.0 / count;
            vec3 hessian = vec3(
                0.25 * xx * inverseCount,
                0.25 * yy * inverseCount,
                0.25 * xy * inverseCount
            );
            // A Gram determinant is non-negative. Form it from orthogonal residual energy
            // instead of subtracting nearly equal xx*yy and xy*xy on one-dimensional edges.
            // With a = max(xx, yy), c = xy: det(H) = a * mean((gMinor-c/a*gMajor)^2)/4.
            bool xMajor = hessian.x >= hessian.y;
            float major = xMajor ? hessian.x : hessian.y;
            float slope = major > 0.0 ? hessian.z / major : 0.0;
            float orthogonalEnergy = 0.0;
            for (int y = 0; y < 64; y += sampleStep) {
                if (y >= uTileSize) break;
                for (int x = 0; x < 64; x += sampleStep) {
                    if (x >= uTileSize) break;
                    vec2 gradient = gradientAt(origin + ivec2(x, y));
                    float residual = xMajor
                        ? gradient.y - slope * gradient.x
                        : gradient.x - slope * gradient.y;
                    orthogonalEnergy += residual * residual;
                }
            }
            oProducts0 = vec4(hessian, major * (0.25 * orthogonalEnergy * inverseCount));
        }
    """.trimIndent()

    /**
     * UpsampleAlignmentI16Halide (0x3c31de0; workers 0x3c31088/0x3c316a4).
     * Tile centers, rather than tile origins, determine the nearest coarse flow and
     * the next-nearest flow on each axis. The three whole candidates are evaluated
     * against the target-level S16 images, avoiding a synthesized motion vector
     * across an alignment discontinuity.
     */
    val upsampleAlignment = buildUpsampleAlignment(globalCandidateTexture = false)

    val rawUpsampleAlignment = buildUpsampleAlignment(globalCandidateTexture = true)

    val yuvUpsampleAlignment = buildUpsampleAlignment(globalCandidateTexture = true, sampleStep = 2)

    private fun buildUpsampleAlignment(globalCandidateTexture: Boolean, sampleStep: Int = 1) = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp isampler2D;
        uniform highp isampler2D uReference;
        uniform highp isampler2D uCurrent;
        uniform sampler2D uInitialAlignment;
        uniform ivec2 uImageSize;
        uniform ivec2 uInitialGridSize;
        uniform int uInitialGridMin;
        uniform int uTargetGridMin;
        uniform int uInitialTileStride;
        uniform int uTargetTileStride;
        uniform int uTargetTileSize;
        uniform ivec2 uTargetImageOffset;
        uniform float uInitialScale;
        uniform int uHasGlobalCandidate;
        ${if (globalCandidateTexture) "uniform highp sampler2D uGlobalCandidateTexture;" else "uniform vec2 uGlobalCandidate;"}
        out vec4 oAlignment;

        int valueAt(highp isampler2D image, ivec2 p) {
            return texelFetch(
                image,
                clamp(p, ivec2(0), uImageSize - ivec2(1)),
                0
            ).r;
        }
        ivec2 boundedInitialTile(ivec2 p) {
            return clamp(p, ivec2(0), uInitialGridSize - ivec2(1));
        }
        vec2 candidateFlow(ivec2 p) {
            return texelFetch(
                uInitialAlignment,
                boundedInitialTile(p),
                0
            ).xy * uInitialScale;
        }
        float candidateCost(ivec2 origin, vec2 flow) {
            // The AArch64 worker rounds each candidate to an integer S16-image
            // displacement and accumulates the block L1 residual in 32-bit integer
            // lanes. Converting every pixel to float first loses integer precision once
            // a high-contrast block total exceeds 2^24 and can flip a close whole-flow
            // candidate, exposing the mistake as a 16-pixel mosaic tile.
            ivec2 displacement = ivec2(roundEven(flow));
            int cost = 0;
            for (int y = 0; y < 64; y += $sampleStep) {
                if (y >= uTargetTileSize) break;
                for (int x = 0; x < 64; x += $sampleStep) {
                    if (x >= uTargetTileSize) break;
                    ivec2 p = origin + ivec2(x, y);
                    cost += abs(
                        valueAt(uReference, p) -
                        valueAt(uCurrent, p + displacement)
                    );
                }
            }
            return float(cost) / float((uTargetTileSize / $sampleStep) * (uTargetTileSize / $sampleStep));
        }
        void main() {
            ivec2 targetTile = ivec2(gl_FragCoord.xy);
            ivec2 targetLogicalTile =
                targetTile + ivec2(uTargetGridMin);
            // Express the target tile center in the initial alignment grid. Using
            // the tile origin here changes the nearest coarse tile at a regular
            // half-grid cadence and produces block-shaped alignment discontinuities.
            vec2 targetCenter =
                (vec2(targetLogicalTile) + vec2(0.5)) *
                float(uTargetTileStride);
            vec2 initialGrid =
                targetCenter /
                (uInitialScale * float(uInitialTileStride)) -
                vec2(float(uInitialGridMin) + 0.5);

            vec2 nearestPosition = roundEven(initialGrid);
            ivec2 nearest = ivec2(nearestPosition);
            ivec2 nextX = nearest + ivec2(
                initialGrid.x < nearestPosition.x ? -1 : 1,
                0
            );
            ivec2 nextY = nearest + ivec2(
                0,
                initialGrid.y < nearestPosition.y ? -1 : 1
            );
            nearest = boundedInitialTile(nearest);
            nextX = boundedInitialTile(nextX);
            nextY = boundedInitialTile(nextY);

            // Original AlignAlt shifts both image buffer minima by +offset. The
            // corresponding physical image window therefore moves by -offset.
            ivec2 origin = targetLogicalTile * uTargetTileStride - uTargetImageOffset;
            vec2 bestFlow = candidateFlow(nearest);
            vec2 nearestFlow = bestFlow;
            float bestCost = candidateCost(origin, bestFlow);
            float nearestCost = bestCost;
            float candidateIndex = 0.0;

            // The generated worker's candidate order is nearest, next X, next Y.
            // Strict less-than comparison makes this ordering observable on equal costs.
            // SAD depends only on the rounded displacement. Reuse its cost, but keep the
            // original fractional flow and candidate order even when displacements coincide.
            vec2 flowX = candidateFlow(nextX);
            float costX = all(equal(roundEven(flowX), roundEven(nearestFlow))) ? nearestCost :
                candidateCost(origin, flowX);
            if (costX < bestCost) {
                bestFlow = flowX;
                bestCost = costX;
                candidateIndex = 1.0;
            }

            vec2 flowY = candidateFlow(nextY);
            float costY = all(equal(roundEven(flowY), roundEven(nearestFlow))) ? nearestCost :
                all(equal(roundEven(flowY), roundEven(flowX))) ? costX :
                candidateCost(origin, flowY);
            if (costY < bestCost) {
                bestFlow = flowY;
                bestCost = costY;
                candidateIndex = 2.0;
            }

            // AlignAlt's ordinary pyramid transitions use threshold=1 and include the
            // whole-grid histogram candidate. The final merge-grid call at 0x38D29BC
            // passes threshold=-1 and uses only the three neighboring candidates.
            if (uHasGlobalCandidate != 0) {
                vec2 globalFlow = ${if (globalCandidateTexture) "texelFetch(uGlobalCandidateTexture, ivec2(0), 0).xy" else "uGlobalCandidate"} * uInitialScale;
                float globalCost = all(equal(roundEven(globalFlow), roundEven(nearestFlow))) ? nearestCost :
                    all(equal(roundEven(globalFlow), roundEven(flowY))) ? costY :
                    all(equal(roundEven(globalFlow), roundEven(flowX))) ? costX :
                    candidateCost(origin, globalFlow);
                if (globalCost < bestCost) {
                    bestFlow = globalFlow;
                    bestCost = globalCost;
                    candidateIndex = 3.0;
                }
            }
            oAlignment = vec4(bestFlow, bestCost, candidateIndex);
        }
    """.trimIndent()

    /**
     * Compute form of [rawUpsampleAlignment]: one 64-lane work group evaluates one target tile.
     * Lane 0 resolves and deduplicates the rounded integer candidate displacements so each
     * reference pixel is read once across up to four unique candidates, then 64 lanes accumulate
     * exact Int32 SAD totals and reduce in shared memory before lane 0 selects the winner using
     * the exact nearest -> nextX -> nextY -> global strict less-than tie-breaking order.
     */
    val rawUpsampleAlignmentCompute = """
        #version 310 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp isampler2D;

        layout(local_size_x = 64, local_size_y = 1, local_size_z = 1) in;
        layout(rgba32f, binding = 0) writeonly uniform highp image2D uOutput;

        uniform highp isampler2D uReference;
        uniform highp isampler2D uCurrent;
        uniform highp sampler2D uInitialAlignment;
        uniform highp sampler2D uGlobalCandidateTexture;
        uniform ivec2 uImageSize;
        uniform ivec2 uInitialGridSize;
        uniform int uInitialGridMin;
        uniform int uTargetGridMin;
        uniform int uInitialTileStride;
        uniform int uTargetTileStride;
        uniform int uTargetTileSize;
        uniform int uTargetTileShift;
        uniform ivec2 uTargetImageOffset;
        uniform float uInitialScale;
        uniform int uHasGlobalCandidate;

        shared ivec2 sUniqueDisplacements[4];
        shared vec2 sCandidateFlows[4];
        shared int sCandidateSlot[4];
        shared int sUniqueCount;
        shared ivec4 sCost[64];

        ivec2 boundedInitialTile(ivec2 p) {
            return clamp(p, ivec2(0), uInitialGridSize - ivec2(1));
        }

        vec2 candidateFlow(ivec2 p) {
            return texelFetch(uInitialAlignment, boundedInitialTile(p), 0).xy * uInitialScale;
        }

        void main() {
            ivec2 targetTile = ivec2(gl_WorkGroupID.xy);
            int lane = int(gl_LocalInvocationIndex);
            ivec2 targetLogicalTile = targetTile + ivec2(uTargetGridMin);

            if (lane == 0) {
                vec2 targetCenter =
                    (vec2(targetLogicalTile) + vec2(0.5)) * float(uTargetTileStride);
                vec2 initialGrid =
                    targetCenter / (uInitialScale * float(uInitialTileStride)) -
                    vec2(float(uInitialGridMin) + 0.5);

                vec2 nearestPosition = roundEven(initialGrid);
                ivec2 nearest = ivec2(nearestPosition);
                ivec2 nextX = nearest + ivec2(initialGrid.x < nearestPosition.x ? -1 : 1, 0);
                ivec2 nextY = nearest + ivec2(0, initialGrid.y < nearestPosition.y ? -1 : 1);

                vec2 flow0 = candidateFlow(nearest);
                vec2 flow1 = candidateFlow(nextX);
                vec2 flow2 = candidateFlow(nextY);
                vec2 flow3 = uHasGlobalCandidate != 0
                    ? texelFetch(uGlobalCandidateTexture, ivec2(0), 0).xy * uInitialScale
                    : flow0;

                sCandidateFlows[0] = flow0;
                sCandidateFlows[1] = flow1;
                sCandidateFlows[2] = flow2;
                sCandidateFlows[3] = flow3;

                ivec2 disp0 = ivec2(roundEven(flow0));
                ivec2 disp1 = ivec2(roundEven(flow1));
                ivec2 disp2 = ivec2(roundEven(flow2));
                ivec2 disp3 = ivec2(roundEven(flow3));

                int uniqueCount = 1;
                sUniqueDisplacements[0] = disp0;
                sCandidateSlot[0] = 0;

                if (disp1 == disp0) {
                    sCandidateSlot[1] = 0;
                } else {
                    sUniqueDisplacements[uniqueCount] = disp1;
                    sCandidateSlot[1] = uniqueCount;
                    uniqueCount += 1;
                }

                if (disp2 == disp0) {
                    sCandidateSlot[2] = 0;
                } else if (disp2 == disp1) {
                    sCandidateSlot[2] = sCandidateSlot[1];
                } else {
                    sUniqueDisplacements[uniqueCount] = disp2;
                    sCandidateSlot[2] = uniqueCount;
                    uniqueCount += 1;
                }

                if (uHasGlobalCandidate != 0) {
                    if (disp3 == disp0) {
                        sCandidateSlot[3] = 0;
                    } else if (disp3 == disp1) {
                        sCandidateSlot[3] = sCandidateSlot[1];
                    } else if (disp3 == disp2) {
                        sCandidateSlot[3] = sCandidateSlot[2];
                    } else {
                        sUniqueDisplacements[uniqueCount] = disp3;
                        sCandidateSlot[3] = uniqueCount;
                        uniqueCount += 1;
                    }
                } else {
                    sCandidateSlot[3] = 0;
                }
                sUniqueCount = uniqueCount;
            }
            memoryBarrierShared();
            barrier();

            int uniqueCount = sUniqueCount;
            ivec2 disp0 = sUniqueDisplacements[0];
            ivec2 disp1 = sUniqueDisplacements[1];
            ivec2 disp2 = sUniqueDisplacements[2];
            ivec2 disp3 = sUniqueDisplacements[3];
            ivec2 origin = targetLogicalTile * uTargetTileStride - uTargetImageOffset;
            int tileSize = uTargetTileSize;
            int tileShift = uTargetTileShift;
            int tileMask = tileSize - 1;
            int pixelCount = tileSize * tileSize;
            ivec2 maxCoord = uImageSize - ivec2(1);
            ivec4 cost = ivec4(0);

            for (int i = lane; i < pixelCount; i += 64) {
                ivec2 local = tileShift >= 0
                    ? ivec2(i & tileMask, i >> tileShift)
                    : ivec2(i % tileSize, i / tileSize);
                ivec2 p = origin + local;
                int refVal = texelFetch(uReference, clamp(p, ivec2(0), maxCoord), 0).r;
                cost.x += abs(refVal - texelFetch(uCurrent, clamp(p + disp0, ivec2(0), maxCoord), 0).r);
                if (uniqueCount > 1) {
                    cost.y += abs(refVal - texelFetch(uCurrent, clamp(p + disp1, ivec2(0), maxCoord), 0).r);
                }
                if (uniqueCount > 2) {
                    cost.z += abs(refVal - texelFetch(uCurrent, clamp(p + disp2, ivec2(0), maxCoord), 0).r);
                }
                if (uniqueCount > 3) {
                    cost.w += abs(refVal - texelFetch(uCurrent, clamp(p + disp3, ivec2(0), maxCoord), 0).r);
                }
            }

            sCost[lane] = cost;
            memoryBarrierShared();
            barrier();

            for (int stride = 32; stride > 0; stride >>= 1) {
                if (lane < stride) {
                    sCost[lane] += sCost[lane + stride];
                }
                memoryBarrierShared();
                barrier();
            }

            if (lane == 0) {
                vec4 normalizedCosts = vec4(sCost[0]) / float(pixelCount);
                vec2 bestFlow = sCandidateFlows[0];
                float bestCost = normalizedCosts.x;
                float candidateIndex = 0.0;

                float costX = normalizedCosts[sCandidateSlot[1]];
                if (costX < bestCost) {
                    bestFlow = sCandidateFlows[1];
                    bestCost = costX;
                    candidateIndex = 1.0;
                }

                float costY = normalizedCosts[sCandidateSlot[2]];
                if (costY < bestCost) {
                    bestFlow = sCandidateFlows[2];
                    bestCost = costY;
                    candidateIndex = 2.0;
                }

                if (uHasGlobalCandidate != 0) {
                    float globalCost = normalizedCosts[sCandidateSlot[3]];
                    if (globalCost < bestCost) {
                        bestFlow = sCandidateFlows[3];
                        bestCost = globalCost;
                        candidateIndex = 3.0;
                    }
                }
                imageStore(uOutput, targetTile, vec4(bestFlow, bestCost, candidateIndex));
            }
        }
    """.trimIndent()

    /**
     * BlockLucasKanadeHalide (0x3be51e4; normalized dispatch 0x3be5ed8 and unnormalized
     * dispatch 0x3be7aa8). One draw is one generated-kernel iteration. Its input has already
     * been expanded onto this LK grid by UpsampleAlignment. Bilinear weights below are the
     * image-warp S16 Q15 conversion and saturating rounded shift used by the AArch64 worker.
     */
    private val blockLucasKanadeCommon = """
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp isampler2D;
        uniform highp isampler2D uReference;
        uniform highp isampler2D uCurrent;
        uniform sampler2D uProducts0;
        uniform sampler2D uInitialAlignment;
        uniform ivec2 uImageSize;
        uniform ivec2 uGridSize;
        uniform int uTileStride;
        uniform int uTileSize;
        uniform int uNormalize;
        uniform int uHasInitialAlignment;

        int referenceValueAt(ivec2 p) {
            return texelFetch(
                uReference,
                clamp(p, ivec2(0), uImageSize - ivec2(1)),
                0
            ).r;
        }
        float referenceAt(ivec2 p) {
            return float(referenceValueAt(p));
        }
        vec2 gradientAt(ivec2 p) {
            return clamp(
                vec2(
                    referenceAt(p + ivec2(1, 0)) -
                        referenceAt(p - ivec2(1, 0)),
                    referenceAt(p + ivec2(0, 1)) -
                        referenceAt(p - ivec2(0, 1))
                ),
                vec2(-32768.0),
                vec2(32767.0)
            );
        }
        int currentAt(ivec2 p) {
            return texelFetch(
                uCurrent,
                clamp(p, ivec2(0), uImageSize - ivec2(1)),
                0
            ).r;
        }
        int q15Weight(float value) {
            return clamp(int(floor(value * 32768.0)), 0, 32767);
        }
        int roundedShiftRight15(int value) {
            // GLSL integer division truncates toward zero. Spell out floor division so
            // negative accumulators match AArch64 SQRSHRN's signed rounded shift.
            int biased = value + 16384;
            return biased >= 0
                ? biased / 32768
                : -((-biased + 32767) / 32768);
        }
        int warpedCurrentValueAt(vec2 p) {
            vec2 bounded = clamp(
                p,
                vec2(0.0),
                vec2(uImageSize - ivec2(1))
            );
            ivec2 p0 = ivec2(floor(bounded));
            vec2 fraction = fract(bounded);
            int w00 = q15Weight((1.0 - fraction.x) * (1.0 - fraction.y));
            int w10 = q15Weight(fraction.x * (1.0 - fraction.y));
            int w01 = q15Weight((1.0 - fraction.x) * fraction.y);
            int w11 = q15Weight(fraction.x * fraction.y);
            // The non-negative bilinear weights sum to at most 32768, so four
            // S16 products fit Int32. Keeping this integer matches SMULL/SMLAL;
            // Float32 loses low accumulator bits on clipped/high-contrast edges.
            int weighted =
                currentAt(p0) * w00 +
                currentAt(p0 + ivec2(1, 0)) * w10 +
                currentAt(p0 + ivec2(0, 1)) * w01 +
                currentAt(p0 + ivec2(1, 1)) * w11;
            return clamp(roundedShiftRight15(weighted), -32768, 32767);
        }
        float warpedCurrentAt(vec2 p) {
            return float(warpedCurrentValueAt(p));
        }
        vec3 initialAlignmentAt(ivec2 tile) {
            return uHasInitialAlignment != 0
                ? texelFetch(
                    uInitialAlignment,
                    clamp(tile, ivec2(0), uGridSize - ivec2(1)),
                    0
                ).xyz
                : vec3(0.0);
        }
        vec4 solveAlignment(ivec2 tile, vec3 initialAlignment, vec2 target, float count) {
            vec4 products0 = texelFetch(uProducts0, tile, 0);
            float bx = 0.5 * target.x / count;
            float by = 0.5 * target.y / count;
            // det(H) crossed a Float32 texture boundary in the reference pass. Keep +1
            // here: evaluating 1 + xx*yy - xy*xy can turn a rank-one tile into 1/0.
            float inverseDeterminant = 1.0 / (1.0 + products0.w);
            vec2 delta = inverseDeterminant * vec2(
                products0.z * by - products0.y * bx,
                products0.z * bx - products0.x * by
            );
            // BlockLucasKanadeHalide updates XY and carries the incoming candidate
            // cost through unchanged in its third planar channel.
            return vec4(
                initialAlignment.xy + clamp(delta, vec2(-1.0), vec2(1.0)),
                initialAlignment.z,
                0.0
            );
        }
    """.trimIndent()

    val blockLucasKanade = "#version 300 es\n" + blockLucasKanadeCommon + "\n" + """
        out vec4 oAlignment;

        void main() {
            ivec2 tile = ivec2(gl_FragCoord.xy);
            vec3 initialAlignment = initialAlignmentAt(tile);
            vec2 flow = initialAlignment.xy;
            ivec2 origin = (tile + ivec2(1)) * uTileStride;
            float count = float(uTileSize * uTileSize);
            float meanResidual = 0.0;
            if (uNormalize != 0) {
                for (int y = 0; y < 64; ++y) {
                    if (y >= uTileSize) break;
                    for (int x = 0; x < 64; ++x) {
                        if (x >= uTileSize) break;
                        meanResidual += warpedCurrentAt(
                            vec2(origin + ivec2(x, y)) + flow
                        ) - referenceAt(origin + ivec2(x, y));
                    }
                }
                meanResidual /= count;
            }

            vec2 target = vec2(0.0);
            for (int y = 0; y < 64; ++y) {
                if (y >= uTileSize) break;
                for (int x = 0; x < 64; ++x) {
                    if (x >= uTileSize) break;
                    ivec2 p = origin + ivec2(x, y);
                    // Subtract before reduction. Separately accumulating current*gradient
                    // and reference*gradient loses small residuals to Float32 cancellation.
                    float residual = warpedCurrentAt(vec2(p) + flow) -
                        referenceAt(p) - meanResidual;
                    target += residual * gradientAt(p);
                }
            }
            oAlignment = solveAlignment(tile, initialAlignment, target, count);
        }
    """.trimIndent()

    /**
     * Compute form of [blockLucasKanade]: one 128-lane work group solves one tile. Lanes stride
     * the tile's pixels and reduce through shared memory. The normalize mean is an exact Int32
     * sum (|residual| <= 65535 over at most 64x64 pixels), so it equals the serial Float32 sum
     * whenever that sum is exact; the gradient products are a Float32 tree sum, whose rounding
     * differs from the serial fragment order only in the last bits.
     */
    val blockLucasKanadeCompute = "#version 310 es\n" + blockLucasKanadeCommon + "\n" + """
        layout(local_size_x = 128, local_size_y = 1, local_size_z = 1) in;
        layout(rgba32f, binding = 0) writeonly uniform highp image2D uOutput;
        shared int sResidualSum[128];
        shared vec2 sTarget[128];

        void main() {
            ivec2 tile = ivec2(gl_WorkGroupID.xy);
            int lane = int(gl_LocalInvocationIndex);
            vec3 initialAlignment = initialAlignmentAt(tile);
            vec2 flow = initialAlignment.xy;
            ivec2 origin = (tile + ivec2(1)) * uTileStride;
            int pixelCount = uTileSize * uTileSize;

            // Barriers stay outside uNormalize branches; disabled lanes contribute zero.
            int residualSum = 0;
            if (uNormalize != 0) {
                for (int i = lane; i < pixelCount; i += 128) {
                    ivec2 p = origin + ivec2(i % uTileSize, i / uTileSize);
                    residualSum += warpedCurrentValueAt(vec2(p) + flow) - referenceValueAt(p);
                }
            }
            sResidualSum[lane] = residualSum;
            memoryBarrierShared();
            barrier();
            for (int stride = 64; stride > 0; stride >>= 1) {
                if (lane < stride) {
                    sResidualSum[lane] += sResidualSum[lane + stride];
                }
                memoryBarrierShared();
                barrier();
            }
            float count = float(pixelCount);
            float meanResidual = uNormalize != 0 ? float(sResidualSum[0]) / count : 0.0;

            vec2 target = vec2(0.0);
            for (int i = lane; i < pixelCount; i += 128) {
                ivec2 p = origin + ivec2(i % uTileSize, i / uTileSize);
                // Subtract before reduction. Separately accumulating current*gradient
                // and reference*gradient loses small residuals to Float32 cancellation.
                float residual = warpedCurrentAt(vec2(p) + flow) -
                    referenceAt(p) - meanResidual;
                target += residual * gradientAt(p);
            }
            sTarget[lane] = target;
            memoryBarrierShared();
            barrier();
            for (int stride = 64; stride > 0; stride >>= 1) {
                if (lane < stride) {
                    sTarget[lane] += sTarget[lane + stride];
                }
                memoryBarrierShared();
                barrier();
            }
            if (lane == 0) {
                imageStore(uOutput, tile, solveAlignment(tile, initialAlignment, sTarget[0], count));
            }
        }
    """.trimIndent()

    /**
     * ConvertAlignmentHalide (0x362479c) evaluates the 3x3 flow range on the alignment grid.
     * Sabre retains that sparse grid (tile size 1 here); Spatial expands each tile-owned
     * value onto RAW/2. Clamp the center tile before its neighborhood so the grid's halo
     * uses the same complete converted value as nearest sampling of the sparse texture.
     */
    val convertAlignment = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uAlignment;
        uniform ivec2 uGridSize;
        uniform int uAlignmentTileSize;
        uniform int uAlignmentGridMin;
        uniform float uAlignmentScale;
        uniform vec2 uFlowNormalizationSize;
        out vec4 oFlow;
        vec2 flowAtTile(ivec2 tile) {
            return texelFetch(
                uAlignment,
                clamp(tile, ivec2(0), uGridSize - ivec2(1)),
                0
            ).xy * uAlignmentScale;
        }
        void main() {
            ivec2 p = ivec2(gl_FragCoord.xy);
            ivec2 tile = clamp(
                p / uAlignmentTileSize - ivec2(uAlignmentGridMin),
                ivec2(0), uGridSize - ivec2(1)
            );
            vec2 flowPixels = flowAtTile(tile);
            vec2 minimumFlow = vec2(1.0e20);
            vec2 maximumFlow = vec2(-1.0e20);
            for (int y = -1; y <= 1; ++y) {
                for (int x = -1; x <= 1; ++x) {
                    vec2 v = flowAtTile(tile + ivec2(x, y));
                    minimumFlow = min(minimumFlow, v);
                    maximumFlow = max(maximumFlow, v);
                }
            }
            vec2 uvFlow = flowPixels / uFlowNormalizationSize;
            vec2 normalizedRange =
                (maximumFlow - minimumFlow) /
                max(uFlowNormalizationSize, vec2(1.0));
            // ConvertAlignmentHalide stores the Euclidean length of the normalized
            // min/max flow extent. X and Y use their own output dimensions.
            float localFlowVariation = length(normalizedRange);
            oFlow = vec4(uvFlow, localFlowVariation, 0.0);
        }
    """.trimIndent()

    /**
     * V25 UnblockerRaw16Halide (0x36380AC), operating on unpacked native RAW values.
     *
     * The original receives fullres_tile_size=8, scale=1 and offset=0.45. Each output cell
     * therefore covers an 8x8 Bayer-quad / 16x16 full-resolution region. The 128/9 variance
     * factor, four-noise subtraction, sqrt, offset/scale mapping and byte-domain truncation are
     * retained.
     */
    val unblocker = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp usampler2D;
        uniform highp usampler2D uRaw;
        uniform ivec2 uRawSize;
        uniform ivec2 uGridSize;
        uniform ivec2 uTileOffset;
        uniform int uCfaPattern;
        uniform float uBlackLevelGreen;
        uniform float uNoiseQuadratic;
        uniform float uNoiseScale;
        uniform float uNoiseOffset;
        uniform float uOutputScale;
        uniform float uOutputOffset;
        out float oUnblocker;

        uvec2 greensAt(ivec2 q) {
            // Raw16 Unblocker mirrors Bayer quads, repeating the boundary quad.
            ivec2 period = (uRawSize / 2) * 2;
            q = (q % period + period) % period;
            ivec2 p = min(q, period - ivec2(1) - q) * 2;
            uint p00 = texelFetch(uRaw, p, 0).r;
            uint p10 = texelFetch(uRaw, p + ivec2(1, 0), 0).r;
            uint p01 = texelFetch(uRaw, p + ivec2(0, 1), 0).r;
            uint p11 = texelFetch(uRaw, p + ivec2(1), 0).r;
            uvec4 v;
            if (uCfaPattern == 0) v = uvec4(p00, p10, p01, p11);
            else if (uCfaPattern == 1) v = uvec4(p10, p00, p11, p01);
            else if (uCfaPattern == 2) v = uvec4(p01, p11, p00, p10);
            else v = uvec4(p11, p01, p10, p00);
            return v.yz;
        }
        uint averageGreen(ivec2 q) {
            uvec2 g = greensAt(q);
            return (g.x + g.y + 1u) >> 1u;
        }
        uint verticalGreen(ivec2 q) {
            uint outer = (averageGreen(q - ivec2(0, 1)) +
                averageGreen(q + ivec2(0, 1))) >> 1u;
            return (outer + averageGreen(q) + 1u) >> 1u;
        }
        uint blurredGreen(ivec2 q) {
            uint outer = (verticalGreen(q - ivec2(1, 0)) +
                verticalGreen(q + ivec2(1, 0)) + 1u) >> 1u;
            return (outer + verticalGreen(q)) >> 1u;
        }
        // Low/high limbs preserve the original integer moments for RAW16 as well
        // as RAW10. A float sum loses low bits before the variance subtraction.
        uvec2 addWide(uvec2 a, uvec2 b) {
            uint low = a.x + b.x;
            return uvec2(low, a.y + b.y + (low < a.x ? 1u : 0u));
        }
        float roundedVariance(uint sum, uvec2 squareSum, uint countShift) {
            uvec2 numerator = uvec2(
                squareSum.x << countShift,
                (squareSum.y << countShift) | (squareSum.x >> (32u - countShift))
            );
            // sum <= 128 * 65535, so the doubled 16-bit cross product fits U32.
            // Keep this in ES 3.00 without extended-integer built-ins.
            uint lo16 = sum & 65535u;
            uint hi16 = sum >> 16u;
            uint cross = 2u * lo16 * hi16;
            uvec2 squared = addWide(uvec2(lo16 * lo16, hi16 * hi16),
                uvec2(cross << 16u, cross >> 16u));
            numerator = uvec2(
                numerator.x - squared.x,
                numerator.y - squared.y - (numerator.x < squared.x ? 1u : 0u)
            );
            uint divisorShift = countShift * 2u;
            numerator = addWide(numerator, uvec2(1u << (divisorShift - 1u), 0u));
            return float((numerator.x >> divisorShift) |
                (numerator.y << (32u - divisorShift)));
        }
        void main() {
            // The original AOT evaluates one extra cell on every side before its
            // UnblockerBlur pass. uTileOffset is (-1, -1) for that padded domain.
            ivec2 tile = ivec2(gl_FragCoord.xy) + uTileOffset;
            ivec2 origin = tile * 8;
            uint preSum = 0u;
            uvec2 preSquareSum = uvec2(0u);
            uint postSum = 0u;
            uvec2 postSquareSum = uvec2(0u);
            for (int y = 0; y < 8; ++y) {
                for (int x = 0; x < 8; ++x) {
                    ivec2 q = origin + ivec2(x, y);
                    uvec2 g = greensAt(q);
                    uint b = blurredGreen(q);
                    preSum += g.x + g.y;
                    preSquareSum = addWide(preSquareSum, uvec2(g.x * g.x, 0u));
                    preSquareSum = addWide(preSquareSum, uvec2(g.y * g.y, 0u));
                    postSum += b;
                    postSquareSum = addWide(postSquareSum, uvec2(b * b, 0u));
                }
            }
            float preMean = float((preSum + 64u) >> 7u);
            float preVariance = roundedVariance(preSum, preSquareSum, 7u);
            float postVariance = roundedVariance(postSum, postSquareSum, 6u);
            float signal = max(preMean - uBlackLevelGreen, 0.0);
            float predictedNoise =
                (uNoiseQuadratic * signal + uNoiseScale) * signal +
                uNoiseOffset;
            float correctedVariance = max(
                preVariance - 4.0 * predictedNoise,
                0.0
            );
            float denominator = postVariance * (128.0 / 9.0);
            float ratio = denominator > 0.0
                ? correctedVariance / denominator
                : 0.0;
            float mapped = denominator > 0.0
                ? uOutputScale * (sqrt(max(ratio, 0.0)) - uOutputOffset)
                : (correctedVariance > 0.0 ? uOutputScale : 0.0);
            // The AOT converts with fcvtzs before storing U8. Quantize explicitly so the
            // normalized GL_R8 conversion cannot round a boundary upward.
            oUnblocker = floor(clamp(mapped, 0.0, 1.0) * 255.0) / 255.0;
        }
    """.trimIndent()

    /**
     * Compute form of [unblocker]: one 8x8 work group evaluates one 8x8 Bayer-quad tile.
     * Only the two green CFA sites per quad are fetched, the 10x10 averaged-green patch
     * (8x8 interior + 1-quad halo) is cached in shared memory to avoid 20x redundant RAW
     * fetches, and exact 64-bit integer moment sums are reduced in shared memory before
     * lane 0 writes the quantized UNORM8 value to RGBA8.r.
     */
    val unblockerCompute = """
        #version 310 es
        precision highp float;
        precision highp int;
        precision highp usampler2D;

        layout(local_size_x = 8, local_size_y = 8, local_size_z = 1) in;
        layout(rgba8, binding = 0) writeonly uniform highp image2D uOutput;

        uniform highp usampler2D uRaw;
        uniform ivec2 uRawSize;
        uniform ivec2 uGridSize;
        uniform ivec2 uTileOffset;
        uniform int uCfaPattern;
        uniform float uBlackLevelGreen;
        uniform float uNoiseQuadratic;
        uniform float uNoiseScale;
        uniform float uNoiseOffset;
        uniform float uOutputScale;
        uniform float uOutputOffset;

        shared uint sAvgGreen[100];
        shared uint sPreSum[64];
        shared uvec2 sPreSq[64];
        shared uint sPostSum[64];
        shared uvec2 sPostSq[64];

        int mirrorQuadAxis(int v, int halfSize) {
            if (v >= 0 && v < halfSize) return v;
            int period = halfSize * 2;
            v = v < 0 ? v + period : v;
            if (v < 0 || v >= period) v = (v % period + period) % period;
            return min(v, period - 1 - v);
        }

        uvec2 greensAtMirrored(ivec2 q, ivec2 halfSize, ivec2 gOff0, ivec2 gOff1) {
            ivec2 p = ivec2(
                mirrorQuadAxis(q.x, halfSize.x),
                mirrorQuadAxis(q.y, halfSize.y)
            ) * 2;
            return uvec2(
                texelFetch(uRaw, p + gOff0, 0).r,
                texelFetch(uRaw, p + gOff1, 0).r
            );
        }

        uint verticalAt(int sx, int sy) {
            uint outer = (sAvgGreen[(sy - 1) * 10 + sx] + sAvgGreen[(sy + 1) * 10 + sx]) >> 1u;
            return (outer + sAvgGreen[sy * 10 + sx] + 1u) >> 1u;
        }

        uvec2 addWide(uvec2 a, uvec2 b) {
            uint low = a.x + b.x;
            return uvec2(low, a.y + b.y + (low < a.x ? 1u : 0u));
        }

        float roundedVariance(uint sum, uvec2 squareSum, uint countShift) {
            uvec2 numerator = uvec2(
                squareSum.x << countShift,
                (squareSum.y << countShift) | (squareSum.x >> (32u - countShift))
            );
            uint lo16 = sum & 65535u;
            uint hi16 = sum >> 16u;
            uint cross = 2u * lo16 * hi16;
            uvec2 squared = addWide(
                uvec2(lo16 * lo16, hi16 * hi16),
                uvec2(cross << 16u, cross >> 16u)
            );
            numerator = uvec2(
                numerator.x - squared.x,
                numerator.y - squared.y - (numerator.x < squared.x ? 1u : 0u)
            );
            uint divisorShift = countShift * 2u;
            numerator = addWide(numerator, uvec2(1u << (divisorShift - 1u), 0u));
            return float((numerator.x >> divisorShift) |
                (numerator.y << (32u - divisorShift)));
        }

        void main() {
            ivec2 outCoord = ivec2(gl_WorkGroupID.xy);
            ivec2 origin = (outCoord + uTileOffset) * 8;
            int lx = int(gl_LocalInvocationID.x);
            int ly = int(gl_LocalInvocationID.y);
            int lane = ly * 8 + lx;

            ivec2 halfSize = uRawSize >> 1;
            bool diag0 = (uCfaPattern == 0 || uCfaPattern == 3);
            ivec2 gOff0 = diag0 ? ivec2(1, 0) : ivec2(0, 0);
            ivec2 gOff1 = diag0 ? ivec2(0, 1) : ivec2(1, 1);

            bool interior = (origin.x >= 1 && origin.y >= 1 &&
                origin.x + 8 < halfSize.x && origin.y + 8 < halfSize.y);

            uvec2 g;
            if (interior) {
                ivec2 p = (origin + ivec2(lx, ly)) * 2;
                g = uvec2(
                    texelFetch(uRaw, p + gOff0, 0).r,
                    texelFetch(uRaw, p + gOff1, 0).r
                );
                sAvgGreen[(ly + 1) * 10 + (lx + 1)] = (g.x + g.y + 1u) >> 1u;
                if (lane < 36) {
                    int hx;
                    int hy;
                    if (lane < 10) { hx = lane; hy = 0; }
                    else if (lane < 20) { hx = lane - 10; hy = 9; }
                    else if (lane < 28) { hx = 0; hy = lane - 19; }
                    else { hx = 9; hy = lane - 27; }
                    ivec2 hp = (origin + ivec2(hx - 1, hy - 1)) * 2;
                    uint h0 = texelFetch(uRaw, hp + gOff0, 0).r;
                    uint h1 = texelFetch(uRaw, hp + gOff1, 0).r;
                    sAvgGreen[hy * 10 + hx] = (h0 + h1 + 1u) >> 1u;
                }
            } else {
                g = greensAtMirrored(origin + ivec2(lx, ly), halfSize, gOff0, gOff1);
                sAvgGreen[(ly + 1) * 10 + (lx + 1)] = (g.x + g.y + 1u) >> 1u;
                if (lane < 36) {
                    int hx;
                    int hy;
                    if (lane < 10) { hx = lane; hy = 0; }
                    else if (lane < 20) { hx = lane - 10; hy = 9; }
                    else if (lane < 28) { hx = 0; hy = lane - 19; }
                    else { hx = 9; hy = lane - 27; }
                    uvec2 hg = greensAtMirrored(
                        origin + ivec2(hx - 1, hy - 1), halfSize, gOff0, gOff1
                    );
                    sAvgGreen[hy * 10 + hx] = (hg.x + hg.y + 1u) >> 1u;
                }
            }

            memoryBarrierShared();
            barrier();

            int sx = lx + 1;
            int sy = ly + 1;
            uint vL = verticalAt(sx - 1, sy);
            uint vC = verticalAt(sx, sy);
            uint vR = verticalAt(sx + 1, sy);
            uint b = (((vL + vR + 1u) >> 1u) + vC) >> 1u;

            sPreSum[lane] = g.x + g.y;
            sPreSq[lane] = addWide(uvec2(g.x * g.x, 0u), uvec2(g.y * g.y, 0u));
            sPostSum[lane] = b;
            sPostSq[lane] = uvec2(b * b, 0u);

            memoryBarrierShared();
            barrier();

            for (int stride = 32; stride > 0; stride >>= 1) {
                if (lane < stride) {
                    sPreSum[lane] += sPreSum[lane + stride];
                    sPreSq[lane] = addWide(sPreSq[lane], sPreSq[lane + stride]);
                    sPostSum[lane] += sPostSum[lane + stride];
                    sPostSq[lane] = addWide(sPostSq[lane], sPostSq[lane + stride]);
                }
                memoryBarrierShared();
                barrier();
            }

            if (lane == 0) {
                float preMean = float((sPreSum[0] + 64u) >> 7u);
                float preVariance = roundedVariance(sPreSum[0], sPreSq[0], 7u);
                float postVariance = roundedVariance(sPostSum[0], sPostSq[0], 6u);
                float signal = max(preMean - uBlackLevelGreen, 0.0);
                float predictedNoise =
                    (uNoiseQuadratic * signal + uNoiseScale) * signal +
                    uNoiseOffset;
                float correctedVariance = max(
                    preVariance - 4.0 * predictedNoise,
                    0.0
                );
                float denominator = postVariance * (128.0 / 9.0);
                float ratio = denominator > 0.0
                    ? correctedVariance / denominator
                    : 0.0;
                float mapped = denominator > 0.0
                    ? uOutputScale * (sqrt(max(ratio, 0.0)) - uOutputOffset)
                    : (correctedVariance > 0.0 ? uOutputScale : 0.0);
                float quantized = floor(clamp(mapped, 0.0, 1.0) * 255.0) / 255.0;
                imageStore(uOutput, outCoord, vec4(quantized, 0.0, 0.0, 1.0));
            }
        }
    """.trimIndent()

    /**
     * Final UnblockerBlur stage used by both the ordinary three-stage path and the
     * direct UnblockerRaw10Halide path. The AOT implements this as U8 NEON halving
     * adds, so retain its intermediate floor/ceil rounding rather than replacing it
     * with a floating-point Gaussian sample.
     */
    val unblockerBlur = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uPreBlur;
        out float oUnblocker;

        int valueAt(ivec2 p) {
            return int(floor(texelFetch(uPreBlur, p, 0).r * 255.0 + 0.5));
        }
        int halvingAdd(int a, int b) {
            return (a + b) >> 1;
        }
        int roundedHalvingAdd(int a, int b) {
            return (a + b + 1) >> 1;
        }
        void main() {
            // The output cell (x,y) is centered at (x+1,y+1) in the padded map.
            ivec2 p = ivec2(gl_FragCoord.xy);
            int topLeft = valueAt(p + ivec2(0, 0));
            int top = valueAt(p + ivec2(1, 0));
            int topRight = valueAt(p + ivec2(2, 0));
            int left = valueAt(p + ivec2(0, 1));
            int center = valueAt(p + ivec2(1, 1));
            int right = valueAt(p + ivec2(2, 1));
            int bottomLeft = valueAt(p + ivec2(0, 2));
            int bottom = valueAt(p + ivec2(1, 2));
            int bottomRight = valueAt(p + ivec2(2, 2));

            int leftPair = halvingAdd(topLeft, bottomLeft);
            int rightPair = halvingAdd(topRight, bottomRight);
            int leftColumn = roundedHalvingAdd(leftPair, left);
            int rightColumn = roundedHalvingAdd(rightPair, right);
            int outerColumns = roundedHalvingAdd(leftColumn, rightColumn);
            int middlePair = halvingAdd(top, bottom);
            int middleColumn = roundedHalvingAdd(middlePair, center);
            int filtered = halvingAdd(outerColumns, middleColumn);
            oUnblocker = float(filtered) / 255.0;
        }
    """.trimIndent()
}
