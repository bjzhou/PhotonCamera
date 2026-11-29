package com.hinnka.mycamera.processor

/** The temporal stage works in un-white-balanced, reference-exposure sensor space. */
internal object GlesMgcQuadBayerFusionShaders {
    private val cfa = """
        uniform ivec2 uRawSize;
        uniform int uCfaPattern;
        uniform int uBlockSize;

        ivec2 blockAt(ivec2 p) {
            return (p / uBlockSize) & 1;
        }

        int channelAt(ivec2 p) {
            ivec2 block = blockAt(p);
            return (block.x + 2 * block.y) ^ uCfaPattern;
        }

        float codeToFloat(uint code) {
            return uintBitsToFloat(0x4B000000u | code) - 8388608.0;
        }

        float sensorValue(highp usampler2D raw, ivec2 p, vec4 black, vec4 scale) {
            int channel = channelAt(p);
            return (codeToFloat(texelFetch(raw, p, 0).r) - black[channel]) * scale[channel];
        }
    """.trimIndent()

    val guide = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp usampler2D;
        uniform usampler2D uRaw;
        uniform vec4 uBlack;
        uniform vec4 uGuideScale;
        layout(location = 0) out int oGray;
        $cfa

        void main() {
            // A complete CFA repeat centered on the RAW/2 alignment texel has the
            // same color population on every phase. Use the nearest complete repeat
            // at the border as an extension of the valid guide.
            int period = 2 * uBlockSize;
            ivec2 base = clamp(2 * ivec2(gl_FragCoord.xy) + 1 - uBlockSize,
                               ivec2(0), uRawSize - period);
            float sum = 0.0;
            for (int y = 0; y < period; ++y) {
                for (int x = 0; x < period; ++x) {
                    sum += sensorValue(uRaw, base + ivec2(x, y), uBlack, uGuideScale);
                }
            }
            oGray = int(round(clamp(sum / float(period * period), 0.0, 1.0) * 16383.0));
        }
    """.trimIndent()

    val reference = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp usampler2D;
        uniform usampler2D uRaw;
        uniform vec4 uBlack;
        uniform vec4 uScale;
        layout(location = 0) out vec2 oSum;
        $cfa

        void main() {
            oSum = vec2(sensorValue(uRaw, ivec2(gl_FragCoord.xy), uBlack, uScale), 1.0);
        }
    """.trimIndent()

    val accumulate = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        precision highp usampler2D;
        precision highp isampler2D;
        uniform usampler2D uReference;
        uniform usampler2D uCurrent;
        uniform isampler2D uReferenceGuide;
        uniform isampler2D uCurrentGuide;
        uniform sampler2D uFlow;
        uniform vec4 uFlowScaleOffset;
        uniform vec4 uReferenceBlack;
        uniform vec4 uCurrentBlack;
        uniform vec4 uReferenceScale;
        uniform vec4 uCurrentScale;
        uniform vec4 uReferenceShot;
        uniform vec4 uReferenceRead;
        uniform vec4 uCurrentShot;
        uniform vec4 uCurrentRead;
        uniform vec2 uGuideNoise;
        uniform float uExposureGain;
        uniform ivec2 uProbeSize;
        layout(location = 0) out vec2 oSum;
        $cfa

        // Each canonical color is a rectangular lattice with unit steps inside each
        // block and a gap between blocks. The two green lattices keep their identity.
        ivec2 sameColorBracket(float position, int block, int size) {
            int period = 2 * uBlockSize;
            int start = block * uBlockSize;
            float relative = position - float(start);
            int cycleStart = int(floor(relative / float(period))) * period + start;
            int lo = min(int(floor(position)), cycleStart + uBlockSize - 1);
            int hi = lo == int(floor(position)) && lo < cycleStart + uBlockSize - 1
                ? lo + 1 : cycleStart + period;
            // At an exact sample the upper tap is unused. This includes the last
            // same-color pixel on the border.
            if (position == float(lo)) hi = lo;
            return ivec2(lo >= 0 ? lo : -1, hi < size ? hi : -1);
        }

        float interpolant(float position, ivec2 bracket) {
            return (position - float(bracket.x)) / float(max(bracket.y - bracket.x, 1));
        }

        float currentAt(ivec2 p) {
            return sensorValue(uCurrent, p, uCurrentBlack, uCurrentScale);
        }

        float guideAt(highp isampler2D guide, ivec2 p) {
            ivec2 site = clamp(p, ivec2(0), textureSize(guide, 0) - 1);
            return codeToFloat(uint(texelFetch(guide, site, 0).r)) / 16383.0;
        }

        float alignedGuide(vec2 p) {
            ivec2 origin = ivec2(floor(p));
            vec2 f = fract(p);
            float top = mix(guideAt(uCurrentGuide, origin),
                            guideAt(uCurrentGuide, origin + ivec2(1, 0)), f.x);
            float bottom = mix(guideAt(uCurrentGuide, origin + ivec2(0, 1)),
                               guideAt(uCurrentGuide, origin + ivec2(1, 1)), f.x);
            return mix(top, bottom, f.y);
        }

        void main() {
            oSum = vec2(0.0);
            ivec2 p = ivec2(gl_FragCoord.xy);
            vec2 size = vec2(uRawSize);
            if (uProbeSize.x > 0) {
                // Deterministic jitter prevents the sparse whole-frame probe from
                // sampling a single CFA phase on regular sensor dimensions.
                vec2 offset = vec2((p.x + 3 * p.y) & 7, (5 * p.x + p.y) & 7) / 8.0 + 0.0625;
                p = min(ivec2((vec2(p) + offset) * size / vec2(uProbeSize)), uRawSize - 1);
            }
            vec2 uv = (vec2(p) + 0.5) / size;
            vec3 flow = texture(uFlow, uv * uFlowScaleOffset.xy + uFlowScaleOffset.zw).rgb;
            vec2 delta = flow.xy * size;
            vec2 target = vec2(p) + delta;
            if (any(lessThan(target, vec2(0.0))) ||
                any(greaterThan(target, size - 1.0))) return;

            ivec2 block = blockAt(p);
            ivec2 bx = sameColorBracket(target.x, block.x, uRawSize.x);
            ivec2 by = sameColorBracket(target.y, block.y, uRawSize.y);
            if (any(lessThan(ivec4(bx, by), ivec4(0)))) return;
            vec2 f = vec2(interpolant(target.x, bx), interpolant(target.y, by));
            vec4 taps = vec4(currentAt(ivec2(bx.x, by.x)), currentAt(ivec2(bx.y, by.x)),
                             currentAt(ivec2(bx.x, by.y)), currentAt(ivec2(bx.y, by.y)));
            float current = mix(mix(taps.x, taps.y, f.x), mix(taps.z, taps.w, f.x), f.y);
            float reference = sensorValue(uReference, p, uReferenceBlack, uReferenceScale);
            // Saturated measurements are censored. Keep the reference on clipping
            // so reconstruction receives the same highlight information as single RAW.
            if (reference >= 1.0 || any(greaterThanEqual(taps, vec4(1.0)))) return;
            current *= uExposureGain;

            int channel = channelAt(p);
            float referenceVar = uReferenceRead[channel] + uReferenceShot[channel] * max(reference, 0.0);
            float currentVar = uCurrentRead[channel] + uCurrentShot[channel] * max(current, 0.0);
            float currentCodeStep = uCurrentScale[channel] * uExposureGain;
            float quantizationVar = (uReferenceScale[channel] * uReferenceScale[channel] +
                currentCodeStep * currentCodeStep) / 12.0;
            float rawSigma = sqrt(max(referenceVar + currentVar + quantizationVar, 1.0e-10));
            float rawConfidence = 1.0 - smoothstep(2.5, 5.0, abs(current - reference) / rawSigma);

            ivec2 guideP = p / 2;
            float referenceGuide = guideAt(uReferenceGuide, guideP);
            float candidateGuide = alignedGuide(vec2(guideP) + delta * 0.5);
            float guideDelta = abs(referenceGuide - candidateGuide);
            float guideSigma = sqrt(max(uGuideNoise.x * referenceGuide + uGuideNoise.y, 1.0e-10));
            float guideConfidence = 1.0 - smoothstep(2.5, 5.0, guideDelta / guideSigma);
            // The flow field is tile-wise. At a displacement discontinuity, confidence
            // needs agreement from both the complete-CFA guide and the actual site.
            float variationPixels = flow.z * min(size.x, size.y);
            float weight = rawConfidence * mix(
                guideConfidence, guideConfidence * guideConfidence,
                smoothstep(1.0, 4.0, variationPixels)
            );
            oSum = vec2(current * weight, weight);
        }
    """.trimIndent()

    val normalizedMosaic = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        uniform sampler2D uAccumulation;
        uniform float uWhiteLevel;
        uniform ivec2 uOrigin;
        layout(location = 0) out uint oRaw;

        void main() {
            vec2 sum = texelFetch(uAccumulation, ivec2(gl_FragCoord.xy) + uOrigin, 0).rg;
            oRaw = uint(round(clamp(sum.x / sum.y * uWhiteLevel, 0.0, 65535.0)));
        }
    """.trimIndent()

    val packRgb = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        uniform sampler2D uRgb;
        uniform ivec2 uOrigin;
        layout(location = 0) out uvec4 oRgb;

        void main() {
            vec3 rgb = texelFetch(uRgb, ivec2(gl_FragCoord.xy) + uOrigin, 0).rgb;
            oRgb = uvec4(uvec3(round(clamp(rgb, 0.0, 1.0) * 65535.0)), 65535u);
        }
    """.trimIndent()
}
