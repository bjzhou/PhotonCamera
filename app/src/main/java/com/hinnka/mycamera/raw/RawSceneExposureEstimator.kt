package com.hinnka.mycamera.raw

internal enum class RawSceneExposureShotMaxSource {
    MAX_POST_CAPTURE_GAIN,
    MAX_OVERALL_GAIN,
}

internal data class RawSceneExposureShotRange(
    /** Lower endpoint supplied to ComputeAeResults before mode-2 RAW-stat adjustment. */
    val requestMinTetMs: Float,
    /** Lower endpoint reconstructed by ProcessAeStats from the current frame and request. */
    val minTetMs: Float,
    val maxTetMs: Float,
    val maxPostCaptureTetMs: Float,
    val maxOverallTetMs: Float,
    val maxSource: RawSceneExposureShotMaxSource,
)


/** Pure scene-coordinate, model-input and branch-fusion math. */
internal object RawSceneExposureMath {
    private const val TAG = "RawSceneExposureMath"

    // Ordinary MGC/Google ZSL exposure tuning. These are finalizer constraints, not sensor limits.
    const val MAX_POST_CAPTURE_GAIN = 26.5f
    const val MAX_OVERALL_GAIN = 102f
    // MGC 9.7 CaptureTuning::max_hdr_ratio(kHdrPlusOn, autoNight=false, factor=-1).
    // This limits the AE final long/short TET pair before the highlight-preservation step.
    const val FAST_MOMENTS_MAX_HDR_RATIO = 9.8f
    const val MIN_CONFIGURED_MAX_HDR_RATIO = 1f
    const val MAX_CONFIGURED_MAX_HDR_RATIO = 20f

    fun normalizeConfiguredMaxHdrRatio(value: Float): Float =
        if (value.isFinite()) value.coerceIn(MIN_CONFIGURED_MAX_HDR_RATIO, MAX_CONFIGURED_MAX_HDR_RATIO)
        else FAST_MOMENTS_MAX_HDR_RATIO

    // DNG exposure equations use ISO 100 as the portable reference sensitivity. Supported sensor
    // ISO ranges are not part of the DNG image contract and must not be read from the current phone.
    const val DNG_REFERENCE_SENSITIVITY_ISO = 100

    /** Reproduces MGC's ordinary shot-TET range construction before ComputeAeResults. */
    fun resolveMgcShotRange(
        exposureTimeMs: Float,
        overallGain: Float,
        deviceMinTetMs: Float = RawSceneExposureDeviceLimits.MIN_TET_MS,
        maxPostCaptureGain: Float = MAX_POST_CAPTURE_GAIN,
        maxOverallGain: Float = MAX_OVERALL_GAIN,
    ): RawSceneExposureShotRange? {
        if (!exposureTimeMs.isFinite() || exposureTimeMs <= 0f ||
            !overallGain.isFinite() || overallGain <= 0f ||
            !deviceMinTetMs.isFinite() || deviceMinTetMs <= 0f ||
            !maxPostCaptureGain.isFinite() || maxPostCaptureGain < 1f ||
            !maxOverallGain.isFinite() || maxOverallGain < 1f
        ) {
            return null
        }
        val currentTetMs = exposureTimeMs * overallGain
        val maxPostCaptureTetMs = currentTetMs * maxPostCaptureGain
        val maxOverallTetMs = exposureTimeMs * maxOverallGain
        if (!currentTetMs.isFinite() || !maxPostCaptureTetMs.isFinite() ||
            !maxOverallTetMs.isFinite()
        ) {
            return null
        }
        val minTetMs = maxOf(currentTetMs, deviceMinTetMs)
        val limitedMaxTetMs = minOf(maxPostCaptureTetMs, maxOverallTetMs)
        val maxTetMs = maxOf(minTetMs, limitedMaxTetMs)
        val maxSource = if (maxPostCaptureTetMs <= maxOverallTetMs) {
            RawSceneExposureShotMaxSource.MAX_POST_CAPTURE_GAIN
        } else {
            RawSceneExposureShotMaxSource.MAX_OVERALL_GAIN
        }
        return RawSceneExposureShotRange(
            requestMinTetMs = deviceMinTetMs,
            minTetMs = minTetMs,
            maxTetMs = maxTetMs,
            maxPostCaptureTetMs = maxPostCaptureTetMs,
            maxOverallTetMs = maxOverallTetMs,
            maxSource = maxSource,
        )
    }

}
