package com.hinnka.mycamera.processor

/** Lanczos output sampling for native YCbCr burst results and HDR side exposures. */
internal object GlesYuvOutputShaders {
    /** Normalize native-grid samples before interpolation: merge confidence is not image alpha. */
    val lanczosOutput = buildLanczosOutput("""
        vec3 lanczosSource(ivec2 p) {
            vec4 a = texelFetch(uAccumulator, clamp(p, ivec2(0), uInputSize - 1), 0);
            return a.a > 1.0e-4 ? clamp(a.rgb / a.a, 0.0, 1.0) : vec3(0.0, 0.5, 0.5);
        }
    """.trimIndent())

    val lanczosFrameOutput = buildLanczosOutput("""
        vec3 lanczosSource(ivec2 p) {
            p = clamp(p, ivec2(0), uInputSize - 1);
            float y = texelFetch(uCurrentY, p, 0).r;
            vec2 cbcr = texelFetch(uCurrentCbCr, p / 2, 0).rg;
            return vec3(y, cbcr);
        }
    """.trimIndent())

    private fun buildLanczosOutput(source: String) = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        uniform sampler2D uAccumulator;
        uniform sampler2D uCurrentY;
        uniform sampler2D uCurrentCbCr;
        uniform ivec2 uInputSize;
        uniform vec3 uTransformX;
        uniform vec3 uTransformY;
        uniform int uIsP010;
        out vec4 oColor;

        ${source.prependIndent("        ")}
        ${GlesLanczosResampling.sampleRgb.prependIndent("        ")}

        void main() {
            vec2 p = gl_FragCoord.xy - vec2(0.5);
            vec2 sourcePosition = vec2(dot(vec3(p, 1.0), uTransformX),
                                       dot(vec3(p, 1.0), uTransformY));
            vec3 ycc = sampleLanczosRgb(sourcePosition);
            float cb = ycc.y - 0.5;
            float cr = ycc.z - 0.5;
            vec3 rgb = uIsP010 != 0
                ? vec3(ycc.x + 1.4746 * cr,
                       ycc.x - 0.16455 * cb - 0.57135 * cr,
                       ycc.x + 1.8814 * cb)
                : vec3(ycc.x + 1.402 * cr,
                       ycc.x - 0.344136 * cb - 0.714136 * cr,
                       ycc.x + 1.772 * cb);
            oColor = vec4(clamp(rgb, 0.0, 1.0), 1.0);
        }
    """.trimIndent()
}
