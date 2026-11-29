package com.hinnka.mycamera.processor

/** Sabre's directional reconstruction on an expanded Bayer lattice. */
internal object GlesMgcQuadBayerShaders {
    private val header = """
        #version 310 es
        precision highp float;
        precision highp int;
        precision highp isampler2D;
        precision highp usampler2D;
        precision highp image2D;
        precision highp uimage2D;

        layout(local_size_x = 8, local_size_y = 8) in;

        uniform ivec2 uImageSize;
        uniform ivec2 uGlobalOrigin;
        uniform int uBlockSize;
        uniform int uBayerPhase;
        uniform int uFirstRow;
        uniform int uRowCount;

        ${GlesMgcGreenDemosaicShaders.integerOps.prependIndent("        ").trimStart()}

        const int RED = 0;
        const int BLUE = 3;
        const float GRADIENT_FLOOR = 1.0 / 4096.0;

        int cfaChannel(ivec2 p) {
            ivec2 parity = ((p + uGlobalOrigin) / uBlockSize) & ivec2(1);
            return (parity.x + 2 * parity.y) ^ uBayerPhase;
        }

        bool inImage(ivec2 p) {
            return all(greaterThanEqual(p, ivec2(0))) && all(lessThan(p, uImageSize));
        }

        // The neighbours in the preceding and following colour blocks are not equidistant.
        ivec2 neighbourOffsets(int p, int origin) {
            int cellOffset = (p + origin) & (uBlockSize - 1);
            return ivec2(-cellOffset - 1, uBlockSize - cellOffset);
        }

        struct Estimate {
            float signal;
            float cost;
            bool valid;
        };

        Estimate absent() { return Estimate(0.0, 0.0, false); }

        // Borrow Sabre's quantized ratio correction and inverse-squared direction blend.
        // The local scale leaves room for linear highlights above sensor white.
        float sabreRatio(float sampleValue, float centerGuide, float sampleGuide) {
            float peak = max(max(sampleValue, centerGuide), sampleGuide);
            float scale = min(8192.0, 24000.0 / max(peak, 1e-6));
            return max(float(ratioCorrect(
                int(roundEven(sampleValue * scale)),
                int(roundEven(centerGuide * scale)),
                int(roundEven(sampleGuide * scale))
            )) / scale, 0.0);
        }

        float sabrePair(vec2 samples, float centerGuide, vec2 guides, vec2 gradients,
                        vec2 distances, bvec2 valid) {
            if (!all(valid)) {
                int donor = valid.x ? 0 : 1;
                return sabreRatio(samples[donor], centerGuide, guides[donor]);
            }
            // On the expanded CFA the measured donors straddle the target asymmetrically.
            vec2 costs = (gradients + GRADIENT_FLOOR) * distances;
            float costScale = 8192.0 / max(costs.x, costs.y);
            float peak = max(centerGuide, max(max(samples.x, samples.y), max(guides.x, guides.y)));
            float scale = min(8192.0, 24000.0 / max(peak, 1e-6));
            return max(float(ratioCorrectPair(
                ivec2(roundEven(costs * costScale)),
                ivec2(roundEven(samples * scale)),
                int(roundEven(centerGuide * scale)),
                ivec2(roundEven(guides * scale))
            )) / scale, 0.0);
        }

        float sabreDirections(Estimate a, Estimate b, float fallbackSignal) {
            if (!a.valid) return b.valid ? b.signal : fallbackSignal;
            if (!b.valid) return a.signal;
            float scale = min(8192.0, 24000.0 / max(max(a.signal, b.signal), 1e-6));
            float costScale = 8192.0 / (max(a.cost, b.cost) + GRADIENT_FLOOR);
            return max(float(ig2(
                int(roundEven((a.cost + GRADIENT_FLOOR) * costScale)),
                int(roundEven((b.cost + GRADIENT_FLOOR) * costScale)),
                int(roundEven(a.signal * scale)),
                int(roundEven(b.signal * scale))
            )) / scale, 0.0);
        }

        vec2 distanceWeights(vec2 distance, bvec2 valid) {
            return vec2(valid.x ? 1.0 / distance.x : 0.0, valid.y ? 1.0 / distance.y : 0.0);
        }
    """.trimIndent()

    val green = """
        ${header.prependIndent("        ").trimStart()}

        layout(binding = 0) uniform highp usampler2D uRaw;
        layout(binding = 1) uniform highp sampler2D uLensShadingMap;
        layout(r32ui, binding = 0) writeonly uniform highp uimage2D uGreenTile;
        uniform vec4 uBlackLevels;
        uniform float uWhiteLevel;
        uniform vec4 uCalculationGains;
        uniform float uHighlightClipThreshold;
        uniform float uHighlightCeiling;
        uniform bool uHighlightReconstructionEnabled;
        uniform bool uLensShadingEnabled;
        uniform bool uLensShadingUsesDngGrid;
        uniform ivec2 uFullImageSize;
        uniform vec2 uLensShadingMapSize;
        uniform vec4 uLensShadingGrid;
        uniform vec2 uLensShadingBoundsOrigin;
        uniform vec2 uLensShadingBoundsSize;

        float sensor(ivec2 p, int channel) {
            uint raw = texelFetch(uRaw, p, 0).r;
            // Exact uint16 to binary32 conversion, independent of sampler float lowering.
            float rawCode = uintBitsToFloat(0x4B000000u | raw) - 8388608.0;
            float black = uBlackLevels[channel];
            return max(rawCode - black, 0.0) / max(uWhiteLevel - black, 1.0);
        }

        float lensShading(ivec2 p, int channel) {
            if (!uLensShadingEnabled) return 1.0;
            ivec2 global = p + uGlobalOrigin;
            vec2 index;
            if (uLensShadingUsesDngGrid) {
                vec2 center = vec2(global) + 0.5;
                vec2 normalized = (center - uLensShadingBoundsOrigin) / max(uLensShadingBoundsSize, vec2(1.0));
                index = (normalized - uLensShadingGrid.xy) / max(uLensShadingGrid.zw, vec2(1e-8));
            } else {
                // Camera2's outer grid samples lie at the active array's first and last photosite.
                vec2 extent = max(vec2(uFullImageSize) - 1.0, vec2(1.0));
                index = vec2(global) / extent * max(uLensShadingMapSize - 1.0, vec2(0.0));
                if (channel != RED && channel != BLUE) channel = 1 + (global.y & 1);
            }
            vec2 uv = (index + 0.5) / max(uLensShadingMapSize, vec2(1.0));
            return max(texture(uLensShadingMap, uv)[channel], 0.0);
        }

        float balanced(ivec2 p, int channel, float signal) {
            return min(signal * lensShading(p, channel) * uCalculationGains[channel], uHighlightCeiling);
        }

        float measured(ivec2 p) {
            int channel = cfaChannel(p);
            return balanced(p, channel, sensor(p, channel));
        }

        float axisMean(ivec2 p, ivec2 axis, ivec2 offsets, float fallbackSignal) {
            ivec2 nearA = p + axis * offsets.x;
            ivec2 nearB = p + axis * offsets.y;
            bvec2 valid = bvec2(inImage(nearA), inImage(nearB));
            if (!any(valid)) return fallbackSignal;
            vec2 samples = vec2(valid.x ? measured(nearA) : 0.0, valid.y ? measured(nearB) : 0.0);
            vec2 weights = distanceWeights(vec2(abs(offsets)), valid);
            return dot(samples, weights) / (weights.x + weights.y);
        }

        float opposedSignal(ivec2 p, int channel, ivec2 dx, ivec2 dy, float center) {
            vec2 opposed;
            if (channel == RED || channel == BLUE) {
                opposed.x = 0.5 * (axisMean(p, ivec2(1, 0), dx, center) +
                    axisMean(p, ivec2(0, 1), dy, center));
                vec2 sumWeight = vec2(0.0);
                for (int x = 0; x < 2; ++x) {
                    for (int y = 0; y < 2; ++y) {
                        ivec2 offset = ivec2(dx[x], dy[y]);
                        ivec2 donor = p + offset;
                        if (!inImage(donor)) continue;
                        float weight = inversesqrt(dot(vec2(offset), vec2(offset)));
                        sumWeight += vec2(measured(donor) * weight, weight);
                    }
                }
                opposed.y = sumWeight.y > 0.0 ? sumWeight.x / sumWeight.y : center;
            } else {
                // With Gr/Gb both axes flip a single block bit, giving opposite R and B.
                opposed = vec2(axisMean(p, ivec2(1, 0), dx, center), axisMean(p, ivec2(0, 1), dy, center));
            }
            float combined = pow(dot(pow(opposed, vec2(1.0 / 3.0)), vec2(0.5)), 3.0);
            return min(max(combined, center), uHighlightCeiling);
        }

        Estimate directionGreen(ivec2 p, ivec2 axis, ivec2 offsets, float center) {
            ivec2 nearA = p + offsets.x * axis;
            ivec2 nearB = p + offsets.y * axis;
            bvec2 valid = bvec2(inImage(nearA), inImage(nearB));
            if (!any(valid)) return absent();

            // Beyond the adjacent green block the sampling line returns to the native colour.
            ivec2 farA = nearA - uBlockSize * axis;
            ivec2 farB = nearB + uBlockSize * axis;
            vec2 distances = vec2(abs(offsets));
            vec2 correctionDistance = distances / (distances + float(uBlockSize));
            vec2 farNative = vec2(
                inImage(farA) ? measured(farA) : center,
                inImage(farB) ? measured(farB) : center
            );
            vec2 green = vec2(valid.x ? measured(nearA) : 0.0, valid.y ? measured(nearB) : 0.0);
            vec2 luma = 0.5 * (green + mix(vec2(center), farNative, correctionDistance));
            vec2 spatial = distanceWeights(distances, valid);
            float greenAtCenter = dot(green, spatial) / (spatial.x + spatial.y);
            float centerLuma = 0.5 * (center + greenAtCenter);
            vec2 gradient = abs(vec2(centerLuma) - luma);
            float estimate = sabrePair(green, centerLuma, luma, gradient, distances, valid);
            float cost = dot(gradient, spatial) / (spatial.x + spatial.y);
            if (all(valid)) cost += abs(luma.x - luma.y) / (distances.x + distances.y);
            return Estimate(estimate, cost, true);
        }

        void main() {
            ivec2 tilePos = ivec2(gl_GlobalInvocationID.xy);
            if (tilePos.x >= uImageSize.x || tilePos.y >= uRowCount) return;
            ivec2 p = tilePos + ivec2(0, uFirstRow);
            int channel = cfaChannel(p);
            float rawValue = sensor(p, channel);
            float native = balanced(p, channel, rawValue);
            ivec2 dx = neighbourOffsets(p.x, uGlobalOrigin.x);
            ivec2 dy = neighbourOffsets(p.y, uGlobalOrigin.y);
            if (uHighlightReconstructionEnabled && rawValue > uHighlightClipThreshold) {
                float mask = smoothstep(uHighlightClipThreshold, 1.0, rawValue);
                native = mix(native, opposedSignal(p, channel, dx, dy, native), mask);
            }
            float green = native;
            if (channel == RED || channel == BLUE) {
                Estimate horizontal = directionGreen(p, ivec2(1, 0), dx, native);
                Estimate vertical = directionGreen(p, ivec2(0, 1), dy, native);
                green = min(sabreDirections(horizontal, vertical, native), uHighlightCeiling);
            }
            imageStore(uGreenTile, tilePos, uvec4(packHalf2x16(vec2(native, green)), 0u, 0u, 0u));
        }
    """.trimIndent()

    val chroma = """
        ${header.prependIndent("        ").trimStart()}

        layout(binding = 0) uniform highp usampler2D uGreenTile;
        layout(rgba16f, binding = 0) writeonly uniform highp image2D uOutput;
        uniform int uFirstGreenRow;
        uniform vec4 uCalculationGains;
        uniform float uHighlightCeiling;

        vec2 at(ivec2 p) {
            uint encoded = texelFetch(uGreenTile, p - ivec2(0, uFirstGreenRow), 0).r;
            return unpackHalf2x16(encoded);
        }

        Estimate chromaPair(ivec2 p, ivec2 offsetA, ivec2 offsetB, float green) {
            bvec2 valid = bvec2(inImage(p + offsetA), inImage(p + offsetB));
            if (!any(valid)) return absent();
            vec2 a = valid.x ? at(p + offsetA) : vec2(0.0);
            vec2 b = valid.y ? at(p + offsetB) : vec2(0.0);
            vec2 distances = vec2(length(vec2(offsetA)), length(vec2(offsetB)));
            vec2 spatial = distanceWeights(distances, valid);
            vec2 guides = vec2(a.y, b.y);
            vec2 gradient = abs(guides - green);
            float estimate = sabrePair(vec2(a.x, b.x), green, guides, gradient, distances, valid);
            float cost = dot(gradient, spatial) / (spatial.x + spatial.y);
            if (all(valid)) cost += abs(a.y - b.y) / (distances.x + distances.y);
            return Estimate(estimate, cost, true);
        }

        float reconstruct(ivec2 p, int channel, int target, ivec2 dx, ivec2 dy, vec2 own) {
            if (channel == target) return own.x;
            int flip = channel ^ target;
            if (flip == 1) {
                Estimate horizontal = chromaPair(p, ivec2(dx.x, 0), ivec2(dx.y, 0), own.y);
                return horizontal.valid ? horizontal.signal : own.y;
            }
            if (flip == 2) {
                Estimate vertical = chromaPair(p, ivec2(0, dy.x), ivec2(0, dy.y), own.y);
                return vertical.valid ? vertical.signal : own.y;
            }
            Estimate diagonalA = chromaPair(p, ivec2(dx.x, dy.x), ivec2(dx.y, dy.y), own.y);
            Estimate diagonalB = chromaPair(p, ivec2(dx.y, dy.x), ivec2(dx.x, dy.y), own.y);
            return sabreDirections(diagonalA, diagonalB, own.y);
        }

        void main() {
            ivec2 pos = ivec2(gl_GlobalInvocationID.xy);
            if (pos.x >= uImageSize.x || pos.y >= uRowCount) return;
            ivec2 p = pos + ivec2(0, uFirstRow);
            int channel = cfaChannel(p);
            ivec2 dx = neighbourOffsets(p.x, uGlobalOrigin.x);
            ivec2 dy = neighbourOffsets(p.y, uGlobalOrigin.y);
            vec2 own = at(p);
            vec3 rgb = min(vec3(
                reconstruct(p, channel, RED, dx, dy, own),
                own.y,
                reconstruct(p, channel, BLUE, dx, dy, own)
            ), uHighlightCeiling);
            float greenGain = channel == RED || channel == BLUE ?
                0.5 * (uCalculationGains.y + uCalculationGains.z) : uCalculationGains[channel];
            rgb /= vec3(uCalculationGains.x, greenGain, uCalculationGains.w);
            imageStore(uOutput, p, vec4(rgb, 1.0));
        }
    """.trimIndent()
}
