package com.hinnka.mycamera.raw

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow

/** Shared constants and helpers for the dedicated Monochrome shooting mode and RAW pipeline. */
object MonochromeConfig {
    const val CAPTURE_MODE_ID = "monochrome"
    const val CUSTOM_PROPERTY_FILTER = "monochrome_filter"

    const val MIN_FRAME_COUNT = 1
    const val MAX_FRAME_COUNT = 20
    const val DEFAULT_FRAME_COUNT = 8

    /**
     * Constrains local dynamic-range compression (PGTM / Adaptive Exposure) in Monochrome mode to
     * ~1.58 EV (vs. ~3.3 EV in color mode), preserving deep blacks and crisp tonal separation
     * while still protecting highlights in high-contrast scenes.
     */
    const val MAX_HDR_RATIO = 3.0f

    /** Default Clarity boost (+25 in UI -100..+100 scale). */
    const val DEFAULT_CLARITY = 0.25f

    fun normalizeFrameCount(frameCount: Int): Int =
        frameCount.coerceIn(MIN_FRAME_COUNT, MAX_FRAME_COUNT)

    fun effectiveMaxHdrRatio(configuredMaxHdrRatio: Float): Float {
        val normalized = RawSceneExposureMath.normalizeConfiguredMaxHdrRatio(configuredMaxHdrRatio)
        return normalized.coerceAtMost(MAX_HDR_RATIO)
    }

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
 * Dedicated monochrome tonal curve synthesized via Fritsch-Carlson monotone cubic Hermite spline
 * (PCHIP), blending M9's deep grounded blacks, ACR3's balanced midtone skeleton, and HNCS's long
 * smooth filmic highlight rolloff.
 *
 * Domain: linear scene luminance [0, 1] after WB + optical filter + constrained DRO.
 * Range: sRGB-encoded luminance [0, 1] (decoded back to linear inside the tone shader so
 * downstream RawAdjustmentPass and RawSrgbPass preserve exact tonal fidelity).
 */
object MonochromeToneCurve {
    const val TABLE_SIZE = 2048

    private val controlX = doubleArrayOf(
        0.000,
        0.005,
        0.020,
        0.050,
        0.100,
        0.180,
        0.320,
        0.500,
        0.700,
        0.850,
        1.000,
    )

    private val controlY = doubleArrayOf(
        0.0000,
        0.0180,
        0.0860,
        0.2280,
        0.4020,
        0.5850,
        0.7520,
        0.8760,
        0.9490,
        0.9820,
        1.0000,
    )

    /** 2048-entry sRGB-encoded LUT uniformly sampled across linear input [0, 1]. */
    val srgbLut: FloatArray by lazy { buildLut() }

    /** Deterministic C1 rational HDR shoulder solved on the linear-output equivalent curve. */
    val hdrCurveExtension: RawHdrReferenceMath.LinearCurveExtension by lazy {
        val linearSamples = FloatArray(TABLE_SIZE) { i ->
            srgbToLinear(srgbLut[i])
        }
        RawHdrReferenceMath.solveLinearCurveExtension(
            linearSamples = linearSamples,
            minJoinInput = 0.25f,
            maxJoinInput = 0.92f,
        )
    }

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

    private fun srgbToLinear(v: Float): Float {
        val clamped = max(v, 0f)
        return if (clamped <= 0.04045f) {
            clamped / 12.92f
        } else {
            ((clamped + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
        }
    }
}
