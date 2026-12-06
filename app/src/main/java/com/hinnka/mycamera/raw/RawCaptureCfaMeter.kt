package com.hinnka.mycamera.raw

/** Exposure solved on the selected CFA frame before fusion changes its signal scale. */
@ConsistentCopyVisibility
data class RawCaptureCfaMeter internal constructor(
    val shortGainAtReference: Float,
    val hdrRatio: Float,
    val metadata: RawMetadata,
    val width: Int,
    val height: Int,
    val frameNumber: Long?,
    internal val exposureNormalizationScale: Float = 1f,
) {
    internal fun withExposureNormalizationScale(scale: Float): RawCaptureCfaMeter =
        copy(exposureNormalizationScale = scale)

    internal fun storedExposure(baselineGain: Float): Pair<Float, Float> {
        // Fusion multiplies the selected Bayer signal by this scale when retaining an ultra-short frame.
        // With an unscaled capture, baseline gain is the camera's post-RAW brightness preference.
        val shortGain = if (exposureNormalizationScale == 1f) shortGainAtReference * baselineGain
            else shortGainAtReference / exposureNormalizationScale
        return shortGain to hdrRatio
    }
}
