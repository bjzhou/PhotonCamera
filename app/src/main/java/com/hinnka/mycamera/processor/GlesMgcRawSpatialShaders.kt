package com.hinnka.mycamera.processor

/**
 * GLES stages for the MGC-compatible Spatial RAW pipeline.
 *
 * The guide, rejection, dilation and merge equations below retain the embedded GLSL equations and
 * constants. The original program first extracts RAW16 into a half-resolution Bayer texture.
 * Photon reads R16UI directly; the RGB branch reconstructs jointly from native CFA observations.
 * Float samplers (including helper parameters) must remain highp: the CPU/Halide alignment
 * products are Float32, and normalized flow/noise samples cannot use the default lowp precision.
 */
internal object GlesMgcRawSpatialShaders {
    val guide get() = GlesMgcFusionSharedShaders.guide

    /**
     * Precomputes the edge-directed green value at native R/B sites for one RAW tile region.
     * MergeRgb consumes this compact guide instead of repeating eight neighboring RAW fetches
     * for every chroma observation at every super-resolution output sample.
     */
    val rgbChromaGuide = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp usampler2D;
        uniform highp usampler2D uRaw;
        uniform ivec2 uRawSize;
        uniform ivec2 uRawTextureOrigin;
        uniform ivec2 uRegionOrigin;
        uniform ivec2 uRegionSize;
        uniform vec4 uGains;
        uniform vec4 uBlackLevelsTimesGains;
        uniform int uCfaPattern;
        out float oGreen;

        int canonicalChannel(ivec2 p) {
            int phase = ((p.y & 1) << 1) + (p.x & 1);
            if (uCfaPattern == 0) return phase;
            if (uCfaPattern == 1) {
                if (phase == 0) return 1;
                if (phase == 1) return 0;
                if (phase == 2) return 3;
                return 2;
            }
            if (uCfaPattern == 2) {
                if (phase == 0) return 2;
                if (phase == 1) return 3;
                if (phase == 2) return 0;
                return 1;
            }
            if (phase == 0) return 3;
            if (phase == 1) return 2;
            if (phase == 2) return 1;
            return 0;
        }

        int clampRawCoordinateToPhase(int coordinate, int extent) {
            int phase = coordinate & 1;
            if (phase >= extent) return extent - 1;
            int last = phase + 2 * ((extent - 1 - phase) / 2);
            return clamp(coordinate, phase, last);
        }

        ivec2 clampRawPixelToPhase(ivec2 p) {
            return ivec2(
                clampRawCoordinateToPhase(p.x, uRawSize.x),
                clampRawCoordinateToPhase(p.y, uRawSize.y)
            );
        }

        float gainedRaw(ivec2 globalPixel) {
            int channel = canonicalChannel(globalPixel);
            globalPixel = clampRawPixelToPhase(globalPixel);
            return float(texelFetch(uRaw, globalPixel - uRawTextureOrigin, 0).r) *
                uGains[channel] +
                uBlackLevelsTimesGains[channel];
        }

        float greenAtNonGreen(ivec2 p, float center) {
            float gL = gainedRaw(p + ivec2(-1, 0));
            float gR = gainedRaw(p + ivec2(1, 0));
            float gU = gainedRaw(p + ivec2(0, -1));
            float gD = gainedRaw(p + ivec2(0, 1));
            float cL2 = gainedRaw(p + ivec2(-2, 0));
            float cR2 = gainedRaw(p + ivec2(2, 0));
            float cU2 = gainedRaw(p + ivec2(0, -2));
            float cD2 = gainedRaw(p + ivec2(0, 2));
            float horizontalLinear = 0.5 * (gL + gR);
            float verticalLinear = 0.5 * (gU + gD);
            float horizontalCorrection = clamp(
                0.25 * (2.0 * center - cL2 - cR2),
                -0.5 * abs(gL - gR),
                0.5 * abs(gL - gR)
            );
            float verticalCorrection = clamp(
                0.25 * (2.0 * center - cU2 - cD2),
                -0.5 * abs(gU - gD),
                0.5 * abs(gU - gD)
            );
            float horizontal = horizontalLinear + horizontalCorrection;
            float vertical = verticalLinear + verticalCorrection;
            float gradientH = abs(gL - gR) + abs(2.0 * center - cL2 - cR2);
            float gradientV = abs(gU - gD) + abs(2.0 * center - cU2 - cD2);
            float blendH = gradientV / max(gradientH + gradientV, 1.0e-7);
            float green = mix(vertical, horizontal, blendH);
            float nativeMinimum = min(min(gL, gR), min(gU, gD));
            float nativeMaximum = max(max(gL, gR), max(gU, gD));
            return clamp(green, nativeMinimum, nativeMaximum);
        }

        void main() {
            ivec2 local = ivec2(gl_FragCoord.xy);
            if (any(greaterThanEqual(local, uRegionSize))) {
                oGreen = 0.0;
                return;
            }
            ivec2 globalPixel = local + uRegionOrigin;
            float center = gainedRaw(globalPixel);
            int channel = canonicalChannel(globalPixel);
            oGreen = channel == 1 || channel == 2
                ? center
                : greenAtNonGreen(globalPixel, center);
        }
    """.trimIndent()

    /**
     * Structure-adaptive Spatial RGB precision matrix recovered with MergeRgbRaw.
     *
     * MGC originally emitted this beside the guide. It is kept as an independent draw here so the
     * corrected Bayer guide/rejection transport remains byte-for-byte isolated from RGB output.
     */
    val covariance = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp usampler2D;
        uniform highp usampler2D uRaw;
        uniform sampler2D uNoiseEstimates;
        uniform ivec2 uRawSize;
        uniform ivec2 uGuideSize;
        uniform int uCfaPattern;
        uniform vec4 uGains;
        uniform vec4 uBlackLevelsTimesGains;
        uniform vec4 uNoiseTextureScaleBias;
        uniform vec4 uCovarianceParameters1;
        uniform vec4 uCovarianceParameters2;
        uniform vec4 uCovRangeRgFactors;
        uniform vec2 uCovRangeBFactor;
        out vec4 oCovariance;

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

        void accumulateGradient(float dx, float dy, inout vec4 tensor) {
            tensor += vec4(dx * dx, dy * dy, dx * dy, 0.0);
        }

        vec4 structureTensor(float green0[9], float green1[9]) {
            vec4 tensor = vec4(0.0);
            for (int y = 0; y < 2; ++y) {
                for (int x = 0; x < 2; ++x) {
                    float g00 = green0[y * 3 + x];
                    float g01 = green0[y * 3 + x + 1];
                    float g10 = green1[y * 3 + x];
                    float g11 = green1[y * 3 + x + 1];
                    float g20 = green0[(y + 1) * 3 + x];
                    float g21 = green0[(y + 1) * 3 + x + 1];
                    float g30 = green1[(y + 1) * 3 + x];
                    float g31 = green1[(y + 1) * 3 + x + 1];
                    float bdx;
                    float bdy;
                    float rdx;
                    float rdy;
                    if (uCfaPattern == 1 || uCfaPattern == 2) {
                        bdx = 0.5 * ((g11 - g01) + (g21 - g10));
                        bdy = 0.5 * ((g01 - g10) + (g11 - g21));
                        rdx = 0.5 * ((g21 - g10) + (g30 - g20));
                        rdy = 0.5 * ((g21 - g30) + (g10 - g20));
                    } else {
                        bdx = 0.5 * ((g11 - g00) + (g20 - g10));
                        bdy = 0.5 * ((g00 - g10) + (g11 - g20));
                        rdx = 0.5 * ((g21 - g11) + (g31 - g20));
                        rdy = 0.5 * ((g21 - g31) + (g11 - g20));
                    }
                    accumulateGradient(bdx, bdy, tensor);
                    accumulateGradient(rdx, rdy, tensor);
                    accumulateGradient(0.5 * (g21 - g00), 0.5 * (g01 - g20), tensor);
                    accumulateGradient(0.5 * (g31 - g10), 0.5 * (g11 - g30), tensor);
                }
            }
            tensor /= 16.0;
            tensor.w = 0.75;
            float c0 = 0.5 * (tensor.x + tensor.y);
            float c1 = 0.5 * (tensor.y - tensor.x);
            return vec4(c0 + tensor.z, c0 - tensor.z, c1, tensor.w);
        }

        vec3 constructCovariance(vec4 tensor, float greenVariance, float greenNoise) {
            float trace = tensor.x + tensor.y;
            float difference = tensor.x - tensor.y;
            float discriminant = sqrt(max(
                difference * difference + 4.0 * tensor.z * tensor.z,
                0.0
            ));
            float eigenvalue1 = 0.5 * (trace + discriminant);
            float eigenvalue2 = 0.5 * (trace - discriminant);
            vec2 eigenvector1 = vec2(1.0, 0.0);
            if (abs(tensor.z) > 0.0001) {
                eigenvector1 = normalize(vec2(tensor.z, eigenvalue1 - tensor.x)) *
                    -sign(tensor.z);
            } else if (tensor.x < tensor.y) {
                eigenvector1 = vec2(0.0, 1.0);
            }
            vec2 eigenvector2 = vec2(-eigenvector1.y, eigenvector1.x);
            float singularValue1 = sqrt(max(eigenvalue1, 0.0));
            float singularValue2 = sqrt(max(eigenvalue2, 0.0));
            float correction = tensor.w * greenNoise;
            eigenvalue1 *= eigenvalue1 / max(eigenvalue1 + correction, 1.0e-8);
            float strength = sqrt(max(eigenvalue1, 0.0));
            float coherence = (singularValue1 - singularValue2) /
                (singularValue1 + singularValue2 + 1.0e-6);
            float correctedGreenStdDev = sqrt(
                greenVariance * greenVariance / max(greenVariance + greenNoise, 1.0e-8)
            );
            float dominantFeature = max(strength, correctedGreenStdDev) -
                uCovarianceParameters1.z;
            float blur = clamp(
                1.0 - dominantFeature * uCovarianceParameters2.y,
                0.0,
                1.0
            );
            float anisotropicShrinking = mix(
                uCovarianceParameters1.w,
                uCovarianceParameters1.x,
                min(coherence, strength * 5.0)
            );
            float precision1 = mix(
                anisotropicShrinking,
                uCovarianceParameters2.x,
                blur
            );
            float precision2 = mix(
                mix(uCovarianceParameters1.w, uCovarianceParameters1.y, coherence),
                uCovarianceParameters2.x,
                blur
            );
            mat2 rotation = mat2(eigenvector1, eigenvector2);
            mat2 covariance = transpose(rotation) * mat2(
                precision1 * precision1, 0.0,
                0.0, precision2 * precision2
            ) * rotation;
            return vec3(covariance[0].x, covariance[1].y, covariance[0].y);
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
            float green0[9];
            float green1[9];
            float greenSum = 0.0;
            float greenSquareSum = 0.0;
            vec3 averageRgb = vec3(0.0);
            for (int y = -1; y <= 1; ++y) {
                for (int x = -1; x <= 1; ++x) {
                    vec4 rggb = rawQuad(center + ivec2(x, y));
                    int index = (y + 1) * 3 + x + 1;
                    if (uCfaPattern == 2 || uCfaPattern == 3) {
                        green0[index] = rggb.z;
                        green1[index] = rggb.y;
                    } else {
                        green0[index] = rggb.y;
                        green1[index] = rggb.z;
                    }
                    float wx = x == 0 ? 0.5 : 0.25;
                    float wy = y == 0 ? 0.5 : 0.25;
                    averageRgb += vec3(rggb.x, 0.5 * (rggb.y + rggb.z), rggb.w) * wx * wy;
                    greenSum += rggb.y + rggb.z;
                    greenSquareSum += rggb.y * rggb.y + rggb.z * rggb.z;
                }
            }
            float greenMean = greenSum / 18.0;
            float greenVariance = max(0.0, greenSquareSum / 18.0 - greenMean * greenMean);
            float averageLuma = dot(averageRgb, vec3(0.25, 0.5, 0.25));
            vec2 noiseUv = vec2(averageLuma, 1.0) * uNoiseTextureScaleBias.xy +
                uNoiseTextureScaleBias.zw;
            float greenNoise = 2.0 * texture(uNoiseEstimates, noiseUv).y;
            vec3 covariance = constructCovariance(
                structureTensor(green0, green1),
                greenVariance,
                greenNoise
            );
            vec2 packedRg = clamp(
                covariance.xy * uCovRangeRgFactors.yw + uCovRangeRgFactors.xz,
                0.0,
                1.0
            );
            float packedB = clamp(
                covariance.z * uCovRangeBFactor.y + uCovRangeBFactor.x,
                0.0,
                1.0
            );
            oCovariance = vec4(packedRg, packedB, 0.0);
        }
    """.trimIndent()

    val rejection = rejectionWithFlowSource("""
        uniform sampler2D uFlow;
        uniform vec4 uFlowScaleOffset;
        vec4 rejectionFlow(vec2 uv) {
            return texture(uFlow, uv * uFlowScaleOffset.xy + uFlowScaleOffset.zw);
        }
    """.trimIndent(), usePaddedFrameBorder = true)

    /** Share rejection equations while allowing the caller to supply dense or tiled flow. */
    fun rejectionWithFlowSource(
        flowSource: String,
        usePaddedFrameBorder: Boolean = false,
    ) = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uBaseGuide;
        uniform sampler2D uAltGuide;
        uniform sampler2D uUnblocker;
        uniform sampler2D uNoiseEstimates;
        uniform ivec2 uGuideSize;
        uniform ivec2 uRejectionSize;
        ${if (usePaddedFrameBorder) "uniform vec4 uFrameBorderPadded;" else ""}
        uniform vec2 uUnblockerScale;
        uniform vec4 uNoiseTextureScaleBias;
        uniform vec2 uColorDifferenceMultiplier;
        uniform float uUnblockerReductionThreshold;
        uniform float uExtraMotionRobustnessBoost;
        uniform float uMotionRobustnessBoostVarianceThreshold;
        uniform float uExtraMotionRobustnessMotionThreshold;
        layout(location = 0) out float oReverseWeight;
        layout(location = 1) out float oPixelDifference;

        $flowSource

        vec2 mirrorUv(vec2 uv) {
            ${if (usePaddedFrameBorder) """
            if (uv.x <= uFrameBorderPadded.x) {
                uv.x = 2.0 * uFrameBorderPadded.x - uv.x;
            }
            if (uv.y <= uFrameBorderPadded.y) {
                uv.y = 2.0 * uFrameBorderPadded.y - uv.y;
            }
            if (uv.x > uFrameBorderPadded.z) {
                uv.x = 2.0 * uFrameBorderPadded.z - uv.x;
            }
            if (uv.y > uFrameBorderPadded.w) {
                uv.y = 2.0 * uFrameBorderPadded.w - uv.y;
            }
            return uv;
            """.trimIndent().prependIndent("            ") else """
            uv = mod(uv, 2.0);
            return mix(uv, 2.0 - uv, greaterThan(uv, vec2(1.0)));
            """.trimIndent().prependIndent("            ")}
        }

        vec4 sampleBiquadraticAbsolute(sampler2D image, vec2 uv) {
            vec2 texelSize = 1.0 / vec2(uGuideSize);
            vec2 fractionalOffset = fract(uv * vec2(uGuideSize));
            vec2 c = fractionalOffset * fractionalOffset -
                fractionalOffset + 0.5;
            vec2 w0 = uv - c * texelSize;
            vec2 w1 = uv + c * texelSize;
            vec4 samples =
                abs(texture(image, vec2(w0.x, w0.y))) +
                abs(texture(image, vec2(w0.x, w1.y))) +
                abs(texture(image, vec2(w1.x, w1.y))) +
                abs(texture(image, vec2(w1.x, w0.y)));
            samples.w /= 1024.0;
            return samples * 0.25;
        }

        void main() {
            // V25 requires GenerateRejectionTexture and GuideImage to share the RAW/2
            // Bayer-quad domain.
            vec2 uv = gl_FragCoord.xy / vec2(uRejectionSize);
            vec4 flow = rejectionFlow(uv);
            vec2 warpedUv = mirrorUv(uv + flow.xy);
            float unblocker = texture(uUnblocker, uv * uUnblockerScale).r;
            if (flow.z < uUnblockerReductionThreshold) unblocker = 0.0;
            bool motionPrior = flow.z > uExtraMotionRobustnessMotionThreshold;
            // MGC Spatial enables FILTER_BASE_GUIDE: both frames need the same
            // biquadratic lookup. Read the green-only flag before filtering; the
            // helper takes abs per lookup and already divides stored variance by 1024.
            bool greenOnly = texture(uBaseGuide, uv).w < 0.0;
            vec4 reference = sampleBiquadraticAbsolute(uBaseGuide, uv);
            vec4 current = sampleBiquadraticAbsolute(uAltGuide, warpedUv);
            float luma = greenOnly
                ? reference.y
                : dot(reference.rgb, vec3(1.0 / 3.0));
            vec2 referenceNoiseUv =
                vec2(luma, 0.0) * uNoiseTextureScaleBias.xy +
                uNoiseTextureScaleBias.zw;
            vec2 currentNoiseUv =
                vec2(luma, 1.0) * uNoiseTextureScaleBias.xy +
                uNoiseTextureScaleBias.zw;
            vec3 referenceNoise =
                texture(uNoiseEstimates, referenceNoiseUv).xyz;
            vec3 currentNoise =
                texture(uNoiseEstimates, currentNoiseUv).xyz;
            float filterVarianceScale = greenOnly ? 0.25 : 0.0976597;
            referenceNoise *= filterVarianceScale;
            currentNoise *= filterVarianceScale;
            reference.w *= filterVarianceScale;
            current.w *= filterVarianceScale;
            float pixelVariance = min(reference.w, current.w);
            float minimumVariance = greenOnly
                ? referenceNoise.y
                : dot(referenceNoise, vec3(1.0 / 3.0));
            float robustnessBoost = 1.0;
            if (reference.w >
                    uMotionRobustnessBoostVarianceThreshold * minimumVariance &&
                motionPrior) {
                robustnessBoost = uExtraMotionRobustnessBoost;
            }
            pixelVariance *= 2.0;
            // Noise estimates are transported through RGBA16F and can quantize to zero at the
            // dark end. Keep the recovered equations defined without changing any positive
            // estimate.
            vec3 combinedNoise = max(
                referenceNoise + currentNoise,
                vec3(1.0e-8)
            );
            vec3 difference = current.rgb - reference.rgb;
            vec3 differenceSquared = max(
                difference * difference - combinedNoise,
                vec3(0.0)
            );
            vec3 variance = max(vec3(pixelVariance), combinedNoise);
            vec3 pixelDistanceSquared = differenceSquared / combinedNoise;
            differenceSquared /= variance;
            float distance = greenOnly
                ? uColorDifferenceMultiplier.y * differenceSquared.y
                : uColorDifferenceMultiplier.x *
                    dot(differenceSquared, vec3(1.0 / 3.0));
            float pixelDistance = greenOnly
                ? uColorDifferenceMultiplier.y * pixelDistanceSquared.y
                : uColorDifferenceMultiplier.x *
                    dot(pixelDistanceSquared, vec3(1.0 / 3.0));
            float pixelDifference = exp2(min(-pixelDistance, 0.0));
            distance *= robustnessBoost;
            float frameWeight = exp2(min(-distance, 0.0));
            float weight = min(1.0 - unblocker, frameWeight);
            oReverseWeight = 1.0 - weight;
            oPixelDifference = pixelDifference;
        }
    """.trimIndent().trimStart()

    /** Applies AdjustRejectionWeights' signal-invariant scale to RAW/4 acceptance. */
    val rejectionAcceptance = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uAcceptance;
        uniform ivec2 uSize;
        uniform float uFrameScale;
        out float oAcceptance;
        void main() {
            ivec2 p = clamp(
                ivec2(gl_FragCoord.xy),
                ivec2(0),
                uSize - ivec2(1)
            );
            float acceptance = texelFetch(uAcceptance, p, 0).r;
            // AdjustRejectionWeightsHalide never raises the original rejection acceptance.
            // Its signal-invariant branch divides special-exposure frames by the shadow-
            // variance ratio. Same-exposure frames reach this shader with an identity scale.
            oAcceptance = acceptance / max(uFrameScale, 1.0);
        }
    """.trimIndent()

    /**
     * Rejection::Downsample2x. GenerateRejectionTextureCpu applies this to pixel-difference
     * immediately after DilateMask has moved the rejection result onto the merge-weight grid.
     */
    val rejectionPixelDifferenceDownsample = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uInput;
        uniform ivec2 uInputSize;
        out float oPixelDifference;
        float valueAt(ivec2 p) {
            return texelFetch(
                uInput,
                clamp(p, ivec2(0), uInputSize - ivec2(1)),
                0
            ).r;
        }
        void main() {
            ivec2 source = ivec2(gl_FragCoord.xy) * 2;
            oPixelDifference = 0.25 * (
                valueAt(source) +
                valueAt(source + ivec2(1, 0)) +
                valueAt(source + ivec2(0, 1)) +
                valueAt(source + ivec2(1, 1))
            );
        }
    """.trimIndent()

    /**
     * ClippedGaussianBlurHalide (0x387cd28), recovered from the AOT workers and verified against
     * the original function with constant, impulse, step and asymmetric synthetic inputs.
     *
     * filtered_a_x = min(input, GaussianX(input))
     * output = min(filtered_a_x, GaussianY(filtered_a_x))
     *
     * MGC keeps the horizontal intermediate in Float32 and quantizes only the final result to U8.
     */
    val clippedGaussianHorizontal = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uInput;
        uniform ivec2 uSize;
        uniform float uKernel[20];
        out float oFiltered;
        float valueAt(ivec2 p) {
            return texelFetch(
                uInput,
                clamp(p, ivec2(0), uSize - ivec2(1)),
                0
            ).r;
        }
        void main() {
            ivec2 p = ivec2(gl_FragCoord.xy);
            float filtered = 0.0;
            for (int tap = 0; tap < 20; ++tap) {
                filtered += uKernel[tap] *
                    valueAt(p + ivec2(tap - 9, 0));
            }
            oFiltered = min(valueAt(p), filtered);
        }
    """.trimIndent()

    val clippedGaussianVertical = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uInput;
        uniform ivec2 uSize;
        uniform float uKernel[20];
        out float oFiltered;
        float valueAt(ivec2 p) {
            return texelFetch(
                uInput,
                clamp(p, ivec2(0), uSize - ivec2(1)),
                0
            ).r;
        }
        void main() {
            ivec2 p = ivec2(gl_FragCoord.xy);
            float filtered = 0.0;
            for (int tap = 0; tap < 20; ++tap) {
                filtered += uKernel[tap] *
                    valueAt(p + ivec2(0, tap - 9));
            }
            oFiltered = round(
                255.0 * clamp(min(valueAt(p), filtered), 0.0, 1.0)
            ) / 255.0;
        }
    """.trimIndent()

    /**
     * SabreProcessor's FilterRejectionMap uses S16/U8 BoxDownsample before the Halide
     * bilateral filter. Both sums round once to integers, including repeated edge samples
     * in a partial 4x4 block. The OpenCL path's fractional averages are a different contract.
     */
    val rejectionFilterDownsample = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp isampler2D;
        uniform highp isampler2D uBaseLuma;
        uniform sampler2D uRejection;
        uniform ivec2 uInputSize;
        layout(location = 0) out float oLuma;
        layout(location = 1) out float oRejection;

        void main() {
            ivec2 origin = ivec2(gl_FragCoord.xy) * 4;
            int luma = 0;
            int rejection = 0;
            for (int y = 0; y < 4; ++y) {
                for (int x = 0; x < 4; ++x) {
                    ivec2 p = min(origin + ivec2(x, y), uInputSize - ivec2(1));
                    luma += texelFetch(uBaseLuma, p, 0).r;
                    rejection += int(floor(texelFetch(uRejection, p, 0).r * 255.0 + 0.5));
                }
            }
            oLuma = float((luma + 8) >> 4) / 16383.0;
            oRejection = float((rejection + 8) >> 4) / 255.0;
        }
    """.trimIndent()

    /**
     * RejectionMapFilterHalide (38B13E0). Compare quantized weights directly, without
     * OpenCL's one-code tolerance, and retain the native round-to-even U8 output.
     */
    val rejectionFilter = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uLuma;
        uniform sampler2D uRejection;
        uniform ivec2 uSize;
        uniform int uRadius;
        uniform float uSigmaSpatial;
        uniform float uColorSigma;
        uniform float uColorSigmaBoost;
        uniform int uClipRejection;
        out float oFilteredRejection;

        float bilateralWeight(float residual, float sigma) {
            float widthSquared = sigma * sigma * 5.0;
            float squaredDistance = residual * residual;
            float distance = 1.0 - squaredDistance / widthSquared;
            return squaredDistance <= widthSquared
                ? distance * distance
                : 0.0;
        }

        float spatialWeight(float radius) {
            return exp(
                -(radius * radius) /
                    (2.0 * uSigmaSpatial * uSigmaSpatial)
            );
        }

        float valueAt(sampler2D image, ivec2 p) {
            return texelFetch(
                image,
                clamp(p, ivec2(0), uSize - ivec2(1)),
                0
            ).r;
        }

        void main() {
            ivec2 p = ivec2(gl_FragCoord.xy);
            float centerLuma = valueAt(uLuma, p);
            float centerRejection = valueAt(uRejection, p);
            int spatialRadius = min(uRadius, 3 * int(uSigmaSpatial));
            float weightedRejection = 0.0;
            float weightSum = 0.0;
            for (int dy = -3; dy <= 3; ++dy) {
                if (abs(dy) > spatialRadius) continue;
                float spatialWeightY = spatialWeight(float(dy));
                for (int dx = -3; dx <= 3; ++dx) {
                    if (abs(dx) > spatialRadius) continue;
                    ivec2 q = p + ivec2(dx, dy);
                    float deltaLuma = valueAt(uLuma, q);
                    float deltaRejection = valueAt(uRejection, q);
                    float sigma = centerRejection < deltaRejection
                        ? uColorSigma
                        : uColorSigma * (
                            uClipRejection != 0 ? uColorSigmaBoost : 1.0
                        );
                    float weight = bilateralWeight(
                        abs(deltaLuma - centerLuma),
                        sigma
                    );
                    weight *= spatialWeight(float(dx)) * spatialWeightY;
                    float value = uClipRejection != 0
                        ? min(deltaRejection, centerRejection)
                        : deltaRejection;
                    weightedRejection += weight * value;
                    weightSum += weight;
                }
            }
            float filtered = weightSum > 0.0
                ? weightedRejection / weightSum
                : centerRejection;
            oFilteredRejection = roundEven(clamp(filtered, 0.0, 1.0) * 255.0) / 255.0;
        }
    """.trimIndent()

    /**
     * FilterRejectionMap's LinearKernel resample and strong postprocess. V25's U8
     * linear AOT (5C1208C) uses fixed 4x coordinates and two integer interpolation
     * stages, vertical first. Normalized texture sampling stretches ceil-sized grids
     * and loses the intermediate U8 rounding.
     */
    val rejectionPostprocess = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uOriginalWeight;
        uniform sampler2D uFilteredWeight;
        uniform sampler2D uPixelDifference;
        uniform ivec2 uSize;
        uniform float uPixelDifferenceThreshold;
        uniform float uClippedThreshold;
        out float oRejection;

        int filteredAt(ivec2 p) {
            p = clamp(p, ivec2(0), textureSize(uFilteredWeight, 0) - ivec2(1));
            return int(floor(texelFetch(uFilteredWeight, p, 0).r * 255.0 + 0.5));
        }
        int lerpU8(int a, int b, int fraction) {
            int sum = a * (255 - fraction) + b * fraction;
            // NEON urshr #8 followed by raddhn: rounded division by 255.
            return (sum + ((sum + 128) >> 8) + 128) >> 8;
        }
        int upsampledAt(ivec2 p) {
            vec2 coordinate = (vec2(p) + vec2(0.5)) * 0.25 - vec2(0.5);
            ivec2 source = ivec2(floor(coordinate));
            ivec2 fraction = ivec2(fract(coordinate) * 256.0);
            int left = lerpU8(
                filteredAt(source), filteredAt(source + ivec2(0, 1)), fraction.y
            );
            int right = lerpU8(
                filteredAt(source + ivec2(1, 0)), filteredAt(source + ivec2(1)), fraction.y
            );
            return lerpU8(left, right, fraction.x);
        }
        void main() {
            ivec2 p = ivec2(gl_FragCoord.xy);
            int original = int(floor(texelFetch(uOriginalWeight, p, 0).r * 255.0 + 0.5));
            int pixelDifference = int(floor(texelFetch(uPixelDifference, p, 0).r * 255.0 + 0.5));
            int pixelThreshold = int(floor(uPixelDifferenceThreshold * 255.0 + 0.5));
            int clippedThreshold = int(floor(uClippedThreshold * 255.0 + 0.5));
            int filtered = upsampledAt(p);
            int postprocessed = filtered;
            if (filtered > original) {
                float weight = pixelDifference <= pixelThreshold
                    ? 0.0
                    : float(pixelDifference) / 255.0;
                postprocessed = int(float(original) + weight * float(filtered - original));
            }
            if (clippedThreshold > 0 &&
                original <= clippedThreshold &&
                pixelDifference <= pixelThreshold) {
                postprocessed = original;
            }
            oRejection = float(postprocessed) / 255.0;
        }
    """.trimIndent()

    val dilateRejection get() = GlesMgcFusionSharedShaders.dilateRejection

    // MRT combines the two RAW downsample draws without changing their sampling or R8 stores.
    val rejectionDownsample = GlesMgcFusionSharedShaders.buildDilateRejection(includePixelDifference = true)

    /**
     * Bento UpdateLinearKernelMaskHalide. MGC invokes this once on the rejection-buffer slice
     * selected by the accepted ultrashort index. It is not a temporal union of normal-frame
     * rejection maps.
     */
    val updateLinearKernelMask = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uRejection;
        uniform ivec2 uSize;
        out float oLinearKernelMask;
        float rejectionAt(ivec2 p) {
            return texelFetch(
                uRejection,
                clamp(p, ivec2(0), uSize - ivec2(1)),
                0
            ).r;
        }
        void main() {
            ivec2 p = ivec2(gl_FragCoord.xy);
            float localMinimum = 1.0;
            float localMaximum = 0.0;
            for (int y = -1; y <= 1; ++y) {
                for (int x = -1; x <= 1; ++x) {
                    float rejection = rejectionAt(p + ivec2(x, y));
                    localMinimum = min(localMinimum, rejection);
                    localMaximum = max(localMaximum, rejection);
                }
            }
            // UpdateLinearKernelMaskHalide emits a strict binary mask: any non-uniform
            // 3x3 rejection neighbourhood selects the linear kernel, independently of
            // the rejection-value amplitude.
            oLinearKernelMask = localMaximum != localMinimum ? 1.0 : 0.0;
        }
    """.trimIndent()

    val bentoGenerateHighlightMask get() = GlesMgcFusionSharedShaders.bentoGenerateHighlightMask

    val bentoCountHighlightMask get() = GlesMgcFusionSharedShaders.bentoCountHighlightMask

    val bentoContinuousHighlightMask get() = GlesMgcFusionSharedShaders.bentoContinuousHighlightMask

    /** Observable collar evidence and unclipped photometric ratio on the 8-quad merge grid. */
    val bentoCollarSupport get() = GlesMgcFusionSharedShaders.bentoCollarSupport

    val bentoAdjustHighlightMask get() = GlesMgcFusionSharedShaders.bentoAdjustHighlightMask

    val bentoFeatherMask get() = GlesMgcFusionSharedShaders.bentoFeatherMask

    val bentoRewriteWeight get() = GlesMgcFusionSharedShaders.bentoRewriteWeight

    /**
     * RAW-domain joint demosaic and super-resolution merge.
     *
     * No per-frame RGB image exists. Every output location gathers native CFA observations in the
     * continuously warped sensor domain. Native greens form the high-resolution edge lattice;
     * native red/blue sites contribute R-G/B-G observations against an edge-directed local green.
     * This couples all output channels to one SR edge geometry instead of reproducing the historical
     * independent-RGB support that produced purple/green fringes on high-contrast edges.
     */
    val mergeRgb = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp usampler2D;
        uniform highp usampler2D uRaw;
        uniform sampler2D uChromaGuideRegion;
        uniform sampler2D uAlignment;
        uniform sampler2D uFrameWeight;
        uniform sampler2D uCovariance;
        uniform ivec2 uRawSize;
        uniform ivec2 uRawTextureOrigin;
        uniform ivec2 uRawRegionOrigin;
        uniform ivec2 uRawRegionSize;
        uniform ivec2 uOutputSize;
        uniform ivec2 uOutputOrigin;
        uniform ivec2 uAccumulatorOrigin;
        uniform vec4 uCovRangeRg;
        uniform vec2 uCovRangeB;
        uniform vec4 uGains;
        uniform vec4 uBlackLevelsTimesGains;
        uniform float uGlobalFrameWeight;
        uniform vec2 uGreenNoise;
        uniform float uChromaEdgeNoiseSigmas;
        uniform float uChromaEdgeSigmaFloor;
        uniform float uInterpolationFlowTolerance;
        uniform int uCfaPattern;
        uniform int uUseFrameWeight;
        layout(location = 0) out vec4 oColorAndRWeight;
        layout(location = 1) out vec4 oGbWeights;

        int canonicalChannel(ivec2 p) {
            int phase = ((p.y & 1) << 1) + (p.x & 1);
            if (uCfaPattern == 0) return phase;
            if (uCfaPattern == 1) {
                if (phase == 0) return 1;
                if (phase == 1) return 0;
                if (phase == 2) return 3;
                return 2;
            }
            if (uCfaPattern == 2) {
                if (phase == 0) return 2;
                if (phase == 1) return 3;
                if (phase == 2) return 0;
                return 1;
            }
            if (phase == 0) return 3;
            if (phase == 1) return 2;
            if (phase == 2) return 1;
            return 0;
        }

        int clampRawCoordinateToPhase(int coordinate, int extent) {
            int phase = coordinate & 1;
            if (phase >= extent) return extent - 1;
            int last = phase + 2 * ((extent - 1 - phase) / 2);
            return clamp(coordinate, phase, last);
        }

        ivec2 clampRawPixelToPhase(ivec2 p) {
            return ivec2(
                clampRawCoordinateToPhase(p.x, uRawSize.x),
                clampRawCoordinateToPhase(p.y, uRawSize.y)
            );
        }

        float gainedRaw(ivec2 globalPixel) {
            int channel = canonicalChannel(globalPixel);
            globalPixel = clampRawPixelToPhase(globalPixel);
            return float(texelFetch(uRaw, globalPixel - uRawTextureOrigin, 0).r) *
                uGains[channel] +
                uBlackLevelsTimesGains[channel];
        }

        float chromaGuideAt(ivec2 globalPixel) {
            ivec2 local = clamp(
                globalPixel - uRawRegionOrigin,
                ivec2(0),
                uRawRegionSize - ivec2(1)
            );
            return texelFetch(uChromaGuideRegion, local, 0).r;
        }

        vec2 alignmentAt(ivec2 tile) {
            ivec2 size = max(textureSize(uAlignment, 0), ivec2(1));
            return texelFetch(uAlignment, clamp(tile, ivec2(0), size - ivec2(1)), 0).xy;
        }

        vec2 interpolatedAlignment(vec2 quadPosition) {
            ivec2 tile = ivec2(floor(quadPosition / 8.0));
            vec2 baseFlow = alignmentAt(tile);
            if (uInterpolationFlowTolerance <= 0.0) return baseFlow;
            vec2 offsetWithinTile = quadPosition - vec2(tile * 8);
            bool leftHalf = offsetWithinTile.x <= 4.0;
            bool topHalf = offsetWithinTile.y <= 4.0;
            int tx0 = leftHalf ? tile.x - 1 : tile.x;
            int ty0 = topHalf ? tile.y - 1 : tile.y;
            ivec2 tile00 = ivec2(tx0, ty0);
            vec2 flow00 = alignmentAt(tile00);
            vec2 flow10 = alignmentAt(tile00 + ivec2(1, 0));
            vec2 flow01 = alignmentAt(tile00 + ivec2(0, 1));
            vec2 flow11 = alignmentAt(tile00 + ivec2(1, 1));
            float threshold = 8.0 * uInterpolationFlowTolerance;
            bool cancelInterpolation =
                any(greaterThanEqual(abs(flow00 - baseFlow), vec2(threshold))) ||
                any(greaterThanEqual(abs(flow10 - baseFlow), vec2(threshold))) ||
                any(greaterThanEqual(abs(flow01 - baseFlow), vec2(threshold))) ||
                any(greaterThanEqual(abs(flow11 - baseFlow), vec2(threshold)));
            if (cancelInterpolation) return baseFlow;
            float ux = quadPosition.x / 8.0 - (float(tx0) + 0.5);
            float uy = quadPosition.y / 8.0 - (float(ty0) + 0.5);
            return mix(mix(flow00, flow10, ux), mix(flow01, flow11, ux), uy);
        }

        vec2 mirrorUv(vec2 uv) {
            uv = mod(uv, 2.0);
            return mix(uv, 2.0 - uv, greaterThan(uv, vec2(1.0)));
        }

        float kernelWeight(vec2 pixelOffset, vec3 covariance) {
            float distance = pixelOffset.x * pixelOffset.x * covariance.x +
                pixelOffset.y * pixelOffset.y * covariance.y +
                2.0 * pixelOffset.x * pixelOffset.y * covariance.z;
            return exp2(-0.5 * max(distance, 0.0)) + 0.00005;
        }

        float chromaGuideWeight(float sampleGreen, float targetGreen) {
            float signal = max(max(sampleGreen, targetGreen), 0.0);
            float variance = max(uGreenNoise.x * signal + uGreenNoise.y, 0.0);
            float sigma = max(
                uChromaEdgeNoiseSigmas * sqrt(variance),
                uChromaEdgeSigmaFloor
            );
            float normalizedDifference = (sampleGreen - targetGreen) / sigma;
            return exp(-0.5 * normalizedDifference * normalizedDifference);
        }

        vec2 greenDirectionMoment(ivec2 center, float signal) {
            float gx = chromaGuideAt(center + ivec2(1, 0)) -
                chromaGuideAt(center - ivec2(1, 0));
            float gy = chromaGuideAt(center + ivec2(0, 1)) -
                chromaGuideAt(center - ivec2(0, 1));
            float energy = gx * gx + gy * gy;
            float variance = max(uGreenNoise.x * max(signal, 0.0) + uGreenNoise.y, 0.0);
            float varianceFloor = uChromaEdgeSigmaFloor * uChromaEdgeSigmaFloor;
            // Two independent central differences contribute four samples of noise energy.
            float noiseEnergy = 4.0 * max(variance, varianceFloor);
            float confidence = clamp(
                (energy - noiseEnergy) / max(energy + noiseEnergy, 1.0e-12),
                0.0,
                1.0
            );
            vec2 doubledAngle = vec2(gx * gx - gy * gy, 2.0 * gx * gy) /
                max(energy, 1.0e-12);
            return doubledAngle * confidence;
        }

        void main() {
            ivec2 localOutput = ivec2(gl_FragCoord.xy) - uAccumulatorOrigin;
            ivec2 outputPixel = localOutput + uOutputOrigin;
            vec2 referenceRaw = (vec2(outputPixel) + vec2(0.5)) *
                vec2(uRawSize) / vec2(uOutputSize) - vec2(0.5);
            vec2 sourceRaw = referenceRaw + 2.0 * interpolatedAlignment(referenceRaw * 0.5);
            vec2 sourceUv = mirrorUv((sourceRaw + vec2(0.5)) / vec2(uRawSize));
            vec3 packedCovariance = texture(uCovariance, sourceUv).xyz;
            vec3 covariance = vec3(
                packedCovariance.xy * uCovRangeRg.yw + uCovRangeRg.xz,
                packedCovariance.z * uCovRangeB.y + uCovRangeB.x
            );
            vec2 samplePosition = sourceRaw + vec2(0.5);
            ivec2 anchor = ivec2(floor(samplePosition));
            vec2 subpixelOffset = vec2(anchor) + vec2(0.5) - samplePosition;
            float greenSum = 0.0;
            float greenWeight = 0.0;
            for (int y = -1; y <= 1; ++y) {
                for (int x = -1; x <= 1; ++x) {
                    ivec2 p = anchor + ivec2(x, y);
                    int channel = canonicalChannel(p);
                    if (channel != 1 && channel != 2) continue;
                    float spatialWeight = kernelWeight(
                        subpixelOffset + vec2(x, y),
                        covariance
                    );
                    greenSum += gainedRaw(p) * spatialWeight;
                    greenWeight += spatialWeight;
                }
            }
            float targetGreen = greenSum / max(greenWeight, 1.0e-8);
            vec3 semanticSums = vec3(greenSum, 0.0, 0.0);
            vec3 weights = vec3(greenWeight, 0.0, 0.0);
            for (int y = -1; y <= 1; ++y) {
                for (int x = -1; x <= 1; ++x) {
                    ivec2 p = anchor + ivec2(x, y);
                    int channel = canonicalChannel(p);
                    if (channel == 1 || channel == 2) continue;
                    float spatialWeight = kernelWeight(
                        subpixelOffset + vec2(x, y),
                        covariance
                    );
                    float nativeValue = gainedRaw(p);
                    float localGreen = chromaGuideAt(p);
                    float jointWeight = spatialWeight *
                        chromaGuideWeight(localGreen, targetGreen);
                    int opponent = channel == 0 ? 1 : 2;
                    semanticSums[opponent] += (nativeValue - localGreen) * jointWeight;
                    weights[opponent] += jointWeight;
                }
            }
            vec2 weightUv = (referenceRaw + vec2(0.5)) / vec2(uRawSize);
            float frameWeight = uUseFrameWeight != 0 ?
                texture(uFrameWeight, clamp(weightUv, vec2(0.0), vec2(1.0))).r : 1.0;
            frameWeight = clamp(frameWeight, 0.0, 1.0);
            frameWeight *= uGlobalFrameWeight;
            vec2 directionMoment = greenDirectionMoment(anchor, targetGreen);
            oColorAndRWeight = vec4(semanticSums * frameWeight, weights.r * frameWeight);
            oGbWeights = vec4(
                weights.gb * frameWeight,
                directionMoment * weights.r * frameWeight
            );
        }
    """.trimIndent()

    val normalizeRgb16 = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uColorAndRWeight;
        uniform sampler2D uGbWeights;
        uniform sampler2D uLensShading;
        uniform ivec2 uAccumulatorSize;
        uniform ivec2 uTargetOrigin;
        uniform ivec2 uOutputOrigin;
        uniform ivec2 uOutputSize;
        uniform vec3 uCameraDomainScale;
        uniform float uOutputExposureScale;
        uniform int uUseLensShading;
        layout(location = 0) out highp uvec4 oRgb16;

        uint encodeSnorm8(float value) {
            int encoded = int(round(clamp(value, -1.0, 1.0) * 127.0));
            return uint(encoded & 0xFF);
        }

        uint packDirectionMoment(vec2 moment) {
            return encodeSnorm8(moment.x) | (encodeSnorm8(moment.y) << 8u);
        }

        void main() {
            ivec2 local = ivec2(gl_FragCoord.xy) - uTargetOrigin;
            if (any(lessThan(local, ivec2(0))) || any(greaterThanEqual(local, uAccumulatorSize))) {
                oRgb16 = uvec4(0u);
                return;
            }
            vec4 colorAndR = texelFetch(uColorAndRWeight, local, 0);
            vec4 gbWeightsAndDirection = texelFetch(uGbWeights, local, 0);
            vec3 semantic = colorAndR.rgb / max(
                vec3(colorAndR.a, gbWeightsAndDirection.x, gbWeightsAndDirection.y),
                vec3(1.0e-8)
            );
            vec2 directionMoment = gbWeightsAndDirection.ba / max(colorAndR.a, 1.0e-8);
            vec3 rgb = vec3(
                semantic.r + semantic.g,
                semantic.r,
                semantic.r + semantic.b
            );
            ivec2 outputPixel = local + uOutputOrigin;
            if (uUseLensShading != 0) {
                vec2 uv = (vec2(outputPixel) + vec2(0.5)) / vec2(uOutputSize);
                vec4 shading = texture(uLensShading, clamp(uv, vec2(0.0), vec2(1.0)));
                rgb *= vec3(shading.r, 0.5 * (shading.g + shading.b), shading.a);
            }
            rgb = max(rgb * uCameraDomainScale * uOutputExposureScale, vec3(0.0));
            oRgb16 = uvec4(
                uvec3(round(clamp(rgb, vec3(0.0), vec3(1.0)) * 65535.0)),
                packDirectionMoment(directionMoment)
            );
        }
    """.trimIndent()

    val copyRgb16ToFloat get() = GlesMgcFusionSharedShaders.copyRgb16ToFloat

    val alignedRawClippingMask get() = GlesMgcFusionSharedShaders.alignedRawClippingMask

    /**
     * MergeBayerRaw transport recovered from the Halide AOT contract.
     *
     * Alignment and the spatial kernel operate on Bayer quads, and every output sample is
     * reconstructed only from the same CFA phase in neighboring quads.
     */
    val mergeBayer = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp usampler2D;
        uniform highp usampler2D uRaw;
        uniform sampler2D uAlignment;
        uniform sampler2D uFrameWeight;
        uniform sampler2D uLinearKernelMask;
        uniform ivec2 uRawSize;
        uniform vec4 uGains;
        uniform vec4 uBlackLevelsTimesGains;
        uniform float uKernelSigma;
        uniform float uGlobalFrameWeight;
        uniform float uInterpolationFlowTolerance;
        uniform int uCfaPattern;
        uniform int uUseFrameWeight;
        out vec4 oBayerAndWeight;

        int phaseIndex(ivec2 phase) {
            return (phase.y << 1) + phase.x;
        }

        int mirrorCoordinate(int coordinate, int extent) {
            if (extent <= 1) return 0;
            if (coordinate < 0) coordinate = -coordinate - 1;
            if (coordinate >= extent) coordinate = 2 * extent - coordinate - 1;
            return clamp(coordinate, 0, extent - 1);
        }

        ivec2 mirrorQuad(ivec2 quad, ivec2 extent) {
            return ivec2(
                mirrorCoordinate(quad.x, extent.x),
                mirrorCoordinate(quad.y, extent.y)
            );
        }

        float kernelWeight(vec2 pixelOffset, float kernelSigmaSquared) {
            return exp(
                -0.5 * dot(pixelOffset * pixelOffset, vec2(kernelSigmaSquared))
            );
        }

        float linearKernelWeight(vec2 pixelOffset) {
            return max(1.0 - length(pixelOffset) * 0.4, 0.0);
        }

        vec4 alignmentAt(ivec2 tile, ivec2 alignmentSize) {
            return texelFetch(
                uAlignment,
                clamp(tile, ivec2(0), alignmentSize - ivec2(1)),
                0
            );
        }

        /**
         * Exact GLES translation of MGC's interpolate_flow.cl/GetInterpolatedFlow.
         *
         * Flow samples live at 8x8 Bayer-quad tile centres. Interpolation is cancelled for
         * the whole pixel when any of the four candidates differs from the current tile by
         * at least the configured per-axis threshold, so motion boundaries stay discontinuous.
         */
        vec4 interpolatedAlignment(
            ivec2 tileId,
            ivec2 offsetWithinTile,
            ivec2 alignmentSize
        ) {
            vec4 baseFlow = alignmentAt(tileId, alignmentSize);
            if (uInterpolationFlowTolerance <= 0.0) {
                return baseFlow;
            }

            bool leftHalf = offsetWithinTile.x <= 4;
            bool topHalf = offsetWithinTile.y <= 4;
            int tx0 = leftHalf ? tileId.x - 1 : tileId.x;
            int ty0 = topHalf ? tileId.y - 1 : tileId.y;
            ivec2 tile00 = ivec2(tx0, ty0);
            ivec2 tile10 = tile00 + ivec2(1, 0);
            ivec2 tile01 = tile00 + ivec2(0, 1);
            ivec2 tile11 = tile00 + ivec2(1, 1);
            vec2 flow00 = alignmentAt(tile00, alignmentSize).xy;
            vec2 flow10 = alignmentAt(tile10, alignmentSize).xy;
            vec2 flow01 = alignmentAt(tile01, alignmentSize).xy;
            vec2 flow11 = alignmentAt(tile11, alignmentSize).xy;

            float threshold = 8.0 * uInterpolationFlowTolerance;
            bool cancelInterpolation =
                any(greaterThanEqual(abs(flow00 - baseFlow.xy), vec2(threshold))) ||
                any(greaterThanEqual(abs(flow10 - baseFlow.xy), vec2(threshold))) ||
                any(greaterThanEqual(abs(flow01 - baseFlow.xy), vec2(threshold))) ||
                any(greaterThanEqual(abs(flow11 - baseFlow.xy), vec2(threshold)));
            if (cancelInterpolation) {
                return baseFlow;
            }

            ivec2 pixelPosition = tileId * 8 + offsetWithinTile;
            float ux = float(pixelPosition.x) / 8.0 - (float(tx0) + 0.5);
            float uy = float(pixelPosition.y) / 8.0 - (float(ty0) + 0.5);
            vec2 flow = mix(
                mix(flow00, flow10, ux),
                mix(flow01, flow11, ux),
                uy
            );
            return vec4(flow, baseFlow.zw);
        }

        void main() {
            ivec2 outputPixel = ivec2(gl_FragCoord.xy);
            ivec2 phase = outputPixel & ivec2(1);
            int phaseChannel = phaseIndex(phase);
            ivec2 outputQuad = outputPixel / 2;
            // MergeBayerRaw16 addresses the final AlignAlt output as one texel per
            // 8x8 Bayer-quad tile. X/Y are displacements in Bayer-quad units.
            ivec2 tileId = outputQuad / 8;
            ivec2 offsetWithinTile = outputQuad - tileId * 8;
            ivec2 alignmentSize = max(textureSize(uAlignment, 0), ivec2(1));
            vec2 alignmentQuadOffset = interpolatedAlignment(
                tileId,
                offsetWithinTile,
                alignmentSize
            ).xy;
            vec2 tilePosition =
                vec2(tileId * 8) + alignmentQuadOffset;
            ivec2 alignedTileQuad = ivec2(roundEven(tilePosition));
            vec2 subquadPixelOffset =
                2.0 * (vec2(alignedTileQuad) - tilePosition);
            ivec2 anchor = alignedTileQuad + offsetWithinTile;
            // MGC samples the final RAW/4 acceptance weight separately for all four Bayer
            // phases. Normalized GLES coordinates preserve each RAW-pixel center, so adjacent
            // phases retain linearly interpolated confidence instead of sharing one texel.
            vec2 rawPixelUv =
                (vec2(outputPixel) + vec2(0.5)) / vec2(uRawSize);
            float frameWeight = uUseFrameWeight != 0
                ? texture(uFrameWeight, rawPixelUv).r
                : 1.0;
            frameWeight *= uGlobalFrameWeight;
            // UpdateLinearKernelMask is sampled once at the center of each Bayer quad.
            vec2 quadCenterUv =
                (2.0 * vec2(outputQuad) + vec2(1.0)) / vec2(uRawSize);
            float linearKernelMix = texture(
                uLinearKernelMask,
                quadCenterUv
            ).r;
            ivec2 quadExtent = max(uRawSize / 2, ivec2(1));
            float kernelSigmaSquared = uKernelSigma * uKernelSigma;
            float intensity = 0.0;
            float accumulatedWeight = 0.0;
            for (int y = -1; y <= 1; ++y) {
                float sampleOffsetY =
                    subquadPixelOffset.y + 2.0 * float(y);
                if (abs(sampleOffsetY) > 2.5) continue;
                for (int x = -1; x <= 1; ++x) {
                    vec2 sampleOffset =
                        subquadPixelOffset + 2.0 * vec2(x, y);
                    ivec2 quad = mirrorQuad(
                        anchor + ivec2(x, y),
                        quadExtent
                    );
                    ivec2 rawPixel = quad * 2 + phase;
                    if (
                        abs(sampleOffset.x) <= 1.5 &&
                        abs(sampleOffset.y) <= 1.5
                    ) {
                        float rawValue = float(
                            texelFetch(uRaw, rawPixel, 0).r
                        );
                        float normalized =
                            rawValue * uGains[phaseChannel] +
                            uBlackLevelsTimesGains[phaseChannel];
                        float weight = mix(
                            kernelWeight(
                                sampleOffset,
                                kernelSigmaSquared
                            ),
                            linearKernelWeight(sampleOffset),
                            linearKernelMix
                        );
                        intensity += normalized * weight;
                        accumulatedWeight += weight;
                    }

                    bool diagonalGreenPair =
                        (uCfaPattern == 0 || uCfaPattern == 3) &&
                        (phaseChannel == 1 || phaseChannel == 2);
                    bool cornerGreenPair =
                        (uCfaPattern == 1 || uCfaPattern == 2) &&
                        (phaseChannel == 0 || phaseChannel == 3);
                    // SampleNeighborhoodDualKernel always merges the two green lattices.
                    // The linear-kernel mask only selects the kernel shape; it does not enable
                    // or disable this cross-phase green support.
                    if (
                        (diagonalGreenPair || cornerGreenPair)
                    ) {
                        int otherPhase = phaseChannel;
                        vec2 diagonalOffset = vec2(0.0);
                        if (diagonalGreenPair) {
                            if (phaseChannel == 1) {
                                otherPhase = 2;
                                diagonalOffset = vec2(-1.0, 1.0);
                            } else {
                                otherPhase = 1;
                                diagonalOffset = vec2(1.0, -1.0);
                            }
                        } else if (phaseChannel == 0) {
                            otherPhase = 3;
                            diagonalOffset = vec2(1.0);
                        } else {
                            otherPhase = 0;
                            diagonalOffset = vec2(-1.0);
                        }
                        vec2 otherPixelOffset =
                            sampleOffset + diagonalOffset;
                        if (
                            abs(otherPixelOffset.x) <= 1.5 &&
                            abs(otherPixelOffset.y) <= 1.5
                        ) {
                            ivec2 otherPhaseCoordinate = ivec2(
                                otherPhase & 1,
                                otherPhase >> 1
                            );
                            ivec2 otherRawPixel =
                                quad * 2 + otherPhaseCoordinate;
                            float otherRawValue = float(
                                texelFetch(uRaw, otherRawPixel, 0).r
                            );
                            float otherNormalized =
                                otherRawValue * uGains[otherPhase] +
                                uBlackLevelsTimesGains[otherPhase];
                            float otherWeight = mix(
                                kernelWeight(
                                    otherPixelOffset,
                                    kernelSigmaSquared
                                ),
                                linearKernelWeight(otherPixelOffset),
                                linearKernelMix
                            );
                            intensity += otherNormalized * otherWeight;
                            accumulatedWeight += otherWeight;
                        }
                    }
                }
            }
            oBayerAndWeight = vec4(
                intensity * frameWeight,
                accumulatedWeight * frameWeight,
                0.0,
                0.0
            );
        }
    """.trimIndent()

    /**
     * MGC Sabre Bayer merge, translated from sabre_merge.cc's
     * SampleNeighborhoodRBF. MGC normally extracts a 2x2 Bayer quad into RGBA before this
     * pass. Direct R16UI fetches preserve the same native-CFA neighborhoods without introducing
     * an intermediate texture or a precision-changing conversion.
     */
    val sabreMergeBayer = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        precision highp usampler2D;
        uniform highp usampler2D uRaw;
        uniform sampler2D uAlignment;
        uniform sampler2D uFrameWeight;
        uniform sampler2D uCovariance;
        uniform ivec2 uRawSize;
        uniform vec4 uGains;
        uniform vec4 uBlackLevelsTimesGains;
        uniform vec4 uCovRangeRg;
        uniform vec2 uCovRangeB;
        uniform float uGlobalFrameWeight;
        uniform int uCfaPattern;
        uniform int uUseFrameWeight;
        out vec4 oBayerAndWeight;

        int canonicalChannel(ivec2 p) {
            int phase = ((p.y & 1) << 1) + (p.x & 1);
            if (uCfaPattern == 1) {
                if (phase == 0) return 1;
                if (phase == 1) return 0;
                if (phase == 2) return 3;
                return 2;
            }
            if (uCfaPattern == 2) {
                if (phase == 0) return 2;
                if (phase == 1) return 3;
                if (phase == 2) return 0;
                return 1;
            }
            if (uCfaPattern == 3) {
                if (phase == 0) return 3;
                if (phase == 1) return 2;
                if (phase == 2) return 1;
                return 0;
            }
            return phase;
        }

        int mirrorCoordinate(int coordinate, int extent) {
            if (extent <= 1) return 0;
            if (coordinate < 0) coordinate = -coordinate - 1;
            if (coordinate >= extent) coordinate = 2 * extent - coordinate - 1;
            return clamp(coordinate, 0, extent - 1);
        }

        ivec2 mirrorPixel(ivec2 p) {
            return ivec2(
                mirrorCoordinate(p.x, uRawSize.x),
                mirrorCoordinate(p.y, uRawSize.y)
            );
        }

        float gainedRaw(ivec2 p) {
            p = mirrorPixel(p);
            int channel = canonicalChannel(p);
            return float(texelFetch(uRaw, p, 0).r) * uGains[channel] +
                uBlackLevelsTimesGains[channel];
        }

        float sabreKernelWeight(vec2 pixelOffset, vec3 covariance) {
            float kernelDistance =
                pixelOffset.x * pixelOffset.x * covariance.x +
                pixelOffset.y * pixelOffset.y * covariance.y +
                pixelOffset.x * pixelOffset.y * covariance.z * 2.0;
            return exp2(-0.5 * kernelDistance) + 0.00005;
        }

        vec3 unpackCovariance(vec3 packed) {
            return vec3(
                packed.x * uCovRangeRg.y + uCovRangeRg.x,
                packed.y * uCovRangeRg.w + uCovRangeRg.z,
                packed.z * uCovRangeB.y + uCovRangeB.x
            );
        }

        vec2 alignmentAt(vec2 rawPixel) {
            vec2 quadPosition = rawPixel * 0.5;
            ivec2 tile = ivec2(floor(quadPosition / 8.0));
            ivec2 size = max(textureSize(uAlignment, 0), ivec2(1));
            return texelFetch(uAlignment, clamp(tile, ivec2(0), size - ivec2(1)), 0).xy;
        }

        void main() {
            ivec2 outputPixel = ivec2(gl_FragCoord.xy);
            vec2 referencePixel = vec2(outputPixel) + vec2(0.5);
            vec2 sourcePixel = referencePixel + 2.0 * alignmentAt(referencePixel);
            vec2 sourceUv = sourcePixel / vec2(uRawSize);
            vec3 covariance = unpackCovariance(
                texture(uCovariance, clamp(sourceUv, vec2(0.0), vec2(1.0))).xyz
            );
            ivec2 anchor = ivec2(floor(sourcePixel));
            vec2 subpixelOffset = vec2(anchor) + vec2(0.5) - sourcePixel;
            int targetChannel = canonicalChannel(outputPixel);
            float intensity = 0.0;
            float accumulatedWeight = 0.0;
            for (int y = -1; y <= 1; ++y) {
                for (int x = -1; x <= 1; ++x) {
                    ivec2 samplePixel = anchor + ivec2(x, y);
                    int sampleChannel = canonicalChannel(mirrorPixel(samplePixel));
                    bool targetIsGreen = targetChannel == 1 || targetChannel == 2;
                    if (targetIsGreen
                        ? !(sampleChannel == 1 || sampleChannel == 2)
                        : sampleChannel != targetChannel) continue;
                    vec2 offset = subpixelOffset + vec2(x, y);
                    float weight = sabreKernelWeight(offset, covariance);
                    intensity += gainedRaw(samplePixel) * weight;
                    accumulatedWeight += weight;
                }
            }
            vec2 weightUv = referencePixel / vec2(uRawSize);
            float frameWeight = uUseFrameWeight != 0
                ? texture(uFrameWeight, clamp(weightUv, vec2(0.0), vec2(1.0))).r
                : 1.0;
            frameWeight *= uGlobalFrameWeight;
            oBayerAndWeight = vec4(
                intensity * frameWeight,
                accumulatedWeight * frameWeight,
                0.0,
                0.0
            );
        }
    """.trimIndent()

    val normalizeBayer = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uBayerAndWeight;
        uniform ivec2 uOutputSize;
        uniform float uOutputExposureScale;
        layout(location = 0) out highp uint oBayer16;
        void main() {
            ivec2 p = clamp(
                ivec2(gl_FragCoord.xy),
                ivec2(0),
                uOutputSize - ivec2(1)
            );
            vec2 valueAndWeight = texelFetch(uBayerAndWeight, p, 0).rg;
            float normalized =
                valueAndWeight.x / max(valueAndWeight.y, 1.0e-8) *
                uOutputExposureScale;
            oBayer16 = uint(round(clamp(normalized, 0.0, 1.0) * 65535.0));
        }
    """.trimIndent()

    /**
     * Packs the full-resolution normalized Bayer mosaic into MGC Fixed16.
     *
     * DownsampleRawF16ToFloatTileSize16 does not consume IEEE FP16. Its F16
     * input is signed Q14 and has Halide dimensions [quadX, quadY, phase].
     * The four phase planes are stacked vertically so the readback has the
     * same conventional planar strides requested by the Halide bounds query.
     * Each padded tile extends the nearest valid sample of its own phase.
     *
     *   address = quadX + quadY * quadWidth
     *       + phase * quadWidth * quadHeight
     */
    val packBayerFixed16 = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uBayerAndWeight;
        uniform ivec2 uSourceSize;
        uniform ivec2 uQuadSize;
        layout(location = 0) out highp int oBayerFixed16;
        void main() {
            ivec2 packed = clamp(
                ivec2(gl_FragCoord.xy),
                ivec2(0),
                ivec2(uQuadSize.x - 1, uQuadSize.y * 4 - 1)
            );
            int phase = packed.y / uQuadSize.y;
            ivec2 quad = ivec2(packed.x, packed.y - phase * uQuadSize.y);
            ivec2 phaseOffset = ivec2(phase & 1, phase >> 1);
            ivec2 last = uSourceSize - 1;
            last -= (last - phaseOffset) & ivec2(1);
            ivec2 source = min(quad * 2 + phaseOffset, last);
            vec2 valueAndWeight = texelFetch(uBayerAndWeight, source, 0).rg;
            float normalized = max(
                valueAndWeight.x / max(valueAndWeight.y, 1.0e-8),
                0.0
            );
            oBayerFixed16 = int(round(clamp(normalized * 16384.0, 0.0, 32767.0)));
        }
    """.trimIndent()

    val rawToGray get() = GlesMgcFusionSharedShaders.rawToGray

    val grayDownsample get() = GlesMgcFusionSharedShaders.grayDownsample
    val yuvGrayDownsample get() = GlesMgcFusionSharedShaders.yuvGrayDownsample

    val grayDownsample4 get() = GlesMgcFusionSharedShaders.grayDownsample4
    val yuvGrayDownsample4 get() = GlesMgcFusionSharedShaders.yuvGrayDownsample4

    val alignmentGradientProducts get() = GlesMgcFusionSharedShaders.alignmentGradientProducts
    val yuvAlignmentGradientProducts get() = GlesMgcFusionSharedShaders.yuvAlignmentGradientProducts

    val upsampleAlignment get() = GlesMgcFusionSharedShaders.upsampleAlignment

    val rawUpsampleAlignment get() = GlesMgcFusionSharedShaders.rawUpsampleAlignment

    val yuvUpsampleAlignment get() = GlesMgcFusionSharedShaders.yuvUpsampleAlignment

    /** Fragment fallback for GLES 3.0: one fragment walks a whole tile serially. */
    val blockLucasKanade get() = GlesMgcFusionSharedShaders.blockLucasKanade

    val blockLucasKanadeCompute get() = GlesMgcFusionSharedShaders.blockLucasKanadeCompute

    /** Component-wise 3x3 median used by the alignment graph. */
    val medianAlignment = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uAlignment;
        uniform ivec2 uGridSize;
        out vec4 oAlignment;
        float median9(float v[9]) {
            for (int i = 1; i < 9; ++i) {
                float x = v[i];
                int j = i - 1;
                while (j >= 0 && v[j] > x) {
                    v[j + 1] = v[j];
                    --j;
                }
                v[j + 1] = x;
            }
            return v[4];
        }
        void main() {
            ivec2 p = ivec2(gl_FragCoord.xy);
            float x[9];
            float y[9];
            float z[9];
            int i = 0;
            for (int oy = -1; oy <= 1; ++oy) {
                for (int ox = -1; ox <= 1; ++ox) {
                    vec3 v = texelFetch(
                        uAlignment,
                        clamp(p + ivec2(ox, oy), ivec2(0), uGridSize - ivec2(1)),
                        0
                    ).xyz;
                    x[i] = v.x;
                    y[i] = v.y;
                    z[i] = v.z;
                    ++i;
                }
            }
            oAlignment = vec4(median9(x), median9(y), median9(z), 0.0);
        }
    """.trimIndent()

    val convertAlignment get() = GlesMgcFusionSharedShaders.convertAlignment

    /** Packs AlignPyramid's final MergeBayer/RGB grid without changing its Bayer-quad units. */
    val strengthAlignment = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uAlignment;
        uniform ivec2 uOutputSize;
        uniform ivec2 uOutputOrigin;
        uniform int uComponent;
        out float oAlignment;
        void main() {
            vec2 local = gl_FragCoord.xy - vec2(uOutputOrigin);
            vec2 uv = local / vec2(uOutputSize);
            oAlignment = texture(uAlignment, uv)[uComponent];
        }
    """.trimIndent()

    val strengthRejection = """
        #version 300 es
        precision highp float;
        precision highp sampler2D;
        precision highp int;
        uniform sampler2D uRejection;
        uniform ivec2 uOutputSize;
        uniform ivec2 uOutputOrigin;
        uniform int uIdentityRejection;
        uniform int uExactDomain;
        out float oRejection;
        void main() {
            vec2 local = gl_FragCoord.xy - vec2(uOutputOrigin);
            vec2 uv = local / vec2(uOutputSize);
            oRejection = uIdentityRejection != 0
                ? 1.0
                : (uExactDomain != 0
                    ? texelFetch(uRejection, ivec2(local), 0).r
                    : texture(uRejection, uv).r);
        }
    """.trimIndent()

    val unblocker get() = GlesMgcFusionSharedShaders.unblocker

    val unblockerBlur get() = GlesMgcFusionSharedShaders.unblockerBlur

}
