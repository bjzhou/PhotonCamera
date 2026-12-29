package com.hinnka.mycamera.raw

import kotlin.math.abs

/** Shared constants and helpers for the dedicated Monochrome shooting mode and RAW pipeline. */
object MonochromeConfig {
    const val CAPTURE_MODE_ID = "monochrome"
    const val CUSTOM_PROPERTY_FILTER = "monochrome_filter"

    const val MIN_FRAME_COUNT = 1
    const val MAX_FRAME_COUNT = 20
    const val DEFAULT_FRAME_COUNT = 8

    /** Default Clarity boost (+25 in UI -100..+100 scale). */
    const val DEFAULT_CLARITY = 0.25f

    fun normalizeFrameCount(frameCount: Int): Int =
        frameCount.coerceIn(MIN_FRAME_COUNT, MAX_FRAME_COUNT)

    fun isMonochromeCaptureMode(captureMode: String?): Boolean =
        captureMode.equals(CAPTURE_MODE_ID, ignoreCase = true)
}

/**
 * Optical color filters applied directly in white-balanced linear camera RGB space (no CCM),
 * modeling classic B&W optical glass filters without CCM noise amplification.
 */
enum class MonochromeOpticalFilter(
    val id: String,
    val weightR: Float,
    val weightG: Float,
    val weightB: Float,
) {
    STANDARD("standard", 0.24f, 0.68f, 0.08f),
    YELLOW("yellow", 0.42f, 0.56f, 0.02f),
    ORANGE("orange", 0.66f, 0.34f, 0.00f),
    RED("red", 0.88f, 0.12f, 0.00f),
    GREEN("green", 0.12f, 0.80f, 0.08f),
    ;

    val weights: FloatArray
        get() = floatArrayOf(weightR, weightG, weightB)

    /**
     * Builds a 3x3 row-major matrix that maps un-white-balanced linear Camera RGB directly into
     * equal-channel linear monochrome luminance (Y, Y, Y), bypassing CCM completely.
     *
     * For neutral white `cameraWhite = (cR, cG, cB)`, `M * cameraWhite = (1, 1, 1)`.
     */
    fun buildCameraToMonochromeMatrix(cameraWhite: FloatArray): FloatArray {
        val cR = cameraWhite.getOrNull(0)?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.001f, 1f) ?: 1f
        val cG = cameraWhite.getOrNull(1)?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.001f, 1f) ?: 1f
        val cB = cameraWhite.getOrNull(2)?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.001f, 1f) ?: 1f
        val r = weightR / cR
        val g = weightG / cG
        val b = weightB / cB
        return floatArrayOf(
            r, g, b,
            r, g, b,
            r, g, b,
        )
    }

    companion object {
        val DEFAULT: MonochromeOpticalFilter = STANDARD

        fun fromId(id: String?): MonochromeOpticalFilter {
            if (id.isNullOrBlank()) return DEFAULT
            return entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: DEFAULT
        }
    }
}

/**
 * Dedicated monochrome tonal curve operating natively in the ITU-R BT.2100 HLG domain, synthesized
 * via Fritsch-Carlson monotone cubic Hermite spline (PCHIP) with strictly unimodal H&D film slope:
 * - Deep grounded toe (M9-inspired blacks)
 * - Crisp, sculptural midtone contrast (M9/ACR3 skeleton)
 * - Long smooth highlight rolloff extending naturally past scene diffuse white > 1.0 (HNCS-inspired)
 *
 * Domain: native HLG-encoded scene luminance [0, 1] (BT.2408 diffuse white Y=1.0 -> h=0.75,
 *         with C1 asymptotic highlight headroom for scene Y > 3.2 so >1.0 highlights never clip).
 * Range:  stylized HLG master luminance [0, 1], decoded once to BT.2100 display light for both
 *         HDR (UltraHDR GainMap reference up to 1000/203 = 4.926x) and SDR (C1 rational shoulder
 *         rolloff from k=0.55 to 1.0, bit-identical to HDR across shadows and midtones).
 */
object MonochromeToneCurve {
    const val TABLE_SIZE = 2048

    /** ITU-R BT.2100 HLG OETF constants. */
    const val HLG_A = 0.17883277f
    const val HLG_B = 0.28466892f
    const val HLG_C = 0.55991073f

    /**
     * BT.2408 scene diffuse-white scaling into HLG E in [0, 1]:
     * E_white = (203 / 1000)^(1 / 1.2) = 0.26496228 so linear Y = 1.0 maps to h = 0.75 and,
     * after HLG OOTF (gamma = 1.2) * (1000 / 203), maps back to display light = 1.0 (203 nit).
     */
    const val HLG_SCENE_WHITE_SCALE = 0.26496228f

    /** C1 soft highlight compression knee in HLG E domain (Y = 0.85 / 0.26496228 ~= 3.21 / +1.68 EV). */
    const val HLG_HIGHLIGHT_KNEE_E = 0.85f

    /** Linear SDR/HDR shoulder knee (1:1 identical across [0, 0.55] ~= sRGB [0, 0.77]). */
    const val SDR_SHOULDER_KNEE = 0.55f

    private val controlX = doubleArrayOf(
        0.0000,
        0.0630,
        0.1260,
        0.2000,
        0.2850,
        0.3781,
        0.5000,
        0.6200,
        0.7500,
        0.8800,
        1.0000,
    )

    private val controlY = doubleArrayOf(
        0.0000,
        0.0560,
        0.1220,
        0.2360,
        0.3860,
        0.5380,
        0.6640,
        0.7580,
        0.8440,
        0.9270,
        1.0000,
    )

    /** 2048-entry native HLG-to-HLG monochrome master LUT uniformly sampled across h in [0, 1]. */
    val hlgLut: FloatArray by lazy { buildLut() }

    private fun buildLut(): FloatArray {
        val n = controlX.size
        val h = DoubleArray(n - 1) { i -> controlX[i + 1] - controlX[i] }
        val delta = DoubleArray(n - 1) { i -> (controlY[i + 1] - controlY[i]) / h[i] }
        val m = DoubleArray(n)

        // Interior tangents via weighted harmonic mean (Fritsch-Carlson PCHIP).
        for (i in 1 until n - 1) {
            if (delta[i - 1] <= 0.0 || delta[i] <= 0.0) {
                m[i] = 0.0
            } else {
                val w1 = 2.0 * h[i] + h[i - 1]
                val w2 = h[i] + 2.0 * h[i - 1]
                m[i] = (w1 + w2) / (w1 / delta[i - 1] + w2 / delta[i])
            }
        }

        // Endpoint tangents with monotonicity clamping.
        m[0] = ((2.0 * h[0] + h[1]) * delta[0] - h[0] * delta[1]) / (h[0] + h[1])
        if (m[0] * delta[0] <= 0.0) {
            m[0] = 0.0
        } else if (abs(m[0]) > 3.0 * abs(delta[0])) {
            m[0] = 3.0 * delta[0]
        }

        val last = n - 1
        m[last] = ((2.0 * h[last - 1] + h[last - 2]) * delta[last - 1] -
            h[last - 1] * delta[last - 2]) / (h[last - 1] + h[last - 2])
        if (m[last] * delta[last - 1] <= 0.0) {
            m[last] = 0.0
        } else if (abs(m[last]) > 3.0 * abs(delta[last - 1])) {
            m[last] = 3.0 * delta[last - 1]
        }

        val lut = FloatArray(TABLE_SIZE)
        var segment = 0
        for (idx in 0 until TABLE_SIZE) {
            val x = idx.toDouble() / (TABLE_SIZE - 1).toDouble()
            while (segment < n - 2 && x > controlX[segment + 1]) {
                segment++
            }
            val hi = h[segment]
            val t = ((x - controlX[segment]) / hi).coerceIn(0.0, 1.0)
            val t2 = t * t
            val t3 = t2 * t
            val h00 = 2.0 * t3 - 3.0 * t2 + 1.0
            val h10 = t3 - 2.0 * t2 + t
            val h01 = -2.0 * t3 + 3.0 * t2
            val h11 = t3 - t2
            val y = h00 * controlY[segment] +
                h10 * hi * m[segment] +
                h01 * controlY[segment + 1] +
                h11 * hi * m[segment + 1]
            lut[idx] = y.toFloat().coerceIn(0f, 1f)
        }
        lut[0] = 0f
        lut[TABLE_SIZE - 1] = 1f
        return lut
    }
}
