package com.hinnka.mycamera.processor

/**
 * Runtime parameters for the classic Bayer ResolveSabre pass.
 *
 * Recovered from libgcastartup.so:
 * - default SNR maps: 0x3882c20
 * - Gr/Gb imbalance retention lookup and interpolation: 0x348c96c
 * - demosaic sharpness TET ratio: 0x348a234
 */
internal object MgcSabreResolve {
    private val stockTuning = PhotonSabreResolveTuning()

    data class Parameters(
        /**
         * Fraction of the Gr/Gb difference kept by ResolveSabre's `g_gb` stage: 0 replaces each
         * green with its diagonal-green blur, 1 keeps it unchanged.
         */
        val greenImbalanceRetention: Float,
        val demosaicExposureRatio: Float,
        val demosaicBlendScale: Float,
        val demosaicBlendBias: Float,
    )

    fun build(
        referenceSnr: Float,
        frameCount: Int,
        desiredExposureProduct: Double?,
        actualExposureProduct: Double,
        tuning: PhotonSabreResolveTuning = stockTuning,
    ): Parameters {
        require(frameCount > 0)
        val coverage = resolveCoverage(frameCount, tuning.coverageByStackFrameCount)
        val range = coverage.fullAccumulatedRgbFrameCoverage - coverage.fullDemosaicFrameCoverage
        return Parameters(
            greenImbalanceRetention = greenImbalanceRetention(referenceSnr, tuning),
            demosaicExposureRatio = demosaicExposureRatio(
                desiredExposureProduct = desiredExposureProduct,
                actualExposureProduct = actualExposureProduct,
                tuning = tuning,
            ),
            // The accumulated texture stores weighted frame coverage divided by the stack size.
            demosaicBlendScale = -frameCount / range,
            demosaicBlendBias = coverage.fullAccumulatedRgbFrameCoverage / range,
        )
    }

    private fun resolveCoverage(
        frameCount: Int,
        nodes: List<PhotonSabreResolveCoverage>,
    ): PhotonSabreResolveCoverage {
        if (frameCount <= nodes.first().stackFrameCount) return nodes.first()
        for (index in 1 until nodes.size) {
            val upper = nodes[index]
            if (frameCount > upper.stackFrameCount) continue
            val lower = nodes[index - 1]
            val blend = (frameCount - lower.stackFrameCount).toFloat() / (upper.stackFrameCount - lower.stackFrameCount)
            val demosaicDelta = upper.fullDemosaicFrameCoverage - lower.fullDemosaicFrameCoverage
            val accumulatedRgbDelta =
                upper.fullAccumulatedRgbFrameCoverage - lower.fullAccumulatedRgbFrameCoverage
            return PhotonSabreResolveCoverage(
                stackFrameCount = frameCount,
                fullDemosaicFrameCoverage = lower.fullDemosaicFrameCoverage + blend * demosaicDelta,
                fullAccumulatedRgbFrameCoverage =
                    lower.fullAccumulatedRgbFrameCoverage + blend * accumulatedRgbDelta,
            )
        }
        return nodes.last()
    }

    internal fun greenImbalanceRetention(
        referenceSnr: Float,
        tuning: PhotonSabreResolveTuning = stockTuning,
    ): Float {
        val points = tuning.greenImbalanceRetentionByReferenceSnr
        val snr = referenceSnr.takeIf { it.isFinite() } ?: points.first().first
        if (snr <= points.first().first) return points.first().second
        for (index in 1 until points.size) {
            val (upperSnr, upperRetention) = points[index]
            if (snr < upperSnr) {
                val (lowerSnr, lowerRetention) = points[index - 1]
                val amount = (snr - lowerSnr) / (upperSnr - lowerSnr)
                return upperRetention * amount + lowerRetention * (1f - amount)
            }
        }
        return points.last().second
    }

    /**
     * MGC uses min(AeResults::FinalTet / reference FrameMetadata actual TET, 1).
     * Camera2 exposure-time*sensitivity is proportional to the same TET on both sides, so its
     * ratio preserves the original result without requiring MGC's private gain representation.
     */
    internal fun demosaicExposureRatio(
        desiredExposureProduct: Double?,
        actualExposureProduct: Double,
        tuning: PhotonSabreResolveTuning = stockTuning,
    ): Float {
        val desired = desiredExposureProduct
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?: return tuning.missingDemosaicExposureRatio
        val actual = actualExposureProduct
            .takeIf { it.isFinite() && it > 0.0 }
            ?: return tuning.missingDemosaicExposureRatio
        return (desired / actual).coerceAtMost(tuning.maximumDemosaicExposureRatio.toDouble()).toFloat()
    }
}
