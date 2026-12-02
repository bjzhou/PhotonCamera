package com.hinnka.mycamera.processor

/** Classic V25 Sabre MergeRaw: 0x344964c -> 0x5f366b4 -> 0x38c8fe0. */
internal object MgcSabreMergedNoiseModel {
    /** Coefficients are in normalized, un-white-balanced camera RGB at reference exposure. */
    data class Frame(val read: FloatArray, val shot: FloatArray)

    data class Output(val read: FloatArray, val shot: FloatArray, val correlation: FloatArray)

    fun merge(
        frames: List<Frame>,
        referenceSnr: Float,
        noiseTuning: PhotonNoiseModelTuning,
    ): Output {
        require(frames.isNotEmpty())
        require(noiseTuning.defaultSpectrumSeed.isFinite() && noiseTuning.defaultSpectrumSeed >= 0f)
        val spectrumScale = noiseTuning.sabreCorrelationSpectrumScale
        require(spectrumScale.isFinite() && spectrumScale >= 0f)
        val readSum = DoubleArray(3)
        val shotSum = DoubleArray(3)
        var weightSum = 0.0
        val alternateWeight = 1f / frames.size.toFloat()
        for ((index, frame) in frames.withIndex()) {
            require(frame.read.size == 3 && frame.shot.size == 3)
            require(frame.read.all { it.isFinite() && it >= 0f })
            require(frame.shot.all { it.isFinite() && it >= 0f })
            // V25 assigns the residual to the reference, including float rounding.
            val weight = if (index == 0) {
                1f - alternateWeight * (frames.size - 1).toFloat()
            } else alternateWeight
            val squaredWeight = (weight * weight).toDouble()
            weightSum += weight.toDouble()
            for (channel in 0..2) {
                readSum[channel] += frame.read[channel].toDouble() * squaredWeight
                shotSum[channel] += frame.shot[channel].toDouble() * squaredWeight
            }
        }
        // The original accumulates in double and normalizes shot by the weighted signal gain.
        // All frame models were transported to reference exposure, so their signal gains are 1.
        val samples = 1f / snrCorrection(referenceSnr, noiseTuning)
        val correction = 1f / samples
        // Sabre normalizes the separable merged spectrum and folds its mean squared
        // into variance. Keep this in the propagated model used by SNR and DNG export.
        val varianceScale = spectrumScale * spectrumScale
        val read = FloatArray(3) { readSum[it].toFloat() * correction * varianceScale }
        val shot = FloatArray(3) { (shotSum[it] / weightSum).toFloat() * correction * varianceScale }
        return Output(read, shot, FloatArray(128) { noiseTuning.defaultSpectrumSeed })
    }

    /** Average(1 / d) scales every coefficient by d; it preserves the correlation spectrum. */
    internal fun snrCorrection(referenceSnr: Float, noiseTuning: PhotonNoiseModelTuning): Float {
        require(referenceSnr.isFinite() && referenceSnr >= 0f)
        val nodes = noiseTuning.sabreMergedVarianceScaleByReferenceSnr
        if (referenceSnr <= nodes.first().first) return nodes.first().second
        val upper = nodes.indexOfFirst { it.first > referenceSnr }
        if (upper < 0) return nodes.last().second
        val (x0, y0) = nodes[upper - 1]
        val (x1, y1) = nodes[upper]
        return interpolate(referenceSnr, x0, x1, y0, y1)
    }

    private fun interpolate(x: Float, x0: Float, x1: Float, y0: Float, y1: Float): Float {
        val fraction = (x - x0) / (x1 - x0)
        return y1 * fraction + y0 * (1f - fraction)
    }
}
