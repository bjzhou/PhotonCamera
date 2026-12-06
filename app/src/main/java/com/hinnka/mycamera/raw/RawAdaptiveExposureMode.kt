package com.hinnka.mycamera.raw

/**
 * The mutually exclusive capture/development modes for adaptive RAW exposure handling.
 *
 * The adaptive modes share GPU exposure metering and apply their own tone mapping.
 * [QUALCOMM_ADRC] applies scene-linear TMC12 and multi-scale Guided Filter LTM.
 * [HDR_NET] applies HDRNet bilateral tone mapping.
 * [GOOGLE_LTM] is the default and applies synthetic-exposure fusion and shadow level matching.
 * [OFF] disables adaptive exposure and local tone mapping.
 */
enum class RawAdaptiveExposureMode(val persistedValue: String) {
    QUALCOMM_ADRC("QUALCOMM_ADRC"),
    HDR_NET("HDRNet"),
    GOOGLE_LTM("GOOGLE_LTM"),
    OFF("OFF");

    val usesQualcommAdrc: Boolean
        get() = this == QUALCOMM_ADRC

    val usesHdrNet: Boolean
        get() = this == HDR_NET

    val usesGoogleLtm: Boolean
        get() = this == GOOGLE_LTM

    val generatesProfileGainTableMap: Boolean
        get() = this != OFF

    companion object {
        val DEFAULT: RawAdaptiveExposureMode = GOOGLE_LTM

        fun resolve(
            usePhotonHdr: Boolean,
            useQualcommAdrc: Boolean = false,
            useGoogleLtm: Boolean = false,
        ): RawAdaptiveExposureMode {
            return when {
                useGoogleLtm -> GOOGLE_LTM
                useQualcommAdrc -> QUALCOMM_ADRC
                usePhotonHdr -> HDR_NET
                else -> OFF
            }
        }

        fun fromPersistedValue(
            value: String?,
            fallback: RawAdaptiveExposureMode = DEFAULT,
        ): RawAdaptiveExposureMode = parsePersistedValue(value) ?: fallback

        fun parsePersistedValue(value: String?): RawAdaptiveExposureMode? {
            if (value == null) return null
            return when {
                value.equals(GOOGLE_LTM.persistedValue, ignoreCase = true) -> GOOGLE_LTM
                value.equals(QUALCOMM_ADRC.persistedValue, ignoreCase = true) -> QUALCOMM_ADRC
                value.equals(HDR_NET.persistedValue, ignoreCase = true) -> HDR_NET
                value.equals(OFF.persistedValue, ignoreCase = true) -> OFF
                else -> null
            }
        }
    }
}
