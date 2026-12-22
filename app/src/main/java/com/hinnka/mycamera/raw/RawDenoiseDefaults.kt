package com.hinnka.mycamera.raw

import com.hinnka.mycamera.processor.DenoiseStrength

/**
 * Capture-time multipliers on RAW denoise tuning. Unity keeps the native model
 * amplitude of the selected noise model. Profile coefficients and Photon core tuning
 * are applied independently of these user-strength multipliers.
 */
object RawDenoiseDefaults {
    const val RAW_MAX_LUMA_STRENGTH = 1.0f
    const val RAW_MAX_CHROMA_STRENGTH = 1.0f

    fun normalize(value: Float): Float = DenoiseStrength.clamp(value)
}

/** Baseline defaults for single-image RAW and bitmap denoise when no tuning snapshot is present. */
internal object SingleImageDenoiseTuning {
    const val DEFAULT_LUMA_STRENGTH = 1f
    const val DEFAULT_CHROMA_STRENGTH = 1f
    const val NOISE_SPECTRUM_SEED = 1f
    const val MISSING_REFERENCE_SIGNAL = 0.18f
}
