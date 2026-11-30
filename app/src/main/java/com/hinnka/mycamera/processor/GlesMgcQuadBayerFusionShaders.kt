package com.hinnka.mycamera.processor

/** Alignment guides, frame admission and packed output for native Quad Bayer bursts. */
internal object GlesMgcQuadBayerFusionShaders {
    private val cfa = """
        uniform ivec2 uRawSize;
        uniform int uCfaPattern;
        uniform int uBlockSize;

        int channelAt(ivec2 p) {
            ivec2 block = (p / uBlockSize) & 1;
            return (block.x + 2 * block.y) ^ uCfaPattern;
        }

        float codeToFloat(uint code) {
            return uintBitsToFloat(0x4B000000u | code) - 8388608.0;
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
        uniform int uRawOriginY;
        uniform int uGuideOriginY;
        layout(location = 0) out int oGray;
        ${cfa.prependIndent("        ").trimStart()}

        void main() {
            // A complete CFA repeat centered on the RAW/2 alignment texel has the
            // same color population on every phase. Use the nearest complete repeat
            // at the border as an extension of the valid guide.
            int period = 2 * uBlockSize;
            ivec2 guideP = ivec2(gl_FragCoord.xy) + ivec2(0, uGuideOriginY);
            ivec2 base = clamp(2 * guideP + 1 - uBlockSize,
                               ivec2(0), uRawSize - period);
            float sum = 0.0;
            for (int y = 0; y < period; ++y) {
                for (int x = 0; x < period; ++x) {
                    ivec2 p = base + ivec2(x, y);
                    int channel = channelAt(p);
                    float code = codeToFloat(texelFetch(uRaw, p - ivec2(0, uRawOriginY), 0).r);
                    sum += (code - uBlack[channel]) * uGuideScale[channel];
                }
            }
            oGray = int(round(clamp(sum / float(period * period), 0.0, 1.0) * 16383.0));
        }
    """.trimIndent()

    val admission = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        precision highp isampler2D;
        uniform isampler2D uReferenceGuide;
        uniform isampler2D uCurrentGuide;
        uniform sampler2D uFlow;
        uniform vec4 uFlowScaleOffset;
        uniform vec2 uGuideNoise;
        uniform ivec2 uRawSize;
        uniform ivec2 uProbeSize;
        layout(location = 0) out vec2 oSupport;

        float guideAt(isampler2D guide, ivec2 p) {
            int code = texelFetch(guide, clamp(p, ivec2(0), textureSize(guide, 0) - 1), 0).r;
            return (uintBitsToFloat(0x4B000000u | uint(code)) - 8388608.0) / 16383.0;
        }

        float guideValue(isampler2D guide, vec2 raw) {
            vec2 q = (raw - 0.5) * 0.5;
            ivec2 p = ivec2(floor(q));
            vec2 t = fract(q);
            float top = mix(guideAt(guide, p), guideAt(guide, p + ivec2(1, 0)), t.x);
            float bottom = mix(guideAt(guide, p + ivec2(0, 1)), guideAt(guide, p + 1), t.x);
            return mix(top, bottom, t.y);
        }

        void main() {
            oSupport = vec2(0.0);
            ivec2 grid = ivec2(gl_FragCoord.xy);
            vec2 offset = vec2((grid.x + 3 * grid.y) & 7, (5 * grid.x + grid.y) & 7) / 8.0 + 0.0625;
            vec2 size = vec2(uRawSize);
            vec2 p = min(floor((vec2(grid) + offset) * size / vec2(uProbeSize)), size - 1.0);
            vec3 flow = texture(uFlow, ((p + 0.5) / size) * uFlowScaleOffset.xy + uFlowScaleOffset.zw).rgb;
            vec2 target = p + flow.xy * size;
            if (any(lessThan(target, vec2(0.0))) || any(greaterThan(target, size - 1.0))) return;

            float reference = guideValue(uReferenceGuide, p);
            float residual = abs(guideValue(uCurrentGuide, target) - reference);
            float noise = max(uGuideNoise.x * reference + uGuideNoise.y, 1e-10);
            float trust = 1.0 - smoothstep(2.5, 5.0, residual * inversesqrt(noise));
            float variation = flow.z * min(size.x, size.y);
            trust = mix(trust, trust * trust, smoothstep(1.0, 4.0, variation));
            oSupport = vec2(residual, trust);
        }
    """.trimIndent()

    val flowRowBounds = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        uniform sampler2D uFlow;
        layout(location = 0) out vec2 oBounds;

        void main() {
            int y = int(gl_FragCoord.y);
            float first = texelFetch(uFlow, ivec2(0, y), 0).y;
            oBounds = vec2(first);
            int width = textureSize(uFlow, 0).x;
            for (int x = 1; x < width; ++x) {
                float dy = texelFetch(uFlow, ivec2(x, y), 0).y;
                oBounds = vec2(min(oBounds.x, dy), max(oBounds.y, dy));
            }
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
