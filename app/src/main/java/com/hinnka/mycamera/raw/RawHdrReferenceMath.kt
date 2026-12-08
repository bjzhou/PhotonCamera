package com.hinnka.mycamera.raw

import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

/** Extends the measured neutral engine response along the local tangent before its SDR shoulder. */
object RawHdrReferenceMath {
    const val BASE_CURVE_SAMPLE_COUNT = 1024
    private const val SCENE_MIDDLE_GRAY = 0.18f
    private const val SLOPE_WINDOWS_PER_CURVE = 64

    /** RAW -> HDRNet long reference from physical short gain and HDR ratio. */
    internal fun hdrNetSceneExposureGain(
        hdrRatio: Float?,
        sourceToShortGain: Float?,
    ): Float? {
        if (hdrRatio == null || !hdrRatio.isFinite() || hdrRatio < 1f ||
            sourceToShortGain == null || !sourceToShortGain.isFinite() || sourceToShortGain <= 0f
        ) return null
        return (sourceToShortGain * hdrRatio).takeIf { it.isFinite() && it > 0f }
    }

    data class CurveExtension(
        val maxInput: Float,
        val joinInput: Float,
        val joinOutput: Float,
        val joinSlope: Float,
    ) {
        fun evaluate(input: Float, baseCurve: FloatArray): Float {
            val x = if (input.isFinite()) input.coerceAtLeast(0f) else 0f
            return if (x <= joinInput) sampleCurve(baseCurve, x, maxInput) else joinOutput + joinSlope * (x - joinInput)
        }
    }

    /**
     * A shoulder must slow over two adjacent windows and curve below the candidate tangent by
     * the end of the measured domain. Compare slopes in engine-input units, independent of the
     * logarithmic texture coordinate. The bounds account for FP16 rounding at each sample.
     */
    fun solve(baseCurve: FloatArray, maxInput: Float = 1f): CurveExtension {
        require(baseCurve.size >= 4) { "HDR base curve needs at least four samples" }
        require(maxInput.isFinite() && maxInput >= 1f)
        val samples = sanitizeCurve(baseCurve)
        val lastIndex = samples.lastIndex
        val domainLog = ln(1.0 + maxInput)
        val inputs = FloatArray(samples.size) { index -> sampleInput(index, lastIndex, domainLog) }
        val span = (lastIndex + SLOPE_WINDOWS_PER_CURVE - 1) / SLOPE_WINDOWS_PER_CURVE
        // Opening the shoulder should preserve the low and middle response through scene gray.
        val searchStart = ceil(ln(1.0 + SCENE_MIDDLE_GRAY) / domainLog * lastIndex).toInt()
            .coerceAtLeast(span)
        val endUpperBound = samples.last() + halfFloatRoundingError(samples.last())

        // A visible decline can be part of the selected look. Do not reinterpret it as a
        // monotone compression shoulder. Preserve those samples and use the measured endpoint.
        if (!hasMeasurableDecline(samples, searchStart, lastIndex)) {
            for (index in searchStart..(lastIndex - 2 * span)) {
                val incoming = measureSlope(samples, inputs, index - span, index)
                val near = measureSlope(samples, inputs, index, index + span)
                val far = measureSlope(samples, inputs, index + span, index + 2 * span)
                if (incoming.lowerBound <= max(near.upperBound, far.upperBound)) continue
                val tangent = measureEndTangent(samples, inputs, index - span, index)
                val tangentAtEnd = samples[index] - halfFloatRoundingError(samples[index]) +
                    tangent.lowerBound * (maxInput - inputs[index])
                if (tangent.lowerBound > 0f && tangentAtEnd > endUpperBound) {
                    return CurveExtension(maxInput, inputs[index], samples[index], tangent.value)
                }
            }
        }

        val terminalStart = (lastIndex - 2 * span).coerceAtLeast(0)
        val terminal = measureEndTangent(samples, inputs, terminalStart, lastIndex)
        val terminalSlope = if (terminal.lowerBound > 0f &&
            !hasMeasurableDecline(samples, terminalStart + 1, lastIndex)
        ) terminal.value else 0f
        return CurveExtension(maxInput, maxInput, samples.last(), terminalSlope)
    }

    private data class MeasuredSlope(val value: Float, val uncertainty: Float) {
        val lowerBound: Float get() = value - uncertainty
        val upperBound: Float get() = value + uncertainty
    }

    private fun measureSlope(curve: FloatArray, inputs: FloatArray, first: Int, last: Int): MeasuredSlope {
        val interval = inputs[last] - inputs[first]
        return MeasuredSlope(
            (curve[last] - curve[first]) / interval,
            (halfFloatRoundingError(curve[first]) + halfFloatRoundingError(curve[last])) / interval,
        )
    }

    private fun measureEndTangent(curve: FloatArray, inputs: FloatArray, first: Int, last: Int): MeasuredSlope {
        val latest = measureSlope(curve, inputs, first, last)
        val previousFirst = first - (last - first)
        if (previousFirst < 0) return latest
        val previous = measureSlope(curve, inputs, previousFirst, first)
        val change = latest.value - previous.value
        val uncertainty = latest.uncertainty + previous.uncertainty
        if (kotlin.math.abs(change) <= uncertainty) return latest

        // The two secants estimate slopes at their midpoints. Resolve the derivative at the
        // endpoint only if their curvature is distinguishable from readback rounding.
        val distance = (inputs[last] - inputs[first]) / (inputs[last] - inputs[previousFirst])
        return MeasuredSlope(latest.value + change * distance, latest.uncertainty + uncertainty * distance)
    }

    private fun hasMeasurableDecline(curve: FloatArray, first: Int, last: Int): Boolean =
        (first..last).any { index ->
            val previous = curve[index - 1]
            val current = curve[index]
            previous - current > halfFloatRoundingError(previous) + halfFloatRoundingError(current)
        }

    internal fun sampleInput(index: Int, sampleCount: Int, maxInput: Float): Float =
        sampleInput(index, sampleCount - 1, ln(1.0 + maxInput))

    private fun sampleInput(index: Int, lastIndex: Int, domainLog: Double): Float =
        Math.expm1(index.toDouble() / lastIndex * domainLog).toFloat()

    internal fun sampleCurve(curve: FloatArray, input: Float, maxInput: Float = 1f): Float {
        require(curve.isNotEmpty()) { "Curve must not be empty" }
        if (curve.size == 1) return curve[0]
        val position = ln(1.0 + input.coerceIn(0f, maxInput)) / ln(1.0 + maxInput) * curve.lastIndex
        val lowerIndex = position.toInt().coerceAtMost(curve.lastIndex - 1)
        val fraction = (position - lowerIndex).toFloat()
        val lower = curve[lowerIndex]
        return lower + (curve[lowerIndex + 1] - lower) * fraction
    }

    /** Preserve finite measured responses when uploading the LUT, including authored declines. */
    internal fun sanitizeCurve(baseCurve: FloatArray): FloatArray {
        var previous = 0f
        return FloatArray(baseCurve.size) { index ->
            val sample = baseCurve[index]
            if (sample.isFinite()) previous = sample.coerceAtLeast(0f)
            previous
        }
    }

    private fun halfFloatRoundingError(value: Float): Float =
        max(Math.ulp(value) * 4096f, 1f / 33_554_432f)
}
