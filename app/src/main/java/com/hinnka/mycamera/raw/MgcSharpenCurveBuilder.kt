package com.hinnka.mycamera.raw

import com.hinnka.mycamera.processor.PhotonSharpenTuning
import com.hinnka.mycamera.processor.photonDetailSnrNodes
import com.hinnka.mycamera.processor.photonSharpenContrastKnots
import com.hinnka.mycamera.processor.photonV25SharpenSnrNodes

/** Interpolates the contrast response for each sharpening band at the selected SNR. */
internal object MgcSharpenCurveBuilder {
    data class Selection(
        /** Three bands in sequence, each with photonSharpenContrastKnots.size input knots. */
        val inputKnots: FloatArray,
        /** Output minus input at the corresponding contrast knots. */
        val contrastDeltas: FloatArray,
        val lowerSnr: Float,
        val upperSnr: Float,
        val interpolation: Float,
    )

    fun build(snr: Float, tuning: PhotonSharpenTuning, curveStrength: Float = 1f): Selection {
        require(snr.isFinite() && snr >= 0f)
        require(curveStrength in RawSharpeningDefaults.valueRange)
        val effectiveStrength = curveStrength * tuning.strengthScale
        val v25 = tuning.v25Nodes
        val snrNodes = if (v25 == null) photonDetailSnrNodes else photonV25SharpenSnrNodes
        val upperIndex = snrNodes.indexOfFirst { it >= snr }
            .let { if (it < 0) snrNodes.lastIndex else it }
        val lowerIndex = if (snr >= snrNodes.last()) snrNodes.lastIndex
            else (upperIndex - 1).coerceAtLeast(0)
        val lowerSnr = snrNodes[lowerIndex]
        val upperSnr = snrNodes[upperIndex]
        val t = if (lowerIndex == upperIndex) 0f else (snr - lowerSnr) / (upperSnr - lowerSnr)
        val count = photonSharpenContrastKnots.size
        val inputs = FloatArray(3 * count)
        val deltas = FloatArray(3 * count)
        for (band in 0..2) {
            val offset = band * count
            if (v25 == null) {
                val lower = tuning.nodes[lowerIndex][band]
                val upper = tuning.nodes[upperIndex][band]
                for (point in photonSharpenContrastKnots.indices) {
                    inputs[offset + point] = photonSharpenContrastKnots[point]
                    deltas[offset + point] = interpolate(lower[point], upper[point], t) * effectiveStrength
                }
            } else {
                val lower = v25[lowerIndex].bands[band]
                val upper = v25[upperIndex].bands[band]
                for (point in lower.inputKnots.indices) {
                    val input = interpolate(lower.inputKnots[point], upper.inputKnots[point], t)
                    val output = interpolate(lower.outputKnots[point], upper.outputKnots[point], t)
                    inputs[offset + point] = input
                    deltas[offset + point] = (output - input) * effectiveStrength
                }
                // The curve continues with unit slope beyond the last native knot.
                for (point in lower.inputKnots.size until count) {
                    val index = offset + point
                    inputs[index] = inputs[index - 1] + 1f
                    deltas[index] = deltas[index - 1]
                }
            }
            for (point in 0 until count) {
                val index = offset + point
                val input = inputs[index]
                val output = input + deltas[index]
                require(input.isFinite() && (point == 0 || input > inputs[index - 1]))
                require(output.isFinite() && output >= 0f) {
                    "Invalid sharpen response at band=$band point=$point strength=$effectiveStrength"
                }
            }
        }
        return Selection(inputs, deltas, lowerSnr, upperSnr, t)
    }

    private fun interpolate(lower: Float, upper: Float, fraction: Float): Float =
        lower * (1f - fraction) + upper * fraction
}
