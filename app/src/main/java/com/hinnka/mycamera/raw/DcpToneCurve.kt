package com.hinnka.mycamera.raw

import kotlin.math.abs
import kotlin.math.pow

data class DcpToneCurve(
    val points: FloatArray,
) {
    val isValid: Boolean
        get() {
            if (points.size < 4 || points.size % 2 != 0) {
                return false
            }
            var lastX = -1f
            for (index in points.indices step 2) {
                val x = points[index]
                val y = points[index + 1]
                if (!x.isFinite() || !y.isFinite() || x !in 0f..1f || y !in 0f..1f) {
                    return false
                }
                if (x <= lastX) {
                    return false
                }
                lastX = x
            }
            return true
        }

    val isIdentity: Boolean
        get() {
            if (!isValid) return true
            for (index in points.indices step 2) {
                if (abs(points[index] - points[index + 1]) > 1e-4f) {
                    return false
                }
            }
            return true
        }

    fun toLut(sampleCount: Int = DEFAULT_SAMPLE_COUNT): FloatArray {
        if (!isValid) {
            return FloatArray(sampleCount) { index -> index / (sampleCount - 1f) }
        }
        return runCatching {
            DcpNativeBridge.solveToneCurve(points, sampleCount)
        }.getOrElse {
            evaluatePiecewiseLinear(sampleCount)
        }
    }

    private fun evaluatePiecewiseLinear(sampleCount: Int): FloatArray {
        val lut = FloatArray(sampleCount)
        var segment = 0
        for (index in 0 until sampleCount) {
            val x = index / (sampleCount - 1f)
            while (segment < points.size / 2 - 2 && x > points[(segment + 1) * 2]) {
                segment++
            }
            val x0 = points[segment * 2]
            val y0 = points[segment * 2 + 1]
            val x1 = points[(segment + 1) * 2]
            val y1 = points[(segment + 1) * 2 + 1]
            val t = if (abs(x1 - x0) < 1e-6f) {
                0f
            } else {
                ((x - x0) / (x1 - x0)).coerceIn(0f, 1f)
            }
            lut[index] = y0 + (y1 - y0) * t
        }
        return lut
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DcpToneCurve) return false
        return points.contentEquals(other.points)
    }

    override fun hashCode(): Int = points.contentHashCode()

    companion object {
        const val DEFAULT_SAMPLE_COUNT = 1025
        const val RGB_CURVE_SAMPLE_COUNT = 256

        /**
         * Composes an sRGB-encoded ACR PV2012 point curve on top of a linear-to-linear base tone
         * curve LUT (such as ACR3 or an explicit DNG ProfileToneCurve).
         */
        fun composeSrgbCurveOverLinearLut(
            baseLinearLut: FloatArray,
            srgbOverlayCurve: DcpToneCurve,
        ): FloatArray {
            if (!srgbOverlayCurve.isValid || srgbOverlayCurve.isIdentity) {
                return baseLinearLut
            }
            val overlayLut = srgbOverlayCurve.toLut(DEFAULT_SAMPLE_COUNT)
            return FloatArray(baseLinearLut.size) { index ->
                val linearOut = baseLinearLut[index].coerceIn(0f, 1f)
                val srgbOut = linearToSrgb(linearOut)
                val curvedSrgb = sampleLut(overlayLut, srgbOut)
                srgbToLinear(curvedSrgb).coerceIn(0f, 1f)
            }
        }

        private fun sampleLut(lut: FloatArray, x: Float): Float {
            if (lut.isEmpty()) return x
            val pos = x.coerceIn(0f, 1f) * (lut.size - 1)
            val i0 = pos.toInt().coerceIn(0, lut.size - 1)
            val i1 = (i0 + 1).coerceAtMost(lut.size - 1)
            val frac = pos - i0
            return lut[i0] + (lut[i1] - lut[i0]) * frac
        }

        private fun linearToSrgb(value: Float): Float {
            val clamped = value.coerceIn(0f, 1f)
            return if (clamped <= 0.0031308f) {
                clamped * 12.92f
            } else {
                1.055f * clamped.pow(1f / 2.4f) - 0.055f
            }
        }

        private fun srgbToLinear(value: Float): Float {
            val clamped = value.coerceIn(0f, 1f)
            return if (clamped <= 0.04045f) {
                clamped / 12.92f
            } else {
                ((clamped + 0.055f) / 1.055f).pow(2.4f)
            }
        }
    }
}
