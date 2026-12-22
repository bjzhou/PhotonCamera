package com.hinnka.mycamera.raw

import com.hinnka.mycamera.processor.photonSharpenContrastKnots

/**
 * GLES implementation of MGC 9.6.080 V24 `gcam::SharpenTo16Bit` (libgcastartup.so entry
 * 0x4B77000) together with the former CPU adapters around it. The algorithm notes live in
 * tools/mgc_sharpen. Everything runs in binary32 on the encoded [0, 1] scale; the original's U12
 * quantisation, NEON halving adds and int16 wraparound are not reproduced.
 *
 * The kernel sharpens luma only, on an undecimated binomial pyramid with dilations 1, 2 and 4:
 *
 * 1. `luma`: encoded RGB -> Y (R16F, image size).
 * 2. `fusedOutput` (compute 16x8): collaboratively loads a 30x22 tile of Y into shared memory,
 *    computes separable binomial levels L1 (dilation 1), L2 (dilation 2), and L3 (dilation 4)
 *    plus the 5x5 halo clamp entirely in shared memory, and writes the sharpened RGBA16F target.
 *
 * Only Y is clamped at the image border (repeat edge); L1 and L2 outside the image are their
 * natural extension, which is why the shared tile computes them over the full 7-pixel halo.
 *
 * [GlesMgcGuidedUpsampleShaders] runs the same fused shared-memory pyramid and kernel on its
 * guided luma.
 */
internal object GlesMgcSharpenShaders {
    const val FUSED_WORKGROUP_X = 16
    const val FUSED_WORKGROUP_Y = 8

    val header = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        precision highp isampler2D;
        precision highp usampler2D;
    """.trimIndent()

    val computeHeader = """
        #version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        precision highp isampler2D;
        precision highp usampler2D;
        precision highp image2D;

        layout(local_size_x = $FUSED_WORKGROUP_X, local_size_y = $FUSED_WORKGROUP_Y) in;
    """.trimIndent()

    /** BT.709 luma of the encoded RGB, the Y row of FinishRaw's YUV matrix. */
    val encodedLuma = """
        const vec3 ENCODED_LUMA = vec3(0.2126, 0.7152, 0.0722);
    """.trimIndent()

    /**
     * Fused 16x8 compute sharpen shader.
     * [lumaProvider] defines `float fetchLuma(ivec2 p)` in image coordinates.
     * [outputComposer] defines `vec4 composeOutput(ivec2 p, float y0, float sharp)` returning
     * the final RGBA color to store into `uTarget`.
     */
    fun fusedComputeShader(lumaProvider: String, outputComposer: String) = join(
        computeHeader,
        encodedLuma,
        lumaProvider,
        outputComposer,
        """
        layout(rgba16f, binding = 0) writeonly uniform highp image2D uTarget;
        uniform ivec2 uImageSize;
        // One component per frequency band. The V25 breakpoints move with SNR.
        uniform highp vec3 uSharpenInput[${photonSharpenContrastKnots.size}];
        uniform highp vec3 uSharpenDelta[${photonSharpenContrastKnots.size}];
        uniform highp vec3 uSharpenSlope[${photonSharpenContrastKnots.lastIndex}];
        uniform int uLimitSharpenHalo;
        uniform float uLowerScale;
        uniform float uUpperScale;

        shared float sLuma[22][30];
        shared float sTmp[22][28];
        shared float sL1[20][28];
        shared float sL2[16][24];

        // Odd, piecewise linear correction. The response has unit slope beyond the last knot.
        float bandResponse(int band, float d) {
            float magnitude = abs(d);
            int lower = 0;
            int upper = ${photonSharpenContrastKnots.lastIndex};
            if (magnitude >= uSharpenInput[upper][band]) {
                return d + sign(d) * uSharpenDelta[upper][band];
            }
            while (upper - lower > 1) {
                int middle = (upper + lower) / 2;
                if (magnitude < uSharpenInput[middle][band]) {
                    upper = middle;
                } else {
                    lower = middle;
                }
            }
            float correction = uSharpenDelta[lower][band]
                + uSharpenSlope[lower][band] * (magnitude - uSharpenInput[lower][band]);
            return d + sign(d) * correction;
        }

        void main() {
            ivec2 blockOrigin = ivec2(gl_WorkGroupID.xy) * ivec2($FUSED_WORKGROUP_X, $FUSED_WORKGROUP_Y);
            ivec2 localPos = ivec2(gl_LocalInvocationID.xy);
            int linearId = int(gl_LocalInvocationIndex);

            // Stage 1: Load 30x22 luma tile (radius 7 around 16x8 block).
            for (int idx = linearId; idx < 660; idx += 128) {
                int sy = idx / 30;
                int sx = idx - sy * 30;
                sLuma[sy][sx] = fetchLuma(blockOrigin + ivec2(sx - 7, sy - 7));
            }
            barrier();

            // Stage 2: Separable Level 1 binomial blur (dilation 1) -> 28x20.
            for (int idx = linearId; idx < 616; idx += 128) {
                int sy = idx / 28;
                int tx = idx - sy * 28;
                sTmp[sy][tx] = 0.25 * (sLuma[sy][tx] + sLuma[sy][tx + 2]) + 0.5 * sLuma[sy][tx + 1];
            }
            barrier();

            for (int idx = linearId; idx < 560; idx += 128) {
                int ty = idx / 28;
                int tx = idx - ty * 28;
                sL1[ty][tx] = 0.25 * (sTmp[ty][tx] + sTmp[ty + 2][tx]) + 0.5 * sTmp[ty + 1][tx];
            }
            barrier();

            // Stage 3: Separable Level 2 binomial blur (dilation 2) -> 24x16.
            for (int idx = linearId; idx < 480; idx += 128) {
                int sy = idx / 24;
                int tx = idx - sy * 24;
                sTmp[sy][tx] = 0.25 * (sL1[sy][tx] + sL1[sy][tx + 4]) + 0.5 * sL1[sy][tx + 2];
            }
            barrier();

            for (int idx = linearId; idx < 384; idx += 128) {
                int ty = idx / 24;
                int tx = idx - ty * 24;
                sL2[ty][tx] = 0.25 * (sTmp[ty][tx] + sTmp[ty + 4][tx]) + 0.5 * sTmp[ty + 2][tx];
            }
            barrier();

            // Stage 4: Separable Level 3 horizontal blur (dilation 4) -> 16x16.
            for (int idx = linearId; idx < 256; idx += 128) {
                int sy = idx / 16;
                int tx = idx - sy * 16;
                sTmp[sy][tx] = 0.25 * (sL2[sy][tx] + sL2[sy][tx + 8]) + 0.5 * sL2[sy][tx + 4];
            }
            barrier();

            ivec2 outPos = blockOrigin + localPos;
            if (any(greaterThanEqual(outPos, uImageSize))) return;

            int lx = localPos.x;
            int ly = localPos.y;
            float y0 = sLuma[ly + 7][lx + 7];
            float y1 = sL1[ly + 6][lx + 6];
            float y2 = sL2[ly + 4][lx + 4];
            float y3 = 0.25 * (sTmp[ly][lx] + sTmp[ly + 8][lx]) + 0.5 * sTmp[ly + 4][lx];
            float sharp = y3 + bandResponse(0, y0 - y1) + bandResponse(1, y1 - y2)
                + bandResponse(2, y2 - y3);
            if (uLimitSharpenHalo != 0) {
                float lowest = y0;
                float highest = y0;
                for (int j = -2; j <= 2; ++j) {
                    for (int i = -2; i <= 2; ++i) {
                        float neighbour = sLuma[ly + 7 + j][lx + 7 + i];
                        lowest = min(lowest, neighbour);
                        highest = max(highest, neighbour);
                    }
                }
                sharp = max(lowest * uLowerScale, min(highest * uUpperScale, sharp));
            }
            sharp = clamp(sharp, 0.0, 1.0);
            imageStore(uTarget, outPos, composeOutput(outPos, y0, sharp));
        }
        """.trimIndent(),
    )

    private val clampedLumaProvider = """
        uniform highp sampler2D uLuma;
        uniform ivec2 uImageMax;

        float fetchLuma(ivec2 p) { return texelFetch(uLuma, clamp(p, ivec2(0), uImageMax), 0).r; }
    """.trimIndent()

    private val luma = """
        uniform highp sampler2D uSource;
        layout(location = 0) out float oLuma;

        void main() {
            vec3 rgb = clamp(texelFetch(uSource, ivec2(gl_FragCoord.xy), 0).rgb, 0.0, 1.0);
            oLuma = dot(rgb, ENCODED_LUMA);
        }
    """.trimIndent()

    private val directOutputComposer = """
        uniform highp sampler2D uSource;

        vec4 composeOutput(ivec2 p, float y0, float sharp) {
            vec3 rgb = clamp(texelFetch(uSource, p, 0).rgb, 0.0, 1.0);
            return vec4(clamp(rgb + (sharp - y0), 0.0, 1.0), 1.0);
        }
    """.trimIndent()

    val lumaShader = join(header, encodedLuma, luma)
    val fusedOutputComputeShader = fusedComputeShader(clampedLumaProvider, directOutputComposer)

    fun join(vararg parts: String) = parts.joinToString("\n\n")
}
