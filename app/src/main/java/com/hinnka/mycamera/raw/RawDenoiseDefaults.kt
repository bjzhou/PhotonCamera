package com.hinnka.mycamera.raw

import com.hinnka.mycamera.processor.DenoiseStrength
import com.hinnka.mycamera.processor.PhotonDenoiseFrequencyResponse
import com.hinnka.mycamera.processor.PhotonDenoiseTuning
import com.hinnka.mycamera.processor.PhotonPyramidScales

/**
 * Capture-time multipliers on the HDR+ denoise tuning. Unity keeps the native model
 * amplitude of the selected noise model. Profile coefficients and Photon core tuning
 * are applied independently of these capture-time user-strength multipliers.
 */
object RawDenoiseDefaults {
    const val RAW_MAX_LUMA_STRENGTH = 1.0f
    const val RAW_MAX_CHROMA_STRENGTH = 1.0f

    fun normalize(value: Float): Float = DenoiseStrength.clamp(value)
}

/** Baseline for single-image RAW and bitmap adjustments using the stock denoise assets. */
internal object SingleImageDenoiseTuning {
    const val DEFAULT_LUMA_STRENGTH = 1f
    const val DEFAULT_CHROMA_STRENGTH = 1f
    const val NOISE_SPECTRUM_SEED = 1f
    const val MISSING_REFERENCE_SIGNAL = 0.18f
    const val CHROMA_MEDIAN_FILTER_TYPE = PhotonDenoiseTuning.CHROMA_MEDIAN_DUAL_3_POINT
    val frequencyResponse = PhotonDenoiseFrequencyResponse.DEFAULT
    val lumaStrengthScale = PhotonPyramidScales.uniform(0.3125f)
    val lumaReconstructionBlendScale = PhotonPyramidScales.uniform(0.125f)
    val lumaOutlierDistanceScale = PhotonPyramidScales.uniform(0.8125f)
    val chromaStrengthScale = PhotonPyramidScales.uniform(0.125f)
}
