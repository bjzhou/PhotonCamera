package com.hinnka.mycamera.processor

import kotlin.math.sqrt

/**
 * Exact MGC 9.6.080 SabreKernelParams generator.
 *
 * Recovered from libgcastartup.so:
 * - tuning construction: 0x3882c20
 * - runtime SNR/stack-size interpolation: 0x38831f4
 * - covariance uniform conversion: 0x34929fc
 */
internal object MgcSabreKernel {
    private val stockTuning = PhotonSabreKernelTuning()

    data class Parameters(
        val directionalScale: Float,
        val isotropicScale: Float,
        val gradientThreshold: Float,
        val gradientTransition: Float,
        val anisotropyScale: Float,
        val coherenceScale: Float,
        val forceReferenceColorRgb: Boolean,
        val covarianceRedRange: ClosedFloatingPointRange<Float>,
        val covarianceGreenRange: ClosedFloatingPointRange<Float>,
        val covarianceBlueRange: ClosedFloatingPointRange<Float>,
    ) {
        val covarianceParameters1: FloatArray
            get() = floatArrayOf(
                coherenceScale / directionalScale,
                1f / (directionalScale * anisotropyScale),
                gradientThreshold,
                1f / directionalScale,
            )

        val covarianceParameters2: FloatArray
            get() = floatArrayOf(
                1f / (directionalScale * isotropicScale),
                1f / gradientTransition,
                0f,
                0f,
            )
    }

    fun build(
        referenceSnr: Float,
        frameCount: Int,
        tuning: PhotonSabreKernelTuning = stockTuning,
    ): Parameters {
        val finiteSnr = referenceSnr.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
        val effectiveSnr = effectiveSnr(finiteSnr, frameCount.coerceAtLeast(0), tuning)
        return Parameters(
            directionalScale = interpolate(effectiveSnr, tuning.directionalScaleByEffectiveSnr),
            isotropicScale = interpolate(effectiveSnr, tuning.isotropicScaleByEffectiveSnr),
            gradientThreshold = tuning.weakTextureBroadeningThreshold ?: interpolate(
                effectiveSnr,
                tuning.weakTextureBroadeningThresholdByEffectiveSnr,
            ),
            gradientTransition = interpolate(
                effectiveSnr,
                tuning.weakTextureBroadeningTransitionByEffectiveSnr,
            ),
            anisotropyScale = interpolate(effectiveSnr, tuning.anisotropyScaleByEffectiveSnr),
            coherenceScale = interpolate(effectiveSnr, tuning.coherenceScaleByEffectiveSnr),
            // The GuideImage shader uses the filtered RGB guide up to this reference SNR.
            forceReferenceColorRgb = finiteSnr <= tuning.filteredReferenceGuideMaxSnr,
            covarianceRedRange = tuning.covarianceRedRange,
            covarianceGreenRange = tuning.covarianceGreenRange,
            covarianceBlueRange = tuning.covarianceBlueRange,
        )
    }

    internal fun effectiveSnr(
        referenceSnr: Float,
        frameCount: Int,
        tuning: PhotonSabreKernelTuning = stockTuning,
    ): Float = referenceSnr * sqrt(frameCount.toFloat() / tuning.snrReferenceFrameCount)

    private fun interpolate(x: Float, points: List<Pair<Float, Float>>): Float {
        if (x <= points.first().first) return points.first().second
        for (index in 1 until points.size) {
            val upper = points[index]
            if (x <= upper.first) {
                val lower = points[index - 1]
                val amount = (x - lower.first) / (upper.first - lower.first)
                return lower.second + amount * (upper.second - lower.second)
            }
        }
        return points.last().second
    }
}
