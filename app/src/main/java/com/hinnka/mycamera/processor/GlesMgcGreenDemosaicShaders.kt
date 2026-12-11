package com.hinnka.mycamera.processor

/**
 * Green reconstruction shared by two MGC Halide AOTs that contain the same `g_gb` / `g_b` Funcs:
 *
 * - MGC 9.6.080 V24 `gcam::ResolveSabreHalide`, whose input is the quantized Sabre colour;
 * - MGC 9.7.047 V25 `gcam::DemosaicGreenRaw16Halide` (libgcastartup.so wrapper 0x38AEE1C,
 *   worker 0x38AA69C), which MergeRgbRaw16F16 calls per burst frame through
 *   DemosaicGreenRawBurst. Its input is the RAW16 frame converted by [convertRaw16].
 *
 * Both AOTs work in a virtual RGGB frame whose (0, 0) is the red site of the sensor CFA, so for a
 * non-RGGB sensor the output is shifted by the red-site offset. Every pass writes an int16 plane
 * padded by [PLANE_PADDING] on each side; the conversion pass resolves the AOT's boundary
 * condition, so the green passes evaluate out-of-range sites from those padded samples exactly as
 * the AOT does. The algorithm notes live in tools/mgc_sabre_resolve and tools/mgc_demosaic_green.
 *
 * Spatial keeps the NEON lane semantics of the AOTs: 16-bit wraparound, SHADD/SRHADD
 * rounding, SABD magnitudes, SQADD/SQSUB saturation and SSHL by a signed byte.
 */
internal object GlesMgcGreenDemosaicShaders {
    const val PLANE_PADDING = 4

    val header = """
        #version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        precision highp isampler2D;
        precision highp usampler2D;
    """.trimIndent()

    private val planeOps = """
        const int PLANE_PADDING = $PLANE_PADDING;

        int s16(int v) { return (v << 16) >> 16; }
        int u16(int v) { return v & 0xffff; }
        int shadd(int a, int b) { return (a + b) >> 1; }
        int srhadd(int a, int b) { return (a + b + 1) >> 1; }
        int sabd(int a, int b) { return abs(a - b); }
        int urhadd(int a, int b) { return (a + b + 1) >> 1; }

        int planeAt(isampler2D plane, ivec2 planeSize, int u, int v) {
            ivec2 p = clamp(
                ivec2(u + PLANE_PADDING, v + PLANE_PADDING),
                ivec2(0),
                planeSize - ivec2(1)
            );
            return texelFetch(plane, p, 0).r;
        }
    """.trimIndent()

    val integerOps = """
        ${planeOps.prependIndent("        ").trimStart()}
        // findMSB never receives 0: Adreno lowers `x == 0u ? 32 : 31 - findMSB(x)` to a
        // count-leading-zeros whose zero result is 0, folding the guard away (see
        // docs/gles-driver-compatibility.md). x | 1 keeps the leading one of every non-zero x,
        // and the zero case adds the missing bit position explicitly.
        int clz16(int x) { return 15 - findMSB(x | 1) + (x == 0 ? 1 : 0); }
        int clz32(uint x) { return 31 - findMSB(x | 1u) + (x == 0u ? 1 : 0); }

        // SSHL .8h: the shift is the signed low byte of the lane; negative shifts are arithmetic.
        int sshl16(int x, int lane) {
            int s = ((lane & 0xff) << 24) >> 24;
            if (s >= 0) return s >= 16 ? 0 : s16(x << s);
            if (s <= -16) return x < 0 ? -1 : 0;
            return x >> (-s);
        }
        int sqadd(int a, int b) { return clamp(a + b, -32768, 32767); }
        int sqsub(int a, int b) { return clamp(a - b, -32768, 32767); }

        // Inverse-gradient pair blend. Candidate A has error dA, candidate B has error dB.
        struct Ig1 {
            bool aIsNear;
            int shift;
        };
        Ig1 makeIg1(int dA, int dB) {
            int hA = dA >> 1;
            int hB = dB >> 1;
            int total = max(u16(hA + hB), 1);
            return Ig1(hB > hA, clz16(total) - clz16(min(hA, hB)));
        }
        int blend1(Ig1 g, int xA, int xB) {
            int nearValue = g.aIsNear ? xA : xB;
            int farValue = g.aIsNear ? xB : xA;
            return s16(nearValue + sshl16(s16(farValue - nearValue), g.shift));
        }

        // Inverse-squared-cost blend; X has cost cX and Y has cost cY.
        int ig2(int cX, int cY, int x, int y) {
            uint sX = (uint(cX) * uint(cX)) >> 1;
            uint sY = (uint(cY) * uint(cY)) >> 1;
            bool xIsNear = sY > sX;
            int nearValue = xIsNear ? x : y;
            int farValue = xIsNear ? y : x;
            uint total = max(sX + sY, 1u);
            int shift = clamp(s16(clz32(total) - clz32(min(sX, sY))), -15, 15);
            return s16(nearValue + sshl16(s16(farValue - nearValue), shift));
        }

        // Bit below the leading one: the half-step fraction of log2(x).
        int log2Fraction(int x) { return sshl16(x, clz16(u16(x)) - 14) & 1; }

        // Log-domain ratio correction: xWeighted * g / gWeighted in half-step powers of two.
        int ratioCorrect(int xWeighted, int g, int gWeighted) {
            int xp = max(xWeighted, 0);
            int m = max(xp, max(gWeighted, g));
            int l = s16(
                log2Fraction(xp) - 2 * clz16(u16(xp)) + 2 * clz16(u16(m)) - log2Fraction(m)
            );
            int t = sshl16(sqsub(g, gWeighted), max(s16(l >> 1), -15));
            int odd = (l & 1) != 0 ? t >> 1 : 0;
            return sqadd(xWeighted, s16(odd + t));
        }

        // Reconstruct a directional colour estimate from two samples and their guides.
        int ratioCorrectPair(ivec2 costs, ivec2 samples, int centerGuide, ivec2 guides) {
            Ig1 weights = makeIg1(costs.x, costs.y);
            return ratioCorrect(
                blend1(weights, samples.x, samples.y), centerGuide,
                blend1(weights, guides.x, guides.y)
            );
        }

    """.trimIndent()

    /**
     * Chroma interpolation of the AOTs' integer demosaic: colour `wantBlue ? B : R` at a site of
     * the virtual RGGB frame whose native colour differs. The including shader defines
     * `int converted(int u, int v)` (R/B CFA samples) and `int green(int u, int v)`.
     */
    val chromaOps = """
        // Chroma of colour `wantBlue ? B : R` at a site whose native colour differs.
        int chroma(int u, int v, bool wantBlue) {
            int nativeOffset = wantBlue ? 1 : 0;
            bool sameRow = ((v - nativeOffset) & 1) == 0;
            bool sameColumn = ((u - nativeOffset) & 1) == 0;
            int gc = green(u, v);
            if (sameRow && !sameColumn) {
                ivec2 guides = ivec2(green(u + 1, v), green(u - 1, v));
                return ratioCorrectPair(abs(ivec2(gc) - guides),
                    ivec2(converted(u + 1, v), converted(u - 1, v)), gc, guides);
            }
            if (!sameRow && sameColumn) {
                ivec2 guides = ivec2(green(u, v + 1), green(u, v - 1));
                return ratioCorrectPair(abs(ivec2(gc) - guides),
                    ivec2(converted(u, v + 1), converted(u, v - 1)), gc, guides);
            }
            int center = converted(u, v);
            int topLeft = converted(u - 1, v - 1);
            int topRight = converted(u + 1, v - 1);
            int bottomLeft = converted(u - 1, v + 1);
            int bottomRight = converted(u + 1, v + 1);
            ivec2 guides1 = ivec2(green(u + 1, v - 1), green(u - 1, v + 1));
            int x1 = ratioCorrectPair(abs(ivec2(gc) - guides1), ivec2(topRight, bottomLeft), gc, guides1);
            ivec2 guides2 = ivec2(green(u + 1, v + 1), green(u - 1, v - 1));
            int x2 = ratioCorrectPair(abs(ivec2(gc) - guides2), ivec2(bottomRight, topLeft), gc, guides2);
            int cost2 = urhadd(sabd(center, topLeft), sabd(center, bottomRight));
            int cost1 = urhadd(sabd(center, bottomLeft), sabd(center, topRight));
            return ig2(cost2, cost1, x2, x1);
        }
    """.trimIndent()

    /**
     * RAW16 access shared by DemosaicGreenRaw16 and MergeRgbRaw16F16: the sensor code at a site of
     * the virtual RGGB frame under `mirror_image`, which mirrors the sensor's four colour planes
     * (plane index -1 reads 0), so a virtual site outside the RAW keeps its colour, and its
     * `wb_gains_applied` int16 conversion. The including shader declares uRaw, uRawSize, uRedSite,
     * uBlackLevels and uConversionGains.
     */
    val raw16Ops by lazy {
        """
        // Halide mirror_image: period 2 * extent, index -1 reads 0 and extent reads extent - 1.
        int mirrorIndex(int index, int extent) {
            int period = 2 * extent;
            // GLSL ES leaves % undefined for negative operands, so fold a non-negative index of
            // the same residue.
            int lifted = index < 0 ? index + period * ((period - 1 - index) / period) : index;
            int folded = lifted % period;
            return folded < extent ? folded : period - 1 - folded;
        }

        int mirrorSite(int site, int extent) {
            return 2 * mirrorIndex(site >> 1, extent >> 1) + (site & 1);
        }

        float sensorValue(ivec2 virtualSite) {
            ivec2 sensorSite = virtualSite + uRedSite;
            ivec2 source = ivec2(
                mirrorSite(sensorSite.x, uRawSize.x),
                mirrorSite(sensorSite.y, uRawSize.y)
            );
            uint code = texelFetch(uRaw, source, 0).r;
            // 2^23 + code is exact in binary32, so the subtraction yields float(code) exactly
            // without an integer-to-float conversion a driver could lower to FP16.
            return uintBitsToFloat(0x4B000000u | code) - 8388608.0;
        }

        // R, Gr, Gb, B index of a virtual site.
        int cfaChannel(ivec2 virtualSite) {
            return (virtualSite.x & 1) + 2 * (virtualSite.y & 1);
        }

        int saturateInt16(float value) {
            return int(clamp(roundEven(value), -32768.0, 32767.0));
        }

        // `wb_gains_applied`; the including shader declares uBlackLevels and uConversionGains.
        int convertedSample(ivec2 virtualSite) {
            int channel = cfaChannel(virtualSite);
            return saturateInt16(
                (sensorValue(virtualSite) - uBlackLevels[channel]) * uConversionGains[channel]
            );
        }
        """.trimIndent()
    }

    /**
     * DemosaicGreenRaw16 pass 1, `wb_gains_applied` over the padded plane:
     * int16(clamp(roundEven((raw - black[c]) * wb[c] * overallGain), -32768, 32767)).
     */
    val convertRaw16 by lazy {
        """
        ${header.prependIndent("        ").trimStart()}
        uniform highp usampler2D uRaw;
        uniform ivec2 uRawSize;
        uniform ivec2 uRedSite;
        uniform vec4 uBlackLevels;
        // whiteBalanceGains[c] * overallGain.
        uniform vec4 uConversionGains;
        layout(location = 0) out highp ivec4 oConverted;

        ${raw16Ops.prependIndent("        ").trimStart()}

        void main() {
            ivec2 virtualSite = ivec2(gl_FragCoord.xy) - ivec2($PLANE_PADDING);
            oConverted = ivec4(convertedSample(virtualSite), 0, 0, 0);
        }
        """.trimIndent()
    }

    /**
     * Pass 2, `g_gb`: blur = (4G + diagonal G + 4) >> 3 and
     * G' = blur + (((G - blur) * k + 0x8000) >> 16), where k = 0 equalizes Gr/Gb fully.
     */
    val greenBalance by lazy {
        """
        ${header.prependIndent("        ").trimStart()}
        uniform highp isampler2D uConverted;
        uniform ivec2 uPlaneSize;
        uniform int uGreenImbalanceRetention;
        layout(location = 0) out highp ivec4 oBalanced;

        ${integerOps.prependIndent("        ").trimStart()}

        int converted(int u, int v) { return planeAt(uConverted, uPlaneSize, u, v); }

        void main() {
            ivec2 virtualSite = ivec2(gl_FragCoord.xy) - ivec2(PLANE_PADDING);
            int u = virtualSite.x;
            int v = virtualSite.y;
            int g = converted(u, v);
            if (((u + v) & 1) == 0) {
                oBalanced = ivec4(g, 0, 0, 0);
                return;
            }
            int total = 4 * g + converted(u - 1, v - 1) + converted(u + 1, v - 1) +
                converted(u - 1, v + 1) + converted(u + 1, v + 1);
            int blur = s16((total + 4) >> 3);
            int difference = s16(g - blur);
            int correction = s16(
                int(uint(difference * uGreenImbalanceRetention) + 0x8000u) >> 16
            );
            oBalanced = ivec4(s16(correction + blur), 0, 0, 0);
        }
        """.trimIndent()
    }

    /**
     * Pass 3, `g_b$1`: green at R/B sites from directional (G + C) / 2 estimates, inverse-gradient
     * candidate blends, log-domain ratio correction and inverse-squared direction costs.
     */
    val greenAtColor by lazy { greenAtColorShader(integerOps) }

    // Sabre uses the same directional stencil on an already merged CFA. Evaluate the
    // inverse costs continuously so small gradient changes do not switch shift buckets.
    val sabreOps = """
        ${planeOps.prependIndent("        ").trimStart()}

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
            // Bound the color-to-guide slope at unity. Equal signals then track the
            // center exactly, even on a steep edge. One code is the quantization floor.
            float slope = sampleValue / max(1.0, max(sampleValue, guide));
            float estimate = sampleValue + slope * (float(centerGuide) - guide);
            return int(round(clamp(estimate, 0.0, 32767.0)));
        }
    """.trimIndent()

    val sabreGreenAtColor = greenAtColorShader(sabreOps)

    private fun greenAtColorShader(ops: String) = """
        ${header.prependIndent("        ").trimStart()}
        uniform highp isampler2D uBalanced;
        uniform ivec2 uPlaneSize;
        layout(location = 0) out highp ivec4 oGreen;

        ${ops.prependIndent("        ").trimStart()}

        // R/B sites hold the converted value, G sites the input green.
        int at(int u, int v) { return planeAt(uBalanced, uPlaneSize, u, v); }

        void main() {
            ivec2 virtualSite = ivec2(gl_FragCoord.xy) - ivec2(PLANE_PADDING);
            int u = virtualSite.x;
            int v = virtualSite.y;
            int c = at(u, v);
            if (((u + v) & 1) != 0) {
                oGreen = ivec4(c, 0, 0, 0);
                return;
            }
            int cL = at(u - 2, v);
            int cR = at(u + 2, v);
            int cU = at(u, v - 2);
            int cD = at(u, v + 2);
            int gl = at(u - 1, v);
            int gr = at(u + 1, v);
            int gu = at(u, v - 1);
            int gd = at(u, v + 1);
            int ul = at(u - 1, v - 1);
            int ur = at(u + 1, v - 1);
            int dl = at(u - 1, v + 1);
            int dr = at(u + 1, v + 1);

            int eH = srhadd(shadd(gl, gr), c);
            int eR = srhadd(shadd(c, cR), gr);
            int eL = srhadd(shadd(cL, c), gl);
            int eV = srhadd(shadd(gu, gd), c);
            int eD = srhadd(shadd(c, cD), gd);
            int eU = srhadd(shadd(cU, c), gu);

            int cH = shadd(srhadd(gl, gr), c);
            int cV = shadd(srhadd(gu, gd), c);
            int eHUpDown = srhadd(
                shadd(srhadd(at(u - 1, v - 2), at(u + 1, v - 2)), cU),
                shadd(srhadd(at(u - 1, v + 2), at(u + 1, v + 2)), cD)
            );
            int eVLeftRight = srhadd(
                shadd(srhadd(at(u - 2, v - 1), at(u - 2, v + 1)), cL),
                shadd(srhadd(at(u + 2, v - 1), at(u + 2, v + 1)), cR)
            );
            int pl = shadd(srhadd(ul, dl), gl);
            int pr = shadd(srhadd(ur, dr), gr);
            int pu = shadd(srhadd(ul, ur), gu);
            int pd = shadd(srhadd(dl, dr), gd);
            // (|.| >> 2) * 9 is a wrapping 16-bit MUL then USHR #3; the sums are USRA mod 2^16.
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
            oGreen = ivec4(ig2(costB, costA, greenV, greenH), 0, 0, 0);
        }
    """.trimIndent()
}
