package com.hinnka.mycamera.processor

/** Resolves measured phase statistics in the linear, calculation-white-balanced camera domain. */
internal object GlesMgcQuadBayerRgbResolveShaders {
    private val reference = """
        uniform ivec2 uRawSize;
        uniform int uCfaPattern;
        uniform int uBlockSize;
        uniform int uReferenceOriginY;
        uniform int uReferenceRows;
        uniform highp usampler2D uReference;
        uniform vec4 uReferenceBlack;
        uniform vec4 uReferenceScale;
        uniform vec4 uCalculationGains;
        uniform float uWhiteLevel;
        uniform int uGuideOriginY;

        int channelAt(ivec2 p) {
            ivec2 block = (p / uBlockSize) & 1;
            return (block.x + 2 * block.y) ^ uCfaPattern;
        }

        float referenceSensor(ivec2 p, int channel) {
            uint code = texelFetch(uReference, p - ivec2(0, uReferenceOriginY), 0).r;
            // Exact 16-bit integer conversion on drivers with narrow sampler lowering.
            float sampleCode = uintBitsToFloat(0x4B000000u | code) - 8388608.0;
            if (sampleCode >= uWhiteLevel) return 1.0;
            return max(sampleCode - uReferenceBlack[channel], 0.0) * uReferenceScale[channel];
        }
    """.trimIndent()

    /** A co-sited, low-frequency estimate of the four CFA phases on the block grid. */
    val colorGuide = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp usampler2D;
        layout(location = 0) out vec4 oPhase;
        ${reference.prependIndent("        ").trimStart()}

        int extendPhase(int site, int extent, int period) {
            int phase = site & (period - 1);
            return clamp(site - phase, 0, extent - period) + phase;
        }

        void main() {
            ivec2 block = ivec2(gl_FragCoord.xy) + ivec2(0, uGuideOriginY);
            int period = 2 * uBlockSize;
            ivec2 center = block * uBlockSize + uBlockSize / 2;
            vec4 sum = vec4(0.0);
            vec4 weight = vec4(0.0);
            // With two centered periods and a 1:3:1 footprint, each phase has
            // the same spatial center, total weight and second moment.
            for (int y = -period; y < period; ++y) {
                int sy = extendPhase(center.y + y, uRawSize.y, period);
                if (sy < uReferenceOriginY || sy >= uReferenceOriginY + uReferenceRows) continue;
                float wy = y >= -uBlockSize && y < uBlockSize ? 3.0 : 1.0;
                for (int x = -period; x < period; ++x) {
                    int sx = extendPhase(center.x + x, uRawSize.x, period);
                    float w = wy * (x >= -uBlockSize && x < uBlockSize ? 3.0 : 1.0);
                    ivec2 p = ivec2(sx, sy);
                    int channel = channelAt(p);
                    sum[channel] += referenceSensor(p, channel) * w;
                    weight[channel] += w;
                }
            }
            oPhase = sum / max(weight, vec4(1.0)) * uCalculationGains;
        }
    """.trimIndent()

    val resolve = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        precision highp usampler2D;
        layout(location = 0) out vec4 oRgb;
        ${reference.prependIndent("        ").trimStart()}

        uniform highp sampler2D uSum;
        uniform highp sampler2D uWeight;
        uniform highp sampler2D uSupport;
        uniform highp sampler2D uColorGuide;
        uniform highp sampler2D uLensShadingMap;
        uniform bool uLensShadingEnabled;
        uniform vec2 uLensShadingMapSize;
        uniform vec4 uReferenceShot;
        uniform vec4 uReferenceRead;
        uniform int uOutputOriginY;
        uniform int uAccumulationOriginY;
        uniform int uAccumulationRows;
        uniform int uGuideRows;

        const vec3 LUMA = vec3(0.25, 0.5, 0.25);
        const float HIGHLIGHT_THRESHOLD = 0.985;
        const float HIGHLIGHT_CEILING = 8.0;

        vec3 phaseRgb(vec4 samples) {
            return vec3(samples.r, 0.5 * (samples.g + samples.b), samples.a);
        }

        vec4 phaseColor(ivec2 p) {
            ivec2 origin = ivec2(0, uGuideOriginY);
            ivec2 size = ivec2(uRawSize.x / uBlockSize, uGuideRows);
            return texelFetch(uColorGuide, clamp(p - origin, ivec2(0), size - 1), 0);
        }

        vec4 variance(vec4 signal) {
            vec4 gain = uCalculationGains;
            vec4 step = gain * uReferenceScale;
            return uReferenceRead * gain * gain + uReferenceShot * gain * max(signal, vec4(0.0)) +
                step * step * (1.0 / 12.0);
        }

        vec2 chromaOf(vec3 rgb, float noiseFloor) {
            return (rgb.rb - vec2(rgb.g)) / (4.0 * dot(rgb, LUMA) + noiseFloor);
        }

        vec3 rgbOf(float y, vec2 difference) {
            float g = y - (difference.x + difference.y) * 0.25;
            return vec3(g + difference.x, g, g + difference.y);
        }

        // Map invalid chroma to the physical RGB range along the fixed-luma plane.
        vec3 atLuma(float y, vec2 difference) {
            vec3 offsets = rgbOf(0.0, difference);
            float low = min(min(offsets.r, offsets.g), offsets.b);
            float high = max(max(offsets.r, offsets.g), offsets.b);
            float scale = min(min(y / max(-low, 1e-6), (HIGHLIGHT_CEILING - y) /
                max(high, 1e-6)), 1.0);
            return vec3(y) + offsets * max(scale, 0.0);
        }

        float imbalance(vec4 signal, vec4 var) {
            return abs(signal.g - signal.b) / sqrt(max(var.g + var.b, 1e-8));
        }

        float maxComponent(vec4 value) {
            return max(max(value.r, value.g), max(value.b, value.a));
        }

        float referenceDetail(ivec2 p, int channel, float signal, float sigma) {
            int period = 2 * uBlockSize;
            const ivec2 AXIS[4] = ivec2[4](ivec2(1, 0), ivec2(-1, 0), ivec2(0, 1), ivec2(0, -1));
            ivec2 lo = ivec2(0, uReferenceOriginY);
            ivec2 hi = ivec2(uRawSize.x, uReferenceOriginY + uReferenceRows);
            float contrast = 0.0;
            for (int i = 0; i < 4; ++i) {
                ivec2 site = p + period * AXIS[i];
                if (any(lessThan(site, lo)) || any(greaterThanEqual(site, hi))) continue;
                float neighbor = referenceSensor(site, channel) * uCalculationGains[channel];
                contrast = max(contrast, abs(neighbor - signal) / max(max(neighbor, signal), 0.02));
            }
            float relativeNoise = sigma / max(signal, 0.05);
            return smoothstep(max(3.0 * relativeNoise, 0.06), max(6.0 * relativeNoise, 0.20), contrast);
        }

        vec2 gatherPrior(ivec2 p, int channel, float nativeSignal, float noiseFloor, out float consistency) {
            ivec2 q = p / uBlockSize;
            vec2 site = (vec2(p) + 0.5) / float(uBlockSize) - 0.5;
            vec4 center = phaseColor(q);
            float matchScale = max(4.0 * noiseFloor, 0.12 * max(center[channel], nativeSignal));
            vec2 gradient = vec2(
                dot(phaseRgb(phaseColor(q + ivec2(1, 0)) - phaseColor(q - ivec2(1, 0))), LUMA),
                dot(phaseRgb(phaseColor(q + ivec2(0, 1)) - phaseColor(q - ivec2(0, 1))), LUMA)
            );
            float gradientScale = max(8.0 * noiseFloor, 0.20 * dot(phaseRgb(center), LUMA));
            vec2 oriented = gradient / max(gradientScale, 1e-4);
            vec2 sum = vec2(0.0);
            float strength = 0.0;
            float total = 0.0;
            for (int y = -1; y <= 1; ++y) {
                for (int x = -1; x <= 1; ++x) {
                    ivec2 donor = q + ivec2(x, y);
                    vec4 phase = phaseColor(donor);
                    vec2 delta = vec2(donor) - site;
                    float across = dot(delta, oriented);
                    float match = (phase[channel] - nativeSignal) / max(matchScale, 1e-4);
                    vec2 chroma = chromaOf(phaseRgb(phase), noiseFloor);
                    float alias = smoothstep(3.0, 8.0, imbalance(phase, variance(phase)));
                    float w = (1.0 - 0.65 * alias) /
                        (1.0 + dot(delta, delta) + across * across + match * match);
                    sum += chroma * w;
                    strength += length(chroma) * w;
                    total += w;
                }
            }
            vec2 chroma = sum / max(total, 1e-6);
            consistency = length(sum) / max(strength, 1e-6);
            // Disagreeing chroma from nearby co-sited footprints cannot explain
            // the reference's high-frequency native signal.
            return chroma * mix(0.4, 1.0, consistency);
        }

        float highlightFallback(float nativeSignal, float sensor, int channel, vec4 phase) {
            if (sensor <= HIGHLIGHT_THRESHOLD) return nativeSignal;
            vec3 rgb = phaseRgb(phase);
            vec2 opposed = channel == 0 ? rgb.gb : (channel == 3 ? rgb.rg : rgb.rb);
            float recovered = pow(0.5 * dot(pow(opposed, vec2(1.0 / 3.0)), vec2(1.0)), 3.0);
            return mix(nativeSignal, max(nativeSignal, recovered), smoothstep(HIGHLIGHT_THRESHOLD, 1.0, sensor));
        }

        // If the unclipped colors support a neutral highlight, their level can
        // also restore the missing clipped color. Fully censored reference values
        // give only a common lower bound, not independent color measurements.
        vec2 neutralHighlight(vec4 phase, vec4 mean, vec4 weight, float noiseFloor) {
            vec4 clipped = smoothstep(vec4(HIGHLIGHT_THRESHOLD), vec4(1.0), phase / uCalculationGains);
            float clipAmount = maxComponent(clipped);
            if (clipAmount <= 0.0) return vec2(0.0);

            float clipFloor = maxComponent(clipped * uCalculationGains);
            float fullClip = min(min(clipped.r, clipped.g), min(clipped.b, clipped.a));
            if (maxComponent(weight) <= 1e-6) return vec2(clipFloor, fullClip);

            vec4 measured = smoothstep(vec4(0.03), vec4(0.35), weight);
            vec4 confidence = max(vec4(1.0) - clipped, measured);
            vec4 estimatePhase = mix(phase, mean, measured);
            vec3 useColor = vec3(confidence.r, max(confidence.g, confidence.b), confidence.a);
            vec3 valid = vec3(estimatePhase.r, dot(estimatePhase.gb, confidence.gb) /
                max(confidence.g + confidence.b, 1e-6), estimatePhase.a);
            float observedColors = dot(useColor, vec3(1.0));
            float estimate = dot(valid, useColor) / max(observedColors, 1e-6);
            float maxError = max(max(useColor.r * abs(valid.r - estimate), useColor.g * abs(valid.g - estimate)),
                useColor.b * abs(valid.b - estimate));
            float tolerance = max(5.0 * noiseFloor, 0.025 * estimate);
            float neutral = (1.0 - smoothstep(tolerance, 2.0 * tolerance, maxError)) *
                smoothstep(1.0, 1.75, observedColors);
            neutral *= smoothstep(clipFloor - 2.0 * tolerance, clipFloor, estimate) * clipAmount;
            return vec2(max(estimate, clipFloor), neutral);
        }

        vec3 cameraRgb(ivec2 p, int channel, vec3 rgb) {
            float greenGain = channel == 1 || channel == 2 ? uCalculationGains[channel] :
                0.5 * (uCalculationGains.y + uCalculationGains.z);
            rgb /= vec3(uCalculationGains.x, greenGain, uCalculationGains.w);
            if (uLensShadingEnabled) {
                vec2 extent = max(vec2(uRawSize) - 1.0, vec2(1.0));
                vec2 index = vec2(p) / extent * max(uLensShadingMapSize - 1.0, vec2(0.0));
                vec4 shading = texture(uLensShadingMap, (index + 0.5) / uLensShadingMapSize);
                rgb *= vec3(shading.x, shading[1 + (p.y & 1)], shading.w);
            }
            return max(rgb, vec3(0.0));
        }

        void main() {
            ivec2 p = ivec2(gl_FragCoord.xy) + ivec2(0, uOutputOriginY);
            ivec2 sumPos = ivec2(p.x, clamp(p.y - uAccumulationOriginY, 0, uAccumulationRows - 1));
            int channel = channelAt(p);
            float sensor = referenceSensor(p, channel);
            float nativeSignal = sensor * uCalculationGains[channel];
            vec4 phase = phaseColor(p / uBlockSize);
            vec4 phaseVariance = variance(phase);
            float noiseFloor = max(0.0001, sqrt(dot(phaseVariance, vec4(0.25))));
            float coherence;
            vec2 priorChroma = gatherPrior(p, channel, nativeSignal, noiseFloor, coherence);

            // The inverse of normalized YCCD gives a unit-luma local color model.
            // Fitting all measured phases to this model puts their fine detail on
            // one scale even where green has few observations.
            vec3 unitRgb = atLuma(1.0, 4.0 * priorChroma);
            vec4 unit = unitRgb.rggb;
            vec4 w = max(texelFetch(uWeight, sumPos, 0), vec4(0.0));
            vec4 sum = max(texelFetch(uSum, sumPos, 0), vec4(0.0));
            vec4 donor = clamp(texelFetch(uSupport, sumPos, 0), vec4(0.0), w);
            vec4 mean = sum / max(w, vec4(1e-6));
            // Relative phase coverage rejects many copies of the same weak off-
            // center samples as evidence for a spatially well-covered footprint.
            vec4 support = donor / max(1.0, maxComponent(donor));
            vec3 covered = smoothstep(vec3(0.10), vec3(0.80), vec3(support.r, max(support.g, support.b), support.a));
            float modelNative = unit[channel];
            float referenceValue = highlightFallback(nativeSignal, sensor, channel, phase);
            float anchorY = referenceValue / max(modelNative, 0.05);
            float refNoise = sqrt(max(variance(vec4(nativeSignal))[channel], 1e-8));
            float matchScale = max(5.0 * refNoise, 0.08 * referenceValue);
            vec4 residual = (mean - anchorY * unit) / max(matchScale, 1e-4);
            vec4 agreeWithReference = 1.0 / (1.0 + residual * residual);
            float nativeReliability = (1.0 - smoothstep(HIGHLIGHT_THRESHOLD, 1.0, sensor)) *
                smoothstep(0.05, 0.3, modelNative);
            float detail = referenceDetail(p, channel, nativeSignal, refNoise);
            float referenceGate = nativeReliability * mix(0.55, 1.0, detail);
            float anchor = max(3.0 / (1.0 + 2.0 * donor[channel]), 3.0 * nativeReliability * detail);
            vec4 fitWeight = w * mix(vec4(1.0), agreeWithReference, referenceGate);
            // Keep a clipped reference as an anchor for the fallback estimate
            // only when there is little measured donor support at that position.
            float fitAnchor = anchor * mix(0.25, 1.0, nativeReliability);
            float fitSum = dot(unit * fitWeight, mean) + fitAnchor * modelNative * referenceValue;
            float fitNorm = dot(unit * unit, fitWeight) + fitAnchor * modelNative * modelNative;
            float fitY = fitNorm > 1e-6 ? fitSum / fitNorm : dot(phaseRgb(phase), LUMA);

            vec3 predicted = atLuma(clamp(fitY, 0.0, HIGHLIGHT_CEILING), 4.0 * fitY * priorChroma);
            vec4 filled = mix(predicted.rggb, mean, step(vec4(1e-6), w));
            float grWeight = smoothstep(0.0, 0.5, donor.g);
            float gbWeight = smoothstep(0.0, 0.5, donor.b);
            float green = (filled.g * (0.5 + grWeight) + filled.b * (0.5 + gbWeight)) /
                (1.0 + grWeight + gbWeight);
            vec3 measured = vec3(filled.r, green, filled.a);
            vec2 measuredChroma = chromaOf(measured, noiseFloor);
            vec2 colorCoverage = min(covered.rb, vec2(covered.g));
            float phaseAlias = smoothstep(3.0, 8.0, imbalance(filled, variance(filled))) *
                smoothstep(0.1, 0.4, min(w.g, w.b));
            // Support coherent colored edges when the measured shade agrees in
            // hue with the wider footprint, even if it has greater contrast.
            float hue = dot(measuredChroma, priorChroma) /
                max(length(measuredChroma) * length(priorChroma), 1e-6);
            float colorEvidence = coherence * smoothstep(0.018, 0.055, length(priorChroma)) *
                smoothstep(0.75, 0.95, hue);
            float reliableColor = 1.0 - phaseAlias * (1.0 - colorEvidence);
            // Weak spatial weights can still represent real color on thin
            // colored features. Require matching hue in the independently
            // phase-balanced RAW guide and independent aligned samples before
            // trusting much weaker weights than a single mosaic can provide.
            vec2 pairWeight = min(w.ra, vec2(max(w.g, w.b)));
            float independent = smoothstep(0.02, 0.25, maxComponent(donor));
            vec2 measuredColor = colorEvidence *
                smoothstep(vec2(0.00005), vec2(0.01), pairWeight) * independent;
            vec2 referenceColor = colorEvidence * smoothstep(vec2(0.04), vec2(0.4), pairWeight);
            vec2 chroma = mix(priorChroma, measuredChroma,
                max(colorCoverage, max(referenceColor, measuredColor)) * reliableColor);
            // Fully covered co-sited observations give the best luma at real
            // color edges. Chroma filtering below does not change this choice.
            float allCovered = min(covered.r, min(covered.g, covered.b));
            float spatialAgreement = dot(donor, agreeWithReference) / max(dot(donor, vec4(1.0)), 1e-6);
            float completeColor = min(measuredColor.x, measuredColor.y);
            float lumaCoverage = max(
                allCovered * mix(1.0, smoothstep(0.28, 0.8, spatialAgreement), referenceGate),
                completeColor
            );
            float y = clamp(mix(fitY, dot(measured, LUMA), lumaCoverage), 0.0, HIGHLIGHT_CEILING);
            if (sensor > HIGHLIGHT_THRESHOLD && allCovered < 1.0) {
                float clippedLowerY = nativeSignal / max(unit[channel], 0.25);
                y = mix(y, max(y, min(clippedLowerY, HIGHLIGHT_CEILING)),
                    smoothstep(HIGHLIGHT_THRESHOLD, 1.0, sensor) * (1.0 - allCovered));
            }
            vec2 highlight = neutralHighlight(phase, mean, w, noiseFloor);
            y = mix(y, min(highlight.x, HIGHLIGHT_CEILING), highlight.y);
            chroma *= 1.0 - highlight.y;
            vec3 rgb = atLuma(y, (4.0 * y + noiseFloor) * chroma);
            oRgb = vec4(cameraRgb(p, channel, rgb), 1.0);
        }
    """.trimIndent()
}
