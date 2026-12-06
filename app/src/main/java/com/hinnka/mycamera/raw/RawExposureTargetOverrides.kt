package com.hinnka.mycamera.raw

import com.hinnka.mycamera.processor.PhotonExposureMeteringTuning

/** An unset target uses the active tuning. Zero is a valid explicit override. */
data class RawExposureTargetOverrides(
    val shortEv: Float? = null,
    val longEv: Float? = null,
) {
    internal fun applyTo(tuning: PhotonExposureMeteringTuning): PhotonExposureMeteringTuning {
        if (shortEv == null && longEv == null) return tuning
        return tuning.copy(
            shortExposureTargetEv = shortEv?.takeIf(Float::isFinite)?.let(::normalizeEv) ?: tuning.shortExposureTargetEv,
            longExposureTargetEv = longEv?.takeIf(Float::isFinite)?.let(::normalizeEv) ?: tuning.longExposureTargetEv,
        )
    }

    companion object {
        val EV_RANGE = -3f..3f

        fun normalizeEv(value: Float): Float =
            if (value.isFinite()) value.coerceIn(EV_RANGE) else 0f
    }
}
