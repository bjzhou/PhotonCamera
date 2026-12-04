package com.hinnka.mycamera.raw

import com.hinnka.mycamera.processor.PhotonSharpenTuning
import com.hinnka.mycamera.processor.photonDetailSnrNodes
import com.hinnka.mycamera.processor.photonSharpenContrastKnots

/** Interpolates the effective contrast deltas at the shared SNR and contrast knots. */
internal object MgcSharpenCurveBuilder {
    data class Selection(
        /** Three band deltas per shared contrast knot. */
        val contrastDeltas: FloatArray,
        val lowerSnr: Float,
        val upperSnr: Float,
        val interpolation: Float,
    )

    fun build(snr: Float, tuning: PhotonSharpenTuning, curveStrength: Float = 1f): Selection {
        require(snr.isFinite() && snr >= 0f)
        require(curveStrength in RawSharpeningDefaults.valueRange)
        val effectiveStrength = curveStrength * tuning.strengthScale
        val nodes = tuning.nodes
        require(nodes.map { it.snr } == photonDetailSnrNodes)
        val upperIndex = nodes.indexOfFirst { it.snr >= snr }
            .let { if (it < 0) nodes.lastIndex else it }
        val lowerIndex = if (snr >= nodes.last().snr) nodes.lastIndex
            else (upperIndex - 1).coerceAtLeast(0)
        val lower = nodes[lowerIndex]
        val upper = nodes[upperIndex]
        val t = if (lowerIndex == upperIndex) 0f else (snr - lower.snr) / (upper.snr - lower.snr)
        val result = FloatArray(3 * photonSharpenContrastKnots.size)
        for (band in 0..2) {
            val a = lower[band]
            val b = upper[band]
            for (point in photonSharpenContrastKnots.indices) {
                val delta = (a[point] * (1f - t) + b[point] * t) * effectiveStrength
                val output = photonSharpenContrastKnots[point] + delta
                require(output.isFinite() && output >= 0f) {
                    "Invalid sharpen response at band=$band point=$point strength=$effectiveStrength"
                }
                result[3 * point + band] = delta
            }
        }
        return Selection(result, lower.snr, upper.snr, t)
    }
}
