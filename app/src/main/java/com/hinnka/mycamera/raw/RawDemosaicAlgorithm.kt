package com.hinnka.mycamera.raw

/**
 * Standard 2x2 Bayer demosaic algorithm used for single-frame RAW development.
 *
 * Multi-frame RAW processing always uses Sabre Resolve.
 */
enum class RawDemosaicAlgorithm {
    SABRE_RESOLVE,
    VGN;

    companion object {
        val DEFAULT: RawDemosaicAlgorithm = SABRE_RESOLVE
        const val CAPTURE_PROPERTY_KEY = "rawDemosaicAlgorithm"

        fun fromName(name: String?): RawDemosaicAlgorithm =
            entries.firstOrNull { it.name == name } ?: DEFAULT

        fun writeCaptureProperty(
            properties: Map<String, String>,
            algorithm: RawDemosaicAlgorithm,
        ): Map<String, String> = properties + (CAPTURE_PROPERTY_KEY to algorithm.name)

        fun readCaptureProperty(properties: Map<String, String>): RawDemosaicAlgorithm =
            fromName(properties[CAPTURE_PROPERTY_KEY])
    }
}
