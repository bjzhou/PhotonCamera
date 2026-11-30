package com.hinnka.mycamera.processor

/** Directly gathers each frame's measured Quad CFA sites into the output grid. */
internal object GlesMgcQuadBayerRgbAccumulationShaders {
    val accumulate = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        precision highp isampler2D;
        precision highp usampler2D;

        uniform usampler2D uRaw;
        uniform isampler2D uReferenceGuide;
        uniform isampler2D uCurrentGuide;
        uniform sampler2D uFlow;
        uniform ivec2 uRawSize;
        uniform int uCfaPattern;
        uniform int uBlockSize;
        uniform int uOutputOriginY;
        uniform int uSourceOriginY;
        uniform int uSourceRows;
        uniform int uReferenceGuideOriginY;
        uniform int uCurrentGuideOriginY;
        uniform int uCurrentGuideRows;
        uniform bool uIsReference;
        uniform vec4 uBlack;
        uniform vec4 uScale;
        uniform float uWhiteLevel;
        uniform vec4 uCalculationGains;
        uniform float uExposureGain;
        uniform vec4 uFlowScaleOffset;
        uniform vec2 uGuideNoise;

        // Additive MRT. All three attachments keep the R, Gr, Gb, B phase order.
        layout(location = 0) out vec4 oSignalSum;
        layout(location = 1) out vec4 oWeightSum;
        layout(location = 2) out vec4 oDonorSupport;

        float codeToFloat(uint code) {
            return uintBitsToFloat(0x4B000000u | code) - 8388608.0;
        }

        int channelAt(ivec2 p) {
            ivec2 block = (p / uBlockSize) & 1;
            return (block.x + 2 * block.y) ^ uCfaPattern;
        }

        // A guide texel is centred at RAW coordinate 2*q + 0.5. Clamp to the
        // full image before addressing the resident part of the guide.
        float guideAt(isampler2D guide, ivec2 site, int originY, ivec2 last) {
            ivec2 global = clamp(site, ivec2(0), last);
            int code = texelFetch(guide, global - ivec2(0, originY), 0).r;
            return codeToFloat(uint(code)) / 16383.0;
        }

        vec4 guidePatch(isampler2D guide, ivec2 p, int originY, ivec2 last) {
            return vec4(
                guideAt(guide, p, originY, last),
                guideAt(guide, p + ivec2(1, 0), originY, last),
                guideAt(guide, p + ivec2(0, 1), originY, last),
                guideAt(guide, p + ivec2(1, 1), originY, last)
            );
        }

        float guideValue(vec4 samples, vec2 f) {
            return mix(mix(samples.x, samples.y, f.x), mix(samples.z, samples.w, f.x), f.y);
        }

        vec3 structureTensor(vec4 samples) {
            vec2 dx = 0.5 * (samples.yw - samples.xz);
            vec2 dy = 0.5 * (samples.zw - samples.xy);
            return vec3(
                0.5 * dot(dx, dx),
                0.5 * dot(dy, dy),
                0.25 * (dx.x + dx.y) * (dy.x + dy.y)
            );
        }

        float kernelWeight(vec2 d, vec3 tensor, float noise) {
            float trace = tensor.x + tensor.y;
            float acrossEdge = dot(tensor, vec3(d.x * d.x, d.y * d.y, 2.0 * d.x * d.y));
            // Width is measured in physical pixels; a larger CFA block extends
            // the search for coverage without broadening the detail kernel.
            float penalty = 3.0 * dot(d, d) + 2.1 * max(acrossEdge, 0.0) / (trace + 9.0 * noise);
            // Taper the final part of the footprint so that changing the closest
            // integer centre at half-pixel alignment gives a continuous kernel.
            vec2 taper = clamp(vec2(float(uBlockSize) + 0.5) - abs(d), 0.0, 1.0);
            return exp2(-penalty) * taper.x * taper.y;
        }

        void main() {
            oSignalSum = vec4(0.0);
            oWeightSum = vec4(0.0);
            oDonorSupport = vec4(0.0);
            ivec2 p = ivec2(gl_FragCoord.xy) + ivec2(0, uOutputOriginY);
            vec2 size = vec2(uRawSize);
            vec3 flow = vec3(0.0);
            if (!uIsReference) {
                vec2 uv = (vec2(p) + 0.5) / size;
                flow = texture(uFlow, uv * uFlowScaleOffset.xy + uFlowScaleOffset.zw).rgb;
            }
            vec2 target = vec2(p) + flow.xy * size;
            if (any(lessThan(target, vec2(0.0))) ||
                any(greaterThan(target, size - 1.0))) return;

            ivec2 guideLast = uRawSize / 2 - 1;
            vec2 refGuidePos = (vec2(p) - 0.5) * 0.5;
            vec4 refPatch = guidePatch(uReferenceGuide, ivec2(floor(refGuidePos)),
                                       uReferenceGuideOriginY, guideLast);
            float refGuide = guideValue(refPatch, fract(refGuidePos));
            float noise = max(uGuideNoise.x * refGuide + uGuideNoise.y, 1.0e-10);
            float confidence = 1.0;
            if (!uIsReference) {
                vec2 guidePos = (target - 0.5) * 0.5;
                ivec2 origin = ivec2(floor(guidePos));
                int first = clamp(origin.y, 0, guideLast.y) - uCurrentGuideOriginY;
                int last = clamp(origin.y + 1, 0, guideLast.y) - uCurrentGuideOriginY;
                if (first < 0 || last >= uCurrentGuideRows) return;
                vec4 samples = guidePatch(uCurrentGuide, origin, uCurrentGuideOriginY, guideLast);
                float residual = abs(guideValue(samples, fract(guidePos)) - refGuide);
                confidence = 1.0 - smoothstep(2.5, 5.0, residual * inversesqrt(noise));
                float flowVariation = flow.z * min(size.x, size.y);
                confidence = mix(confidence, confidence * confidence, smoothstep(1.0, 4.0, flowVariation));
                if (confidence <= 0.0) return;
            }

            vec3 tensor = structureTensor(refPatch);
            ivec2 centre = ivec2(floor(target + 0.5));
            vec4 signalSum = vec4(0.0);
            vec4 weightSum = vec4(0.0);
            vec4 strongestTap = vec4(0.0);
            ivec2 first = max(centre - uBlockSize, ivec2(0, uSourceOriginY));
            ivec2 last = min(centre + uBlockSize, ivec2(
                uRawSize.x - 1, min(uRawSize.y, uSourceOriginY + uSourceRows) - 1
            ));
            for (int y = first.y; y <= last.y; ++y) {
                for (int x = first.x; x <= last.x; ++x) {
                    ivec2 site = ivec2(x, y);
                    int channel = channelAt(site);
                    float code = codeToFloat(texelFetch(uRaw, site - ivec2(0, uSourceOriginY), 0).r);
                    // Saturation is censored at this frame's sensor white level,
                    // independently of its reference-exposure calculation scale.
                    if (code >= uWhiteLevel) continue;
                    float sampleValue = (code - uBlack[channel]) * uScale[channel];
                    float weight = kernelWeight(vec2(site) - target, tensor, noise);
                    float signal = sampleValue * uExposureGain * uCalculationGains[channel];
                    signalSum[channel] += weight * signal;
                    weightSum[channel] += weight;
                    strongestTap[channel] = max(strongestTap[channel], weight);
                }
            }

            // One frame cannot provide more than one unit of temporal weight per
            // phase. The best tap records spatial support without counting several
            // correlated taps in a block as independent donor frames.
            vec4 normalizer = confidence / max(weightSum, vec4(1.0));
            oSignalSum = signalSum * normalizer;
            oWeightSum = weightSum * normalizer;
            if (!uIsReference) oDonorSupport = confidence * strongestTap;
        }
    """.trimIndent()
}
