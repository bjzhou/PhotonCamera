package com.hinnka.mycamera.raw

/**
 * The mutually exclusive capture/development modes for adaptive RAW exposure handling.
 *
 * The adaptive modes share GPU exposure metering and apply their own tone mapping.
 * [QUALCOMM_ADRC] applies scene-linear TMC12 and multi-scale Guided Filter LTM.
 * [PHOTON_HDR] is the default and applies HDRNet bilateral tone mapping.
 * [GOOGLE_LTM] applies synthetic-exposure fusion and shadow level matching.
 * [OFF] disables adaptive exposure and local tone mapping.
 */
enum class RawAdaptiveExposureMode(val persistedValue: String) {
    QUALCOMM_ADRC("QUALCOMM_ADRC"),
    PHOTON_HDR("PHOTON_HDR"),
    GOOGLE_LTM("GOOGLE_LTM"),
    OFF("OFF");

    val usesQualcommAdrc: Boolean
        get() = this == QUALCOMM_ADRC

    val usesPhotonHdr: Boolean
        get() = this == PHOTON_HDR

    val usesGoogleLtm: Boolean
        get() = this == GOOGLE_LTM

    val generatesProfileGainTableMap: Boolean
        get() = this != OFF

    companion object {
        val DEFAULT: RawAdaptiveExposureMode = PHOTON_HDR

        fun resolve(
            usePhotonHdr: Boolean,
            useQualcommAdrc: Boolean = false,
            useGoogleLtm: Boolean = false,
        ): RawAdaptiveExposureMode {
            return when {
                useGoogleLtm -> GOOGLE_LTM
                useQualcommAdrc -> QUALCOMM_ADRC
                usePhotonHdr -> PHOTON_HDR
                else -> OFF
            }
        }

        fun fromPersistedValue(
            value: String?,
            fallback: RawAdaptiveExposureMode = DEFAULT,
        ): RawAdaptiveExposureMode {
            if (value == null) return fallback
            return when {
                value.equals(GOOGLE_LTM.persistedValue, ignoreCase = true) -> GOOGLE_LTM
                value.equals(QUALCOMM_ADRC.persistedValue, ignoreCase = true) -> QUALCOMM_ADRC
                value.equals(PHOTON_HDR.persistedValue, ignoreCase = true) ||
                    value.equals("HDRNET", ignoreCase = true) ||
                    value.equals("HDR_NET", ignoreCase = true) -> PHOTON_HDR
                value.equals(OFF.persistedValue, ignoreCase = true) -> OFF
                else -> fallback
            }
        }
    }
}
